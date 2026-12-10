package com.satish.fleet.maintenance;

import com.satish.fleet.model.Alert;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Raises alerts from detector results and opens a proactive remediation
 * ticket for each one (schedule a truck roll / push a firmware check before
 * the device fails outright). Repeat detections for the same device+type
 * inside the cooldown are suppressed so a degrading device does not spam
 * the operations queue.
 */
public final class AlertService {

    private static final Duration COOLDOWN = Duration.ofHours(1);

    private final List<Alert> alerts = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Instant> lastRaised = new ConcurrentHashMap<>();

    public Optional<Alert> raise(String deviceId, DegradationDetector.Detection detection, Instant now) {
        String key = deviceId + "|" + detection.type();
        Instant previous = lastRaised.get(key);
        if (previous != null && now.isBefore(previous.plus(COOLDOWN))) {
            return Optional.empty();
        }
        lastRaised.put(key, now);
        String ticketId = "REM-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String action = switch (detection.type()) {
            case DEGRADATION -> "Schedule proactive field check and firmware diagnostics for device " + deviceId;
            case HIGH_ERROR_RATE -> "Open incident: remote diagnostics and possible replacement for device " + deviceId;
        };
        Alert alert = new Alert(
                "ALRT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                deviceId, detection.type(), detection.severity(), detection.message(),
                ticketId, action, now);
        alerts.add(alert);
        return Optional.of(alert);
    }

    public List<Alert> listAlerts() {
        return new ArrayList<>(alerts);
    }

    public List<Alert> alertsForDevice(String deviceId) {
        List<Alert> result = new ArrayList<>();
        for (Alert a : alerts) {
            if (a.deviceId().equals(deviceId)) result.add(a);
        }
        return result;
    }

    public long alertCount() {
        return alerts.size();
    }
}
