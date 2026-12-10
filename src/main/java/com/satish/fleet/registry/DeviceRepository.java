package com.satish.fleet.registry;

import com.satish.fleet.model.Device;

import java.util.List;
import java.util.Optional;

/**
 * Persistence port for the device registry. The shape mirrors a relational
 * (PostgreSQL-style) repository: keyed CRUD by deviceId. The production
 * adapter would be JDBC against PostgreSQL; tests and local runs use the
 * in-memory implementation.
 */
public interface DeviceRepository {
    Device save(Device device);
    Optional<Device> findById(String deviceId);
    List<Device> findAll();
    boolean deleteById(String deviceId);
    long count();
}
