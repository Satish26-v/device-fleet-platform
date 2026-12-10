package com.satish.fleet;

import com.satish.fleet.telemetry.PostgresTelemetryStore;
import com.satish.fleet.telemetry.TelemetryStore;
import org.junit.jupiter.api.Tag;

/**
 * The telemetry-store contract against real PostgreSQL. Excluded from
 * the default build; run with `mvn -Plive test` when a database is
 * reachable at DATABASE_URL (docker-compose or the CI service container).
 */
@Tag("live")
class PostgresTelemetryStoreLiveTest extends TelemetryStoreContractTest {

    @Override
    protected TelemetryStore newStore() {
        FleetConfig config = FleetConfig.fromEnvironment();
        return new PostgresTelemetryStore(config.jdbcUrl(), config.dbUser(), config.dbPassword());
    }
}
