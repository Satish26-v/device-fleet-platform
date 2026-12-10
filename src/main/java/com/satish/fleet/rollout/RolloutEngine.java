package com.satish.fleet.rollout;

import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.TelemetryEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Staged OTA firmware rollout engine for intermittently-connected
 * terminals.
 *
 * <p>Terminals are only reachable in random online windows, check in out
 * of order, duplicate their check-ins when links flap, and drop offline
 * mid-download. The engine therefore drives everything off idempotent
 * check-ins: each carries the device's monotonic sequence and is deduped
 * on {@code campaignId + deviceId + sequence} (the telemetry-ingestion
 * pattern), and downloads resume from a checkpoint that only moves
 * forward.
 *
 * <p>Rollout proceeds ring by ring (1% → 10% → 50% → 100% by default).
 * After a ring updates, the {@link HealthGate} judges the cohort on its
 * own post-update telemetry against the pre-update fleet baseline: pass
 * and the next ring is promoted; fail and the campaign auto-pauses and
 * the cohort is rolled back to its previous firmware. Every decision is
 * written to the campaign's decision log with its metrics.
 */
public final class RolloutEngine {

    public static final List<Double> DEFAULT_RINGS = List.of(0.01, 0.10, 0.50, 1.00);
    public static final int MAX_ATTEMPTS = 3;
    private static final int HEALTH_WINDOW = 40;
    private static final double RING_SETTLED_FRACTION = 0.90;

    private final HealthGate gate;
    private final Map<String, CampaignContext> contexts = new ConcurrentHashMap<>();

    public RolloutEngine(DegradationDetector detector) {
        this.gate = new HealthGate(detector);
    }

    // ---- campaign lifecycle ----

    public RolloutCampaign createCampaign(String campaignId, String targetVersion,
                                          List<String> deviceIds, Map<String, String> currentVersions,
                                          List<Double> ringFractions, long firmwareSizeBytes, Instant now) {
        if (contexts.containsKey(campaignId)) {
            throw new IllegalArgumentException("campaign already exists: " + campaignId);
        }
        RolloutCampaign campaign = new RolloutCampaign(campaignId, targetVersion, ringFractions, firmwareSizeBytes, now);
        CampaignContext ctx = new CampaignContext(campaign, campaign.ringCount());
        for (String deviceId : deviceIds) {
            int ring = campaign.ringForPercentile(percentileOf(deviceId));
            DeviceUpdate update = new DeviceUpdate(deviceId, ring,
                    currentVersions.getOrDefault(deviceId, "0.0.0"));
            ctx.devices.put(deviceId, update);
            ctx.rings.get(ring).add(update);
        }
        contexts.put(campaignId, ctx);
        return campaign;
    }

    public RolloutCampaign startCampaign(String campaignId, Instant now) {
        CampaignContext ctx = requireContext(campaignId);
        RolloutCampaign campaign = ctx.campaign;
        if (campaign.status() != RolloutCampaign.Status.DRAFT) {
            throw new IllegalStateException("campaign not in DRAFT: " + campaignId);
        }
        campaign.markStarted(now);
        campaign.log(new RolloutCampaign.GateDecision(now, 0, RolloutCampaign.Verdict.STARTED,
                "rollout started: ring 0 opens to " + ctx.rings.get(0).size() + " devices",
                ctx.rings.get(0).size(), 0, 0, 0, 0, 0));
        return campaign;
    }

    public void pauseCampaign(String campaignId, Instant now, String reason) {
        CampaignContext ctx = requireContext(campaignId);
        RolloutCampaign campaign = ctx.campaign;
        if (campaign.status() != RolloutCampaign.Status.RUNNING) {
            throw new IllegalStateException("only a RUNNING campaign can be paused: " + campaignId);
        }
        campaign.setStatus(RolloutCampaign.Status.PAUSED);
        campaign.log(new RolloutCampaign.GateDecision(now, campaign.currentRing(), RolloutCampaign.Verdict.PAUSED,
                reason, ctx.rings.get(campaign.currentRing()).size(), ctx.updatedPerRing[campaign.currentRing()],
                ctx.baselineMeanError(), 0, 0, ctx.ringSamples[campaign.currentRing()]));
    }

    public void resumeCampaign(String campaignId, Instant now) {
        CampaignContext ctx = requireContext(campaignId);
        RolloutCampaign campaign = ctx.campaign;
        if (campaign.status() != RolloutCampaign.Status.PAUSED) {
            throw new IllegalStateException("only a PAUSED campaign can be resumed: " + campaignId);
        }
        campaign.setStatus(RolloutCampaign.Status.RUNNING);
        campaign.log(new RolloutCampaign.GateDecision(now, campaign.currentRing(), RolloutCampaign.Verdict.RESUMED,
                "operator resumed the rollout", ctx.rings.get(campaign.currentRing()).size(),
                ctx.updatedPerRing[campaign.currentRing()], ctx.baselineMeanError(), 0, 0,
                ctx.ringSamples[campaign.currentRing()]));
    }

