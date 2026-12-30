package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.todayeat.common.BinaryValues.uuid;

@Repository
class CookingRepository {
    record Flow(UUID id, UUID user, String state, UUID recognition, int recognitionMs,
                UUID active, UUID current, int version) {}
    record Operation(UUID id, UUID user, UUID flow, String kind, UUID key, byte[] hash, byte[] itemsHash,
                     UUID recognition, UUID retry, int version, UUID result, Instant expires, String state,
                     Instant received, Instant deadline, Instant response, String outcome, String failure,
                     String blocked, String publicError, JsonNode payload) {
        boolean recognitionCall() { return kind.equals("RECOGNIZE"); }
        boolean active() { return state.equals("RUNNING") || state.equals("CANDIDATE"); }
    }
    record Result(UUID id, UUID operation, JsonNode items, JsonNode recipe, Instant expires) {}
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    CookingRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Flow flow(UUID user, UUID flow, boolean lock) {
        Flow value = first(jdbc.query("SELECT * FROM flow WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                (row, idx) -> new Flow(id(row, "id"), id(row, "user_id"), row.getString("state"),
                        id(row, "last_recognition_id"), row.getInt("recognition_ms"), id(row, "active_op_id"),
                        id(row, "current_result_id"), row.getInt("version")), uuid(flow)));
        if (value == null || !value.user().equals(user)) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        return value;
    }

    Operation byKey(UUID user, UUID key) {
        return oneOperation("user_id=? AND request_key=?", uuid(user), uuid(key));
    }

    Operation operation(UUID id) {
        return id == null ? null : oneOperation("id=?", uuid(id));
    }

    Operation byResult(UUID id) {
        return oneOperation("result_id=?", uuid(id));
    }

    private Operation oneOperation(String where, Object... args) {
        return first(jdbc.query("SELECT * FROM model_operation WHERE " + where, (row, idx) -> new Operation(
                id(row, "id"), id(row, "user_id"), id(row, "flow_id"), row.getString("kind"), id(row, "request_key"),
                row.getBytes("input_hash"), row.getBytes("items_hash"), id(row, "recognition_id"), id(row, "retry_of"),
                row.getInt("base_version"), id(row, "result_id"), time(row, "result_expires_at"), row.getString("state"),
                time(row, "received_at"), time(row, "deadline"), time(row, "response_at"), row.getString("outcome"),
                row.getString("failure_category"), row.getString("blocked_scope"), row.getString("public_error"), read(row, "payload")), args));
    }

    void insert(UUID id, Flow flow, String kind, UUID key, byte[] hash, byte[] itemsHash, UUID recognition,
                UUID retry, Instant received, Instant deadline, List<String> items) {
        jdbc.update("""
                INSERT INTO model_operation(id,user_id,flow_id,kind,request_key,input_hash,items_hash,
                    recognition_id,retry_of,base_version,state,received_at,deadline,payload)
                VALUES(?,?,?,?,?,?,?,?,?,?,'RUNNING',?,?,?)
                """, uuid(id), uuid(flow.user()), uuid(flow.id()), kind, uuid(key), hash, itemsHash,
                binary(recognition), binary(retry), flow.version(), utc(received), utc(deadline),
                items == null ? null : json.writeValueAsString(items));
        jdbc.update("UPDATE flow SET active_op_id=?, updated_at=? WHERE id=?", uuid(id), utc(received), uuid(flow.id()));
    }

    void completeRecognition(Operation op, List<String> items, Instant now, long elapsed) {
        jdbc.update("""
                UPDATE model_operation SET state='DELIVERED',response_at=?,outcome='SUCCESS',payload=? WHERE id=?
                """, utc(now), json.writeValueAsString(items), uuid(op.id()));
        jdbc.update("""
                UPDATE flow SET state='EDITABLE',last_recognition_id=?,recognition_ms=?,active_op_id=NULL,updated_at=?
                  WHERE id=? AND active_op_id=?
                """, uuid(op.id()), elapsed, utc(now), uuid(op.flow()), uuid(op.id()));
    }

    UUID candidate(Operation op, List<String> items, RecipeValidator.Recipe recipe, Instant now, Instant expires) {
        UUID result = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO recipe_result(id,user_id,flow_id,operation_id,base_version,state,final_items,recipe,expires_at)
                VALUES(?,?,?,?,?,'CANDIDATE',?,?,?)
                """, uuid(result), uuid(op.user()), uuid(op.flow()), uuid(op.id()), op.version(),
                json.writeValueAsString(items), json.writeValueAsString(recipe), utc(expires));
        jdbc.update("""
                UPDATE model_operation SET state='CANDIDATE',result_id=?,result_expires_at=?,response_at=? WHERE id=?
                """, uuid(result), utc(expires), utc(now), uuid(op.id()));
        return result;
    }

    void accept(Flow flow, Operation op, Instant now) {
        if (flow.current() != null) invalidate(flow.current());
        if (jdbc.update("UPDATE recipe_result SET state='CURRENT' WHERE id=? AND state='CANDIDATE'",
                uuid(op.result())) != 1) throw ApiError.FLOW_CONFLICT.exception();
        jdbc.update("UPDATE model_operation SET state='DELIVERED',outcome='SUCCESS' WHERE id=?", uuid(op.id()));
        jdbc.update("""
                UPDATE flow SET current_result_id=?,version=version+1,active_op_id=NULL,updated_at=?
                  WHERE id=? AND active_op_id=?
                """, uuid(op.result()), utc(now), uuid(flow.id()), uuid(op.id()));
    }

    void finish(Operation op, String state, String outcome, String category, String scope, String blockedBy,
                String publicError, Instant now) {
        jdbc.update("""
                UPDATE model_operation SET state=?,outcome=?,failure_category=?,blocked_scope=?,blocked_by=?,public_error=?,response_at=?
                  WHERE id=? AND state IN ('RUNNING','CANDIDATE')
                """, state, outcome, category, scope, blockedBy, publicError, utc(now), uuid(op.id()));
        if (op.result() != null) invalidate(op.result());
        jdbc.update("UPDATE flow SET active_op_id=NULL,updated_at=? WHERE id=? AND active_op_id=?",
                utc(now), uuid(op.flow()), uuid(op.id()));
    }

    private void invalidate(UUID result) {
        jdbc.update("UPDATE recipe_result SET state='INVALID' WHERE id=?", uuid(result));
    }

    Result result(UUID id) {
        if (id == null) return null;
        return first(jdbc.query("SELECT * FROM recipe_result WHERE id=?", (row, idx) ->
                new Result(id, id(row, "operation_id"), read(row, "final_items"), read(row, "recipe"),
                        time(row, "expires_at")), uuid(id)));
    }

    boolean hasSaved(UUID user, UUID result) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM saved_recipe WHERE user_id=? AND result_id=?)
                """, Boolean.class, uuid(user), uuid(result)));
    }

    void save(UUID user, Result result) {
        jdbc.update("INSERT INTO saved_recipe(user_id,result_id,final_items,recipe) VALUES(?,?,?,?)",
                uuid(user), uuid(result.id()), json.writeValueAsString(result.items()), json.writeValueAsString(result.recipe()));
    }

    void event(UUID flow, String kind, String reason) {
        jdbc.update("""
                INSERT INTO metric_event(flow_id,event_kind,reason) VALUES(?,?,?)
                  ON DUPLICATE KEY UPDATE reason=metric_event.reason
                """, uuid(flow), kind, reason);
    }

    List<Operation> expired(Instant now) {
        RowMapper<UUID> id = (row, idx) -> uuid(row.getBytes(1));
        return jdbc.query("""
                SELECT id FROM model_operation WHERE state IN ('RUNNING','CANDIDATE') AND deadline<=?
                  ORDER BY deadline LIMIT 100
                """, id, utc(now)).stream().map(this::operation).filter(java.util.Objects::nonNull).toList();
    }

    void clearExpiredPayloads(Instant now) {
        jdbc.update("""
                UPDATE model_operation SET payload=NULL
                  WHERE payload IS NOT NULL AND state NOT IN ('RUNNING','CANDIDATE') AND response_at<=?
                  LIMIT 500
                """, utc(now.minusSeconds(1800)));
        jdbc.update("""
                UPDATE recipe_result SET recipe=CAST('null' AS JSON),final_items=CAST('null' AS JSON)
                  WHERE expires_at<=? AND JSON_TYPE(recipe)<>'NULL' LIMIT 500
                """, utc(now));
    }

    private JsonNode read(ResultSet row, String field) throws SQLException {
        String value = row.getString(field);
        return value == null ? null : json.readTree(value);
    }

    private static UUID id(ResultSet row, String field) throws SQLException {
        byte[] bytes = row.getBytes(field);
        return bytes == null ? null : uuid(bytes);
    }

    private static Instant time(ResultSet row, String field) throws SQLException {
        LocalDateTime value = row.getObject(field, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static byte[] binary(UUID id) { return id == null ? null : uuid(id); }

    private static LocalDateTime utc(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC); }

    private static <T> T first(List<T> rows) { return rows.isEmpty() ? null : rows.getFirst(); }
}
