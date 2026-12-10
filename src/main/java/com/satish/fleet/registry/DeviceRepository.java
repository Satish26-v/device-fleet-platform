package com.satish.fleet.registry;

import com.satish.fleet.model.Device;

import java.util.List;
import java.util.Optional;

/**
 * Persistence port for the device registry: keyed CRUD by deviceId.
 * Implementations: {@link PostgresDeviceRepository} (JDBC against
 * PostgreSQL) and {@link InMemoryDeviceRepository} (the zero-setup
 * default for tests and local runs).
 */
public interface DeviceRepository {
    Device save(Device device);
    Optional<Device> findById(String deviceId);
    List<Device> findAll();
    boolean deleteById(String deviceId);
    long count();
}
