package com.satish.fleet.cache;

import com.satish.fleet.model.Device;
import com.satish.fleet.storage.DataAccessException;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis-backed {@link Cache} for device records, over Jedis. Each device
 * is stored as a Redis hash under {@code fleet:device:<deviceId>} with a
 * millisecond TTL (PEXPIRE), so expiry semantics match {@link TtlCache}:
 * an expired entry reads as a miss. Hit/miss counters are kept locally —
 * the same signals the in-memory cache reports and the /metrics endpoint
 * scrapes.
 */
public final class RedisDeviceCache implements Cache<String, Device>, AutoCloseable {

    static final String KEY_PREFIX = "fleet:device:";

    private final JedisPooled jedis;
    private final Duration ttl;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();

    public RedisDeviceCache(String redisUrl, Duration ttl) {
        this(new JedisPooled(URI.create(redisUrl)), ttl);
    }

    public RedisDeviceCache(JedisPooled jedis, Duration ttl) {
        this.jedis = jedis;
        this.ttl = ttl;
    }

    @Override
    public Optional<Device> get(String deviceId) {
        Map<String, String> fields;
        try {
            fields = jedis.hgetAll(key(deviceId));
        } catch (RuntimeException e) {
            throw new DataAccessException("redis cache get failed for " + deviceId, e);
        }
        Device device = decode(deviceId, fields);
        if (device == null) {
            misses.incrementAndGet();
            return Optional.empty();
        }
        hits.incrementAndGet();
        return Optional.of(device);
    }

    @Override
    public void put(String deviceId, Device device) {
        try {
            jedis.hset(key(deviceId), encode(device));
            jedis.pexpire(key(deviceId), ttl.toMillis());
        } catch (RuntimeException e) {
            throw new DataAccessException("redis cache put failed for " + deviceId, e);
        }
    }

    @Override
    public void invalidate(String deviceId) {
        try {
            jedis.del(key(deviceId));
        } catch (RuntimeException e) {
            throw new DataAccessException("redis cache invalidate failed for " + deviceId, e);
        }
    }

    @Override
    public long hits() { return hits.get(); }

    @Override
    public long misses() { return misses.get(); }

    @Override
    public int size() {
        try {
            int count = 0;
            String cursor = ScanParams.SCAN_POINTER_START;
            ScanParams params = new ScanParams().match(KEY_PREFIX + "*").count(500);
            do {
                ScanResult<String> result = jedis.scan(cursor, params);
                count += result.getResult().size();
                cursor = result.getCursor();
            } while (!ScanParams.SCAN_POINTER_START.equals(cursor));
            return count;
        } catch (RuntimeException e) {
            throw new DataAccessException("redis cache size failed", e);
        }
    }

    @Override
    public void close() {
        jedis.close();
    }

    private static String key(String deviceId) {
        return KEY_PREFIX + deviceId;
    }

    private static Map<String, String> encode(Device d) {
        Map<String, String> fields = new HashMap<>();
        fields.put("model", d.model());
        fields.put("firmwareVersion", d.firmwareVersion());
        fields.put("plan", d.plan());
        fields.put("status", d.status().name());
        fields.put("region", d.region());
        fields.put("registeredAt", d.registeredAt().toString());
        return fields;
    }

    /** @return the decoded device, or null if the hash is absent or incomplete. */
    private static Device decode(String deviceId, Map<String, String> f) {
        if (f == null || f.isEmpty()
                || f.get("model") == null || f.get("firmwareVersion") == null
                || f.get("plan") == null || f.get("status") == null
                || f.get("region") == null || f.get("registeredAt") == null) {
            return null;
        }
        return new Device(
                deviceId,
                f.get("model"),
                f.get("firmwareVersion"),
                f.get("plan"),
                Device.Status.valueOf(f.get("status")),
                f.get("region"),
                Instant.parse(f.get("registeredAt")));
    }
}
