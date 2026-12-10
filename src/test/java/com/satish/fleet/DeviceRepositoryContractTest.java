package com.satish.fleet;

import com.satish.fleet.model.Device;
import com.satish.fleet.registry.DeviceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract every {@link DeviceRepository} adapter must satisfy. Run
 * against the in-memory adapter in the default suite and against
 * PostgreSQL in the "live" profile. Device ids are unique per test so
 * the persistent adapters need no cleanup.
 */
abstract class DeviceRepositoryContractTest {

    private final String prefix = "contract-" + UUID.randomUUID() + "-";
    private DeviceRepository repository;

    protected abstract DeviceRepository newRepository();

    @BeforeEach
    void setUp() {
        repository = newRepository();
    }

    private Device device(String suffix) {
        return new Device(prefix + suffix, "gateway-x2", "4.2.1", "BASIC",
                Device.Status.ACTIVE, "us-central",
                Instant.parse("2026-01-15T10:30:00Z"));
    }

    private String id(String suffix) {
        return prefix + suffix;
    }

    @Test
    void saveAndFindRoundTrips() {
        Device saved = repository.save(device("a"));
        assertEquals(device("a"), saved);
        assertEquals(device("a"), repository.findById(id("a")).orElseThrow());
    }

    @Test
    void saveOverwritesExistingDevice() {
        repository.save(device("a"));
        repository.save(device("a").withPlan("PREMIUM"));
        assertEquals("PREMIUM", repository.findById(id("a")).orElseThrow().plan());
    }

    @Test
    void unknownDeviceIsEmpty() {
        assertTrue(repository.findById(id("missing")).isEmpty());
    }

    @Test
    void findAllIncludesSavedDevices() {
        repository.save(device("a"));
        repository.save(device("b"));
        var ids = repository.findAll().stream().map(Device::deviceId).toList();
        assertTrue(ids.contains(id("a")));
        assertTrue(ids.contains(id("b")));
    }

    @Test
    void deleteRemovesDevice() {
        repository.save(device("a"));
        assertTrue(repository.deleteById(id("a")));
        assertTrue(repository.findById(id("a")).isEmpty());
        assertFalse(repository.deleteById(id("a")));
    }

    @Test
    void countReflectsSavesAndDeletes() {
        long before = repository.count();
        repository.save(device("a"));
        repository.save(device("b"));
        assertEquals(before + 2, repository.count());
        repository.deleteById(id("a"));
        assertEquals(before + 1, repository.count());
    }
}
