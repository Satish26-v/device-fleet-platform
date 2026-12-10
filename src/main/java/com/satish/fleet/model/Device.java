package com.satish.fleet.model;

import java.time.Instant;
import java.util.Objects;

/** A managed device in the fleet registry. */
public record Device(
        String deviceId,
        String model,
        String firmwareVersion,
        String plan,
        Status status,
        String region,
        Instant registeredAt) {

    public enum Status { ACTIVE, INACTIVE, MAINTENANCE, DECOMMISSIONED }

    public Device {
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(firmwareVersion, "firmwareVersion");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(registeredAt, "registeredAt");
    }

    public Device withPlan(String newPlan) {
        return new Device(deviceId, model, firmwareVersion, newPlan, status, region, registeredAt);
    }

    public Device withStatus(Status newStatus) {
        return new Device(deviceId, model, firmwareVersion, plan, newStatus, region, registeredAt);
    }
}
