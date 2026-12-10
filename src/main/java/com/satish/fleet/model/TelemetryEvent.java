package com.satish.fleet.model;

import java.time.Instant;
import java.util.Objects;

/**
 * One telemetry sample reported by a device.
 * Idempotency / dedupe key is deviceId + timestamp + sequence: a device that
 * retries a send after a network flap reuses the same key and is dropped.
 */
public record TelemetryEvent(
        String deviceId,
        Instant timestamp,
        long sequence,
        double signalQuality,   // 0..100, higher is better
        double errorRate,       // 0..1 fraction of failed operations in the interval
        double temperatureC,
        double batteryPercent) {

    public TelemetryEvent {
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(timestamp, "timestamp");
    }

    public String dedupeKey() {
        return deviceId + "|" + timestamp.toEpochMilli() + "|" + sequence;
    }
}
