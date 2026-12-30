package com.todayeat.database;

import com.todayeat.common.BinaryValues;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class GalleryAliasSeed {
    static final String VERSION = "gallery-aliases-001";
    private static final String RESOURCE = "/db/seed/gallery-aliases.json";

    private GalleryAliasSeed() {}

    static void apply(Connection db) throws SQLException, IOException {
        JsonNode root;
        try (InputStream input = GalleryAliasSeed.class.getResourceAsStream(RESOURCE)) {
            if (input == null) throw new IOException("Missing gallery alias seed resource");
            root = JsonMapper.builder().build().readTree(input);
        }
        if (!VERSION.equals(root.path("version").stringValue()) || !root.path("images").isArray()) {
            throw new IllegalArgumentException("Invalid gallery alias seed");
        }
        JsonNode images = root.path("images");
        db.setAutoCommit(false);
        try {
            try (var lock = db.createStatement();
                 var row = lock.executeQuery("""
                         SELECT state FROM schema_version WHERE version = '007-gallery-alias' FOR UPDATE
                         """)) {
                if (!row.next() || !"APPLIED".equals(row.getString(1))) {
                    throw new SQLException("Gallery alias schema is not applied");
                }
            }
            Set<String> targets = new HashSet<>();
            int inserted = 0;
            for (JsonNode item : images) {
                String kind = item.path("kind").stringValue();
                if (!"INGREDIENT".equals(kind) && !"RECIPE".equals(kind)) {
                    throw new IllegalArgumentException("Invalid gallery alias kind");
                }
                String primary = normalize(item.path("name").stringValue());
                if (!targets.add(kind + "\n" + primary)) {
                    throw new IllegalArgumentException("Duplicate gallery alias target: " + primary);
                }
                String key = key(kind, primary);
                requireImage(db, key, kind, primary);
                JsonNode aliases = item.path("aliases");
                if (!aliases.isArray()) throw new IllegalArgumentException("Aliases must be an array: " + primary);
                Set<String> names = new LinkedHashSet<>();
                for (JsonNode alias : aliases) {
                    if (!alias.isString()) throw new IllegalArgumentException("Alias must be a string");
                    String name = normalize(alias.stringValue());
                    if (name.equals(primary)) throw new IllegalArgumentException("Alias equals primary: " + primary);
                    if (!names.add(name)) throw new IllegalArgumentException("Duplicate seed alias: " + name);
                }
                for (String alias : names) {
                    if (ownedByOtherPrimary(db, kind, alias, key)) {
                        throw new SQLException("Gallery alias conflicts with another primary name: " + alias);
                    }
                    String owner = aliasOwner(db, kind, alias);
                    if (owner != null) {
                        if (owner.equals(key)) continue;
                        throw new SQLException("Gallery alias conflicts with another image: " + alias);
                    }
                    try (var insert = db.prepareStatement("""
                            INSERT INTO gallery_image_name(image_key, kind, name) VALUES (?, ?, ?)
                            """)) {
                        insert.setString(1, key);
                        insert.setString(2, kind);
                        insert.setString(3, alias);
                        insert.executeUpdate();
                    }
                    inserted++;
                }
            }
            db.commit();
            System.out.println("Gallery alias seed ensured " + targets.size() + " images, inserted " + inserted + " aliases");
        } catch (SQLException | RuntimeException failure) {
            db.rollback();
            throw failure;
        } finally {
            db.setAutoCommit(true);
        }
    }

    private static String normalize(String raw) {
        String name = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 64
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid gallery alias name");
        }
        if (!name.equals(raw)) {
            throw new IllegalArgumentException("Gallery alias seed names must already be NFC and stripped");
        }
        return name;
    }

    private static String key(String kind, String name) {
        return HexFormat.of().formatHex(BinaryValues.sha256((kind + "\n" + name).getBytes(StandardCharsets.UTF_8)));
    }

    private static void requireImage(Connection db, String key, String kind, String name) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT name FROM gallery_image WHERE image_key = ? AND kind = ?
                """)) {
            query.setString(1, key);
            query.setString(2, kind);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next() || !name.equals(row.getString(1))) {
                    throw new SQLException("Gallery alias seed image missing: " + kind + " " + name);
                }
            }
        }
    }

    private static boolean ownedByOtherPrimary(Connection db, String kind, String alias, String key) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT COUNT(*) FROM gallery_image WHERE kind = ? AND name = ? AND image_key <> ?
                """)) {
            query.setString(1, kind);
            query.setString(2, alias);
            query.setString(3, key);
            try (ResultSet row = query.executeQuery()) {
                row.next();
                return row.getInt(1) > 0;
            }
        }
    }

    private static String aliasOwner(Connection db, String kind, String alias) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT image_key FROM gallery_image_name WHERE kind = ? AND name = ?
                """)) {
            query.setString(1, kind);
            query.setString(2, alias);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }
}
