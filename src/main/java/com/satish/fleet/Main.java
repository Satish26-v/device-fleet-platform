package com.satish.fleet;

import com.satish.fleet.api.FleetHttpServer;
import com.satish.fleet.billing.BillingService;
import com.satish.fleet.cache.Cache;
import com.satish.fleet.cache.RedisDeviceCache;
import com.satish.fleet.cache.TtlCache;
import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.Device;
import com.satish.fleet.registry.DeviceRepository;
import com.satish.fleet.registry.DeviceService;
import com.satish.fleet.registry.InMemoryDeviceRepository;
import com.satish.fleet.registry.PostgresDeviceRepository;
import com.satish.fleet.rollout.RolloutEngine;
import com.satish.fleet.telemetry.InMemoryBroker;
import com.satish.fleet.telemetry.InMemoryTelemetryStore;
import com.satish.fleet.telemetry.IngestionService;
import com.satish.fleet.telemetry.MessageBroker;
import com.satish.fleet.telemetry.PostgresTelemetryStore;
import com.satish.fleet.telemetry.TelemetryStore;

import java.time.Duration;

/**
 * Application entry point: wires the registry, cache, broker, ingestion
 * pipeline, alerting and billing services, starts a background consumer
 * draining the telemetry topic, and serves the REST API.
 *
 * Environment: PORT (default 8080), FLEET_API_TOKEN (default "dev-token"),
 * plus the adapter selection in {@link FleetConfig}: FLEET_STORE=memory|postgres,
 * FLEET_CACHE=memory|redis, DATABASE_URL / DATABASE_USER / DATABASE_PASSWORD,
 * REDIS_URL. Defaults are in-memory, so no infrastructure is required.
 */
public final class Main {

    private static final Duration CACHE_TTL = Duration.ofSeconds(30);

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        String apiToken = System.getenv().getOrDefault("FLEET_API_TOKEN", "dev-token");
        FleetConfig config = FleetConfig.fromEnvironment();

        DeviceRepository repository = switch (config.store()) {
            case MEMORY -> new InMemoryDeviceRepository();
            case POSTGRES -> new PostgresDeviceRepository(
                    config.jdbcUrl(), config.dbUser(), config.dbPassword());
        };
        Cache<String, Device> cache = switch (config.cache()) {
            case MEMORY -> new TtlCache<>(CACHE_TTL);
            case REDIS -> new RedisDeviceCache(config.redisUrl(), CACHE_TTL);
        };
        DeviceService deviceService = new DeviceService(repository, cache);
        TelemetryStore telemetryStore = switch (config.store()) {
            case MEMORY -> new InMemoryTelemetryStore();
            case POSTGRES -> new PostgresTelemetryStore(
                    config.jdbcUrl(), config.dbUser(), config.dbPassword());
        };
        MessageBroker broker = new InMemoryBroker();
        AlertService alertService = new AlertService();
        IngestionService ingestionService = new IngestionService(
                broker, telemetryStore, new DegradationDetector(), alertService);
        BillingService billingService = new BillingService(deviceService);
        RolloutEngine rolloutEngine = new RolloutEngine(new DegradationDetector());

        Thread consumer = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                ingestionService.pollOnce(500, Duration.ofMillis(200));
            }
        }, "telemetry-consumer");
        consumer.setDaemon(true);
        consumer.start();

        FleetHttpServer server = new FleetHttpServer(
                port, deviceService, telemetryStore, ingestionService, alertService, billingService,
                rolloutEngine, apiToken);
        server.start();
        System.out.println("device-fleet-platform listening on port " + server.port()
                + " (store=" + config.store().name().toLowerCase()
                + ", cache=" + config.cache().name().toLowerCase() + ")");
        Thread.currentThread().join();
    }
}
