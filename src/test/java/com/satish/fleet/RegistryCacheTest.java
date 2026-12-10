package com.satish.fleet;

import com.satish.fleet.cache.TtlCache;
import com.satish.fleet.model.Device;
import com.satish.fleet.registry.DeviceService;
import com.satish.fleet.registry.InMemoryDeviceRepository;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegistryCacheTest {

    private Device device(String id) {
        return new Device(id, "gateway-x2", "4.2.1", "BASIC",
                Device.Status.ACTIVE, "us-central", Instant.now());
    }

    @Test
    void registerAndGetRoundTrips() {
        DeviceService service = new DeviceService(new InMemoryDeviceRepository());
        service.register(device("dev-1"));
        assertTrue(service.getDevice("dev-1").isPresent());
        assertEquals("gateway-x2", service.getDevice("dev-1").get().model());
        assertEquals(1, service.deviceCount());
    }

    @Test
    void secondReadIsACacheHit() {
        TtlCache<String, Device> cache = new TtlCache<>(Duration.ofSeconds(30));
        DeviceService service = new DeviceService(new InMemoryDeviceRepository(), cache);
        service.register(device("dev-1"));
        service.getDevice("dev-1"); // miss -> populate
        service.getDevice("dev-1"); // hit
        service.getDevice("dev-1"); // hit
        assertEquals(1, cache.misses());
        assertEquals(2, cache.hits());
    }

    @Test
    void expiredEntriesCountAsMisses() throws InterruptedException {
        TtlCache<String, String> cache = new TtlCache<>(Duration.ofMillis(40));
        cache.put("k", "v");
        assertTrue(cache.get("k").isPresent());
        Thread.sleep(70);
        assertTrue(cache.get("k").isEmpty());
        assertEquals(1, cache.misses());
    }

    @Test
    void updatePlanInvalidatesCache() {
        TtlCache<String, Device> cache = new TtlCache<>(Duration.ofSeconds(30));
        DeviceService service = new DeviceService(new InMemoryDeviceRepository(), cache);
        service.register(device("dev-1"));
        assertEquals("BASIC", service.getDevice("dev-1").get().plan()); // populates cache
        service.updatePlan("dev-1", "PREMIUM");
        // Must not serve the stale cached plan.
        assertEquals("PREMIUM", service.getDevice("dev-1").get().plan());
    }

    @Test
    void deleteRemovesDevice() {
        DeviceService service = new DeviceService(new InMemoryDeviceRepository());
        service.register(device("dev-1"));
        assertTrue(service.deleteDevice("dev-1"));
        assertTrue(service.getDevice("dev-1").isEmpty());
        assertFalse(service.deleteDevice("dev-1"));
    }

    @Test
    void unknownDeviceIsEmpty() {
        DeviceService service = new DeviceService(new InMemoryDeviceRepository());
        assertTrue(service.getDevice("nope").isEmpty());
        assertTrue(service.updatePlan("nope", "PREMIUM").isEmpty());
    }
}