    public Optional<RolloutCampaign> campaign(String campaignId) {
        CampaignContext ctx = contexts.get(campaignId);
        return ctx == null ? Optional.empty() : Optional.of(ctx.campaign);
    }

    public List<String> campaignIds() {
        return new ArrayList<>(contexts.keySet());
    }

    public Optional<DeviceUpdate> deviceUpdate(String campaignId, String deviceId) {
        CampaignContext ctx = contexts.get(campaignId);
        return ctx == null ? Optional.empty() : Optional.ofNullable(ctx.devices.get(deviceId));
    }

    // ---- check-in handling ----

    public CheckInResponse handleCheckIn(CheckIn in) {
        CampaignContext ctx = requireContext(in.campaignId());
        RolloutCampaign campaign = ctx.campaign;
        DeviceUpdate device = ctx.devices.get(in.deviceId());
        if (device == null) {
            return CheckInResponse.rejected(null, campaign.targetVersion(), campaign.firmwareSizeBytes());
        }
        if (!ctx.seen.add(in.dedupeKey())) {
            ctx.duplicates++;
            return CheckInResponse.duplicate(device.state(), campaign.targetVersion(), campaign.firmwareSizeBytes());
        }
        ctx.totalCheckIns++;

        routeHealthSample(ctx, campaign, device, in);

        CheckInResponse response = switch (in.kind()) {
            case HELLO -> onHello(ctx, campaign, device, in);
            case DOWNLOAD_PROGRESS -> onDownloadProgress(campaign, device, in);
            case DOWNLOAD_COMPLETE -> onDownloadComplete(campaign, device, in);
            case APPLY_RESULT -> onApplyResult(campaign, device, in);
            case VERIFY_RESULT -> onVerifyResult(ctx, campaign, device, in);
        };
        maybeEvaluateGate(ctx, in.timestamp());
        return response;
    }

    private CheckInResponse onHello(CampaignContext ctx, RolloutCampaign campaign, DeviceUpdate device, CheckIn in) {
        boolean offersOpen = (campaign.status() == RolloutCampaign.Status.RUNNING
                || campaign.status() == RolloutCampaign.Status.COMPLETED)
                && device.ring() <= campaign.currentRing();
        if (offersOpen) {
            switch (device.state()) {
                case PENDING -> {
                    device.transitionTo(UpdateState.OFFERED, in.timestamp());
                    return download(device, campaign);
                }
                case OFFERED, DOWNLOADING -> {
                    return download(device, campaign);
                }
                case FAILED -> {
                    if (device.attempts() < MAX_ATTEMPTS) {
                        device.transitionTo(UpdateState.OFFERED, in.timestamp());
                        return download(device, campaign);
                    }
                }
                default -> { /* in-flight or finished: nothing to offer */ }
            }
        }
        return none(device, campaign);
    }

    private CheckInResponse onDownloadProgress(RolloutCampaign campaign, DeviceUpdate device, CheckIn in) {
        if (device.state() == UpdateState.OFFERED) {
            device.transitionTo(UpdateState.DOWNLOADING, in.timestamp());
        }
        if (device.state() == UpdateState.DOWNLOADING) {
            // Checkpoint only moves forward: a re-delivered or out-of-order
            // progress report can never rewind a resumable download.
            device.advanceCheckpoint(in.downloadCheckpointBytes());
            return none(device, campaign);
        }
        return CheckInResponse.rejected(device.state(), campaign.targetVersion(), campaign.firmwareSizeBytes());
    }

    private CheckInResponse onDownloadComplete(RolloutCampaign campaign, DeviceUpdate device, CheckIn in) {
        if (device.state() != UpdateState.DOWNLOADING) {
            return CheckInResponse.rejected(device.state(), campaign.targetVersion(), campaign.firmwareSizeBytes());
        }
        device.advanceCheckpoint(in.downloadCheckpointBytes());
        if (device.checkpointBytes() >= campaign.firmwareSizeBytes()) {
            device.transitionTo(UpdateState.APPLYING, in.timestamp());
            return CheckInResponse.of(CheckInResponse.Action.APPLY, device.state(),
                    campaign.targetVersion(), device.checkpointBytes(), campaign.firmwareSizeBytes());
        }
        // Claimed complete but the checkpoint is short: tell it where to resume.
        return download(device, campaign);
    }

