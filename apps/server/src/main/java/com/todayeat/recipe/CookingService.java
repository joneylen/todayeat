package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.common.BinaryValues;
import com.todayeat.upload.UploadService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.todayeat.recipe.CookingRepository.Flow;
import static com.todayeat.recipe.CookingRepository.Operation;
import static com.todayeat.recipe.CookingRepository.Result;

@Service
public class CookingService {
    private static final Duration RETENTION = Duration.ofMinutes(30);
    private final CookingRepository db;
    private final CookingModel model;
    private final org.springframework.beans.factory.ObjectProvider<ModelTaskService> tasks;
    private final UploadService uploads;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final JsonMapper json;
    private final int safety;

    CookingService(CookingRepository db, CookingModel model,
                   org.springframework.beans.factory.ObjectProvider<ModelTaskService> tasks, UploadService uploads,
                   TransactionTemplate tx, Clock clock, JsonMapper json,
                   @Value("${todayeat.model.safety-ms:1500}") int safety) {
        if (safety < 0 || safety > 30000) throw new IllegalArgumentException("Invalid model safety margin");
        this.db = db;
        this.model = model;
        this.tasks = tasks;
        this.uploads = uploads;
        this.tx = new TransactionTemplate(Objects.requireNonNull(tx.getTransactionManager()));
        this.tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
        this.json = json;
        this.safety = safety;
    }

    record Call(UUID user, UUID flow, UUID key, String kind, UUID recognition, UUID retry,
                Integer version, UUID source, List<String> items) {
        boolean recognizing() { return kind.equals("RECOGNIZE"); }
    }
    private record Admission(Operation operation, boolean created) {}
    private record Completion(Operation operation, boolean imageExpired, boolean unavailable, long elapsedMs) {}

    Map<String, Object> call(Call call) {
        long receivedNanos = System.nanoTime();
        Instant received = now();
        byte[] hash = digest(Arrays.asList(call.flow(), call.kind(), call.recognition(), call.retry(),
                call.version(), call.source(), call.items()));
        expireActive(call.user(), call.flow());
        Admission admission;
        try {
            admission = tx.execute(status -> admit(call, received, hash));
        } catch (DuplicateKeyException duplicate) {
            // Unique (account, requestKey) is the final arbiter for concurrent requests on different flows.
            admission = tx.execute(status -> {
                db.flow(call.user(), call.flow(), true);
                Operation operation = db.byKey(call.user(), call.key());
                if (operation == null) throw duplicate;
                match(operation, call.flow(), hash);
                return new Admission(operation, false);
            });
        }
        ModelTaskService tasking = tasks.getIfAvailable();
        if (!admission.created()) {
            if (tasking != null && admission.operation().state().equals("RUNNING")
                    && now().isBefore(admission.operation().deadline())) {
                return tasking.replay(admission.operation());
            }
            return response(call, admission.operation());
        }
        Operation op = admission.operation();
        if (!now().isBefore(op.deadline())) {
            expireActive(op.user(), op.flow());
            return response(call, db.operation(op.id()));
        }
        if (tasking != null) {
            try {
                byte[] image = call.recognizing() ? uploads.read(call.user(), call.flow()) : null;
                List<String> items = op.payload() == null ? null : RecipeValidator.items(op.payload(), false);
                return tasking.issue(op, image, items);
            } catch (ApiException failure) {
                tx.executeWithoutResult(status -> {
                    Operation current = db.operation(op.id());
                    if (current != null && current.state().equals("RUNNING")) {
                        if (failure.error() == ApiError.PERSONAL_LIMIT || failure.error() == ApiError.GLOBAL_LIMIT) {
                            finish(current, "FAILED", "BLOCKED", "QUOTA",
                                    failure.error() == ApiError.PERSONAL_LIMIT ? "USER" : "GLOBAL", "USER_CALL", now());
                        } else if (failure.error() == ApiError.RECOGNITION_TIMEOUT
                                || failure.error() == ApiError.GENERATION_TIMEOUT) {
                            finish(current, "TIMEOUT", "TIMEOUT", "TIMEOUT", null, null, now());
                        } else {
                            finish(current, "FAILED", "FAILURE",
                                    failure.error() == ApiError.IMAGE_EXPIRED ? "STORAGE" : "MODEL", null, null,
                                    failure.error() == ApiError.IMAGE_EXPIRED ? ApiError.IMAGE_EXPIRED : null, now());
                        }
                    }
                });
                throw failure;
            }
        }
        byte[] image = null;
        boolean imageExpired = false;
        boolean unavailable = false;
        CookingModel.Outcome outcome;
        try {
            if (call.recognizing()) image = uploads.read(call.user(), call.flow());
            List<String> items = op.payload() == null ? null : RecipeValidator.items(op.payload(), false);
            outcome = withinBudget(op, image, items, receivedNanos);
        } catch (ApiException failure) {
            imageExpired = failure.error() == ApiError.IMAGE_EXPIRED;
            unavailable = failure.error() == ApiError.SERVICE_UNAVAILABLE;
            outcome = CookingModel.Outcome.failed("STORAGE");
        } catch (DataAccessException failure) {
            outcome = CookingModel.Outcome.failed("STORAGE");
        }
        var finalOutcome = outcome;
        var completed = new Completion(op, imageExpired, unavailable,
                Math.ceilDiv(System.nanoTime() - receivedNanos, 1_000_000));
        Operation finalOp = tx.execute(status -> complete(completed, finalOutcome));
        return response(call, finalOp);
    }

