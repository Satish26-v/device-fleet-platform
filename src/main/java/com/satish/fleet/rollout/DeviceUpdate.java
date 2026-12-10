package com.satish.fleet.rollout;

import java.time.Instant;
import java.util.Objects;

/**
 * One device's rollout progress within a campaign. Mutable: the engine
 * drives it through the {@link UpdateState} machine as check-ins land.
 * The download checkpoint is the resumability contract — it only ever
 * moves forward, so a terminal whose link drops mid-download resumes from
 * the checkpoint instead of restarting the transfer.
 */
public final class DeviceUpdate {

    private final String deviceId;
    private final int ring;
    private final String previousVersion;
    private UpdateState state = UpdateState.PENDING;
    private String currentVersion;
    private long checkpointBytes;
    private int attempts;
    private Instant updatedAt;

    DeviceUpdate(String deviceId, int ring, String currentVersion) {
        this.deviceId = Objects.requireNonNull(deviceId, "deviceId");
        this.ring = ring;
        this.currentVersion = Objects.requireNonNull(currentVersion, "currentVersion");
        this.previousVersion = currentVersion;
    }

    public String deviceId() { return deviceId; }
    public int ring() { return ring; }
    public UpdateState state() { return state; }
    public String currentVersion() { return currentVersion; }
    public String previousVersion() { return previousVersion; }
    public long checkpointBytes() { return checkpointBytes; }
    public int attempts() { return attempts; }
    public Instant updatedAt() { return updatedAt; }

    /** Guarded transition — throws on an illegal move. */
    void transitionTo(UpdateState next, Instant at) {
        this.state = state.requireTransition(next);
        this.updatedAt = at;
    }

    /** Advance the download checkpoint; never moves backwards. */
    void advanceCheckpoint(long bytes) {
        if (bytes > checkpointBytes) {
            checkpointBytes = bytes;
        }
    }

    void resetCheckpoint() {
        checkpointBytes = 0;
    }

    void recordAttempt() {
        attempts++;
    }

    /** The device now runs {@code version} (target on update, previous on rollback). */
    void setCurrentVersion(String version) {
        this.currentVersion = version;
    }
}