    private CheckInResponse onApplyResult(RolloutCampaign campaign, DeviceUpdate device, CheckIn in) {
        if (device.state() != UpdateState.APPLYING) {
            return CheckInResponse.rejected(device.state(), campaign.targetVersion(), campaign.firmwareSizeBytes());
        }
        if (in.success()) {
            device.transitionTo(UpdateState.VERIFYING, in.timestamp());
            return CheckInResponse.of(CheckInResponse.Action.VERIFY, device.state(),
                    campaign.targetVersion(), device.checkpointBytes(), campaign.firmwareSizeBytes());
        }
        device.recordAttempt();
        device.transitionTo(UpdateState.FAILED, in.timestamp());
        device.resetCheckpoint();
        return CheckInResponse.of(CheckInResponse.Action.RETRY_LATER, device.state(),
                campaign.targetVersion(), 0, campaign.firmwareSizeBytes());
    }

    private CheckInResponse onVerifyResult(CampaignContext ctx, RolloutCampaign campaign, DeviceUpdate device, CheckIn in) {
        if (device.state() != UpdateState.VERIFYING) {
            return CheckInResponse.rejected(device.state(), campaign.targetVersion(), campaign.firmwareSizeBytes());
        }
        if (in.success()) {
            device.transitionTo(UpdateState.UPDATED, in.timestamp());
            device.setCurrentVersion(campaign.targetVersion());
            ctx.updatedPerRing[device.ring()]++;
            return CheckInResponse.of(CheckInResponse.Action.UPDATED_ACK, device.state(),
                    campaign.targetVersion(), device.checkpointBytes(), campaign.firmwareSizeBytes());
        }
        device.recordAttempt();
        device.transitionTo(UpdateState.FAILED, in.timestamp());
        device.resetCheckpoint();
        return CheckInResponse.of(CheckInResponse.Action.RETRY_LATER, device.state(),
                campaign.targetVersion(), 0, campaign.firmwareSizeBytes());
    }

    private CheckInResponse download(DeviceUpdate device, RolloutCampaign campaign) {
        return CheckInResponse.of(CheckInResponse.Action.START_DOWNLOAD, device.state(),
                campaign.targetVersion(), device.checkpointBytes(), campaign.firmwareSizeBytes());
    }

    private CheckInResponse none(DeviceUpdate device, RolloutCampaign campaign) {
        return CheckInResponse.of(CheckInResponse.Action.NONE, device.state(),
                campaign.targetVersion(), device.checkpointBytes(), campaign.firmwareSizeBytes());
    }

    // ---- health samples & the gate ----

    private void routeHealthSample(CampaignContext ctx, RolloutCampaign campaign, DeviceUpdate device, CheckIn in) {
        if (!in.hasHealth()) {
            return;
        }
        boolean runningTarget = in.reportedVersion().equals(campaign.targetVersion());
        if (runningTarget && (device.state() == UpdateState.UPDATED || device.state() == UpdateState.VERIFYING)) {
            List<TelemetryEvent> window = ctx.windows.computeIfAbsent(device.deviceId(), id -> new ArrayList<>());
            window.add(new TelemetryEvent(device.deviceId(), in.timestamp(), in.sequence(),
                    in.signalQuality(), in.errorRate(), 0, 0));
            while (window.size() > HEALTH_WINDOW) {
                window.remove(0);
            }
            ctx.ringErrorSum[device.ring()] += in.errorRate();
            ctx.ringSignalSum[device.ring()] += in.signalQuality();
            ctx.ringSamples[device.ring()]++;
        } else if (!runningTarget) {
            ctx.baselineErrorSum += in.errorRate();
            ctx.baselineSignalSum += in.signalQuality();
            ctx.baselineSamples++;
        }
    }

