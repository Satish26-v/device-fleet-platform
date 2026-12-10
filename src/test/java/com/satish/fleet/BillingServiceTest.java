package com.satish.fleet;

import com.satish.fleet.billing.BillingService;
import com.satish.fleet.model.BillingEvent;
import com.satish.fleet.model.Device;
import com.satish.fleet.registry.DeviceService;
import com.satish.fleet.registry.InMemoryDeviceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BillingServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private DeviceService deviceService;
    private BillingService billingService;

    @BeforeEach
    void setUp() {
        deviceService = new DeviceService(new InMemoryDeviceRepository());
        billingService = new BillingService(deviceService);
        deviceService.register(new Device("dev-1", "gateway-x2", "4.2.1", "BASIC",
                Device.Status.ACTIVE, "us-central", T0));
    }

    @Test
    void subscriptionCreatedEventCarriesPlanAndPrice() {
        Device device = deviceService.getDevice("dev-1").orElseThrow();
        BillingEvent event = billingService.onSubscriptionCreated(device, T0);
        assertEquals(BillingEvent.Type.SUBSCRIPTION_CREATED, event.type());
        assertEquals("BASIC", event.toPlan());
        assertEquals(999, event.amountCents());
    }

    @Test
    void planChangeUpdatesRegistryAndEmitsEventWithDelta() {
        Optional<BillingEvent> event = billingService.changePlan("dev-1", "PREMIUM", T0.plusSeconds(60));
        assertTrue(event.isPresent());
        assertEquals(BillingEvent.Type.PLAN_CHANGED, event.get().type());
        assertEquals("BASIC", event.get().fromPlan());
        assertEquals("PREMIUM", event.get().toPlan());
        assertEquals(3999 - 999, event.get().amountCents());
        assertEquals("PREMIUM", deviceService.getDevice("dev-1").orElseThrow().plan());
    }

    @Test
    void planChangeForUnknownDeviceEmitsNothing() {
        assertTrue(billingService.changePlan("ghost", "PREMIUM", T0).isEmpty());
        assertEquals(0, billingService.listEvents().size());
    }

    @Test
    void paymentOutcomesAreRecorded() {
        billingService.recordPayment("dev-1", true, 999, T0);
        billingService.recordPayment("dev-1", false, 999, T0.plusSeconds(60));
        assertEquals(2, billingService.eventsForDevice("dev-1").size());
        assertEquals(BillingEvent.Type.PAYMENT_SUCCEEDED, billingService.listEvents().get(0).type());
        assertEquals(BillingEvent.Type.PAYMENT_FAILED, billingService.listEvents().get(1).type());
    }
}
