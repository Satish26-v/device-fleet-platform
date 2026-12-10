package com.satish.fleet.storage;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Applies the bundled PostgreSQL schema (schema.sql on the classpath).
 * Every statement is idempotent (CREATE ... IF NOT EXISTS), so adapters
 * run this on startup and never need a separate migration step.
 */
public final class Schemas {

    private Schemas() {}

    public static void applyPostgresSchema(Connection connection) {
        String sql = loadSchemaSql();
        try (Statement statement = connection.createStatement()) {
            for (String ddl : sql.split(";")) {
                String trimmed = stripComments(ddl).trim();
                if (!trimmed.isEmpty()) {
                    statement.execute(trimmed);
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException("failed to apply PostgreSQL schema", e);
        }
    }

    private static String loadSchemaSql() {
        try (InputStream in = Schemas.class.getResourceAsStream("/schema.sql")) {
            if (in == null) {
                throw new DataAccessException("schema.sql not found on classpath", null);
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            return sb.toString();
        } catch (IOException e) {
            throw new DataAccessException("failed to read schema.sql", e);
        }
    }

    private static String stripComments(String sql) {
        StringBuilder out = new StringBuilder();
        for (String line : sql.split("\n")) {
            if (!line.trim().startsWith("--")) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }
}
