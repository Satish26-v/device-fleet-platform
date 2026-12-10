package com.satish.fleet.telemetry;

import com.satish.fleet.model.TelemetryEvent;

import java.time.Duration;
import java.util.List;

/** A message as delivered by the broker, with the time it was published (for ingest-latency measurement). */
record Envelope(TelemetryEvent event, long publishedAtNanos) {}

/**
 * Broker port for the telemetry pipeline, shaped like a Kafka producer/consumer
 * pair: producers publish to a topic, consumers poll batches. The production
 * adapter would be a Kafka client; this repo ships an in-memory broker with
 * the same publish/poll contract.
 */
public interface MessageBroker {
    String TELEMETRY_TOPIC = "device-telemetry";

    void publish(String topic, TelemetryEvent event);

    /** Poll up to {@code max} messages, waiting up to {@code timeout} for the first one. */
    List<Envelope> poll(String topic, int max, Duration timeout);

    long publishedCount(String topic);
}
