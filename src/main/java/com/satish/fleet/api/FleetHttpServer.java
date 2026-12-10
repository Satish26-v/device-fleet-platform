package com.satish.fleet.api;

import com.satish.fleet.billing.BillingService;
import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.model.BillingEvent;
import com.satish.fleet.model.Device;
import com.satish.fleet.model.TelemetryEvent;
import com.satish.fleet.registry.DeviceService;
import com.satish.fleet.rollout.RolloutCampaign;
import com.satish.fleet.rollout.RolloutEngine;
import com.satish.fleet.telemetry.IngestionService;
import com.satish.fleet.telemetry.TelemetryStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * REST API on the JDK's built-in HttpServer. Routes are versioned under
 * /v1/; /health and /metrics are unversioned operational endpoints. Write
 * endpoints (POST/PUT/DELETE) require a bearer token; reads are open.
 */
public final class FleetHttpServer {

    private final HttpServer server;
    private final DeviceService deviceService;
    private final TelemetryStore telemetryStore;
    private final IngestionService ingestionService;
    private final AlertService alertService;
    private final BillingService billingService;
    private final RolloutEngine rolloutEngine;
    private final String apiToken;

    public FleetHttpServer(int port, DeviceService deviceService, TelemetryStore telemetryStore,
                           IngestionService ingestionService, AlertService alertService,
                           BillingService billingService, RolloutEngine rolloutEngine,
                           String apiToken) throws IOException {
        this.deviceService = deviceService;
        this.telemetryStore = telemetryStore;
        this.ingestionService = ingestionService;
        this.alertService = alertService;
        this.billingService = billingService;
        this.rolloutEngine = rolloutEngine;
        this.apiToken = apiToken;
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/devices", this::handleDevices);
        server.createContext("/v1/telemetry", this::handleTelemetry);
        server.createContext("/v1/alerts", this::handleAlerts);
        server.createContext("/v1/billing/events", this::handleBillingEvents);
        server.createContext("/v1/campaigns", this::handleCampaigns);
        server.createContext("/health", ex -> respond(ex, 200, "{\"status\":\"UP\"}"));
        server.createContext("/metrics", this::handleMetrics);
    }

    public void start() { server.start(); }
    public void stop() { server.stop(0); }
    public int port() { return server.getAddress().getPort(); }

    // ---- /v1/devices ----

    private void handleDevices(HttpExchange ex) throws IOException {
        String rest = ex.getRequestURI().getPath().substring("/v1/devices".length());
        String method = ex.getRequestMethod();
        if (rest.isEmpty() || rest.equals("/")) {
            switch (method) {
                case "GET" -> {
                    String body = deviceService.listDevices().stream()
                            .map(Json::device).collect(Collectors.joining(",", "[", "]"));
                    respond(ex, 200, body);
                }
                case "POST" -> {
                    if (!authorized(ex)) return;
                    Map<String, String> fields = Json.parseFlatObject(readBody(ex));
                    String deviceId = fields.get("deviceId");
                    if (deviceId == null || deviceId.isBlank()) {
                        respond(ex, 400, Json.error("deviceId is required"));
                        return;
                    }
                    Device device = new Device(
                            deviceId,
                            fields.getOrDefault("model", "unknown"),
                            fields.getOrDefault("firmwareVersion", "0.0.0"),
                            fields.getOrDefault("plan", "BASIC"),
                            parseStatus(fields.get("status")),
                            fields.getOrDefault("region", "us-central"),
                            Instant.now());
                    deviceService.register(device);
                    billingService.onSubscriptionCreated(device, Instant.now());
                    respond(ex, 201, Json.device(device));
                }
                default -> respond(ex, 405, Json.error("method not allowed"));
            }
            return;
        }
        String deviceId = rest.substring(1);
        switch (method) {
            case "GET" -> {
                Optional<Device> device = deviceService.getDevice(deviceId);
                if (device.isPresent()) {
                    respond(ex, 200, Json.device(device.get()));
                } else {
                    respond(ex, 404, Json.error("device not found"));
                }
            }
            case "DELETE" -> {
                if (!authorized(ex)) return;
                if (deviceService.deleteDevice(deviceId)) {
                    respond(ex, 204, "");
                } else {
                    respond(ex, 404, Json.error("device not found"));
                }
            }
            default -> respond(ex, 405, Json.error("method not allowed"));
        }
    }

    // ---- /v1/telemetry ----

