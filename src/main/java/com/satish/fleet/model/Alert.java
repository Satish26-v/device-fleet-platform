package com.satish.fleet.model;

import java.time.Instant;
import java.util.Objects;

/** A predictive-maintenance alert plus the proactive remediation ticket raised with it. */
public record Alert(
        String alertId,
        String deviceId,
        Type type,
        Severity severity,
        String message,
        String remediationTicketId,
        String remediationAction,
        Instant createdAt) {

    public enum Type { DEGRADATION, HIGH_ERROR_RATE }
    public enum Severity { WARNING, CRITICAL }

    public Alert {
        Objects.requireNonNull(alertId, "alertId");
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(remediationTicketId, "remediationTicketId");
        Objects.requireNonNull(remediationAction, "remediationAction");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
