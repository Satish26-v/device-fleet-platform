package com.satish.fleet.billing;

import com.satish.fleet.model.BillingEvent;
import com.satish.fleet.model.Device;
import com.satish.fleet.registry.DeviceService;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Billing lifecycle service: plan changes and payment outcomes are recorded
 * as an append-only stream of billing events (the same event stream a
 * billing provider's webhooks would feed). A plan change is applied to the
 * registry first, then the event is emitted, so the event log always
 * reflects committed state.
 */
public final class BillingService {

    /** List price per plan, in cents/month. */
    private static long planPriceCents(String plan) {
        return switch (plan) {
            case "BASIC" -> 999;
            case "STANDARD" -> 1999;
            case "PREMIUM" -> 3999;
            default -> 0;
        };
    }

    private final DeviceService deviceService;
    private final List<BillingEvent> events = new CopyOnWriteArrayList<>();

    public BillingService(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    /** Emits SUBSCRIPTION_CREATED for a freshly registered device. */
    public BillingEvent onSubscriptionCreated(Device device, Instant now) {
        BillingEvent event = new BillingEvent(newId(), device.deviceId(),
                BillingEvent.Type.SUBSCRIPTION_CREATED, null, device.plan(),
                planPriceCents(device.plan()), now);
        events.add(event);
        return event;
    }

    /** Changes the device's plan in the registry and emits PLAN_CHANGED. Empty if the device is unknown. */
    public Optional<BillingEvent> changePlan(String deviceId, String newPlan, Instant now) {
        Optional<Device> before = deviceService.getDevice(deviceId);
        if (before.isEmpty()) {
            return Optional.empty();
        }
        String fromPlan = before.get().plan();
        deviceService.updatePlan(deviceId, newPlan);
        BillingEvent event = new BillingEvent(newId(), deviceId,
                BillingEvent.Type.PLAN_CHANGED, fromPlan, newPlan,
                planPriceCents(newPlan) - planPriceCents(fromPlan), now);
        events.add(event);
        return Optional.of(event);
    }

    public BillingEvent recordPayment(String deviceId, boolean succeeded, long amountCents, Instant now) {
        Optional<Device> device = deviceService.getDevice(deviceId);
        BillingEvent event = new BillingEvent(newId(), deviceId,
                succeeded ? BillingEvent.Type.PAYMENT_SUCCEEDED : BillingEvent.Type.PAYMENT_FAILED,
                device.map(Device::plan).orElse(null), device.map(Device::plan).orElse(null),
                amountCents, now);
        events.add(event);
        return event;
    }

    public List<BillingEvent> listEvents() {
        return new ArrayList<>(events);
    }

    public List<BillingEvent> eventsForDevice(String deviceId) {
        List<BillingEvent> result = new ArrayList<>();
        for (BillingEvent e : events) {
            if (e.deviceId().equals(deviceId)) result.add(e);
        }
        return result;
    }

    private static String newId() {
        return "BILL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
