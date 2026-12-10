package com.satish.fleet.model;

import java.time.Instant;
import java.util.Objects;

/** A subscription / payment lifecycle event for a device account. */
public record BillingEvent(
        String eventId,
        String deviceId,
        Type type,
        String fromPlan,
        String toPlan,
        long amountCents,
        Instant occurredAt) {

    public enum Type { SUBSCRIPTION_CREATED, PLAN_CHANGED, PAYMENT_SUCCEEDED, PAYMENT_FAILED }

    public BillingEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