    private void maybeEvaluateGate(CampaignContext ctx, Instant now) {
        RolloutCampaign campaign = ctx.campaign;
        if (campaign.status() != RolloutCampaign.Status.RUNNING) {
            return;
        }
        int ring = campaign.currentRing();
        List<DeviceUpdate> members = ctx.rings.get(ring);
        if (members.isEmpty()) {
            promote(ctx, now, new HealthGate.CohortReport(0, 0, 0, 0, 0), "ring is empty");
            return;
        }
        long samples = ctx.ringSamples[ring];
        double baseline = ctx.baselineMeanError();
        double cohortMean = samples == 0 ? 0 : ctx.ringErrorSum[ring] / samples;

        // Continuous early-danger check on the running aggregate: a bad
        // build is caught after its first post-update check-ins, long
        // before the ring settles.
        if (gate.aggregateBreached(cohortMean, baseline, samples)) {
            failGate(ctx, now, String.format(
                    "early aggregate breach: cohort error rate %.3f vs baseline %.3f after %d post-update check-ins",
                    cohortMean, baseline, samples));
            return;
        }

        long updated = ctx.updatedPerRing[ring];
        boolean settled = updated >= Math.ceil(RING_SETTLED_FRACTION * members.size());
        if (settled && samples >= Math.max(50, updated)) {
            HealthGate.CohortReport report = gate.analyze(windowsOf(ctx, members));
            if (gate.passes(report, baseline)) {
                promote(ctx, now, report, String.format(
                        "cohort healthy: error rate %.3f vs baseline %.3f, degraded fraction %.2f",
                        report.meanErrorRate(), baseline, report.degradedFraction()));
            } else {
                failGate(ctx, now, String.format(
                        "settled gate failed: cohort error rate %.3f vs baseline %.3f, degraded fraction %.2f",
                        report.meanErrorRate(), baseline, report.degradedFraction()));
            }
        }
    }

    private void promote(CampaignContext ctx, Instant now, HealthGate.CohortReport report, String reason) {
        RolloutCampaign campaign = ctx.campaign;
        int ring = campaign.currentRing();
        campaign.log(new RolloutCampaign.GateDecision(now, ring, RolloutCampaign.Verdict.PROMOTED, reason,
                ctx.rings.get(ring).size(), ctx.updatedPerRing[ring], ctx.baselineMeanError(),
                report.meanErrorRate(), report.degradedFraction(), report.samples()));
        if (ring == campaign.ringCount() - 1) {
            campaign.setStatus(RolloutCampaign.Status.COMPLETED);
            campaign.log(new RolloutCampaign.GateDecision(now, ring, RolloutCampaign.Verdict.COMPLETED,
                    "all rings promoted; rollout complete (stragglers still served on check-in)",
                    ctx.rings.get(ring).size(), ctx.updatedPerRing[ring], ctx.baselineMeanError(),
                    report.meanErrorRate(), report.degradedFraction(), report.samples()));
        } else {
            campaign.advanceRing();
        }
    }

    private void failGate(CampaignContext ctx, Instant now, String reason) {
        RolloutCampaign campaign = ctx.campaign;
        int ring = campaign.currentRing();
        List<DeviceUpdate> members = ctx.rings.get(ring);
        HealthGate.CohortReport report = gate.analyze(windowsOf(ctx, members));
        long updated = ctx.updatedPerRing[ring];
        campaign.recordDetection(updated, report.samples());
        campaign.log(new RolloutCampaign.GateDecision(now, ring, RolloutCampaign.Verdict.GATE_FAILED, reason,
                members.size(), updated, ctx.baselineMeanError(), report.meanErrorRate(),
                report.degradedFraction(), report.samples()));
        // Auto-pause first, then roll the cohort back to its previous firmware.
        campaign.setStatus(RolloutCampaign.Status.PAUSED);
        long rolledBack = rollbackRing(ctx, now);
        campaign.log(new RolloutCampaign.GateDecision(now, ring, RolloutCampaign.Verdict.ROLLED_BACK,
                "auto-paused and rolled back: " + rolledBack + " devices restored to their previous firmware; "
                        + "the rest of the fleet was never offered the build",
                members.size(), rolledBack, ctx.baselineMeanError(), report.meanErrorRate(),
                report.degradedFraction(), report.samples()));
        campaign.setStatus(RolloutCampaign.Status.ROLLED_BACK);
    }

    /** @return how many devices were restored to their previous firmware version. */
    private long rollbackRing(CampaignContext ctx, Instant now) {
        RolloutCampaign campaign = ctx.campaign;
        int ring = campaign.currentRing();
        long rolledBack = 0;
        for (DeviceUpdate device : ctx.rings.get(ring)) {
            switch (device.state()) {
                case UPDATED, VERIFYING -> {
                    boolean wasUpdated = device.state() == UpdateState.UPDATED;
                    device.transitionTo(UpdateState.ROLLED_BACK, now);
                    device.setCurrentVersion(device.previousVersion());
                    device.resetCheckpoint();
                    ctx.windows.remove(device.deviceId());
                    if (wasUpdated) {
                        ctx.updatedPerRing[ring]--;
                    }
                    rolledBack++;
                }
                case OFFERED, DOWNLOADING, APPLYING -> {
                    // Offer withdrawn before the build ever ran: back to waiting.
                    device.transitionTo(UpdateState.PENDING, now);
                    device.resetCheckpoint();
                }
                default -> { /* PENDING / FAILED / ROLLED_BACK: nothing to undo */ }
            }
        }
        return rolledBack;
    }

