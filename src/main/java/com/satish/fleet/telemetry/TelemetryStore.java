package com.satish.fleet.telemetry;

import com.satish.fleet.model.TelemetryEvent;

import java.time.Instant;
import java.util.List;

/**
 * Telemetry store port: per-device time series plus the dedupe-key set
 * that makes ingestion idempotent. Implementations:
 * {@link InMemoryTelemetryStore} (zero-setup default) and
 * {@link PostgresTelemetryStore} (PostgreSQL over JDBC, where the dedupe
 * key is a primary key and a conflicting insert is dropped).
 */
public interface TelemetryStore {

    /** @return true if the event was new, false if it was a duplicate retry. */
    boolean add(TelemetryEvent event);

    /** Time-range query for one device, oldest first. Null bounds are open. */
    List<TelemetryEvent> query(String deviceId, Instant from, Instant to);

    /** The most recent {@code n} events for a device, oldest first. */
    List<TelemetryEvent> recent(String deviceId, int n);

    long count();

    long countForDevice(String deviceId);
}
