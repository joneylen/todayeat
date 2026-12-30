package com.todayeat.quota;

import com.todayeat.common.ApiError;
import com.todayeat.integration.ModelClient;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.todayeat.common.BinaryValues.uuid;

@Service
public class ModelQuota {
    private static final Logger LOG = LoggerFactory.getLogger(ModelQuota.class);
    private static final byte[] GLOBAL = new byte[16];
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final JsonMapper json;
    private final int localUserLimit;
    private final int localGlobalLimit;
    private final boolean enforcementEnabled;
    private final LocalUserQuotaOverride override;

    ModelQuota(JdbcTemplate jdbc, TransactionTemplate tx, Clock clock, JsonMapper json,
               LocalUserQuotaOverride override,
               @Value("${todayeat.model.bootstrap-user-limit:0}") int localUserLimit,
               @Value("${todayeat.model.bootstrap-global-limit:0}") int localGlobalLimit,
               @Value("${todayeat.model.quota-enforcement-enabled:true}") boolean enforcementEnabled) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(java.util.Objects.requireNonNull(tx.getTransactionManager()));
        this.tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
        this.json = json;
        this.override = override;
        this.localUserLimit = localUserLimit;
        this.localGlobalLimit = localGlobalLimit;
        this.enforcementEnabled = enforcementEnabled;
        if (!enforcementEnabled) {
            LOG.warn("Model quota enforcement disabled; usage accounting remains active");
        }
    }

    public record Permit(UUID user, UUID flow, UUID operation, UUID attempt, LocalDate day, int epoch,
                         Instant deadline, String blockedScope, boolean inactive) {}

    public Permit reserve(UUID user, UUID flow, UUID operation, int sequence, String model, Instant deadline) {
        return tx.execute(status -> {
            String flowState = lockFlow(flow);
            String state = lockOperation(operation);
            LocalDate day = day(clock.instant());
            UUID attempt = UUID.randomUUID();
            if ("CLOSED".equals(flowState) || !"RUNNING".equals(state) || !clock.instant().isBefore(deadline)) {
                return new Permit(user, flow, operation, attempt, day, 0, deadline, null, true);
            }
            jdbc.update("""
                    INSERT INTO model_attempt(id,user_id,operation_id,seq,state,bucket_day,model,updated_at)
                    VALUES(?,?,?,?,'CHECKED',?,?,?)
                    """, uuid(attempt), uuid(user), uuid(operation), sequence, day, model, utc(clock.instant()));
            String scope = reserveBuckets(day, user);
            if (scope != null) {
                markBlocked(attempt, scope, sequence);
                return new Permit(user, flow, operation, attempt, day, 0, deadline, scope, false);
            }
            jdbc.update("UPDATE model_attempt SET state='RESERVED' WHERE id=?", uuid(attempt));
            return new Permit(user, flow, operation, attempt, day, 0, deadline, null, false);
        });
    }

    public Permit claim(Permit permit, int sequence, boolean provenNotSent) {
        return tx.execute(status -> {
            String flowState = lockFlow(permit.flow());
            String operation = lockOperation(permit.operation());
            var attempt = lockAttempt(permit.attempt());
            String expected = provenNotSent ? "SENDING" : "RESERVED";
            if (!attempt.state().equals(expected) || attempt.epoch() != permit.epoch()) {
                throw new IllegalStateException("Invalid model send claim");
            }
            Instant now = clock.instant();
            LocalDate today = day(now);
            boolean active = !"CLOSED".equals(flowState) && "RUNNING".equals(operation) && now.isBefore(permit.deadline());
            if (!active || !today.equals(attempt.day())) {
                // Both bucket pairs are locked in chronological order before moving a reservation.
                List<LocalDate> days = List.of(attempt.day(), today).stream().distinct().sorted().toList();
                for (LocalDate value : days) buckets(value, permit.user());
                adjustPair(attempt.day(), permit.user(), -1, 0);
                if (!active) {
                    jdbc.update("UPDATE model_attempt SET state='RELEASED', updated_at=? WHERE id=?",
                            utc(now), uuid(permit.attempt()));
                    return new Permit(permit.user(), permit.flow(), permit.operation(), permit.attempt(),
                            attempt.day(), attempt.epoch(), permit.deadline(), null, true);
                }
                String scope = reserveBuckets(today, permit.user());
                if (scope != null) {
                    jdbc.update("UPDATE model_attempt SET bucket_day=? WHERE id=?", today, uuid(permit.attempt()));
                    markBlocked(permit.attempt(), scope, sequence);
                    return new Permit(permit.user(), permit.flow(), permit.operation(), permit.attempt(),
                            today, attempt.epoch(), permit.deadline(), scope, false);
                }
            } else if (provenNotSent) {
                throw new IllegalStateException("Unexpired send claim");
            }
            int epoch = attempt.epoch() + 1;
            jdbc.update("""
                    UPDATE model_attempt SET state='SENDING',send_epoch=?, bucket_day=?,intent_at=?,updated_at=? WHERE id=?
                    """, epoch, today, utc(now), utc(now), uuid(permit.attempt()));
            return new Permit(permit.user(), permit.flow(), permit.operation(), permit.attempt(),
                    today, epoch, permit.deadline(), null, false);
        });
    }

    public void verifyHandoff(Permit permit) {
        Instant now = clock.instant();
        if (!now.isBefore(permit.deadline()) || !day(now).equals(permit.day())) {
            throw new ExpiredPermit(now.isBefore(permit.deadline()));
        }
        boolean active = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM model_operation o JOIN flow f ON f.active_op_id=o.id
                    JOIN model_attempt a ON a.operation_id=o.id
                    WHERE a.id=? AND a.send_epoch=? AND a.state='SENDING'
                      AND f.state<>'CLOSED' AND o.state='RUNNING')
                """, Boolean.class, uuid(permit.attempt()), permit.epoch()));
        now = clock.instant();
        if (!active || !now.isBefore(permit.deadline()) || !day(now).equals(permit.day())) {
            throw new ExpiredPermit(active && now.isBefore(permit.deadline()));
        }
    }

    public static final class ExpiredPermit extends RuntimeException {
        public final boolean rollover;
        ExpiredPermit(boolean rollover) { this.rollover = rollover; }
    }

    public void settle(Permit permit, ModelClient.Evidence evidence, String failure, String validation,
                       JsonNode usage, long elapsed) {
        tx.executeWithoutResult(status -> {
            lockFlow(permit.flow());
            lockOperation(permit.operation());
            var attempt = lockAttempt(permit.attempt());
            if (!attempt.state().equals("SENDING") || attempt.epoch() != permit.epoch()) return;
            String state = switch (evidence.dispatch()) {
                case SENT -> "SENT";
                case NOT_SENT -> "RELEASED";
                case UNKNOWN -> "UNKNOWN";
            };
            if (evidence.dispatch() != ModelClient.Dispatch.UNKNOWN) {
                adjustPair(attempt.day(), permit.user(), -1, evidence.dispatch() == ModelClient.Dispatch.SENT ? 1 : 0);
            }
            jdbc.update("""
                    UPDATE model_attempt SET state=?,sent_at=?,evidence_ref=?,evidence_type=?,evidence_at=?,
                        outcome=?,failure_category=?,validation=?,usage_data=?,timing=?,updated_at=? WHERE id=?
                    """, state, evidence.dispatch() == ModelClient.Dispatch.SENT ? utc(evidence.at()) : null,
                    evidence.reference(), evidence.type(), utc(evidence.at()),
                    failure == null ? "SUCCESS" : failure.equals("TIMEOUT") ? "TIMEOUT" : "FAILURE",
                    failure, validation, usage == null ? null : json.writeValueAsString(usage),
                    json.writeValueAsString(new LinkedHashMap<>(java.util.Map.of("elapsedMs", elapsed))),
                    utc(clock.instant()), uuid(permit.attempt()));
        });
    }

    private record Attempt(String state, LocalDate day, int epoch, UUID user, UUID operation, UUID flow) {}

    private Attempt lockAttempt(UUID id) {
        return attempt(id, true);
    }

    private Attempt attempt(UUID attempt, boolean lock) {
        return jdbc.queryForObject("""
                SELECT a.state, a.bucket_day, a.send_epoch, a.user_id, a.operation_id, o.flow_id
                  FROM model_attempt a JOIN model_operation o ON o.id=a.operation_id WHERE a.id=?
                """ + (lock ? " FOR UPDATE OF a" : ""), (row, index) -> new Attempt(row.getString(1), row.getObject(2, LocalDate.class), row.getInt(3),
                uuid(row.getBytes(4)), uuid(row.getBytes(5)), uuid(row.getBytes(6))), uuid(attempt));
    }

    private String lockFlow(UUID flow) {
        return jdbc.queryForObject("SELECT state FROM flow WHERE id=? FOR UPDATE", String.class, uuid(flow));
    }

    private String lockOperation(UUID operation) {
        return jdbc.queryForObject("SELECT state FROM model_operation WHERE id=? FOR UPDATE", String.class, uuid(operation));
    }

    private void markBlocked(UUID attempt, String scope, int sequence) {
        jdbc.update("""
                UPDATE model_attempt SET state='BLOCKED',outcome='BLOCKED',failure_category='QUOTA',
                    blocked_scope=?,blocked_by=?,updated_at=? WHERE id=?
                """, scope, sequence == 1 ? "USER_CALL" : "INTERNAL_RETRY", utc(clock.instant()), uuid(attempt));
    }

    record Bucket(int limit, int reserved, int sent) {
        boolean full() { return (long) reserved + sent >= limit; }
    }

    String blockedScope(Bucket userBucket, Bucket globalBucket, UUID user, LocalDate day) {
        if (!enforcementEnabled) return null;
        if (userBucket.full() && !override.bypassesPersonalLimit(user, day)) return "USER";
        if (globalBucket.full()) return "GLOBAL";
        return null;
    }

    private List<Bucket> buckets(LocalDate day, UUID user) {
        if (localUserLimit > 0 && localGlobalLimit > 0) {
            jdbc.update("""
                    INSERT INTO quota_policy(effective_day,user_limit,global_limit)
                    VALUES('2000-01-01',?,?) ON DUPLICATE KEY UPDATE effective_day=quota_policy.effective_day
                    """, localUserLimit, localGlobalLimit);
        }
        var policy = jdbc.query("""
                SELECT user_limit,global_limit FROM quota_policy WHERE effective_day<=?
                  ORDER BY effective_day DESC LIMIT 1
                """, (row, index) -> new int[]{row.getInt(1), row.getInt(2)}, day);
        if (policy.isEmpty()) throw ApiError.SERVICE_UNAVAILABLE.exception();
        int[] limits = policy.getFirst();
        Bucket userBucket = bucket(day, "USER", uuid(user), limits[0]);
        return List.of(userBucket, bucket(day, "GLOBAL", GLOBAL, limits[1]));
    }

    private Bucket bucket(LocalDate day, String scope, byte[] owner, int limit) {
        jdbc.update("""
                INSERT INTO quota_bucket(bucket_day,scope,owner_id,limit_count) VALUES(?,?,?,?)
                  ON DUPLICATE KEY UPDATE limit_count=quota_bucket.limit_count
                """, day, scope, owner, limit);
        return jdbc.queryForObject("""
                SELECT limit_count,reserved,sent FROM quota_bucket WHERE bucket_day=? AND scope=? AND owner_id=? FOR UPDATE
                """, (row, index) -> new Bucket(row.getInt(1), row.getInt(2), row.getInt(3)), day, scope, owner);
    }

    private String reserveBuckets(LocalDate day, UUID user) {
        var buckets = buckets(day, user);
        if (!enforcementEnabled) {
            // 测试阶段关闭拦截：仍维护预扣与统计，只是不再因个人/全局额度或冻结门禁拒绝。
            adjustPair(day, user, 1, 0);
            return null;
        }
        var frozen = jdbc.queryForList("""
                SELECT user_id FROM model_attempt WHERE bucket_day=? AND state='UNKNOWN' LIMIT 1
                """, byte[].class, day);
        if (!frozen.isEmpty()) throw ApiError.SERVICE_UNAVAILABLE.exception();
        String scope = blockedScope(buckets.getFirst(), buckets.getLast(), user, day);
        if (scope != null) return scope;
        adjustPair(day, user, 1, 0);
        return null;
    }

    private void adjustPair(LocalDate day, UUID user, int reserved, int sent) {
        adjust(day, "USER", uuid(user), reserved, sent);
        adjust(day, "GLOBAL", GLOBAL, reserved, sent);
    }

    private void adjust(LocalDate day, String scope, byte[] owner, int reserved, int sent) {
        if (jdbc.update("""
                UPDATE quota_bucket SET reserved=reserved+?,sent=sent+? WHERE bucket_day=? AND scope=? AND owner_id=?
                """, reserved, sent, day, scope, owner) != 1) throw new IllegalStateException("Missing quota bucket");
    }

    public void publishPolicy(LocalDate effective, int userLimit, int globalLimit) {
        if (effective == null || !effective.isAfter(day(clock.instant())) || userLimit < 0 || globalLimit < 0) {
            throw ApiError.INVALID_INPUT.exception();
        }
        tx.executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO quota_policy(effective_day,user_limit,global_limit) VALUES(?,?,?)
                      ON DUPLICATE KEY UPDATE effective_day=quota_policy.effective_day
                    """, effective, userLimit, globalLimit);
            int same = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM quota_policy WHERE effective_day=? AND user_limit=? AND global_limit=?
                    """, Integer.class, effective, userLimit, globalLimit);
            if (same != 1) throw ApiError.KEY_CONFLICT.exception();
        });
    }

    public record Correction(UUID id, UUID attempt, String actor, String reason, String type, String reference,
                             Instant evidenceAt) {}

    public void correct(Correction correction) {
        if (correction.id() == null || correction.attempt() == null || correction.actor() == null ||
                !correction.actor().matches("[a-zA-Z0-9_.-]{1,64}") || correction.reason() == null ||
                correction.reason().isBlank() || correction.reason().length() > 255 ||
                correction.reference() == null || !correction.reference().matches("[a-zA-Z0-9_-]{1,64}") ||
                correction.evidenceAt() == null || correction.evidenceAt().isAfter(clock.instant()) ||
                !("NOT_SENT".equals(correction.type()) || "OUTBOUND_HANDOFF".equals(correction.type())
                        || "PROVIDER_RECEIPT".equals(correction.type()))) {
            throw ApiError.INVALID_INPUT.exception();
        }
        tx.executeWithoutResult(status -> {
            Attempt source = attempt(correction.attempt(), false);
            lockFlow(source.flow());
            lockOperation(source.operation());
            Attempt attempt = lockAttempt(correction.attempt());
            var prior = jdbc.query("""
                    SELECT attempt_id,actor_id,reason,evidence_type,evidence_ref,evidence_at
                      FROM quota_correction WHERE correction_id=?
                    """, (row, index) -> new Correction(correction.id(), uuid(row.getBytes(1)), row.getString(2),
                    row.getString(3), row.getString(4), row.getString(5),
                    row.getObject(6, LocalDateTime.class).toInstant(ZoneOffset.UTC)), uuid(correction.id()));
            var evidenceAt = correction.evidenceAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            var normalized = new Correction(correction.id(), correction.attempt(), correction.actor(),
                    correction.reason(), correction.type(), correction.reference(), evidenceAt);
            if (!prior.isEmpty()) {
                if (!prior.getFirst().equals(normalized)) throw ApiError.KEY_CONFLICT.exception();
                return;
            }
            boolean sent = !"NOT_SENT".equals(correction.type());
            if (!attempt.state().equals("UNKNOWN") && !(attempt.state().equals("SENT") && sent)) {
                throw ApiError.FLOW_CONFLICT.exception();
            }
            LocalDate newDay = sent ? day(evidenceAt) : attempt.day();
            for (LocalDate value : List.of(attempt.day(), newDay).stream().distinct().sorted().toList()) {
                buckets(value, attempt.user());
            }
            if (attempt.state().equals("UNKNOWN")) {
                adjustPair(attempt.day(), attempt.user(), -1, 0);
                if (sent) adjustPair(newDay, attempt.user(), 0, 1);
            } else if (!newDay.equals(attempt.day())) {
                adjustPair(attempt.day(), attempt.user(), 0, -1);
                adjustPair(newDay, attempt.user(), 0, 1);
            }
            String next = sent ? "SENT" : "RELEASED";
            jdbc.update("""
                    UPDATE model_attempt SET state=?, bucket_day=?, sent_at=?, evidence_type=?, evidence_ref=?,
                        evidence_at=?, updated_at=? WHERE id=?
                    """, next, newDay, sent ? utc(evidenceAt) : null, correction.type(), correction.reference(),
                    utc(evidenceAt), utc(clock.instant()), uuid(correction.attempt()));
            jdbc.update("""
                    INSERT INTO quota_correction(correction_id,attempt_id,actor_id,reason,old_state,new_state,
                        old_day,new_day,evidence_type,evidence_ref,evidence_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, uuid(correction.id()), uuid(correction.attempt()), correction.actor(), correction.reason(),
                    attempt.state(), next, attempt.day(), newDay, correction.type(), correction.reference(), utc(evidenceAt));
        });
    }

    @Scheduled(fixedDelayString = "${todayeat.model.ledger-recovery-ms:5000}")
    void recover() {
        var abandoned = jdbc.query("""
                SELECT a.id FROM model_attempt a JOIN model_operation o ON o.id=a.operation_id
                  WHERE a.state IN ('RESERVED','SENDING') AND o.deadline<=? LIMIT 100
                """, (row, index) -> uuid(row.getBytes(1)), utc(clock.instant().minusSeconds(60)));
        for (UUID id : abandoned) {
            tx.executeWithoutResult(status -> {
                Attempt source = attempt(id, false);
                lockFlow(source.flow());
                lockOperation(source.operation());
                Attempt current = lockAttempt(id);
                if (current.state().equals("RESERVED")) {
                    adjustPair(current.day(), current.user(), -1, 0);
                    jdbc.update("UPDATE model_attempt SET state='RELEASED',updated_at=? WHERE id=?",
                            utc(clock.instant()), uuid(id));
                } else if (current.state().equals("SENDING")) {
                    jdbc.update("UPDATE model_attempt SET state='UNKNOWN',updated_at=? WHERE id=?",
                            utc(clock.instant()), uuid(id));
                }
            });
        }
    }

    static LocalDate day(Instant instant) { return instant.atZone(SHANGHAI).toLocalDate(); }

    static LocalDateTime utc(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }
}
