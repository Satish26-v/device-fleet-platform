package com.satish.fleet.registry;

import com.satish.fleet.model.Device;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Thread-safe in-memory {@link DeviceRepository}. */
public final class InMemoryDeviceRepository implements DeviceRepository {

    private final ConcurrentHashMap<String, Device> devices = new ConcurrentHashMap<>();

    @Override
    public Device save(Device device) {
        devices.put(device.deviceId(), device);
        return device;
    }

    @Override
    public Optional<Device> findById(String deviceId) {
        return Optional.ofNullable(devices.get(deviceId));
    }

    @Override
    public List<Device> findAll() {
        return new ArrayList<>(devices.values());
    }

    @Override
    public boolean deleteById(String deviceId) {
        return devices.remove(deviceId) != null;
    }

    @Override
    public long count() {
        return devices.size();
    }
}
