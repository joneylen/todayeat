package com.todayeat.database;

import com.todayeat.common.BinaryValues;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

final class SchemaMigration {
    private static final List<Migration> MIGRATIONS = List.of(
            new Migration("000-schema-version", "37ab96a23d172a6771560b65860775ce69d6e8f3b9fb2422d24e70aa9abe8784"),
            new Migration("001-session", "061f88090e7a0f89c26a5e0dcea5b0f9aaa43ed6b73b9c04f573381dc346f171"),
            new Migration("002-ingredient", "acf9ee642ce90d234c523d4e7914011e95800fdae27152386e48bd4378313eda"),
            new Migration("003-upload", "21fa23ba87c3cbe5d1af9216f04a4ffeb3ee865bbd430337e3e4160dc66ec13d"),
            new Migration("004-cooking", "2021c60eee0072bad89691873cb8c80f29f15b4efaff991f63e090228e06822a"),
            new Migration("005-model-task", "9c790ad320259961772bf02f0fd88d086bfb6606fa35242695f197be08f10a4b"),
            new Migration("006-gallery", "6d342ded853fcf4d1800b73d4870352780fbc0837a7ff57dff20e6f58352de38"),
            new Migration("007-gallery-alias", "6c86d3b7c6a01aa455021476bf179f12459211229ab2265b0baa999018998bc7"));
    private static final Pattern CREATE_TABLE = Pattern.compile("^CREATE TABLE ([a-z][a-z0-9_]*) \\(");
    private static final String PROBE = "todayeat_schema_verify";
    private static final String LOCK = "CONCAT('todayeat:', MD5(DATABASE()))";

    private SchemaMigration() {}

    static void apply(Connection db) throws SQLException, IOException {
        applyThrough(db, MIGRATIONS.getLast().version());
    }

    static void applyThrough(Connection db, String target) throws SQLException, IOException {
        try (var lock = db.createStatement()) {
            try (var row = lock.executeQuery("SELECT GET_LOCK(" + LOCK + ", 20)")) {
                if (!row.next() || row.getInt(1) != 1) {
                    throw new StructureException("Could not acquire the schema migration lock");
                }
            }
            try {
                var bootstrap = MIGRATIONS.getFirst();
                ensureTable(db, bootstrap.statements().getFirst());
                for (Migration migration : MIGRATIONS) {
                    apply(db, migration);
                    if (migration.version().equals(target)) {
                        return;
                    }
                }
                throw new StructureException("Unknown migration target");
            } finally {
                lock.executeQuery("SELECT RELEASE_LOCK(" + LOCK + ")").close();
            }
        }
    }

    private static void apply(Connection db, Migration migration) throws SQLException, IOException {
        String version = migration.version();
        byte[] hash = migration.checksum();
        var statements = migration.statements();
        try (var query = db.prepareStatement("SELECT checksum, state FROM schema_version WHERE version = ?")) {
            query.setString(1, version);
            try (var result = query.executeQuery()) {
                if (result.next()) {
                    if (!Arrays.equals(hash, result.getBytes("checksum"))) {
                        throw new StructureException("Stored checksum mismatch for " + version);
                    }
                    String state = result.getString("state");
                    if ("APPLIED".equals(state)) {
                        return;
                    }
                    if (!"STARTED".equals(state)) {
                        throw new StructureException("Unknown migration state for " + version);
                    }
                } else {
                    try (var start = db.prepareStatement("""
                            INSERT INTO schema_version(version, checksum, state) VALUES (?, ?, 'STARTED')
                            """)) {
                        start.setString(1, version);
                        start.setBytes(2, hash);
                        start.executeUpdate();
                    }
                }
            }
        }
        // MySQL DDL 会隐式提交。恢复时逐张比对已存在的表，失配停机，再补齐尚未创建的表。
        for (String statement : statements) {
            ensureTable(db, statement);
        }
        try (var finish = db.prepareStatement("""
                UPDATE schema_version SET state = 'APPLIED', applied_at = CURRENT_TIMESTAMP(3)
                WHERE version = ? AND state = 'STARTED'
                """)) {
            finish.setString(1, version);
            if (finish.executeUpdate() != 1) {
                throw new StructureException("Could not mark applied: " + version);
            }
        }
    }

    private static void ensureTable(Connection db, String ddl) throws SQLException {
        var matcher = CREATE_TABLE.matcher(ddl);
        if (!matcher.find()) {
            throw new StructureException("Unsupported migration statement");
        }
        String table = matcher.group(1);
        String definition = ddl.substring(matcher.end(1));
        try (var statement = db.createStatement()) {
            boolean exists;
            try (var query = db.prepareStatement("""
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_name = ?
                    """)) {
                query.setString(1, table);
                try (var row = query.executeQuery()) {
                    row.next();
                    exists = row.getInt(1) != 0;
                }
            }
            if (!exists) {
                statement.execute(ddl);
            }
            statement.execute("CREATE TEMPORARY TABLE " + PROBE + definition);
            try {
                String expected = definition(statement, PROBE)
                        .replaceFirst("^CREATE TEMPORARY TABLE `" + PROBE + "`", "CREATE TABLE `" + table + "`");
                if (!expected.equals(definition(statement, table))) {
                    throw new StructureException("Schema differs from migration for " + table);
                }
            } finally {
                statement.execute("DROP TEMPORARY TABLE " + PROBE);
            }
        }
    }

    private static String definition(java.sql.Statement statement, String table) throws SQLException {
        try (var create = statement.executeQuery("SHOW CREATE TABLE " + table)) {
            create.next();
            return create.getString(2);
        }
    }

    static final class StructureException extends SQLException {
        StructureException(String message) {
            super(message);
        }
    }

    private record Migration(String version, String expectedHash) {
        byte[] checksum() {
            return HexFormat.of().parseHex(expectedHash);
        }

        List<String> statements() throws IOException, StructureException {
            try (var input = SchemaMigration.class.getResourceAsStream("/db/schema/" + version + ".sql")) {
                if (input == null) {
                    throw new StructureException("Missing migration " + version);
                }
                byte[] bytes = input.readAllBytes();
                if (!Arrays.equals(checksum(), BinaryValues.sha256(bytes))) {
                    throw new StructureException("Resource checksum mismatch for " + version);
                }
                return Arrays.stream(new String(bytes, StandardCharsets.UTF_8).split(";"))
                        .map(String::strip).filter(sql -> !sql.isEmpty()).toList();
            }
        }
    }
}
