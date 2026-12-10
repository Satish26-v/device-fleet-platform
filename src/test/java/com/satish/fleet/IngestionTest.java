package com.satish.fleet;

import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.TelemetryEvent;
import com.satish.fleet.telemetry.InMemoryBroker;
import com.satish.fleet.telemetry.IngestionService;
import com.satish.fleet.telemetry.MessageBroker;
import com.satish.fleet.telemetry.InMemoryTelemetryStore;
import com.satish.fleet.telemetry.TelemetryStore;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IngestionTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private TelemetryEvent event(String deviceId, long seq, Instant ts) {
        return new TelemetryEvent(deviceId, ts, seq, 90, 0.01, 40, 80);
    }

    private IngestionService newService(TelemetryStore store, MessageBroker broker) {
        return new IngestionService(broker, store, new DegradationDetector(), new AlertService());
    }

    @Test
    void duplicateRetriesAreDropped() {
        TelemetryStore store = new InMemoryTelemetryStore();
        IngestionService service = newService(store, new InMemoryBroker());
        TelemetryEvent e = event("dev-1", 0, T0);
        IngestionService.IngestResult first = service.ingestBatch(List.of(e, event("dev-1", 1, T0.plusSeconds(30))));
        // Same events retried after a network flap: identical dedupe keys.
        IngestionService.IngestResult retry = service.ingestBatch(List.of(e, event("dev-1", 1, T0.plusSeconds(30))));
        assertEquals(2, first.accepted());
        assertEquals(0, first.duplicates());
        assertEquals(0, retry.accepted());
        assertEquals(2, retry.duplicates());
        assertEquals(2, store.count());
        assertEquals(2, service.duplicateCount());
    }

    @Test
    void sameSequenceDifferentTimestampIsNotADuplicate() {
        TelemetryStore store = new InMemoryTelemetryStore();
        IngestionService service = newService(store, new InMemoryBroker());
        service.ingestBatch(List.of(event("dev-1", 0, T0), event("dev-1", 0, T0.plusSeconds(30))));
        assertEquals(2, store.count());
    }

    @Test
    void brokerPipelineDeliversPublishedEvents() {
        TelemetryStore store = new InMemoryTelemetryStore();
        InMemoryBroker broker = new InMemoryBroker();
        IngestionService service = newService(store, broker);
        for (int i = 0; i < 25; i++) {
            broker.publish(MessageBroker.TELEMETRY_TOPIC, event("dev-9", i, T0.plusSeconds(30L * i)));
        }
        int polled = 0;
        int n;
        while ((n = service.pollOnce(10, Duration.ofMillis(50))) > 0) {
            polled += n;
        }
        assertEquals(25, polled);
        assertEquals(25, store.count());
        assertEquals(25, service.latencyStats().count());
    }

    @Test
    void timeRangeQueryFiltersCorrectly() {
        TelemetryStore store = new InMemoryTelemetryStore();
        IngestionService service = newService(store, new InMemoryBroker());
        List<TelemetryEvent> batch = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            batch.add(event("dev-2", i, T0.plusSeconds(60L * i)));
        }
        service.ingestBatch(batch);
        List<TelemetryEvent> window = store.query("dev-2", T0.plusSeconds(120), T0.plusSeconds(300));
        assertEquals(4, window.size()); // minutes 2,3,4,5 inclusive
        assertEquals(T0.plusSeconds(120), window.get(0).timestamp());
        assertEquals(10, store.query("dev-2", null, null).size());
        assertEquals(3, store.recent("dev-2", 3).size());
    }
}
