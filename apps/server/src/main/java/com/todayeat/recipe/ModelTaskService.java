package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.integration.ModelClient;
import com.todayeat.quota.ModelQuota;
import com.todayeat.upload.UploadService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@ConditionalOnProperty(name = "todayeat.model.mode", havingValue = "cloudbase-task")
class ModelTaskService {
    static final String RECOGNITION_MODEL = "hy4-flash";
    static final String RECIPE_MODEL = "deepseek-v4.1-flash";
    private final ModelTaskRepository tasks;
    private final CookingRepository cooking;
    private final ModelQuota quota;
    private final UploadService uploads;
    private final RecipeValidator validator;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final JsonMapper json;
    private final String secret;
    private final String appId;

    ModelTaskService(ModelTaskRepository tasks, CookingRepository cooking, ModelQuota quota, UploadService uploads,
                     RecipeValidator validator, JdbcTemplate jdbc, Clock clock, JsonMapper json,
                     @Value("${todayeat.model.task-secret:}") String secret,
                     @Value("${todayeat.model.task-app-id:}") String appId) {
        if (secret == null || secret.length() < 32) throw new IllegalArgumentException("Missing model task secret");
        if (appId == null || !appId.matches("wx[a-f0-9]{16}")) throw new IllegalArgumentException("Missing model task AppID");
        this.tasks = tasks;
        this.cooking = cooking;
        this.quota = quota;
        this.uploads = uploads;
        this.validator = validator;
        this.jdbc = jdbc;
        this.clock = clock;
        this.json = json;
        this.secret = secret;
        this.appId = appId;
    }

    static String modelFor(String kind) {
        return switch (kind) {
            case "RECOGNIZE" -> RECOGNITION_MODEL;
            case "GENERATE", "RETRY", "REPLACE" -> RECIPE_MODEL;
            default -> throw new IllegalArgumentException("Unknown model task kind");
        };
    }

    Map<String, Object> issue(CookingRepository.Operation op, byte[] image, List<String> items) {
        ModelTaskRepository.Task existing = tasks.byOperation(op.id());
        if (existing != null) return ticket(existing, op.payload(), items, remaining(op));
        String model = modelFor(op.kind());
        byte[] digest = digest(op, image, items);
        var permit = quota.reserve(op.user(), op.flow(), op.id(), 1, model, op.deadline());
        if (permit.inactive()) throw timeout(op);
        if (permit.blockedScope() != null) {
            throw new ApiException("USER".equals(permit.blockedScope()) ? ApiError.PERSONAL_LIMIT : ApiError.GLOBAL_LIMIT,
                    op.id(), null);
        }
        permit = quota.claim(permit, 1, false);
        if (permit.inactive()) throw timeout(op);
        if (permit.blockedScope() != null) {
            throw new ApiException("USER".equals(permit.blockedScope()) ? ApiError.PERSONAL_LIMIT : ApiError.GLOBAL_LIMIT,
                    op.id(), null);
        }
        Instant now = now();
        var task = new ModelTaskRepository.Task(UUID.randomUUID(), op.id(), op.user(), op.flow(), permit.attempt(), 1,
                op.kind(), model, digest, "ISSUED", op.deadline(), null);
        try {
            tasks.insert(task, now);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            ModelTaskRepository.Task raced = tasks.byOperation(op.id());
            if (raced == null) throw duplicate;
            return ticket(raced, op.payload(), items, remaining(op));
        }
        return ticket(task, op.payload(), items, remaining(op));
    }

    Map<String, Object> replay(CookingRepository.Operation op) {
        ModelTaskRepository.Task task = tasks.byOperation(op.id());
        if (task == null || !"ISSUED".equals(task.state()) || !now().isBefore(task.expires())) {
            throw new ApiException(ApiError.OP_RUNNING, op.id(), null);
        }
        List<String> items = op.payload() == null ? null : MenuRules.payloadItems(op.payload(), false);
        return ticket(task, op.payload(), items, remaining(op));
    }

