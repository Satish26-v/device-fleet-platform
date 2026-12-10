package com.satish.fleet.cache;

import java.util.Optional;

/**
 * TTL cache port in front of registry reads. Implementations: the
 * in-memory {@link TtlCache} (zero-setup default) and
 * {@link RedisDeviceCache} (Redis over Jedis). Both count hits and
 * misses the way a Redis INFO stats scrape would report them, and both
 * expire entries after the configured TTL.
 */
public interface Cache<K, V> {

    Optional<V> get(K key);

    void put(K key, V value);

    void invalidate(K key);

    long hits();

    long misses();

    int size();
}