    private List<List<TelemetryEvent>> windowsOf(CampaignContext ctx, List<DeviceUpdate> members) {
        List<List<TelemetryEvent>> windows = new ArrayList<>();
        for (DeviceUpdate device : members) {
            if (device.state() == UpdateState.UPDATED) {
                List<TelemetryEvent> window = ctx.windows.get(device.deviceId());
                if (window != null && !window.isEmpty()) {
                    windows.add(window);
                }
            }
        }
        return windows;
    }

    // ---- status ----

    public CampaignStatus status(String campaignId) {
        CampaignContext ctx = requireContext(campaignId);
        RolloutCampaign campaign = ctx.campaign;
        Map<UpdateState, Long> histogram = new EnumMap<>(UpdateState.class);
        for (UpdateState s : UpdateState.values()) {
            histogram.put(s, 0L);
        }
        for (DeviceUpdate device : ctx.devices.values()) {
            histogram.merge(device.state(), 1L, Long::sum);
        }
        List<RingStatus> rings = new ArrayList<>();
        for (int r = 0; r < ctx.rings.size(); r++) {
            long updated = 0, inFlight = 0, failed = 0, rolledBack = 0;
            for (DeviceUpdate device : ctx.rings.get(r)) {
                switch (device.state()) {
                    case UPDATED -> updated++;
                    case FAILED -> failed++;
                    case ROLLED_BACK -> rolledBack++;
                    default -> { if (device.state().isInFlight()) inFlight++; }
                }
            }
            rings.add(new RingStatus(r, campaign.ringFractions().get(r), ctx.rings.get(r).size(),
                    updated, inFlight, failed, rolledBack));
        }
        return new CampaignStatus(campaign.campaignId(), campaign.targetVersion(), campaign.status(),
                campaign.currentRing(), rings, histogram, campaign.decisions(),
                ctx.totalCheckIns, ctx.duplicates, ctx.baselineMeanError());
    }

    public record RingStatus(int ring, double cumulativeFraction, int size,
                             long updated, long inFlight, long failed, long rolledBack) {}

    public record CampaignStatus(String campaignId, String targetVersion, RolloutCampaign.Status status,
                                 int currentRing, List<RingStatus> rings,
                                 Map<UpdateState, Long> stateHistogram,
                                 List<RolloutCampaign.GateDecision> decisions,
                                 long totalCheckIns, long duplicateCheckIns, double baselineErrorRate) {}

    /**
     * Stable fleet percentile for a device id. {@code String.hashCode} of
     * similar ids (term-1, term-2, ...) clusters badly under a modulo, so
     * the hash goes through a splitmix-style avalanche mixer first — ring
     * assignment is deterministic across runs and JVMs, and sequential ids
     * spread evenly over the rings.
     */
    static double percentileOf(String deviceId) {
        int h = deviceId.hashCode();
        h ^= h >>> 16;
        h *= 0x7feb352d;
        h ^= h >>> 15;
        h *= 0x846ca68b;
        h ^= h >>> 16;
        return Integer.toUnsignedLong(h) % 100_000 / 100_000.0;
    }

    private CampaignContext requireContext(String campaignId) {
        CampaignContext ctx = contexts.get(campaignId);
        if (ctx == null) {
            throw new IllegalArgumentException("unknown campaign: " + campaignId);
        }
        return ctx;
    }

    private static final class CampaignContext {
        final RolloutCampaign campaign;
        final Map<String, DeviceUpdate> devices = new HashMap<>();
        final List<List<DeviceUpdate>> rings = new ArrayList<>();
        final Set<String> seen = ConcurrentHashMap.newKeySet();
        final Map<String, List<TelemetryEvent>> windows = new HashMap<>();
        final double[] ringErrorSum;
        final double[] ringSignalSum;
        final long[] ringSamples;
        final long[] updatedPerRing;
        double baselineErrorSum;
        double baselineSignalSum;
        long baselineSamples;
        long totalCheckIns;
        long duplicates;

        CampaignContext(RolloutCampaign campaign, int ringCount) {
            this.campaign = campaign;
            for (int i = 0; i < ringCount; i++) {
                rings.add(new ArrayList<>());
            }
            this.ringErrorSum = new double[ringCount];
            this.ringSignalSum = new double[ringCount];
            this.ringSamples = new long[ringCount];
            this.updatedPerRing = new long[ringCount];
        }

        double baselineMeanError() {
            return baselineSamples == 0 ? 0 : baselineErrorSum / baselineSamples;
        }
    }
}
