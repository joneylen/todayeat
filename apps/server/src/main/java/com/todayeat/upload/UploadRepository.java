package com.todayeat.upload;

import com.todayeat.common.BinaryValues;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class UploadRepository {
    record Flow(UUID owner, String state) {}
    record Image(UUID flow, String key, byte[] hash, String mime, Instant expiresAt, String state) {}

    private final JdbcTemplate jdbc;

    UploadRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void ensureFlow(UUID flow, UUID owner, Instant now) {
        jdbc.update("""
                INSERT INTO flow(id, user_id, state, updated_at) VALUES (?, ?, 'NEW', ?)
                ON DUPLICATE KEY UPDATE id=id
                """, BinaryValues.uuid(flow), BinaryValues.uuid(owner), utc(now));
    }

    Optional<Flow> flow(UUID flow, boolean lock) {
        return jdbc.query("SELECT user_id, state FROM flow WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                (row, index) -> new Flow(BinaryValues.uuid(row.getBytes("user_id")), row.getString("state")),
                BinaryValues.uuid(flow)).stream().findFirst();
    }

    void setState(UUID flow, String state, Instant now) {
        jdbc.update("UPDATE flow SET state=?, updated_at=? WHERE id=? AND state<>?",
                state, utc(now), BinaryValues.uuid(flow), state);
    }

    boolean started(UUID flow) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM metric_event WHERE flow_id=? AND event_kind='UPLOAD_START' AND reason='')
                """, Boolean.class, BinaryValues.uuid(flow)));
    }

    void event(UUID flow, String kind, String reason) {
        jdbc.update("""
                INSERT INTO metric_event(flow_id, event_kind, reason) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE reason=metric_event.reason
                """, BinaryValues.uuid(flow), kind, reason);
    }

    Optional<Image> image(UUID flow) {
        return jdbc.query("""
                SELECT object_key, file_hash, mime, expires_at, state FROM image_object WHERE flow_id=?
                """, (row, index) -> new Image(flow, row.getString("object_key"), row.getBytes("file_hash"),
                row.getString("mime"), row.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getString("state")), BinaryValues.uuid(flow)).stream().findFirst();
    }

    void insertImage(UUID flow, String key, byte[] hash, String mime, int size, Instant now, Instant expiry) {
        jdbc.update("""
                INSERT INTO image_object(flow_id, object_key, file_hash, mime, byte_size, uploaded_at, expires_at, state)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'READY')
                """, BinaryValues.uuid(flow), key, hash, mime, size, utc(now), utc(expiry));
    }

    List<UUID> expiring(Instant now, int limit) {
        return jdbc.query("""
                SELECT flow_id FROM image_object
                WHERE state IN ('READY', 'DELETE_PENDING') AND expires_at <= ? ORDER BY expires_at, flow_id LIMIT ?
                """, (row, idx) -> BinaryValues.uuid(row.getBytes("flow_id")), utc(now), limit);
    }

    Optional<String> markPending(UUID flow, Instant now) {
        jdbc.update("""
                UPDATE image_object SET state='DELETE_PENDING' WHERE flow_id=? AND state='READY' AND expires_at<=?
                """, BinaryValues.uuid(flow), utc(now));
        return image(flow).filter(value -> "DELETE_PENDING".equals(value.state())).map(Image::key);
    }

    void markDeleted(UUID flow, String key) {
        jdbc.update("""
                UPDATE image_object SET object_key=NULL, state='DELETED'
                WHERE flow_id=? AND object_key=? AND state='DELETE_PENDING'
                """, BinaryValues.uuid(flow), key);
    }

    boolean references(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM image_object WHERE object_key=?)", Boolean.class, key));
    }

    private LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