    private void handleTelemetry(HttpExchange ex) throws IOException {
        switch (ex.getRequestMethod()) {
            case "POST" -> {
                if (!authorized(ex)) return;
                Map<String, String> fields = Json.parseFlatObject(readBody(ex));
                String deviceId = fields.get("deviceId");
                if (deviceId == null || deviceId.isBlank()) {
                    respond(ex, 400, Json.error("deviceId is required"));
                    return;
                }
                TelemetryEvent event = new TelemetryEvent(
                        deviceId,
                        fields.containsKey("timestamp") ? Instant.parse(fields.get("timestamp")) : Instant.now(),
                        parseLong(fields.get("sequence"), 0),
                        parseDouble(fields.get("signalQuality"), 0),
                        parseDouble(fields.get("errorRate"), 0),
                        parseDouble(fields.get("temperatureC"), 0),
                        parseDouble(fields.get("batteryPercent"), 0));
                IngestionService.IngestResult result = ingestionService.ingestBatch(List.of(event));
                respond(ex, result.accepted() > 0 ? 201 : 200,
                        "{\"accepted\":" + result.accepted() + ",\"duplicates\":" + result.duplicates() + "}");
            }
            case "GET" -> {
                Map<String, String> query = queryParams(ex);
                String deviceId = query.get("deviceId");
                if (deviceId == null) {
                    respond(ex, 400, Json.error("deviceId query parameter is required"));
                    return;
                }
                Instant from = query.containsKey("from") ? Instant.parse(query.get("from")) : null;
                Instant to = query.containsKey("to") ? Instant.parse(query.get("to")) : null;
                String body = telemetryStore.query(deviceId, from, to).stream()
                        .map(Json::telemetry).collect(Collectors.joining(",", "[", "]"));
                respond(ex, 200, body);
            }
            default -> respond(ex, 405, Json.error("method not allowed"));
        }
    }

    // ---- /v1/alerts ----

