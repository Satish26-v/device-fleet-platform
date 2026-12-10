package com.satish.fleet.telemetry;

import com.satish.fleet.model.TelemetryEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Telemetry store: per-device time series plus the dedupe-key set that makes
 * ingestion idempotent. The production shape is a partitioned time-series
 * table; here it is concurrent maps, sorted on read.
 */
public final class TelemetryStore {

    private final ConcurrentHashMap<String, List<TelemetryEvent>> byDevice = new ConcurrentHashMap<>();
    private final Set<String> seenKeys = ConcurrentHashMap.newKeySet();

    /** @return true if the event was new, false if it was a duplicate retry. */
    public boolean add(TelemetryEvent event) {
        if (!seenKeys.add(event.dedupeKey())) {
            return false;
        }
        byDevice.computeIfAbsent(event.deviceId(), id -> new ArrayList<>());
        List<TelemetryEvent> list = byDevice.get(event.deviceId());
        synchronized (list) {
            list.add(event);
        }
        return true;
    }

    /** Time-range query for one device, oldest first. Null bounds are open. */
    public List<TelemetryEvent> query(String deviceId, Instant from, Instant to) {
        List<TelemetryEvent> all = snapshot(deviceId);
        List<TelemetryEvent> result = new ArrayList<>();
        for (TelemetryEvent e : all) {
            if (from != null && e.timestamp().isBefore(from)) continue;
            if (to != null && e.timestamp().isAfter(to)) continue;
            result.add(e);
        }
        result.sort(Comparator.comparing(TelemetryEvent::timestamp).thenComparingLong(TelemetryEvent::sequence));
        return result;
    }

    /** The most recent {@code n} events for a device, oldest first. */
    public List<TelemetryEvent> recent(String deviceId, int n) {
        List<TelemetryEvent> all = query(deviceId, null, null);
        if (all.size() <= n) {
            return all;
        }
        return new ArrayList<>(all.subList(all.size() - n, all.size()));
    }

    public long count() {
        return seenKeys.size();
    }

    public long countForDevice(String deviceId) {
        List<TelemetryEvent> list = byDevice.get(deviceId);
        if (list == null) return 0;
        synchronized (list) {
            return list.size();
        }
    }

    private List<TelemetryEvent> snapshot(String deviceId) {
        List<TelemetryEvent> list = byDevice.get(deviceId);
        if (list == null) return List.of();
        synchronized (list) {
            return new ArrayList<>(list);
        }
    }
}