    private CookingModel.Outcome withinBudget(Operation op, byte[] image, List<String> items, long receivedNanos) {
        long budget = Duration.between(op.received(), op.deadline()).toNanos();
        long remaining = budget - (System.nanoTime() - receivedNanos);
        if (remaining <= 0) return CookingModel.Outcome.failed("TIMEOUT");
        var work = new FutureTask<>(() -> model.call(op, image, items));
        Thread.ofVirtual().name("todayeat-model").start(work);
        try {
            return work.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException timeout) {
            // The adapter can still settle handoff evidence. Only the HTTP operation loses its delivery right.
            return CookingModel.Outcome.failed("TIMEOUT");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return CookingModel.Outcome.failed("TIMEOUT");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Model workflow failed", failure.getCause());
        }
    }

    private Admission admit(Call call, Instant received, byte[] hash) {
        Flow flow = db.flow(call.user(), call.flow(), true);
        Operation old = db.byKey(call.user(), call.key());
        if (old != null) {
            match(old, flow.id(), hash);
            return new Admission(old, false);
        }
        if (flow.state().equals("CLOSED") || flow.active() != null) throw ApiError.FLOW_CONFLICT.exception();
        if (call.version() != null && call.version() != flow.version()) throw ApiError.FLOW_CONFLICT.exception();
        List<String> items = call.items();
        UUID recognition = call.recognition();
        int budget = 30000 - safety;
        if (call.recognizing()) {
            if (flow.state().equals("NEW")) throw ApiError.FLOW_CONFLICT.exception();
        } else if (call.kind().equals("REPLACE")) {
            var source = owned(db.byResult(call.source()), call.user(), call.flow());
            Result result = current(flow, source);
            recognition = source.recognition();
            items = RecipeValidator.items(result.items(), false);
        } else {
            Operation recognized = owned(db.operation(recognition), call.user(), call.flow());
            if (!recognition.equals(flow.recognition()) || !usableRecognition(recognized)) {
                throw ApiError.FLOW_CONFLICT.exception();
            }
            if (call.retry() != null) {
                Operation retry = owned(db.operation(call.retry()), call.user(), call.flow());
                if (!(retry.kind().equals("GENERATE") || retry.kind().equals("RETRY")) ||
                        !(retry.state().equals("FAILED") || retry.state().equals("TIMEOUT")) ||
                        !recognition.equals(retry.recognition()) || !Arrays.equals(digest(items), retry.itemsHash())) {
                    throw ApiError.FLOW_CONFLICT.exception();
                }
            } else if (flow.current() == null) {
                budget -= flow.recognitionMs();
            }
        }
        UUID id = UUID.randomUUID();
        db.insert(id, flow, call.kind(), call.key(), hash, items == null ? null : digest(items),
                recognition, call.retry(), received, received.plusMillis(Math.max(0, budget)), items);
        db.event(flow.id(), "CALL_REQUEST", "");
        db.event(flow.id(), call.recognizing() ? "RECOGNIZE_START" : "GENERATE_START", "");
        if (!call.recognizing() && !call.kind().equals("REPLACE")) db.event(flow.id(), "CONFIRM", "");
        return new Admission(db.operation(id), true);
    }

