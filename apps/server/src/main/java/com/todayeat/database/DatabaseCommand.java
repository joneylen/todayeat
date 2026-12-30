package com.todayeat.database;

import java.sql.DriverManager;

public final class DatabaseCommand {
    private DatabaseCommand() {}

    public static void run(String[] args) {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected migrate, seed or seed-gallery");
        }
        try (var connection = DriverManager.getConnection(required("TODAYEAT_DB_URL"),
                required("TODAYEAT_DB_USER"), required("TODAYEAT_DB_PASSWORD"))) {
            try (var statement = connection.createStatement()) {
                statement.execute("SET time_zone = '+00:00'");
            }
            switch (args[0]) {
                case "migrate" -> SchemaMigration.apply(connection);
                case "seed" -> IngredientSeed.apply(connection, required("TODAYEAT_SEED_AUTHOR"),
                        required("TODAYEAT_SEED_LICENSE_NOTE"));
                case "seed-gallery" -> GalleryAliasSeed.apply(connection);
                default -> throw new IllegalArgumentException("Unknown database command");
            }
            System.out.println("Database command complete: " + args[0]);
        } catch (Exception failure) {
            // JDBC 因素可能包含连接配置。命令仅报告受控分类。
            System.err.println("Database command failed (" + failure.getClass().getSimpleName() + ")");
            if (failure instanceof SchemaMigration.StructureException structure) {
                System.err.println(structure.getMessage());
            }
            System.exit(1);
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing configuration: " + name);
        }
        return value;
    }
}
