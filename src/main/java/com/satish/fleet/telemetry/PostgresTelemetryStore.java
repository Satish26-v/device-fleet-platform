package com.satish.fleet.telemetry;

import com.satish.fleet.model.TelemetryEvent;
import com.satish.fleet.storage.DataAccessException;
import com.satish.fleet.storage.Schemas;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * PostgreSQL adapter for {@link TelemetryStore}, over plain JDBC.
 * Idempotent ingestion maps directly onto the database: the dedupe key
 * is the primary key and {@code ON CONFLICT DO NOTHING} drops a retried
 * send, with the update count reporting whether the event was new.
 * The schema (schema.sql) is applied idempotently on construction.
 */
public final class PostgresTelemetryStore implements TelemetryStore {

    private final String jdbcUrl;
    private final String user;
    private final String password;

    public PostgresTelemetryStore(String jdbcUrl, String user, String password) {
        this.jdbcUrl = jdbcUrl;
        this.user = user;
        this.password = password;
        try (Connection connection = connect()) {
            Schemas.applyPostgresSchema(connection);
        } catch (SQLException e) {
            throw new DataAccessException("failed to initialise PostgreSQL telemetry store", e);
        }
    }

    @Override
    public boolean add(TelemetryEvent event) {
        String sql = """
                INSERT INTO telemetry (dedupe_key, device_id, ts, sequence,
                                       signal_quality, error_rate, temperature_c, battery_percent)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (dedupe_key) DO NOTHING
                """;
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, event.dedupeKey());
            ps.setString(2, event.deviceId());
            ps.setTimestamp(3, Timestamp.from(event.timestamp()));
            ps.setLong(4, event.sequence());
            ps.setDouble(5, event.signalQuality());
            ps.setDouble(6, event.errorRate());
            ps.setDouble(7, event.temperatureC());
            ps.setDouble(8, event.batteryPercent());
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException("failed to store telemetry for " + event.deviceId(), e);
        }
    }

    @Override
    public List<TelemetryEvent> query(String deviceId, Instant from, Instant to) {
        StringBuilder sql = new StringBuilder(
                "SELECT device_id, ts, sequence, signal_quality, error_rate, temperature_c, battery_percent"
                        + " FROM telemetry WHERE device_id = ?");
        if (from != null) sql.append(" AND ts >= ?");
        if (to != null) sql.append(" AND ts <= ?");
        sql.append(" ORDER BY ts ASC, sequence ASC");
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql.toString())) {
            int i = 1;
            ps.setString(i++, deviceId);
            if (from != null) ps.setTimestamp(i++, Timestamp.from(from));
            if (to != null) ps.setTimestamp(i++, Timestamp.from(to));
            return readAll(ps);
        } catch (SQLException e) {
            throw new DataAccessException("failed to query telemetry for " + deviceId, e);
        }
    }

    @Override
    public List<TelemetryEvent> recent(String deviceId, int n) {
        String sql = "SELECT device_id, ts, sequence, signal_quality, error_rate, temperature_c, battery_percent"
                + " FROM telemetry WHERE device_id = ? ORDER BY ts DESC, sequence DESC LIMIT ?";
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, deviceId);
            ps.setInt(2, n);
            List<TelemetryEvent> newestFirst = readAll(ps);
            Collections.reverse(newestFirst);
            return newestFirst;
        } catch (SQLException e) {
            throw new DataAccessException("failed to load recent telemetry for " + deviceId, e);
        }
    }

    @Override
    public long count() {
        return countWhere("");
    }

    @Override
    public long countForDevice(String deviceId) {
        return countWhere(deviceId);
    }

    private long countWhere(String deviceId) {
        boolean filtered = deviceId != null && !deviceId.isEmpty();
        String sql = "SELECT COUNT(*) FROM telemetry" + (filtered ? " WHERE device_id = ?" : "");
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            if (filtered) ps.setString(1, deviceId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new DataAccessException("failed to count telemetry", e);
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, user, password);
    }

    private static List<TelemetryEvent> readAll(PreparedStatement ps) throws SQLException {
        List<TelemetryEvent> result = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(new TelemetryEvent(
                        rs.getString("device_id"),
                        rs.getTimestamp("ts").toInstant(),
                        rs.getLong("sequence"),
                        rs.getDouble("signal_quality"),
                        rs.getDouble("error_rate"),
                        rs.getDouble("temperature_c"),
                        rs.getDouble("battery_percent")));
            }
        }
        return result;
    }
}
