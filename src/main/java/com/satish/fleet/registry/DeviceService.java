package com.satish.fleet.registry;

import com.satish.fleet.cache.Cache;
import com.satish.fleet.cache.TtlCache;
import com.satish.fleet.model.Device;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Registry service: reads go through the TTL cache in front of the
 * repository (the hot path for a 50k-device fleet, where the same device
 * records are read by telemetry, billing and support tooling all day);
 * writes go to the repository and invalidate the cached entry.
 */
public final class DeviceService {

    private final DeviceRepository repository;
    private final Cache<String, Device> cache;

    public DeviceService(DeviceRepository repository) {
        this(repository, new TtlCache<>(Duration.ofSeconds(30)));
    }

    public DeviceService(DeviceRepository repository, Cache<String, Device> cache) {
        this.repository = repository;
        this.cache = cache;
    }

    public Device register(Device device) {
        Device saved = repository.save(device);
        cache.invalidate(device.deviceId());
        return saved;
    }

    public Optional<Device> getDevice(String deviceId) {
        Optional<Device> cached = cache.get(deviceId);
        if (cached.isPresent()) {
            return cached;
        }
        Optional<Device> found = repository.findById(deviceId);
        found.ifPresent(d -> cache.put(deviceId, d));
        return found;
    }

    public List<Device> listDevices() {
        return repository.findAll();
    }

    public Optional<Device> updatePlan(String deviceId, String newPlan) {
        Optional<Device> existing = repository.findById(deviceId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        Device updated = repository.save(existing.get().withPlan(newPlan));
        cache.invalidate(deviceId);
        return Optional.of(updated);
    }

    public boolean deleteDevice(String deviceId) {
        boolean removed = repository.deleteById(deviceId);
        if (removed) {
            cache.invalidate(deviceId);
        }
        return removed;
    }

    public long deviceCount() {
        return repository.count();
    }

    public Cache<String, Device> cache() {
        return cache;
    }
}
