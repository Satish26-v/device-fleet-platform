package com.satish.fleet.registry;

import com.satish.fleet.model.Device;
import com.satish.fleet.storage.DataAccessException;
import com.satish.fleet.storage.Schemas;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL adapter for {@link DeviceRepository}, over plain JDBC.
 * The schema (schema.sql) is applied idempotently on construction.
 * Connections are opened per operation — deliberately simple; a pooled
 * DataSource (HikariCP) is the drop-in upgrade for sustained load.
 */
public final class PostgresDeviceRepository implements DeviceRepository {

    private final String jdbcUrl;
    private final String user;
    private final String password;

    public PostgresDeviceRepository(String jdbcUrl, String user, String password) {
        this.jdbcUrl = jdbcUrl;
        this.user = user;
        this.password = password;
        try (Connection connection = connect()) {
            Schemas.applyPostgresSchema(connection);
        } catch (SQLException e) {
            throw new DataAccessException("failed to initialise PostgreSQL device repository", e);
        }
    }

    @Override
    public Device save(Device device) {
        String sql = """
                INSERT INTO devices (device_id, model, firmware_version, plan, status, region, registered_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (device_id) DO UPDATE SET
                    model = EXCLUDED.model,
                    firmware_version = EXCLUDED.firmware_version,
                    plan = EXCLUDED.plan,
                    status = EXCLUDED.status,
                    region = EXCLUDED.region,
                    registered_at = EXCLUDED.registered_at
                """;
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, device);
            ps.executeUpdate();
            return device;
        } catch (SQLException e) {
            throw new DataAccessException("failed to save device " + device.deviceId(), e);
        }
    }

    @Override
    public Optional<Device> findById(String deviceId) {
        String sql = "SELECT device_id, model, firmware_version, plan, status, region, registered_at"
                + " FROM devices WHERE device_id = ?";
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, deviceId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new DataAccessException("failed to load device " + deviceId, e);
        }
    }

    @Override
    public List<Device> findAll() {
        String sql = "SELECT device_id, model, firmware_version, plan, status, region, registered_at"
                + " FROM devices ORDER BY device_id";
        List<Device> result = new ArrayList<>();
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(mapRow(rs));
            }
            return result;
        } catch (SQLException e) {
            throw new DataAccessException("failed to list devices", e);
        }
    }

    @Override
    public boolean deleteById(String deviceId) {
        try (Connection c = connect();
             PreparedStatement ps = c.prepareStatement("DELETE FROM devices WHERE device_id = ?")) {
            ps.setString(1, deviceId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException("failed to delete device " + deviceId, e);
        }
    }

    @Override
    public long count() {
        try (Connection c = connect();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM devices");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new DataAccessException("failed to count devices", e);
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, user, password);
    }

    private static void bind(PreparedStatement ps, Device d) throws SQLException {
        ps.setString(1, d.deviceId());
        ps.setString(2, d.model());
        ps.setString(3, d.firmwareVersion());
        ps.setString(4, d.plan());
        ps.setString(5, d.status().name());
        ps.setString(6, d.region());
        ps.setTimestamp(7, Timestamp.from(d.registeredAt()));
    }

    private static Device mapRow(ResultSet rs) throws SQLException {
        return new Device(
                rs.getString("device_id"),
                rs.getString("model"),
                rs.getString("firmware_version"),
                rs.getString("plan"),
                Device.Status.valueOf(rs.getString("status")),
                rs.getString("region"),
                rs.getTimestamp("registered_at").toInstant());
    }
}
