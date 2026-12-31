package com.todayeat.gallery;

import com.todayeat.common.ApiError;
import com.todayeat.common.BinaryValues;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class GalleryRepository {
    private static final String IMAGE_COLUMNS = "g.image_key, g.kind, g.name, g.state, g.file_id, g.provider_request_id, g.elapsed_ms";
    private final JdbcTemplate db;

    GalleryRepository(JdbcTemplate db) {
        this.db = db;
    }

    String ingredientName(String name) {
        return db.query("""
                SELECT i.canonical FROM ingredient_alias a
                JOIN ingredient i ON i.id = a.ingredient_id
                WHERE a.match_name = ?
                """, (row, index) -> row.getString(1), name).stream().findFirst().orElse(name);
    }

    @Transactional
    public List<Job> submit(String id, String digest, List<Entry> entries) {
        db.update("""
                INSERT INTO gallery_batch (id, input_digest) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE id = id
                """, id, digest);
        String existing = db.queryForObject("SELECT input_digest FROM gallery_batch WHERE id = ? FOR UPDATE",
                String.class, id);
        if (!digest.equals(existing)) throw ApiError.FLOW_CONFLICT.exception();
        for (Entry entry : entries) {
            Integer aliasConflict = db.queryForObject("""
                    SELECT COUNT(*) FROM gallery_image_name
                    WHERE kind = ? AND name = ? AND image_key <> ?
                    """, Integer.class, entry.kind(), entry.name(), entry.key());
            if (aliasConflict != null && aliasConflict > 0) throw ApiError.FLOW_CONFLICT.exception();
            db.update("""
                    INSERT INTO gallery_image (image_key, kind, name) VALUES (?, ?, ?)
                    ON DUPLICATE KEY UPDATE image_key = image_key
                    """, entry.key(), entry.kind(), entry.name());
            db.update("""
                    INSERT INTO gallery_batch_item (batch_id, image_key) VALUES (?, ?)
                    ON DUPLICATE KEY UPDATE batch_id = batch_id
                    """, id, entry.key());
        }
        return status(id);
    }

    List<Job> status(String id) {
        var jobs = db.query("SELECT " + IMAGE_COLUMNS + """
                 FROM gallery_batch_item b JOIN gallery_image g ON g.image_key = b.image_key
                 WHERE b.batch_id = ? ORDER BY g.kind, g.name
                """, GalleryRepository::job, id);
        if (jobs.isEmpty()) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        return jobs;
    }

    Job find(String key) {
        return db.query("SELECT " + IMAGE_COLUMNS + " FROM gallery_image g WHERE g.image_key = ?",
                GalleryRepository::job, key).stream().findFirst().orElse(null);
    }

    Job findByName(String kind, String name) {
        return db.query("SELECT " + IMAGE_COLUMNS + """
                 FROM gallery_image g
                 WHERE g.kind = ?
                   AND (g.name = ? OR EXISTS (
                       SELECT 1 FROM gallery_image_name n
                       WHERE n.image_key = g.image_key AND n.kind = g.kind AND n.name = ?))
                 ORDER BY (g.state = 'PUBLISHED') DESC
                 LIMIT 1
                """, GalleryRepository::job, kind, name, name).stream().findFirst().orElse(null);
    }

    List<String> deliveredRecipeNames(UUID account, UUID result) {
        return db.query("""
                SELECT dish.name FROM recipe_result r
                JOIN JSON_TABLE(COALESCE(JSON_EXTRACT(r.recipe, '$.dishes'), JSON_ARRAY(r.recipe)),
                  '$[*]' COLUMNS (name VARCHAR(64) PATH '$.name')) dish
                WHERE r.id = ? AND r.user_id = ? AND r.state = 'CURRENT' AND r.expires_at > UTC_TIMESTAMP(3)
                  AND dish.name IS NOT NULL
                """, (row, ignored) -> row.getString(1), BinaryValues.uuid(result), BinaryValues.uuid(account));
    }

    List<String> deliveredIngredientNames(UUID account, UUID recognition) {
        return db.query("""
                SELECT ingredient.name FROM model_operation o
                JOIN flow f ON f.id = o.flow_id AND f.user_id = o.user_id AND f.last_recognition_id = o.id
                JOIN JSON_TABLE(o.payload, '$[*]' COLUMNS (name VARCHAR(64) PATH '$')) ingredient
                WHERE o.id = ? AND o.user_id = ? AND o.kind = 'RECOGNIZE' AND o.state = 'DELIVERED'
                  AND f.state <> 'CLOSED' AND o.response_at > UTC_TIMESTAMP(3) - INTERVAL 30 MINUTE
                  AND ingredient.name IS NOT NULL
                """, (row, ignored) -> row.getString(1), BinaryValues.uuid(recognition), BinaryValues.uuid(account));
    }

    Job findPublished(String kind, String name) {
        Job job = findByName(kind, name);
        return job != null && "PUBLISHED".equals(job.state()) ? job : null;
    }

    void publishAutomatic(Entry entry, String fileId, String requestId, int elapsed) {
        db.update("""
                INSERT INTO gallery_image (image_key, kind, name, state, file_id, provider_request_id, elapsed_ms)
                SELECT ?, ?, ?, 'PUBLISHED', ?, ?, ?
                WHERE NOT EXISTS (SELECT 1 FROM gallery_image_name WHERE kind = ? AND name = ?)
                ON DUPLICATE KEY UPDATE image_key = gallery_image.image_key
                """, entry.key(), entry.kind(), entry.name(), fileId, requestId, elapsed, entry.kind(), entry.name());
    }

    AliasState findAliases(String key) {
        Job job = find(key);
        if (job == null) return null;
        List<String> aliases = db.query("""
                SELECT name FROM gallery_image_name
                WHERE image_key = ? AND kind = ? ORDER BY name
                """, (row, index) -> row.getString(1), key, job.kind());
        return new AliasState(job.key(), job.kind(), job.name(), aliases);
    }

    @Transactional
    public AliasState setAliases(String key, List<String> requested) {
        List<Job> locked = db.query("SELECT " + IMAGE_COLUMNS + """
                 FROM gallery_image g WHERE g.image_key = ? FOR UPDATE
                """, GalleryRepository::job, key);
        if (locked.isEmpty()) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        Job job = locked.getFirst();
        List<String> desired = requested.stream().filter(name -> !name.equals(job.name())).toList();
        for (String alias : desired) {
            Integer primaryConflict = db.queryForObject("""
                    SELECT COUNT(*) FROM gallery_image
                    WHERE kind = ? AND name = ? AND image_key <> ?
                    """, Integer.class, job.kind(), alias, key);
            if (primaryConflict != null && primaryConflict > 0) throw ApiError.FLOW_CONFLICT.exception();
            Integer aliasConflict = db.queryForObject("""
                    SELECT COUNT(*) FROM gallery_image_name
                    WHERE kind = ? AND name = ? AND image_key <> ?
                    """, Integer.class, job.kind(), alias, key);
            if (aliasConflict != null && aliasConflict > 0) throw ApiError.FLOW_CONFLICT.exception();
        }
        List<String> existing = db.query("SELECT name FROM gallery_image_name WHERE image_key = ?",
                (row, index) -> row.getString(1), key);
        for (String old : existing) {
            if (!desired.contains(old)) {
                db.update("DELETE FROM gallery_image_name WHERE image_key = ? AND name = ?", key, old);
            }
        }
        for (String alias : desired) {
            if (existing.contains(alias)) continue;
            try {
                db.update("INSERT INTO gallery_image_name(image_key, kind, name) VALUES (?, ?, ?)",
                        key, job.kind(), alias);
            } catch (DuplicateKeyException conflict) {
                throw ApiError.FLOW_CONFLICT.exception();
            }
        }
        return findAliases(key);
    }

    int receive(String key, String fileId, String requestId, int elapsed) {
        return db.update("""
                UPDATE gallery_image SET state = 'REVIEW', file_id = ?, provider_request_id = ?, elapsed_ms = ?
                WHERE image_key = ? AND state = 'DISPATCHED'
                """, fileId, requestId, elapsed, key);
    }

    void dispatch(String key) {
        db.update("UPDATE gallery_image SET state = 'DISPATCHED' WHERE image_key = ? AND state = 'QUEUED'", key);
    }

    void review(String key, String state) {
        db.update("UPDATE gallery_image SET state = ? WHERE image_key = ? AND state = 'REVIEW'", state, key);
    }

    private static Job job(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Job(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                row.getString(5), row.getString(6), row.getObject(7, Integer.class));
    }

    record Entry(String key, String kind, String name) {}
    record Job(String key, String kind, String name, String state, String fileId, String requestId, Integer elapsedMs) {}
    record AliasState(String key, String kind, String name, List<String> aliases) {}
}