    private void handleAlerts(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("GET")) {
            respond(ex, 405, Json.error("method not allowed"));
            return;
        }
        String deviceId = queryParams(ex).get("deviceId");
        List<com.satish.fleet.model.Alert> alerts = deviceId == null
                ? alertService.listAlerts()
                : alertService.alertsForDevice(deviceId);
        String body = alerts.stream().map(Json::alert).collect(Collectors.joining(",", "[", "]"));
        respond(ex, 200, body);
    }

    // ---- /v1/billing/events ----

    private void handleBillingEvents(HttpExchange ex) throws IOException {
        switch (ex.getRequestMethod()) {
            case "GET" -> {
                String deviceId = queryParams(ex).get("deviceId");
                List<BillingEvent> events = deviceId == null
                        ? billingService.listEvents()
                        : billingService.eventsForDevice(deviceId);
                String body = events.stream().map(Json::billingEvent).collect(Collectors.joining(",", "[", "]"));
                respond(ex, 200, body);
            }
            case "POST" -> {
                if (!authorized(ex)) return;
                Map<String, String> fields = Json.parseFlatObject(readBody(ex));
                String deviceId = fields.get("deviceId");
                String toPlan = fields.get("toPlan");
                if (deviceId == null || toPlan == null) {
                    respond(ex, 400, Json.error("deviceId and toPlan are required"));
                    return;
                }
                Optional<BillingEvent> event = billingService.changePlan(deviceId, toPlan, Instant.now());
                if (event.isPresent()) {
                    respond(ex, 201, Json.billingEvent(event.get()));
                } else {
                    respond(ex, 404, Json.error("device not found"));
                }
            }
            default -> respond(ex, 405, Json.error("method not allowed"));
        }
    }

    // ---- /v1/campaigns ----

    private void handleCampaigns(HttpExchange ex) throws IOException {
        String rest = ex.getRequestURI().getPath().substring("/v1/campaigns".length());
        String method = ex.getRequestMethod();
        if (rest.isEmpty() || rest.equals("/")) {
            switch (method) {
                case "GET" -> {
                    String body = rolloutEngine.campaignIds().stream()
                            .map(id -> Json.campaignStatus(rolloutEngine.status(id)))
                            .collect(Collectors.joining(",", "[", "]"));
                    respond(ex, 200, body);
                }
                case "POST" -> {
                    if (!authorized(ex)) return;
                    Map<String, String> fields = Json.parseFlatObject(readBody(ex));
                    String targetVersion = fields.get("targetVersion");
                    if (targetVersion == null || targetVersion.isBlank()) {
                        respond(ex, 400, Json.error("targetVersion is required"));
                        return;
                    }
                    String campaignId = fields.getOrDefault("campaignId",
                            "CMP-" + java.util.UUID.randomUUID().toString().substring(0, 8).toUpperCase());
                    long firmwareSize = (long) parseDouble(fields.get("firmwareSizeBytes"), 24L * 1024 * 1024);
                    List<Device> devices = deviceService.listDevices();
                    List<String> ids = devices.stream().map(Device::deviceId).toList();
                    Map<String, String> versions = devices.stream()
                            .collect(Collectors.toMap(Device::deviceId, Device::firmwareVersion, (a, b) -> a));
                    try {
                        rolloutEngine.createCampaign(campaignId, targetVersion, ids, versions,
                                RolloutEngine.DEFAULT_RINGS, firmwareSize, Instant.now());
                        rolloutEngine.startCampaign(campaignId, Instant.now());
                    } catch (IllegalArgumentException e) {
                        respond(ex, 409, Json.error(e.getMessage()));
                        return;
                    }
                    respond(ex, 201, Json.campaignStatus(rolloutEngine.status(campaignId)));
                }
                default -> respond(ex, 405, Json.error("method not allowed"));
            }
            return;
        }
        String[] parts = rest.substring(1).split("/");
        String campaignId = parts[0];
        Optional<RolloutCampaign> campaign = rolloutEngine.campaign(campaignId);
        if (campaign.isEmpty()) {
            respond(ex, 404, Json.error("campaign not found"));
            return;
        }
        if (parts.length == 1) {
            if (method.equals("GET")) {
                respond(ex, 200, Json.campaignStatus(rolloutEngine.status(campaignId)));
            } else {
                respond(ex, 405, Json.error("method not allowed"));
            }
            return;
        }
        if (parts.length == 2 && method.equals("POST") && (parts[1].equals("pause") || parts[1].equals("resume"))) {
            if (!authorized(ex)) return;
            try {
                if (parts[1].equals("pause")) {
                    rolloutEngine.pauseCampaign(campaignId, Instant.now(), "paused by operator via API");
                } else {
                    rolloutEngine.resumeCampaign(campaignId, Instant.now());
                }
            } catch (IllegalStateException e) {
                respond(ex, 409, Json.error(e.getMessage()));
                return;
            }
            respond(ex, 200, Json.campaignStatus(rolloutEngine.status(campaignId)));
            return;
        }
        respond(ex, 404, Json.error("not found"));
    }

    // ---- /metrics (Prometheus text format) ----

    private void handleMetrics(HttpExchange ex) throws IOException {
        String body = ""
                + "# HELP fleet_devices_total Devices in the registry\n"
                + "# TYPE fleet_devices_total gauge\n"
                + "fleet_devices_total " + deviceService.deviceCount() + "\n"
                + "# HELP fleet_telemetry_events_total Telemetry events stored\n"
                + "# TYPE fleet_telemetry_events_total counter\n"
                + "fleet_telemetry_events_total " + telemetryStore.count() + "\n"
                + "# HELP fleet_telemetry_duplicates_total Duplicate telemetry events dropped by idempotent ingestion\n"
                + "# TYPE fleet_telemetry_duplicates_total counter\n"
                + "fleet_telemetry_duplicates_total " + ingestionService.duplicateCount() + "\n"
                + "# HELP fleet_cache_hits_total Registry cache hits\n"
                + "# TYPE fleet_cache_hits_total counter\n"
                + "fleet_cache_hits_total " + deviceService.cache().hits() + "\n"
                + "# HELP fleet_cache_misses_total Registry cache misses\n"
                + "# TYPE fleet_cache_misses_total counter\n"
                + "fleet_cache_misses_total " + deviceService.cache().misses() + "\n"
                + "# HELP fleet_alerts_total Predictive-maintenance alerts raised\n"
                + "# TYPE fleet_alerts_total counter\n"
                + "fleet_alerts_total " + alertService.alertCount() + "\n"
                + "# HELP fleet_rollout_campaigns OTA rollout campaigns known to the engine\n"
                + "# TYPE fleet_rollout_campaigns gauge\n"
                + "fleet_rollout_campaigns " + rolloutEngine.campaignIds().size() + "\n";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    // ---- helpers ----

    private boolean authorized(HttpExchange ex) throws IOException {
        String header = ex.getRequestHeaders().getFirst("Authorization");
        if (header != null && header.equals("Bearer " + apiToken)) {
            return true;
        }
        respond(ex, 401, Json.error("missing or invalid bearer token"));
        return false;
    }

    private static Device.Status parseStatus(String raw) {
        if (raw == null) return Device.Status.ACTIVE;
        try {
            return Device.Status.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return Device.Status.ACTIVE;
        }
    }

    private static long parseLong(String raw, long fallback) {
        try { return raw == null ? fallback : Long.parseLong(raw); }
        catch (NumberFormatException e) { return fallback; }
    }

    private static double parseDouble(String raw, double fallback) {
        try { return raw == null ? fallback : Double.parseDouble(raw); }
        catch (NumberFormatException e) { return fallback; }
    }

    private static Map<String, String> queryParams(HttpExchange ex) {
        Map<String, String> params = new java.util.HashMap<>();
        String query = ex.getRequestURI().getRawQuery();
        if (query == null) return params;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                params.put(java.net.URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return params;
    }

    private static String readBody(HttpExchange ex) throws IOException {
        return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        if (status == 204) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
