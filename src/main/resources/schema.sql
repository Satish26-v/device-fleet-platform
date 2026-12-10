-- device-fleet-platform schema (PostgreSQL).
-- Applied idempotently by the JDBC adapters on startup
-- (CREATE ... IF NOT EXISTS), so no separate migration step is needed
-- for this project. The same file can be mounted into a postgres
-- container's /docker-entrypoint-initdb.d/ if preferred.

CREATE TABLE IF NOT EXISTS devices (
    device_id        TEXT PRIMARY KEY,
    model            TEXT NOT NULL,
    firmware_version TEXT NOT NULL,
    plan             TEXT NOT NULL,
    status           TEXT NOT NULL,
    region           TEXT NOT NULL,
    registered_at    TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS telemetry (
    dedupe_key     TEXT PRIMARY KEY,
    device_id      TEXT NOT NULL,
    ts             TIMESTAMPTZ NOT NULL,
    sequence       BIGINT NOT NULL,
    signal_quality DOUBLE PRECISION NOT NULL,
    error_rate     DOUBLE PRECISION NOT NULL,
    temperature_c  DOUBLE PRECISION NOT NULL,
    battery_percent DOUBLE PRECISION NOT NULL
);

-- Time-range queries are always per device, oldest first.
CREATE INDEX IF NOT EXISTS telemetry_device_ts_idx
    ON telemetry (device_id, ts, sequence);
