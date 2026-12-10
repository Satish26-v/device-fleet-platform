package com.satish.fleet;

import com.satish.fleet.cache.Cache;
import com.satish.fleet.model.Device;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract every {@link Cache} adapter must satisfy: TTL expiry, write
 * invalidation, and hit/miss accounting. Run against the in-memory
 * TtlCache in the default suite and against Redis in the "live"
 * profile. Keys are unique per test.
 */
abstract class CacheContractTest {

    private final String key = "contract-" + UUID.randomUUID();

    protected abstract Cache<String, Device> newCache(Duration ttl);

    private Device device() {
        return new Device(key, "gateway-x2", "4.2.1", "BASIC",
                Device.Status.ACTIVE, "us-central", Instant.parse("2026-01-15T10:30:00Z"));
    }

    @Test
    void putThenGetRoundTrips() {
        Cache<String, Device> cache = newCache(Duration.ofSeconds(30));
        cache.put(key, device());
        assertEquals(device(), cache.get(key).orElseThrow());
    }

    @Test
    void hitsAndMissesAreCounted() {
        Cache<String, Device> cache = newCache(Duration.ofSeconds(30));
        assertTrue(cache.get(key).isEmpty());
        cache.put(key, device());
        assertTrue(cache.get(key).isPresent());
        assertEquals(1, cache.misses());
        assertEquals(1, cache.hits());
    }

    @Test
    void invalidateRemovesEntry() {
        Cache<String, Device> cache = newCache(Duration.ofSeconds(30));
        cache.put(key, device());
        assertEquals(1, cache.size());
        cache.invalidate(key);
        assertTrue(cache.get(key).isEmpty());
        assertEquals(0, cache.size());
    }

    @Test
    void expiredEntriesCountAsMisses() throws InterruptedException {
        Cache<String, Device> cache = newCache(Duration.ofMillis(80));
        cache.put(key, device());
        assertTrue(cache.get(key).isPresent());
        Thread.sleep(160);
        assertTrue(cache.get(key).isEmpty());
        assertEquals(1, cache.misses());
    }
}
