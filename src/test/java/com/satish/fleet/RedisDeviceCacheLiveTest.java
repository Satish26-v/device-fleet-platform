package com.satish.fleet;

import com.satish.fleet.cache.Cache;
import com.satish.fleet.cache.RedisDeviceCache;
import com.satish.fleet.model.Device;
import org.junit.jupiter.api.Tag;

import java.time.Duration;

/**
 * The cache contract against real Redis. Excluded from the default
 * build; run with `mvn -Plive test` when Redis is reachable at
 * REDIS_URL (docker-compose or the CI service container).
 */
@Tag("live")
class RedisDeviceCacheLiveTest extends CacheContractTest {

    @Override
    protected Cache<String, Device> newCache(Duration ttl) {
        return new RedisDeviceCache(FleetConfig.fromEnvironment().redisUrl(), ttl);
    }
}
