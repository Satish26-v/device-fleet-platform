package com.satish.fleet;

import com.satish.fleet.maintenance.AlertService;
import com.satish.fleet.maintenance.DegradationDetector;
import com.satish.fleet.model.Alert;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Alert de-duplication: a degrading device must open one remediation ticket,
 * not spam the operations queue — repeat detections inside the 1-hour
 * cooldown are suppressed per device+type.
 */
class AlertServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private static DegradationDetector.Detection detection(Alert.Type type) {
        return new DegradationDetector.Detection(type, Alert.Severity.WARNING,
                "signal degrading", 0.02, 0.22, 92, 55);
    }

    @Test
    void raiseCreatesAlertWithRemediationTicket() {
        AlertService service = new AlertService();
        Optional<Alert> raised = service.raise("dev-1", detection(Alert.Type.DEGRADATION), T0);

        assertTrue(raised.isPresent());
        Alert alert = raised.get();
        assertEquals("dev-1", alert.deviceId());
        assertEquals(Alert.Type.DEGRADATION, alert.type());
        assertTrue(alert.alertId().startsWith("ALRT-"));
        assertTrue(alert.remediationTicketId().startsWith("REM-"));
        assertTrue(alert.remediationAction().contains("dev-1"));
        assertEquals(T0, alert.createdAt());
        assertEquals(1, service.alertCount());
    }

    @Test
    void repeatDetectionInsideCooldownIsSuppressed() {
        AlertService service = new AlertService();
        assertTrue(service.raise("dev-1", detection(Alert.Type.DEGRADATION), T0).isPresent());

        Optional<Alert> again = service.raise("dev-1", detection(Alert.Type.DEGRADATION),
                T0.plus(Duration.ofMinutes(59)));
        assertTrue(again.isEmpty());
        assertEquals(1, service.alertCount());
    }

    @Test
    void detectionAfterCooldownRaisesAgain() {
        AlertService service = new AlertService();
        assertTrue(service.raise("dev-1", detection(Alert.Type.DEGRADATION), T0).isPresent());

        Optional<Alert> after = service.raise("dev-1", detection(Alert.Type.DEGRADATION),
                T0.plus(Duration.ofHours(1)));
        assertTrue(after.isPresent());
        assertEquals(2, service.alertCount());
    }

    @Test
    void cooldownIsPerDeviceAndPerType() {
        AlertService service = new AlertService();
        assertTrue(service.raise("dev-1", detection(Alert.Type.DEGRADATION), T0).isPresent());
        // Same device, different problem -> not suppressed.
        assertTrue(service.raise("dev-1", detection(Alert.Type.HIGH_ERROR_RATE), T0).isPresent());
        // Different device, same problem -> not suppressed.
        assertTrue(service.raise("dev-2", detection(Alert.Type.DEGRADATION), T0).isPresent());
        assertEquals(3, service.alertCount());
        assertEquals(2, service.alertsForDevice("dev-1").size());
        assertEquals(1, service.alertsForDevice("dev-2").size());
        assertEquals(0, service.alertsForDevice("dev-unknown").size());
    }

    @Test
    void highErrorRateOpensIncidentAction() {
        AlertService service = new AlertService();
        Alert alert = service.raise("dev-9", detection(Alert.Type.HIGH_ERROR_RATE), T0).orElseThrow();
        assertTrue(alert.remediationAction().contains("incident"));
    }
}
