package com.satish.fleet.rollout;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A staged firmware rollout campaign. The fleet is divided into rings by
 * cumulative fraction — ring 0 is the first {@code fractions[0]} of the
 * fleet, ring 1 expands to {@code fractions[1]}, and so on (the standard
 * 1% → 10% → 50% → 100% canary ladder). A ring is only promoted after the
 * health gate passes on the cohort that just updated; a failing gate
 * pauses the campaign and rolls the cohort back.
 *
 * Every gate and operator decision is appended to the decision log with
 * its metrics and reason — the audit trail for "why did the rollout stop
 * at 1% at 03:12".
 */
public final class RolloutCampaign {

    public enum Status { DRAFT, RUNNING, PAUSED, COMPLETED, ROLLED_BACK }

    public enum Verdict { STARTED, PROMOTED, GATE_FAILED, ROLLED_BACK, PAUSED, RESUMED, COMPLETED }

    /** One entry in the campaign's decision log. */
    public record GateDecision(
            Instant at,
            int ring,
            Verdict verdict,
            String reason,
            long cohortSize,
            long cohortUpdated,
            double baselineErrorRate,
            double cohortErrorRate,
            double degradedFraction,
            long postUpdateSamples) {}

    private final String campaignId;
    private final String targetVersion;
    private final List<Double> ringFractions; // cumulative, strictly increasing, last is 1.0
    private final long firmwareSizeBytes;
    private final Instant createdAt;
    private final List<GateDecision> decisions = new CopyOnWriteArrayList<>();
    private Status status = Status.DRAFT;
    private int currentRing = -1;
    private Instant startedAt;
    private long devicesUpdatedBeforeDetection = -1;
    private long postUpdateSamplesAtDetection = -1;

    RolloutCampaign(String campaignId, String targetVersion, List<Double> ringFractions,
                    long firmwareSizeBytes, Instant createdAt) {
        this.campaignId = Objects.requireNonNull(campaignId, "campaignId");
        this.targetVersion = Objects.requireNonNull(targetVersion, "targetVersion");
        Objects.requireNonNull(ringFractions, "ringFractions");
        if (ringFractions.isEmpty() || ringFractions.get(ringFractions.size() - 1) != 1.0) {
            throw new IllegalArgumentException("ring fractions must be cumulative and end at 1.0");
        }
        for (int i = 1; i < ringFractions.size(); i++) {
            if (ringFractions.get(i) <= ringFractions.get(i - 1)) {
                throw new IllegalArgumentException("ring fractions must be strictly increasing");
            }
        }
        if (firmwareSizeBytes <= 0) {
            throw new IllegalArgumentException("firmwareSizeBytes must be positive");
        }
        this.ringFractions = List.copyOf(ringFractions);
        this.firmwareSizeBytes = firmwareSizeBytes;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public String campaignId() { return campaignId; }
    public String targetVersion() { return targetVersion; }
    public List<Double> ringFractions() { return ringFractions; }
    public int ringCount() { return ringFractions.size(); }
    public long firmwareSizeBytes() { return firmwareSizeBytes; }
    public Instant createdAt() { return createdAt; }
    public Status status() { return status; }
    public int currentRing() { return currentRing; }
    public Instant startedAt() { return startedAt; }
    public List<GateDecision> decisions() { return new ArrayList<>(decisions); }
    public long devicesUpdatedBeforeDetection() { return devicesUpdatedBeforeDetection; }
    public long postUpdateSamplesAtDetection() { return postUpdateSamplesAtDetection; }

    void markStarted(Instant at) {
        this.status = Status.RUNNING;
        this.currentRing = 0;
        this.startedAt = at;
    }

    void setStatus(Status status) { this.status = status; }
    void advanceRing() { currentRing++; }
    void log(GateDecision decision) { decisions.add(decision); }

    void recordDetection(long updatedBeforeDetection, long samplesAtDetection) {
        this.devicesUpdatedBeforeDetection = updatedBeforeDetection;
        this.postUpdateSamplesAtDetection = samplesAtDetection;
    }

    /** Ring index for a fleet percentile in [0,1): the first ring whose cumulative fraction exceeds it. */
    int ringForPercentile(double percentile) {
        for (int i = 0; i < ringFractions.size(); i++) {
            if (percentile < ringFractions.get(i)) {
                return i;
            }
        }
        return ringFractions.size() - 1;
    }
}
