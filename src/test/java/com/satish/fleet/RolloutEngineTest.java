package com.satish.fleet;

import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.rollout.CheckIn;
import com.satish.fleet.rollout.CheckInResponse;
import com.satish.fleet.rollout.DeviceUpdate;
import com.satish.fleet.rollout.RolloutCampaign;
import com.satish.fleet.rollout.RolloutEngine;
import com.satish.fleet.rollout.UpdateState;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RolloutEngineTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    private static final String CAMPAIGN = "c1";
    private static final String PREV = "4.2.1";
    private static final String TARGET = "5.0.0";
    private static final long FW = 10_000;

    private RolloutEngine engine;
    private List<String> ids;
    private Map<String, AtomicLong> seqs;

    private void newCampaign(int fleetSize, List<Double> rings) {
        engine = new RolloutEngine(new DegradationDetector());
        ids = new ArrayList<>();
        seqs = new HashMap<>();
        Map<String, String> versions = new HashMap<>();
        for (int i = 0; i < fleetSize; i++) {
            String id = "term-" + i;
            ids.add(id);
            versions.put(id, PREV);
            seqs.put(id, new AtomicLong());
        }
        engine.createCampaign(CAMPAIGN, TARGET, ids, versions, rings, FW, T0);
        engine.startCampaign(CAMPAIGN, T0);
    }

    private long seq(String deviceId) {
        return seqs.get(deviceId).incrementAndGet();
    }

    private Instant at(long seconds) {
        return T0.plusSeconds(seconds);
    }

    private List<String> devicesInRing(int ring) {
        List<String> result = new ArrayList<>();
        for (String id : ids) {
            if (engine.deviceUpdate(CAMPAIGN, id).orElseThrow().ring() == ring) {
                result.add(id);
            }
        }
        return result;
    }

    private DeviceUpdate update(String deviceId) {
        return engine.deviceUpdate(CAMPAIGN, deviceId).orElseThrow();
    }

    /** Drives one eligible device through offer -> download -> apply -> verify with healthy pre-update health. */
    private void driveToUpdated(String deviceId, double postError, double postSignal) {
        CheckInResponse r = engine.handleCheckIn(
                CheckIn.hello(CAMPAIGN, deviceId, seq(deviceId), at(0), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.START_DOWNLOAD, r.action(), "expected an offer for " + deviceId);
        long cp = 0;
        while (cp < FW) {
            cp = Math.min(FW, cp + 4_000);
            engine.handleCheckIn(CheckIn.downloadProgress(CAMPAIGN, deviceId, seq(deviceId), at(0), PREV, cp));
        }
        r = engine.handleCheckIn(CheckIn.downloadComplete(CAMPAIGN, deviceId, seq(deviceId), at(0), PREV, FW));
        assertEquals(CheckInResponse.Action.APPLY, r.action());
        r = engine.handleCheckIn(CheckIn.applyResult(CAMPAIGN, deviceId, seq(deviceId), at(0), PREV, true));
        assertEquals(CheckInResponse.Action.VERIFY, r.action());
        r = engine.handleCheckIn(CheckIn.verifyResult(CAMPAIGN, deviceId, seq(deviceId), at(0), TARGET, true,
                postError, postSignal));
        assertEquals(CheckInResponse.Action.UPDATED_ACK, r.action());
        assertEquals(UpdateState.UPDATED, update(deviceId).state());
        assertEquals(TARGET, update(deviceId).currentVersion());
    }

    private void feedPostUpdateSamples(String deviceId, int n, double error, double signal) {
        for (int i = 0; i < n; i++) {
            engine.handleCheckIn(CheckIn.hello(CAMPAIGN, deviceId, seq(deviceId), at(0), TARGET, error, signal));
        }
    }

    // ---- eligibility & rings ----

    @Test
    void onlyCurrentRingDevicesAreOfferedTheUpdate() {
        newCampaign(100, List.of(0.5, 1.0));
        List<String> ring0 = devicesInRing(0);
        List<String> ring1 = devicesInRing(1);
        assertFalse(ring0.isEmpty());
        assertFalse(ring1.isEmpty());

        CheckInResponse offered = engine.handleCheckIn(
                CheckIn.hello(CAMPAIGN, ring0.get(0), seq(ring0.get(0)), at(0), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.START_DOWNLOAD, offered.action());
        assertEquals(UpdateState.OFFERED, update(ring0.get(0)).state());

        CheckInResponse tooEarly = engine.handleCheckIn(
                CheckIn.hello(CAMPAIGN, ring1.get(0), seq(ring1.get(0)), at(0), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.NONE, tooEarly.action());
        assertEquals(UpdateState.PENDING, update(ring1.get(0)).state());
    }

    @Test
    void campaignValidationRejectsBadRings() {
        RolloutEngine e = new RolloutEngine(new DegradationDetector());
        assertThrows(IllegalArgumentException.class, () -> e.createCampaign(
                "bad", TARGET, List.of("term-1"), Map.of("term-1", PREV), List.of(0.5, 0.9), FW, T0));
    }

    // ---- idempotency & resumability ----

    @Test
    void duplicateCheckInChangesNothing() {
        newCampaign(10, List.of(1.0));
        String id = ids.get(0);
        engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(0), PREV, 0.02, 88.0));

        CheckIn progress = new CheckIn(CAMPAIGN, id, 42, at(0), CheckIn.Kind.DOWNLOAD_PROGRESS,
                PREV, 4_000, false, null, null);
        CheckInResponse first = engine.handleCheckIn(progress);
        assertFalse(first.duplicate());
        assertEquals(4_000, update(id).checkpointBytes());

        // The link flapped and the terminal re-sent the same check-in —
        // even with a different payload it must not be applied twice.
        CheckIn resent = new CheckIn(CAMPAIGN, id, 42, at(0), CheckIn.Kind.DOWNLOAD_PROGRESS,
                PREV, 9_999, false, null, null);
        CheckInResponse duplicate = engine.handleCheckIn(resent);
        assertTrue(duplicate.duplicate());
        assertEquals(4_000, update(id).checkpointBytes());
        assertEquals(1, engine.status(CAMPAIGN).duplicateCheckIns());
    }

    @Test
    void downloadResumesFromCheckpointAfterLinkDrop() {
        newCampaign(10, List.of(1.0));
        String id = ids.get(0);
        CheckInResponse offer = engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(0), PREV, 0.02, 88.0));
        assertEquals(0, offer.resumeOffsetBytes());

        engine.handleCheckIn(CheckIn.downloadProgress(CAMPAIGN, id, seq(id), at(0), PREV, 4_000));
        assertEquals(UpdateState.DOWNLOADING, update(id).state());

        // Link dropped at 4,000 of 10,000 bytes. The terminal comes back
        // online later and says hello: the engine offers a resume, not a restart.
        CheckInResponse resume = engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(600), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.START_DOWNLOAD, resume.action());
        assertEquals(4_000, resume.resumeOffsetBytes());

        engine.handleCheckIn(CheckIn.downloadProgress(CAMPAIGN, id, seq(id), at(600), PREV, FW));
        CheckInResponse complete = engine.handleCheckIn(
                CheckIn.downloadComplete(CAMPAIGN, id, seq(id), at(600), PREV, FW));
        assertEquals(CheckInResponse.Action.APPLY, complete.action());
        assertEquals(UpdateState.APPLYING, update(id).state());
    }

    @Test
    void outOfOrderCheckInsAreRejected() {
        newCampaign(10, List.of(1.0));
        String id = ids.get(0);
        CheckInResponse r = engine.handleCheckIn(
                CheckIn.downloadComplete(CAMPAIGN, id, seq(id), at(0), PREV, FW));
        assertTrue(r.rejected());
        assertEquals(UpdateState.PENDING, update(id).state());
        r = engine.handleCheckIn(CheckIn.applyResult(CAMPAIGN, id, seq(id), at(0), PREV, true));
        assertTrue(r.rejected());
        assertEquals(UpdateState.PENDING, update(id).state());
    }

    @Test
    void failedApplyRetriesOnLaterCheckIn() {
        newCampaign(10, List.of(1.0));
        String id = ids.get(0);
        engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(0), PREV, 0.02, 88.0));
        engine.handleCheckIn(CheckIn.downloadProgress(CAMPAIGN, id, seq(id), at(0), PREV, FW));
        engine.handleCheckIn(CheckIn.downloadComplete(CAMPAIGN, id, seq(id), at(0), PREV, FW));
        CheckInResponse failed = engine.handleCheckIn(CheckIn.applyResult(CAMPAIGN, id, seq(id), at(0), PREV, false));
        assertEquals(CheckInResponse.Action.RETRY_LATER, failed.action());
        assertEquals(UpdateState.FAILED, update(id).state());
        assertEquals(1, update(id).attempts());

        CheckInResponse retry = engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(3600), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.START_DOWNLOAD, retry.action());
        assertEquals(UpdateState.OFFERED, update(id).state());
    }

    // ---- the health gate ----

    @Test
    void gatePassesHealthyCohortAndPromotesNextRing() {
        newCampaign(100, List.of(0.5, 1.0));
        List<String> ring0 = devicesInRing(0);
        List<String> ring1 = devicesInRing(1);
        // Baseline samples from the not-yet-updated part of the fleet.
        for (String id : ring1) {
            engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(0), PREV, 0.02, 88.0));
        }
        for (String id : ring0) {
            driveToUpdated(id, 0.021, 87.0);
        }
        for (String id : ring0) {
            feedPostUpdateSamples(id, 3, 0.021, 87.0);
        }
        RolloutCampaign campaign = engine.campaign(CAMPAIGN).orElseThrow();
        assertEquals(RolloutCampaign.Status.RUNNING, campaign.status());
        assertEquals(1, campaign.currentRing());
        assertTrue(campaign.decisions().stream().anyMatch(d ->
                d.verdict() == RolloutCampaign.Verdict.PROMOTED && d.ring() == 0));

        // Ring 1 is open now.
        CheckInResponse r = engine.handleCheckIn(
                CheckIn.hello(CAMPAIGN, ring1.get(0), seq(ring1.get(0)), at(0), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.START_DOWNLOAD, r.action());
    }

    @Test
    void gateFiresOnDegradingCohortAndRollsBack() {
        newCampaign(200, List.of(0.10, 1.0));
        List<String> ring0 = devicesInRing(0);
        List<String> ring1 = devicesInRing(1);
        assertTrue(ring0.size() >= 10, "ring 0 should hold ~20 devices, got " + ring0.size());
        for (String id : ring1) {
            engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(0), PREV, 0.02, 88.0));
        }
        // The new build silently wrecks every terminal that installs it.
        for (String id : ring0) {
            driveToUpdated(id, 0.25, 55.0);
        }
        // Post-update check-ins stream in; the gate must fire on its own.
        RolloutCampaign campaign = engine.campaign(CAMPAIGN).orElseThrow();
        for (int round = 0; round < 40
                && campaign.status() != RolloutCampaign.Status.ROLLED_BACK; round++) {
            for (String id : ring0) {
                feedPostUpdateSamples(id, 1, 0.25, 55.0);
            }
        }
        assertEquals(RolloutCampaign.Status.ROLLED_BACK, campaign.status());
        assertTrue(campaign.decisions().stream().anyMatch(d -> d.verdict() == RolloutCampaign.Verdict.GATE_FAILED));
        assertTrue(campaign.decisions().stream().anyMatch(d -> d.verdict() == RolloutCampaign.Verdict.ROLLED_BACK));
        assertEquals(ring0.size(), campaign.devicesUpdatedBeforeDetection());

        // Every updated terminal is back on the previous firmware...
        for (String id : ring0) {
            assertEquals(UpdateState.ROLLED_BACK, update(id).state());
            assertEquals(PREV, update(id).currentVersion());
        }
        // ...and the rest of the fleet was never touched.
        for (String id : ring1) {
            assertEquals(UpdateState.PENDING, update(id).state());
            assertEquals(PREV, update(id).currentVersion());
        }
    }

    // ---- operator controls ----

    @Test
    void manualPauseSuppressesOffersAndResumeRestoresThem() {
        newCampaign(10, List.of(1.0));
        String id = ids.get(0);
        engine.pauseCampaign(CAMPAIGN, at(0), "operator pause for this test");
        CheckInResponse paused = engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(0), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.NONE, paused.action());
        assertEquals(UpdateState.PENDING, update(id).state());

        engine.resumeCampaign(CAMPAIGN, at(60));
        CheckInResponse resumed = engine.handleCheckIn(CheckIn.hello(CAMPAIGN, id, seq(id), at(60), PREV, 0.02, 88.0));
        assertEquals(CheckInResponse.Action.START_DOWNLOAD, resumed.action());
    }
}
