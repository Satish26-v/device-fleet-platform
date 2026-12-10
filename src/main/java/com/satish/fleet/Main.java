package com.satish.fleet;

import com.satish.fleet.api.FleetHttpServer;
import com.satish.fleet.billing.BillingService;
import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.registry.DeviceService;
import com.satish.fleet.registry.InMemoryDeviceRepository;
import com.satish.fleet.rollout.RolloutEngine;
import com.satish.fleet.telemetry.InMemoryBroker;
import com.satish.fleet.telemetry.IngestionService;
import com.satish.fleet.telemetry.MessageBroker;
import com.satish.fleet.telemetry.TelemetryStore;

import java.time.Duration;

/**
 * Application entry point: wires the registry, cache, broker, ingestion
 * pipeline, alerting and billing services, starts a background consumer
 * draining the telemetry topic, and serves the REST API.
 *
 * Environment: PORT (default 8080), FLEET_API_TOKEN (default "dev-token").
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        String apiToken = System.getenv().getOrDefault("FLEET_API_TOKEN", "dev-token");

        DeviceService deviceService = new DeviceService(new InMemoryDeviceRepository());
        TelemetryStore telemetryStore = new TelemetryStore();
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
        System.out.println("device-fleet-platform listening on port " + server.port());
        Thread.currentThread().join();
    }
}
