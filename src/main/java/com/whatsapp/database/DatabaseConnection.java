package com.whatsapp.database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Opens a new connection for each repository operation. */
public class DatabaseConnection {

    private final ConnectionSource connectionSource;

    public DatabaseConnection() {
        this(null);
    }

    /** Binds every operation to a caller-supplied connection, e.g. a disposable test schema. */
    public DatabaseConnection(ConnectionSource connectionSource) {
        this.connectionSource = connectionSource;
    }

    @FunctionalInterface
    public interface ConnectionSource {
        Connection open() throws SQLException;
    }

    public Connection openConnection() throws SQLException {
        if (connectionSource != null) {
            return connectionSource.open();
        }
        return DriverManager.getConnection(
                setting("whatsapp.db.url", "WHATSAPP_DB_URL", "jdbc:mysql://localhost:3306/app_whatsapp"),
                setting("whatsapp.db.user", "WHATSAPP_DB_USER", "root"),
                setting("whatsapp.db.password", "WHATSAPP_DB_PASSWORD", "5898"));
    }

    /** Kept for the existing connection test and callers. Never returns null. */
    public Connection seConnecter() {
        try {
            return openConnection();
        } catch (SQLException e) {
            throw new IllegalStateException("Unable to connect to the WhatsApp database.", e);
        }
    }

    private static String setting(String property, String environment, String fallback) {
        String value = System.getProperty(property);
        if (value == null) {
            value = System.getenv(environment);
        }
        return value == null ? fallback : value;
    }
}
