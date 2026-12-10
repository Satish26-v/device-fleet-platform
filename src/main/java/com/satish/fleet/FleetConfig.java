package com.satish.fleet;

import java.util.function.Function;

/**
 * Adapter selection and connection settings, read from the environment:
 *
 *   FLEET_STORE       memory (default) | postgres
 *   FLEET_CACHE       memory (default) | redis
 *   DATABASE_URL      JDBC URL      (default jdbc:postgresql://localhost:5432/fleet)
 *   DATABASE_USER     (default fleet)
 *   DATABASE_PASSWORD (default fleet-dev-password, matching docker-compose)
 *   REDIS_URL         (default redis://localhost:6379)
 *
 * The defaults keep `mvn test`, the load harness and the rollout
 * simulation running with zero setup; docker-compose sets the postgres /
 * redis selections explicitly.
 */
public record FleetConfig(
        Store store,
        CacheKind cache,
        String jdbcUrl,
        String dbUser,
        String dbPassword,
        String redisUrl) {

    public enum Store { MEMORY, POSTGRES }
    public enum CacheKind { MEMORY, REDIS }

    public static FleetConfig fromEnvironment() {
        return fromEnv(System::getenv);
    }

    static FleetConfig fromEnv(Function<String, String> env) {
        return new FleetConfig(
                parseStore(env.apply("FLEET_STORE")),
                parseCache(env.apply("FLEET_CACHE")),
                orDefault(env.apply("DATABASE_URL"), "jdbc:postgresql://localhost:5432/fleet"),
                orDefault(env.apply("DATABASE_USER"), "fleet"),
                orDefault(env.apply("DATABASE_PASSWORD"), "fleet-dev-password"),
                orDefault(env.apply("REDIS_URL"), "redis://localhost:6379"));
    }

    private static Store parseStore(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("memory")) {
            return Store.MEMORY;
        }
        if (value.equalsIgnoreCase("postgres")) {
            return Store.POSTGRES;
        }
        throw new IllegalArgumentException(
                "FLEET_STORE must be 'memory' or 'postgres', got: " + value);
    }

    private static CacheKind parseCache(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("memory")) {
            return CacheKind.MEMORY;
        }
        if (value.equalsIgnoreCase("redis")) {
            return CacheKind.REDIS;
        }
        throw new IllegalArgumentException(
                "FLEET_CACHE must be 'memory' or 'redis', got: " + value);
    }

    private static String orDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value;
    }
}
