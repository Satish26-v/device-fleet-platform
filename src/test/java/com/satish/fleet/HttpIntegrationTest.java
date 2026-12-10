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
import com.satish.fleet.telemetry.InMemoryTelemetryStore;
import com.satish.fleet.telemetry.TelemetryStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpIntegrationTest {

    private static final String TOKEN = "test-token";
    private static FleetHttpServer server;
    private static HttpClient client;
    private static String base;

    @BeforeAll
    static void startServer() throws Exception {
        DeviceService deviceService = new DeviceService(new InMemoryDeviceRepository());
        TelemetryStore store = new InMemoryTelemetryStore();
        AlertService alertService = new AlertService();
        IngestionService ingestion = new IngestionService(
                new InMemoryBroker(), store, new DegradationDetector(), alertService);
        BillingService billingService = new BillingService(deviceService);
        RolloutEngine rolloutEngine = new RolloutEngine(new DegradationDetector());
        server = new FleetHttpServer(0, deviceService, store, ingestion, alertService, billingService,
                rolloutEngine, TOKEN);
        server.start();
        base = "http://localhost:" + server.port();
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    static void stopServer() {
        server.stop();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path));
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        HttpResponse<String> res = send(request("/health").GET().build());
        assertEquals(200, res.statusCode());
        assertTrue(res.body().contains("\"UP\""));
    }

    @Test
    void writeEndpointsRequireBearerToken() throws Exception {
        String json = "{\"deviceId\":\"dev-http-1\",\"model\":\"gateway-x2\",\"plan\":\"BASIC\"}";
        HttpResponse<String> noToken = send(request("/v1/devices")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build());
        assertEquals(401, noToken.statusCode());

        HttpResponse<String> wrongToken = send(request("/v1/devices")
                .header("Authorization", "Bearer nope")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build());
        assertEquals(401, wrongToken.statusCode());
    }

    @Test
    void deviceLifecycleAndTelemetryFlow() throws Exception {
        String deviceJson = "{\"deviceId\":\"dev-http-2\",\"model\":\"gateway-x2\","
                + "\"firmwareVersion\":\"4.2.1\",\"plan\":\"STANDARD\",\"region\":\"us-east\"}";
        HttpResponse<String> created = send(request("/v1/devices")
                .header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(deviceJson)).build());
        assertEquals(201, created.statusCode());
        assertTrue(created.body().contains("\"dev-http-2\""));

        HttpResponse<String> fetched = send(request("/v1/devices/dev-http-2").GET().build());
        assertEquals(200, fetched.statusCode());
        assertTrue(fetched.body().contains("\"STANDARD\""));

        String telemetryJson = "{\"deviceId\":\"dev-http-2\",\"timestamp\":\"2026-12-01T00:00:00Z\","
                + "\"sequence\":0,\"signalQuality\":91.5,\"errorRate\":0.01,\"temperatureC\":41.0,\"batteryPercent\":77.0}";
        HttpResponse<String> ingested = send(request("/v1/telemetry")
                .header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(telemetryJson)).build());
        assertEquals(201, ingested.statusCode());
        assertTrue(ingested.body().contains("\"accepted\":1"));

        // Retried send of the same sample is a duplicate, not a second record.
        HttpResponse<String> retried = send(request("/v1/telemetry")
                .header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(telemetryJson)).build());
        assertEquals(200, retried.statusCode());
        assertTrue(retried.body().contains("\"duplicates\":1"));

        HttpResponse<String> queried = send(request("/v1/telemetry?deviceId=dev-http-2").GET().build());
        assertEquals(200, queried.statusCode());
        assertTrue(queried.body().contains("\"sequence\":0"));

        HttpResponse<String> missing = send(request("/v1/devices/ghost").GET().build());
        assertEquals(404, missing.statusCode());
    }

    @Test
    void billingPlanChangeOverHttp() throws Exception {
        String deviceJson = "{\"deviceId\":\"dev-http-3\",\"model\":\"gateway-x2\",\"plan\":\"BASIC\"}";
        send(request("/v1/devices").header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(deviceJson)).build());

        HttpResponse<String> changed = send(request("/v1/billing/events")
                .header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"deviceId\":\"dev-http-3\",\"toPlan\":\"PREMIUM\"}")).build());
        assertEquals(201, changed.statusCode());
        assertTrue(changed.body().contains("\"PLAN_CHANGED\""));
        assertTrue(changed.body().contains("\"toPlan\":\"PREMIUM\""));

        HttpResponse<String> events = send(request("/v1/billing/events?deviceId=dev-http-3").GET().build());
        assertEquals(200, events.statusCode());
        assertTrue(events.body().contains("SUBSCRIPTION_CREATED"));
        assertTrue(events.body().contains("PLAN_CHANGED"));
    }

    @Test
    void metricsExposePrometheusCounters() throws Exception {
        HttpResponse<String> res = send(request("/metrics").GET().build());
        assertEquals(200, res.statusCode());
        assertTrue(res.body().contains("fleet_devices_total"));
        assertTrue(res.body().contains("fleet_telemetry_events_total"));
        assertTrue(res.body().contains("fleet_cache_hits_total"));
        assertTrue(res.body().contains("fleet_alerts_total"));
    }
}
