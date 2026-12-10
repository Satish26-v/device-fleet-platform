package com.satish.fleet;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FleetConfigTest {

    private FleetConfig config(Map<String, String> env) {
        return FleetConfig.fromEnv(env::get);
    }

    @Test
    void defaultsAreZeroSetupInMemory() {
        FleetConfig config = config(Map.of());
        assertEquals(FleetConfig.Store.MEMORY, config.store());
        assertEquals(FleetConfig.CacheKind.MEMORY, config.cache());
        assertEquals("jdbc:postgresql://localhost:5432/fleet", config.jdbcUrl());
        assertEquals("redis://localhost:6379", config.redisUrl());
    }

    @Test
    void postgresAndRedisSelectionIsHonoured() {
        FleetConfig config = config(Map.of(
                "FLEET_STORE", "postgres",
                "FLEET_CACHE", "redis",
                "DATABASE_URL", "jdbc:postgresql://db:5432/fleet",
                "REDIS_URL", "redis://cache:6379"));
        assertEquals(FleetConfig.Store.POSTGRES, config.store());
        assertEquals(FleetConfig.CacheKind.REDIS, config.cache());
        assertEquals("jdbc:postgresql://db:5432/fleet", config.jdbcUrl());
        assertEquals("redis://cache:6379", config.redisUrl());
    }

    @Test
    void unknownAdapterNamesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> config(Map.of("FLEET_STORE", "oracle")));
        assertThrows(IllegalArgumentException.class,
                () -> config(Map.of("FLEET_CACHE", "memcached")));
    }
}
