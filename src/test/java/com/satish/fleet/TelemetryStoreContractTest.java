package com.satish.fleet;

import com.satish.fleet.model.TelemetryEvent;
import com.satish.fleet.telemetry.TelemetryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract every {@link TelemetryStore} adapter must satisfy. Run
 * against the in-memory store in the default suite and against
 * PostgreSQL in the "live" profile. Device ids are unique per test.
 */
abstract class TelemetryStoreContractTest {

    private final String deviceId = "contract-" + UUID.randomUUID();
    private TelemetryStore store;

    protected abstract TelemetryStore newStore();

    @BeforeEach
    void setUp() {
        store = newStore();
    }

    private TelemetryEvent event(long sequence, long epochSecond) {
        return new TelemetryEvent(deviceId, Instant.ofEpochSecond(epochSecond),
                sequence, 90.0, 0.02, 41.0, 87.0);
    }

    @Test
    void addReportsNewThenDuplicate() {
        assertTrue(store.add(event(1, 1_700_000_000L)));
        assertFalse(store.add(event(1, 1_700_000_000L))); // same dedupe key: retry
        assertEquals(1, store.countForDevice(deviceId));
    }

    @Test
    void queryFiltersByRangeAndSortsOldestFirst() {
        store.add(event(3, 1_700_000_300L));
        store.add(event(1, 1_700_000_100L));
        store.add(event(2, 1_700_000_200L));
        var all = store.query(deviceId, null, null);
        assertEquals(3, all.size());
        assertEquals(1, all.get(0).sequence());
        assertEquals(3, all.get(2).sequence());
        var ranged = store.query(deviceId,
                Instant.ofEpochSecond(1_700_000_150L), Instant.ofEpochSecond(1_700_000_250L));
        assertEquals(1, ranged.size());
        assertEquals(2, ranged.get(0).sequence());
    }

    @Test
    void recentReturnsNewestOldestFirst() {
        for (long seq = 1; seq <= 5; seq++) {
            store.add(event(seq, 1_700_000_000L + seq * 100));
        }
        var recent = store.recent(deviceId, 2);
        assertEquals(2, recent.size());
        assertEquals(4, recent.get(0).sequence());
        assertEquals(5, recent.get(1).sequence());
    }

    @Test
    void countsTrackStoredEvents() {
        long before = store.count();
        store.add(event(1, 1_700_000_000L));
        store.add(event(2, 1_700_000_100L));
        assertEquals(before + 2, store.count());
        assertEquals(2, store.countForDevice(deviceId));
        assertEquals(0, store.countForDevice(deviceId + "-other"));
    }
}
