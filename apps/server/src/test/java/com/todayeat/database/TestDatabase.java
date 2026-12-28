package com.todayeat.database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public final class TestDatabase {
    public static final String URL = required("TODAYEAT_IT_DB_URL");
    public static final String USER = required("TODAYEAT_IT_DB_USER");
    public static final String PASSWORD = required("TODAYEAT_IT_DB_PASSWORD");

    private TestDatabase() {}

    public static Connection connect() throws SQLException {
        if (!URL.matches("jdbc:mysql://[^/?#]+/todayeat_it(?:\\?[^#]*)?")) {
            throw new IllegalStateException("Integration tests require a dedicated todayeat_it database");
        }
        var db = DriverManager.getConnection(URL, USER, PASSWORD);
        if (!"todayeat_it".equals(db.getCatalog())) {
            db.close();
            throw new IllegalStateException("Unexpected integration database");
        }
        try (var statement = db.createStatement()) {
            statement.execute("SET time_zone = '+00:00'");
        }
        return db;
    }

    public static void migrate() throws Exception {
        try (var db = connect()) {
            SchemaMigration.apply(db);
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing isolated test configuration: " + name);
        }
        return value;
    }
}
