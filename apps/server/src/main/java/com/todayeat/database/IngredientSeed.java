package com.todayeat.database;

import com.todayeat.common.BinaryValues;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class IngredientSeed {
    static final String VERSION = "seasoning-001";
    private static final List<String> INGREDIENTS = List.of(
            "盐", "食用油", "酱油", "醋", "料酒", "白糖", "淀粉", "胡椒粉", "花椒", "辣椒粉", "清水");
    private static final Map<String, String> ALIASES = Map.of("生抽", "酱油", "老抽", "酱油");

    private IngredientSeed() {}

    static void apply(Connection db, String author, String license) throws SQLException {
        String source = "todayeat 项目组自编，编制人 " + author.strip();
        if (author.isBlank() || license.isBlank() || source.length() > 160 || license.length() > 160) {
            throw new IllegalArgumentException("Invalid seed provenance");
        }
        var names = names();
        db.setAutoCommit(false);
        try {
            // 锁住已应用的迁移行，串行运行此版本导入。其余写入由数据库唯一键保护。
            try (var lock = db.createStatement();
                 var row = lock.executeQuery("""
                         SELECT state FROM schema_version WHERE version = '002-ingredient' FOR UPDATE
                         """)) {
                if (!row.next() || !"APPLIED".equals(row.getString(1))) {
                    throw new SQLException("Seed schema is not applied");
                }
            }
            writeIngredients(db, source, license);
            writeAliases(db, names);
            writeSeasonings(db);
            checkCount(db, "ingredient", INGREDIENTS.size());
            checkCount(db, "ingredient_alias", names.size());
            checkCount(db, "seasoning", INGREDIENTS.size());
            db.commit();
        } catch (SQLException | RuntimeException failure) {
            db.rollback();
            throw failure;
        } finally {
            db.setAutoCommit(true);
        }
    }

    private static Map<String, String> names() {
        var names = new LinkedHashMap<String, String>();
        INGREDIENTS.forEach(name -> add(names, name, name));
        ALIASES.forEach((alias, canonical) -> {
            if (!INGREDIENTS.contains(canonical)) {
                throw new IllegalStateException("Seed alias references a missing ingredient");
            }
            add(names, alias, canonical);
        });
        return names;
    }

    private static void add(Map<String, String> names, String name, String canonical) {
        String normalized = Normalizer.normalize(name.strip(), Normalizer.Form.NFC);
        if (normalized.isEmpty() || !normalized.equals(name) || names.putIfAbsent(normalized, canonical) != null) {
            throw new IllegalStateException("Seed name collision or invalid canonical form");
        }
    }

    private static void writeIngredients(Connection db, String source, String license) throws SQLException {
        for (String name : INGREDIENTS) {
            ensure(db, """
                    SELECT 1 FROM ingredient
                    WHERE id = ? AND canonical = ? AND seed_version = ? AND BINARY source = ?
                    AND BINARY license_note = ?
                    """, "INSERT INTO ingredient(id, canonical, seed_version, source, license_note) VALUES (?, ?, ?, ?, ?)",
                    id(name), name, VERSION, source, license);
        }
    }

    private static void writeAliases(Connection db, Map<String, String> names) throws SQLException {
        for (var alias : names.entrySet()) {
            ensure(db, "SELECT 1 FROM ingredient_alias WHERE match_name = ? AND ingredient_id = ? AND seed_version = ?",
                    "INSERT INTO ingredient_alias(match_name, ingredient_id, seed_version) VALUES (?, ?, ?)",
                    alias.getKey(), id(alias.getValue()), VERSION);
        }
    }

    private static void writeSeasonings(Connection db) throws SQLException {
        for (String name : INGREDIENTS) {
            ensure(db, "SELECT 1 FROM seasoning WHERE ingredient_id = ? AND seed_version = ?",
                    "INSERT INTO seasoning(ingredient_id, seed_version) VALUES (?, ?)", id(name), VERSION);
        }
    }

    private static void ensure(Connection db, String read, String insert, Object... values) throws SQLException {
        try (var query = db.prepareStatement(read)) {
            bind(query, values);
            try (var row = query.executeQuery()) {
                if (row.next()) {
                    return;
                }
            }
        }
        try (var write = db.prepareStatement(insert)) {
            bind(write, values);
            write.executeUpdate();
        }
    }

    private static void checkCount(Connection db, String table, int expected) throws SQLException {
        try (var query = db.prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE seed_version = ?")) {
            query.setString(1, VERSION);
            try (var row = query.executeQuery()) {
                row.next();
                if (row.getInt(1) != expected) {
                    throw new SQLException("Unexpected same-version seed entries in " + table);
                }
            }
        }
    }

    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            statement.setObject(index + 1, values[index]);
        }
    }

    private static byte[] id(String canonical) {
        return BinaryValues.uuid(UUID.nameUUIDFromBytes(("todayeat:ingredient:" + canonical)
                .getBytes(StandardCharsets.UTF_8)));
    }
}
