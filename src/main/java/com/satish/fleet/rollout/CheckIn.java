package com.satish.fleet.rollout;

import java.time.Instant;
import java.util.Objects;

/**
 * One device check-in against a rollout campaign. Satellite terminals are
 * only intermittently reachable, so the whole update protocol is driven by
 * these check-ins: a terminal comes online, reports where it is, and the
 * engine answers with the next step. Check-ins arrive out of order and are
 * routinely duplicated (the terminal retries after a link drop), so every
 * check-in carries the device's monotonic {@code sequence} and the engine
 * dedupes on {@code campaignId + deviceId + sequence} — the same
 * idempotency pattern as telemetry ingestion.
 *
 * {@code errorRate} / {@code signalQuality} are the health sample the
 * terminal reports on this check-in (null when it reports none); the health
 * gate consumes the samples of devices already running the target firmware.
 */
public record CheckIn(
        String campaignId,
        String deviceId,
        long sequence,
        Instant timestamp,
        Kind kind,
        String reportedVersion,
        long downloadCheckpointBytes,
        boolean success,
        Double errorRate,
        Double signalQuality) {

    public enum Kind { HELLO, DOWNLOAD_PROGRESS, DOWNLOAD_COMPLETE, APPLY_RESULT, VERIFY_RESULT }

    public CheckIn {
        Objects.requireNonNull(campaignId, "campaignId");
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(reportedVersion, "reportedVersion");
    }

    public String dedupeKey() {
        return campaignId + "|" + deviceId + "|" + sequence;
    }

    public boolean hasHealth() {
        return errorRate != null && signalQuality != null;
    }

    // ---- factories (used by the simulation and tests) ----

    public static CheckIn hello(String campaignId, String deviceId, long seq, Instant at,
                                String version, Double errorRate, Double signalQuality) {
        return new CheckIn(campaignId, deviceId, seq, at, Kind.HELLO, version, 0, false, errorRate, signalQuality);
    }

    public static CheckIn downloadProgress(String campaignId, String deviceId, long seq, Instant at,
                                           String version, long checkpointBytes) {
        return new CheckIn(campaignId, deviceId, seq, at, Kind.DOWNLOAD_PROGRESS, version, checkpointBytes, false, null, null);
    }

    public static CheckIn downloadComplete(String campaignId, String deviceId, long seq, Instant at,
                                           String version, long checkpointBytes) {
        return new CheckIn(campaignId, deviceId, seq, at, Kind.DOWNLOAD_COMPLETE, version, checkpointBytes, false, null, null);
    }

    public static CheckIn applyResult(String campaignId, String deviceId, long seq, Instant at,
                                      String version, boolean success) {
        return new CheckIn(campaignId, deviceId, seq, at, Kind.APPLY_RESULT, version, 0, success, null, null);
    }

    public static CheckIn verifyResult(String campaignId, String deviceId, long seq, Instant at,
                                       String version, boolean success, Double errorRate, Double signalQuality) {
        return new CheckIn(campaignId, deviceId, seq, at, Kind.VERIFY_RESULT, version, 0, success, errorRate, signalQuality);
    }
}
