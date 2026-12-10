package com.satish.fleet;

import com.satish.fleet.registry.DeviceRepository;
import com.satish.fleet.registry.PostgresDeviceRepository;
import org.junit.jupiter.api.Tag;

/**
 * The repository contract against real PostgreSQL. Excluded from the
 * default build; run with `mvn -Plive test` when a database is reachable
 * at DATABASE_URL (docker-compose or the CI service container).
 */
@Tag("live")
class PostgresDeviceRepositoryLiveTest extends DeviceRepositoryContractTest {

    @Override
    protected DeviceRepository newRepository() {
        FleetConfig config = FleetConfig.fromEnvironment();
        return new PostgresDeviceRepository(config.jdbcUrl(), config.dbUser(), config.dbPassword());
    }
}