    private Operation complete(Completion completion, CookingModel.Outcome outcome) {
        Operation original = completion.operation();
        Flow flow = db.flow(original.user(), original.flow(), true);
        Operation op = db.operation(original.id());
        if (!op.state().equals("RUNNING") || !op.id().equals(flow.active())) return op;
        Instant now = now();
        if (flow.state().equals("CLOSED")) {
            finish(op, "CANCELLED", "CANCELLED", "CANCELLED", null, null, now);
        } else if (!now.isBefore(op.deadline()) || "TIMEOUT".equals(outcome.failure())) {
            finish(op, "TIMEOUT", "TIMEOUT", "TIMEOUT", null, null, now);
        } else if (outcome.failure() != null) {
            boolean blocked = "USER_CALL".equals(outcome.blockedBy());
            ApiError publicError = completion.imageExpired() ? ApiError.IMAGE_EXPIRED
                    : completion.unavailable() ? ApiError.SERVICE_UNAVAILABLE : null;
            finish(op, "FAILED", blocked ? "BLOCKED" : "FAILURE", outcome.failure(),
                    outcome.scope(), outcome.blockedBy(), publicError, now);
        } else if (op.recognitionCall()) {
            db.completeRecognition(op, outcome.recognized(), now, Math.max(completion.elapsedMs(),
                    Duration.between(op.received(), now).toMillis()));
        } else {
            db.candidate(op, RecipeValidator.items(op.payload(), false), outcome.recipe(), now, now.plus(RETENTION));
        }
        return db.operation(op.id());
    }

    private void finish(Operation op, String state, String outcome, String category, String scope,
                        String blockedBy, Instant now) {
        finish(op, state, outcome, category, scope, blockedBy, null, now);
    }

    private void finish(Operation op, String state, String outcome, String category, String scope,
                        String blockedBy, ApiError publicError, Instant now) {
        db.finish(op, state, outcome, category, scope, blockedBy, publicError == null ? null : publicError.name(), now);
        if ("BLOCKED".equals(outcome)) {
            db.event(op.flow(), "BLOCKED", scope);
        } else if (!"CANCELLED".equals(state) && publicError == null) {
            db.event(op.flow(), op.recognitionCall() ? "STAGE_FAIL_RECOGNIZE" : "STAGE_FAIL_GENERATE", category);
        }
    }

    private Map<String, Object> response(Call call, Operation op) {
        Flow flow = db.flow(call.user(), call.flow(), false);
        return switch (op.state()) {
            case "RUNNING" -> throw error(ApiError.OP_RUNNING, op);
            case "CANDIDATE" -> candidate(op);
            case "DELIVERED" -> {
                if (op.recognitionCall()) {
                    if (!op.id().equals(flow.recognition()) || !usableRecognition(op)) {
                        throw ApiError.FLOW_CONFLICT.exception();
                    }
                    yield Map.of("operationId", op.id(), "version", op.version(), "items", op.payload(),
                            "budgetRemainingMs", remaining(op));
                }
                try {
                    yield delivered(flow, op);
                } catch (ApiException conflict) {
                    if (conflict.error() != ApiError.FLOW_CONFLICT) throw conflict;
                    throw new ApiException(ApiError.FLOW_CONFLICT, null, currentData(flow));
                }
            }
            case "TIMEOUT" -> throw error(timeout(op), op);
            case "FAILED" -> throw error(failed(op), op);
            default -> throw ApiError.FLOW_CONFLICT.exception();
        };
    }

    private Map<String, Object> candidate(Operation op) {
        if (!now().isBefore(op.deadline())) throw error(timeout(op), op);
        Result result = db.result(op.result());
        if (result == null) throw ApiError.FLOW_CONFLICT.exception();
        return Map.of("operationId", op.id(), "resultId", result.id(), "baseVersion", op.version(),
                "finalItems", result.items(), "expiresAt", result.expires(), "budgetRemainingMs", remaining(op),
                "recipe", result.recipe());
    }

    private Map<String, Object> delivered(Flow flow, Operation op) {
        Result result = current(flow, op);
        return Map.of("operationId", op.id(), "resultId", result.id(), "version", flow.version(),
                "finalItems", result.items(), "expiresAt", result.expires(),
                "deliveryState", "DELIVERED", "recipe", result.recipe());
    }

    private Map<String, Object> currentData(Flow flow) {
        Operation current = flow.current() == null ? null : db.byResult(flow.current());
        return current != null && now().isBefore(current.expires()) && !flow.state().equals("CLOSED")
                && db.result(current.result()) != null ? delivered(flow, current) : null;
    }

