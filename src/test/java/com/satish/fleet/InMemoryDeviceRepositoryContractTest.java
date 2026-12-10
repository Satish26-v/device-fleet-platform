package com.satish.fleet;

import com.satish.fleet.registry.DeviceRepository;
import com.satish.fleet.registry.InMemoryDeviceRepository;

class InMemoryDeviceRepositoryContractTest extends DeviceRepositoryContractTest {

    @Override
    protected DeviceRepository newRepository() {
        return new InMemoryDeviceRepository();
    }
}
