package com.satish.fleet.cache;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis-style TTL cache: values expire after a fixed time-to-live and reads
 * are instrumented with hit/miss counters (the same signals a Redis INFO
 * stats scrape would give). Single-node, in-memory implementation.
 */
public final class TtlCache<K, V> implements Cache<K, V> {

    private record Entry<V>(V value, Instant expiresAt) {}

    private final ConcurrentHashMap<K, Entry<V>> entries = new ConcurrentHashMap<>();
    private final Duration ttl;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();

    public TtlCache(Duration ttl) {
        this.ttl = ttl;
    }

    public Optional<V> get(K key) {
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            misses.incrementAndGet();
            return Optional.empty();
        }
        if (Instant.now().isAfter(entry.expiresAt())) {
            entries.remove(key, entry);
            misses.incrementAndGet();
            return Optional.empty();
        }
        hits.incrementAndGet();
        return Optional.of(entry.value());
    }

    public void put(K key, V value) {
        entries.put(key, new Entry<>(value, Instant.now().plus(ttl)));
    }

    public void invalidate(K key) {
        entries.remove(key);
    }

    public long hits() { return hits.get(); }
    public long misses() { return misses.get(); }
    public int size() { return entries.size(); }
}