    private Result current(Flow flow, Operation operation) {
        if (operation.expires() == null || !now().isBefore(operation.expires())) throw ApiError.RESULT_EXPIRED.exception();
        if (!operation.state().equals("DELIVERED") || !operation.result().equals(flow.current())
                || flow.state().equals("CLOSED")) throw ApiError.FLOW_CONFLICT.exception();
        Result result = db.result(operation.result());
        if (result == null) throw ApiError.RESULT_EXPIRED.exception();
        return result;
    }

    Map<String, Object> completeModelResult(UUID user, UUID flowId, UUID operationId, JsonNode body) {
        ModelTaskService tasking = tasks.getIfAvailable();
        if (tasking == null) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        Operation current = db.operation(operationId);
        owned(current, user, flowId);
        if (!current.state().equals("RUNNING")) {
            return response(new Call(user, flowId, current.key(), current.kind(), current.recognition(), current.retry(),
                    current.version(), current.result(), null), current);
        }
        CookingModel.Outcome outcome;
        try {
            outcome = tasking.accept(current, body);
        } catch (ApiException failure) {
            if (failure.error() == ApiError.RECOGNITION_TIMEOUT || failure.error() == ApiError.GENERATION_TIMEOUT) {
                tx.executeWithoutResult(status -> {
                    Operation op = db.operation(operationId);
                    if (op != null && op.state().equals("RUNNING")) {
                        finish(op, "TIMEOUT", "TIMEOUT", "TIMEOUT", null, null, now());
                    }
                });
            }
            throw failure;
        }
        if (outcome == null) {
            Operation done = db.operation(operationId);
            return response(new Call(user, flowId, done.key(), done.kind(), done.recognition(), done.retry(),
                    done.version(), done.result(), null), done);
        }
        var completed = new Completion(current, false, false,
                Math.max(0, Duration.between(current.received(), now()).toMillis()));
        Operation finalOp = tx.execute(status -> complete(completed, outcome));
        return response(new Call(user, flowId, finalOp.key(), finalOp.kind(), finalOp.recognition(), finalOp.retry(),
                finalOp.version(), finalOp.result(), null), finalOp);
    }

    Map<String, Object> decision(UUID user, UUID flowId, UUID operationId, boolean accept, UUID result, Integer version) {
        Operation op = tx.execute(status -> {
            Flow flow = db.flow(user, flowId, true);
            Operation existing = owned(db.operation(operationId), user, flowId);
            if (accept) {
                if (existing.recognitionCall()) throw ApiError.INVALID_INPUT.exception();
                if ((existing.result() != null && !existing.result().equals(result)) ||
                        existing.version() != version) throw ApiError.KEY_CONFLICT.exception();
            }
            if (!existing.active()) return existing;
            Instant now = now();
            if (!now.isBefore(existing.deadline())) {
                finish(existing, "TIMEOUT", "TIMEOUT", "TIMEOUT", null, null, now);
            } else if (!accept) {
                finish(existing, "CANCELLED", "CANCELLED", "CANCELLED", null, null, now);
            } else {
                if (!existing.state().equals("CANDIDATE") || !existing.id().equals(flow.active())
                        || flow.version() != existing.version() || flow.state().equals("CLOSED")) {
                    throw ApiError.FLOW_CONFLICT.exception();
                }
                db.accept(flow, existing, now);
            }
            return db.operation(existing.id());
        });
        if (op.state().equals("CANCELLED") || op.state().equals("TIMEOUT")) {
            ModelTaskService tasking = tasks.getIfAvailable();
            if (tasking != null) tasking.abandon(op);
        }
        if (op.state().equals("DELIVERED")) {
            return op.recognitionCall() ? Map.of("state", op.state(), "operationId", op.id())
                    : Map.of("state", op.state(), "version", op.version() + 1, "resultId", op.result());
        }
        if (accept) throw op.state().equals("TIMEOUT") ? error(timeout(op), op) : ApiError.FLOW_CONFLICT.exception();
        return Map.of("state", op.state());
    }

    Map<String, Object> lookup(UUID user, UUID flowId, UUID key) {
        // No timeout transitions, quota access or writes belong to the lookup path.
        return tx.execute(status -> {
            Flow flow = db.flow(user, flowId, false);
            Operation op = db.byKey(user, key);
            if (op == null) return Map.of("lookupState", "NOT_ACCEPTED");
            owned(op, user, flowId);
            var data = new LinkedHashMap<String, Object>();
            data.put("lookupState", op.state());
            data.put("operationId", op.id());
            data.put("kind", op.kind());
            if (op.state().equals("FAILED")) data.put("code", failed(op).name());
            if (op.state().equals("DELIVERED") && !flow.state().equals("CLOSED")) {
                if (op.recognitionCall() && op.id().equals(flow.recognition()) && usableRecognition(op)) {
                    data.put("items", op.payload());
                    data.put("version", flow.version());
                } else if (!op.recognitionCall() && op.result().equals(flow.current()) && now().isBefore(op.expires())
                        && db.result(op.result()) != null) {
                    data.putAll(delivered(flow, op));
                }
            }
            return data;
        });
    }

