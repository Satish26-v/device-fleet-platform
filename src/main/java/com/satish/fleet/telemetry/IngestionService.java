package com.satish.fleet.telemetry;

import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.TelemetryEvent;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Telemetry ingestion pipeline: polls batches off the broker, stores them
 * idempotently (device retries collapse on the dedupe key), records ingest
 * latency from publish time, and runs the degradation detector over each
 * touched device's recent window so alerts are raised as data lands.
 */
public final class IngestionService {

    private static final int DETECTOR_WINDOW = 40;

    private final MessageBroker broker;
    private final TelemetryStore store;
    private final DegradationDetector detector;
    private final AlertService alertService;
    private final LatencyStats latencyStats = new LatencyStats();
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong duplicates = new AtomicLong();

    public IngestionService(MessageBroker broker, TelemetryStore store,
                            DegradationDetector detector, AlertService alertService) {
        this.broker = broker;
        this.store = store;
        this.detector = detector;
        this.alertService = alertService;
    }

    /** Ingest one batch directly (used by tests and by the consumer loop). */
    public IngestResult ingestBatch(List<TelemetryEvent> batch) {
        long ok = 0;
        long dup = 0;
        Set<String> touchedDevices = new HashSet<>();
        for (TelemetryEvent event : batch) {
            if (store.add(event)) {
                ok++;
                touchedDevices.add(event.deviceId());
            } else {
                dup++;
            }
        }
        accepted.addAndGet(ok);
        duplicates.addAndGet(dup);
        for (String deviceId : touchedDevices) {
            runDetector(deviceId);
        }
        return new IngestResult(ok, dup);
    }

    /**
     * Poll one batch from the broker and ingest it, recording per-event
     * latency (publish -> stored).
     *
     * @return number of events polled (0 on timeout)
     */
    public int pollOnce(int maxBatch, Duration timeout) {
        List<Envelope> envelopes = broker.poll(MessageBroker.TELEMETRY_TOPIC, maxBatch, timeout);
        if (envelopes.isEmpty()) {
            return 0;
        }
        long now = System.nanoTime();
        for (Envelope envelope : envelopes) {
            latencyStats.record(now - envelope.publishedAtNanos());
        }
        ingestBatch(envelopes.stream().map(Envelope::event).toList());
        return envelopes.size();
    }

    private void runDetector(String deviceId) {
        if (store.countForDevice(deviceId) < DegradationDetector.MIN_WINDOW) {
            return;
        }
        List<TelemetryEvent> window = store.recent(deviceId, DETECTOR_WINDOW);
        detector.analyze(deviceId, window).ifPresent(detection -> {
            TelemetryEvent latest = window.get(window.size() - 1);
            alertService.raise(deviceId, detection, latest.timestamp());
        });
    }

    public long acceptedCount() { return accepted.get(); }
    public long duplicateCount() { return duplicates.get(); }
    public LatencyStats latencyStats() { return latencyStats; }
    public TelemetryStore store() { return store; }

    public record IngestResult(long accepted, long duplicates) {}
}