    CookingModel.Outcome accept(CookingRepository.Operation op, JsonNode body) {
        String taskId = text(body, "taskId");
        JsonNode result = body.path("result");
        if (!result.isObject()) throw ApiError.INVALID_INPUT.exception();
        ModelTaskRepository.Task task = tasks.byId(uuid(taskId));
        if (task == null || !task.operation().equals(op.id()) || !task.user().equals(op.user())
                || !task.flow().equals(op.flow())) {
            throw ApiError.RESOURCE_UNAVAILABLE.exception();
        }
        String signature = text(result, "signature");
        String kind = text(result, "kind");
        String model = text(result, "model");
        String inputDigest = text(result, "inputDigest");
        String failure = "";
        JsonNode failureNode = result.path("failure");
        if (!failureNode.isMissingNode() && !failureNode.isNull()) {
            if (!failureNode.isString()) throw ApiError.INVALID_INPUT.exception();
            failure = failureNode.stringValue();
        }
        long expiresAt = result.path("expiresAt").isIntegralNumber() ? result.path("expiresAt").longValue() : -1;
        JsonNode output = result.path("output");
        String outputDigest = ModelTaskSigner.outputDigest(json, output);
        String expectedModel = modelFor(task.kind());
        String expected = ModelTaskSigner.result(secret, task.id().toString(), op.id().toString(), task.kind(),
                task.model(), HexFormat.of().formatHex(task.digest()), outputDigest, failure, task.expires().toEpochMilli());
        if (!ModelTaskSigner.same(signature, expected) || !task.kind().equals(kind)
                || !expectedModel.equals(task.model()) || !expectedModel.equals(model)
                || !HexFormat.of().formatHex(task.digest()).equals(inputDigest)
                || expiresAt != task.expires().toEpochMilli()
                || !task.id().toString().equals(text(result, "taskId"))
                || !op.id().toString().equals(text(result, "operationId"))) {
            throw ApiError.INVALID_INPUT.exception();
        }
        if ("COMPLETED".equals(task.state())) {
            if (task.resultDigest() != null && ModelTaskSigner.same(HexFormat.of().formatHex(task.resultDigest()),
                    ModelTaskSigner.sha256Hex(signature.getBytes(StandardCharsets.US_ASCII)))) {
                return null;
            }
            throw ApiError.KEY_CONFLICT.exception();
        }
        if (!"ISSUED".equals(task.state()) || !now().isBefore(op.deadline()) || !now().isBefore(task.expires())) {
            settle(task, "TIMEOUT", "TIMEOUT", null, 0);
            tasks.close(task.id(), "TIMEOUT", now());
            throw timeout(op);
        }
        byte[] current = digest(op, op.recognitionCall() ? uploads.read(op.user(), op.flow()) : null,
                op.payload() == null ? null : MenuRules.payloadItems(op.payload(), false));
        if (!java.util.Arrays.equals(current, task.digest())) {
            throw ApiError.INVALID_INPUT.exception();
        }
        if (!failure.isEmpty()) {
            String category = switch (failure) {
                case "TIMEOUT", "NETWORK", "MODEL", "VALIDATION" -> failure;
                default -> "MODEL";
            };
            settle(task, category, category, null, 0);
            tasks.close(task.id(), "FAILED", now());
            return CookingModel.Outcome.failed(category);
        }
        List<String> recognized = null;
        Object recipe = null;
        String validation = "PASS";
        String fail = null;
        try {
            if (op.recognitionCall()) recognized = RecipeValidator.items(output.path("items"), true);
            else if (MenuRules.isMenuPayload(op.payload())) {
                List<String> items = MenuRules.payloadItems(op.payload(), false);
                JsonNode context = op.payload();
                if ("REPLACE".equals(context.path("mode").stringValue())) {
                    RecipeValidator.Recipe dish = validator.replacement(output, items,
                            context.path("replaceDishId").asText("d1"));
                    var source = cooking.result(UUID.fromString(context.path("sourceResultId").asText()));
                    if (source == null) throw new RecipeValidator.Invalid("SCHEMA");
                    recipe = MenuMerger.merge(source.recipe(), dish, context);
                } else {
                    recipe = MenuMerger.checkRefresh(validator.menu(output, items, context.path("diners").asInt(2),
                            context.path("minDishes").asInt(3), context.path("maxDishes").asInt(4)),
                            context.path("previousDishNames"));
                }
            } else {
                recipe = validator.recipe(output, RecipeValidator.items(op.payload(), false));
            }
        } catch (RecipeValidator.Invalid invalid) {
            fail = "VALIDATION";
            validation = invalid.category;
        } catch (ApiException invalid) {
            fail = "VALIDATION";
            validation = "SCHEMA";
        }
        settle(task, fail, fail, validation, 0);
        if (fail != null) {
            tasks.close(task.id(), "FAILED", now());
            return CookingModel.Outcome.failed(fail);
        }
        byte[] resultDigest = HexFormat.of().parseHex(
                ModelTaskSigner.sha256Hex(signature.getBytes(StandardCharsets.US_ASCII)));
        if (!tasks.complete(task.id(), resultDigest, now())) {
            return null;
        }
        return new CookingModel.Outcome(recognized, recipe, null, null, null);
    }