    Map<String, Object> save(UUID user, UUID id) {
        try {
            tx.executeWithoutResult(status -> {
                if (db.hasSaved(user, id)) return;
                Operation source = db.byResult(id);
                if (source == null || !source.user().equals(user)) throw ApiError.RESOURCE_UNAVAILABLE.exception();
                Flow flow = db.flow(user, source.flow(), true);
                // The second check is a current read after acquiring the flow lock.
                if (db.hasSaved(user, id)) return;
                db.save(user, current(flow, db.byResult(id)));
                db.event(flow.id(), "SAVED", "");
            });
        } catch (DuplicateKeyException duplicate) {
            if (!db.hasSaved(user, id)) throw ApiError.SAVE_FAILED.exception();
        } catch (DataAccessException failure) {
            throw ApiError.SAVE_FAILED.exception();
        }
        return Map.of("resultId", id, "saved", true);
    }

    public void shown(UUID user, UUID flowId, String kind, UUID operation, UUID result) {
        tx.executeWithoutResult(status -> {
            Flow flow = db.flow(user, flowId, true);
            Operation op = owned(db.operation(operation), user, flowId);
            boolean list = kind.equals("LIST_SHOWN");
            if (op.recognitionCall() != list || !op.state().equals("DELIVERED")) throw ApiError.FLOW_CONFLICT.exception();
            if (!list && !Objects.equals(result, op.result())) {
                owned(db.byResult(result), user, flowId);
                throw ApiError.FLOW_CONFLICT.exception();
            }
            db.event(flow.id(), kind, "");
        });
    }

    @Scheduled(fixedDelayString = "${todayeat.model.cleanup-interval-ms:1000}")
    void expire() {
        Instant now = now();
        for (Operation op : db.expired(now)) expireActive(op.user(), op.flow());
    }

    @Scheduled(fixedDelayString = "${todayeat.model.payload-cleanup-ms:60000}", initialDelay = 60000)
    void clearExpiredPayloads() {
        db.clearExpiredPayloads(now());
    }

    private void expireActive(UUID user, UUID flowId) {
        tx.executeWithoutResult(status -> {
            Flow flow = db.flow(user, flowId, true);
            Operation op = db.operation(flow.active());
            Instant now = now();
            if (op != null && op.active() && !now.isBefore(op.deadline())) {
                ModelTaskService tasking = tasks.getIfAvailable();
                if (tasking != null) tasking.abandon(op);
                finish(op, "TIMEOUT", "TIMEOUT", "TIMEOUT", null, null, now);
            }
        });
    }

    private boolean usableRecognition(Operation op) {
        return op.recognitionCall() && op.state().equals("DELIVERED") && op.payload() != null
                && now().isBefore(op.response().plus(RETENTION));
    }

    private long remaining(Operation op) { return Math.max(0, Duration.between(now(), op.deadline()).toMillis()); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }
    private byte[] digest(Object value) { return BinaryValues.sha256(json.writeValueAsBytes(value)); }

    private static void match(Operation op, UUID flow, byte[] hash) {
        if (!op.flow().equals(flow) || !Arrays.equals(op.hash(), hash)) throw ApiError.KEY_CONFLICT.exception();
    }

    private static Operation owned(Operation op, UUID user, UUID flow) {
        if (op == null || !op.user().equals(user) || !op.flow().equals(flow)) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        return op;
    }

    private static ApiException error(ApiError error, Operation op) { return new ApiException(error, op.id(), null); }
    private static ApiError timeout(Operation op) {
        return op.recognitionCall() ? ApiError.RECOGNITION_TIMEOUT : ApiError.GENERATION_TIMEOUT;
    }

    private static ApiError failed(Operation op) {
        if (op.publicError() != null) return ApiError.valueOf(op.publicError());
        if ("BLOCKED".equals(op.outcome())) return "USER".equals(op.blocked()) ? ApiError.PERSONAL_LIMIT : ApiError.GLOBAL_LIMIT;
        return op.recognitionCall() ? ApiError.RECOGNITION_FAILED : ApiError.GENERATION_FAILED;
    }
}
