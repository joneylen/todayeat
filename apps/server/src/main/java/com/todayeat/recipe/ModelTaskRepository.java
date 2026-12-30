package com.todayeat.recipe;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import static com.todayeat.common.BinaryValues.uuid;

@Repository
class ModelTaskRepository {
    record Task(UUID id, UUID operation, UUID user, UUID flow, UUID attempt, int seq, String kind, String model,
                byte[] digest, String state, Instant expires, byte[] resultDigest) {}

    private final JdbcTemplate jdbc;

    ModelTaskRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void insert(Task task, Instant created) {
        jdbc.update("""
                INSERT INTO model_task(id,operation_id,user_id,flow_id,attempt_id,seq,kind,model,input_digest,
                    state,expires_at,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,'ISSUED',?,?)
                """, uuid(task.id()), uuid(task.operation()), uuid(task.user()), uuid(task.flow()), uuid(task.attempt()),
                task.seq(), task.kind(), task.model(), task.digest(), utc(task.expires()), utc(created));
    }

    Task byId(UUID id) {
        return one("id=?", uuid(id));
    }

    Task byOperation(UUID operation) {
        return one("operation_id=? ORDER BY seq DESC LIMIT 1", uuid(operation));
    }

    boolean complete(UUID id, byte[] resultDigest, Instant now) {
        return jdbc.update("""
                UPDATE model_task SET state='COMPLETED', result_digest=?, completed_at=?
                 WHERE id=? AND state='ISSUED'
                """, resultDigest, utc(now), uuid(id)) == 1;
    }

    void close(UUID id, String state, Instant now) {
        jdbc.update("""
                UPDATE model_task SET state=?, completed_at=? WHERE id=? AND state='ISSUED'
                """, state, utc(now), uuid(id));
    }

    private Task one(String where, Object... args) {
        List<Task> rows = jdbc.query("SELECT * FROM model_task WHERE " + where, (row, idx) -> read(row), args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static Task read(ResultSet row) throws SQLException {
        return new Task(uuid(row.getBytes("id")), uuid(row.getBytes("operation_id")), uuid(row.getBytes("user_id")),
                uuid(row.getBytes("flow_id")), uuid(row.getBytes("attempt_id")), row.getInt("seq"),
                row.getString("kind"), row.getString("model"), row.getBytes("input_digest"), row.getString("state"),
                time(row, "expires_at"), row.getBytes("result_digest"));
    }

    private static Instant time(ResultSet row, String field) throws SQLException {
        LocalDateTime value = row.getObject(field, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }
}
