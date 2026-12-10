package com.satish.fleet;

import com.satish.fleet.cache.Cache;
import com.satish.fleet.cache.TtlCache;
import com.satish.fleet.model.Device;

import java.time.Duration;

class TtlCacheContractTest extends CacheContractTest {

    @Override
    protected Cache<String, Device> newCache(Duration ttl) {
        return new TtlCache<>(ttl);
    }
}
