package com.satish.fleet;

import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.Alert;
import com.satish.fleet.model.TelemetryEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DegradationTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    /** 20 samples: first half healthy, second half error rate climbs and signal falls. */
    private List<TelemetryEvent> degradingWindow(String deviceId) {
        List<TelemetryEvent> events = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            boolean later = i >= 10;
            events.add(new TelemetryEvent(deviceId, T0.plusSeconds(30L * i), i,
                    later ? 55 : 92,          // signal quality collapses
                    later ? 0.22 : 0.02,      // error rate climbs 10x
                    45, 70));
        }
        return events;
    }

    private List<TelemetryEvent> healthyWindow(String deviceId) {
        List<TelemetryEvent> events = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            events.add(new TelemetryEvent(deviceId, T0.plusSeconds(30L * i), i, 90, 0.02, 40, 80));
        }
        return events;
    }

    @Test
    void degradingTrendIsDetected() {
        Optional<DegradationDetector.Detection> detection =
                new DegradationDetector().analyze("dev-1", degradingWindow("dev-1"));
        assertTrue(detection.isPresent());
        assertEquals(Alert.Type.DEGRADATION, detection.get().type());
    }

    @Test
    void healthyTrendRaisesNothing() {
        assertTrue(new DegradationDetector().analyze("dev-1", healthyWindow("dev-1")).isEmpty());
    }

    @Test
    void tooFewSamplesRaisesNothing() {
        assertTrue(new DegradationDetector().analyze("dev-1", healthyWindow("dev-1").subList(0, 5)).isEmpty());
    }

    @Test
    void alertCarriesRemediationTicketAndCooldownSuppressesRepeats() {
        AlertService alerts = new AlertService();
        DegradationDetector.Detection detection =
                new DegradationDetector().analyze("dev-1", degradingWindow("dev-1")).orElseThrow();
        Optional<Alert> first = alerts.raise("dev-1", detection, T0.plusSeconds(600));
        assertTrue(first.isPresent());
        assertTrue(first.get().remediationTicketId().startsWith("REM-"));
        assertTrue(first.get().remediationAction().contains("dev-1"));
        // Same device + type 10 minutes later: inside the 1h cooldown.
        assertTrue(alerts.raise("dev-1", detection, T0.plusSeconds(1200)).isEmpty());
        // After the cooldown it raises again.
        assertTrue(alerts.raise("dev-1", detection, T0.plusSeconds(600).plusSeconds(3601)).isPresent());
        assertEquals(2, alerts.alertCount());
        assertEquals(2, alerts.alertsForDevice("dev-1").size());
    }
}