    void abandon(CookingRepository.Operation op) {
        ModelTaskRepository.Task task = tasks.byOperation(op.id());
        if (task == null || !"ISSUED".equals(task.state())) return;
        settle(task, "TIMEOUT", "TIMEOUT", null, 0);
        tasks.close(task.id(), "TIMEOUT", now());
    }

    private Map<String, Object> ticket(ModelTaskRepository.Task task, JsonNode payload, List<String> items, long remaining) {
        String digest = HexFormat.of().formatHex(task.digest());
        long expiresAt = task.expires().toEpochMilli();
        String signature = ModelTaskSigner.ticket(secret, task.id().toString(), task.operation().toString(),
                task.attempt().toString(), task.kind(), task.model(), digest, expiresAt, appId);
        var ticket = new LinkedHashMap<String, Object>();
        ticket.put("taskId", task.id().toString());
        ticket.put("operationId", task.operation().toString());
        ticket.put("attemptId", task.attempt().toString());
        ticket.put("kind", task.kind());
        ticket.put("model", task.model());
        ticket.put("inputDigest", digest);
        ticket.put("expiresAt", expiresAt);
        ticket.put("appId", appId);
        ticket.put("signature", signature);
        if (items != null) ticket.put("items", items);
        if (MenuRules.isMenuPayload(payload)) ticket.put("context", payload);
        var data = new LinkedHashMap<String, Object>();
        data.put("operationId", task.operation().toString());
        data.put("state", "TASK");
        data.put("budgetRemainingMs", remaining);
        data.put("task", ticket);
        return data;
    }

    private void settle(ModelTaskRepository.Task task, String failure, String outcomeFailure, String validation, long elapsed) {
        var permit = permit(task);
        if (permit == null) return;
        var evidence = new ModelClient.Evidence(ModelClient.Dispatch.SENT, "OUTBOUND_HANDOFF",
                task.attempt().toString(), now());
        quota.settle(permit, evidence, failure, validation, null, elapsed);
    }

    private ModelQuota.Permit permit(ModelTaskRepository.Task task) {
        return jdbc.query("""
                SELECT send_epoch, bucket_day FROM model_attempt WHERE id=?
                """, rs -> {
            if (!rs.next()) return null;
            return new ModelQuota.Permit(task.user(), task.flow(), task.operation(), task.attempt(),
                    rs.getObject("bucket_day", java.time.LocalDate.class), rs.getInt("send_epoch"),
                    task.expires(), null, false);
        }, uuid(task.attempt()));
    }

    private byte[] digest(CookingRepository.Operation op, byte[] image, List<String> items) {
        if (op.recognitionCall()) {
            if (image == null || image.length == 0) throw ApiError.IMAGE_EXPIRED.exception();
            byte[] hash = uploads.fileHash(op.user(), op.flow());
            if (hash == null || hash.length != 32) throw ApiError.IMAGE_EXPIRED.exception();
            return hash;
        }
        if (items == null || items.isEmpty()) throw ApiError.INVALID_INPUT.exception();
        if (MenuRules.isMenuPayload(op.payload())) {
            return HexFormat.of().parseHex(ModelTaskSigner.sha256Hex(
                    ModelTaskSigner.canonical(json, op.payload()).getBytes(StandardCharsets.UTF_8)));
        }
        return HexFormat.of().parseHex(ModelTaskSigner.sha256Hex(String.join("\u001f", items).getBytes(StandardCharsets.UTF_8)));
    }

    private long remaining(CookingRepository.Operation op) {
        return Math.max(0, java.time.Duration.between(now(), op.deadline()).toMillis());
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isString() || value.stringValue().isBlank()) throw ApiError.INVALID_INPUT.exception();
        return value.stringValue();
    }

    private static UUID uuid(String value) {
        if (value != null && value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            return UUID.fromString(value);
        }
        throw ApiError.INVALID_INPUT.exception();
    }

    private static ApiException timeout(CookingRepository.Operation op) {
        return new ApiException(op.recognitionCall() ? ApiError.RECOGNITION_TIMEOUT : ApiError.GENERATION_TIMEOUT, op.id(), null);
    }

    private static byte[] uuid(UUID id) {
        return com.todayeat.common.BinaryValues.uuid(id);
    }
}
