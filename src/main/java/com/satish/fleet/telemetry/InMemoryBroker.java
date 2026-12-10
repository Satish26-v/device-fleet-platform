package com.satish.fleet.telemetry;

import com.satish.fleet.model.TelemetryEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** In-memory {@link MessageBroker} backed by one blocking queue per topic. */
public final class InMemoryBroker implements MessageBroker {

    private final ConcurrentHashMap<String, BlockingQueue<Envelope>> topics = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> published = new ConcurrentHashMap<>();

    @Override
    public void publish(String topic, TelemetryEvent event) {
        queue(topic).offer(new Envelope(event, System.nanoTime()));
        published.computeIfAbsent(topic, t -> new AtomicLong()).incrementAndGet();
    }

    @Override
    public List<Envelope> poll(String topic, int max, Duration timeout) {
        BlockingQueue<Envelope> queue = queue(topic);
        List<Envelope> batch = new ArrayList<>(max);
        try {
            Envelope first = queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (first == null) {
                return batch;
            }
            batch.add(first);
            queue.drainTo(batch, max - 1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return batch;
    }

    @Override
    public long publishedCount(String topic) {
        AtomicLong count = published.get(topic);
        return count == null ? 0 : count.get();
    }

    private BlockingQueue<Envelope> queue(String topic) {
        return topics.computeIfAbsent(topic, t -> new LinkedBlockingQueue<>());
    }
}
