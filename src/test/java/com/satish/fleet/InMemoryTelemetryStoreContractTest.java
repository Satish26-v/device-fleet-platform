package com.satish.fleet;

import com.satish.fleet.telemetry.InMemoryTelemetryStore;
import com.satish.fleet.telemetry.TelemetryStore;

class InMemoryTelemetryStoreContractTest extends TelemetryStoreContractTest {

    @Override
    protected TelemetryStore newStore() {
        return new InMemoryTelemetryStore();
    }
}
