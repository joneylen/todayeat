package com.todayeat.recipe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.quota.ModelQuota;
import com.todayeat.upload.UploadService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class ModelTaskServiceTest {
    private static final String SECRET = "unit-test-model-task-secret-value";
    private static final String APP_ID = "wx3d07daa33a436854";
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @SuppressWarnings("unchecked")
    void issuesTicketsWithModelMappedByKindAndReservesTheSameModel() {
        Map<String, String> expected = Map.of(
                "RECOGNIZE", "hy4-flash",
                "GENERATE", "deepseek-v4.1-flash",
                "RETRY", "deepseek-v4.1-flash",
                "REPLACE", "deepseek-v4.1-flash");
        for (var entry : expected.entrySet()) {
            String kind = entry.getKey();
            String model = entry.getValue();
            var tasks = mock(ModelTaskRepository.class);
            var quota = mock(ModelQuota.class);
            var uploads = mock(UploadService.class);
            var service = new ModelTaskService(tasks, mock(CookingRepository.class), quota, uploads,
                    mock(RecipeValidator.class), mock(JdbcTemplate.class), Clock.fixed(NOW, ZoneOffset.UTC), JSON,
                    SECRET, APP_ID);
            UUID user = UUID.randomUUID();
            UUID flow = UUID.randomUUID();
            UUID operationId = UUID.randomUUID();
            UUID attempt = UUID.randomUUID();
            Instant deadline = NOW.plusSeconds(30);
            byte[] digest = new byte[32];
            java.util.Arrays.fill(digest, (byte) 7);
            when(tasks.byOperation(operationId)).thenReturn(null);
            when(uploads.fileHash(user, flow)).thenReturn(digest);
            var reserved = new ModelQuota.Permit(user, flow, operationId, attempt, LocalDate.of(2026, 12, 30), 0,
                    deadline, null, false);
            var claimed = new ModelQuota.Permit(user, flow, operationId, attempt, LocalDate.of(2026, 12, 30), 1,
                    deadline, null, false);
            when(quota.reserve(eq(user), eq(flow), eq(operationId), eq(1), eq(model), eq(deadline)))
                    .thenReturn(reserved);
            when(quota.claim(eq(reserved), eq(1), eq(false))).thenReturn(claimed);
            boolean recognition = "RECOGNIZE".equals(kind);
            var operation = operation(kind, user, flow, operationId, deadline,
                    recognition ? null : JSON.readTree("[\"鸡蛋\"]"));
            Map<String, Object> result = service.issue(operation, recognition ? new byte[]{1, 2, 3} : null,
                    recognition ? null : List.of("鸡蛋"));
            Map<String, Object> ticket = (Map<String, Object>) result.get("task");
            assertEquals(kind, ticket.get("kind"));
            assertEquals(model, ticket.get("model"));
            ArgumentCaptor<ModelTaskRepository.Task> inserted = ArgumentCaptor.forClass(ModelTaskRepository.Task.class);
            verify(tasks).insert(inserted.capture(), eq(NOW));
            assertEquals(kind, inserted.getValue().kind());
            assertEquals(model, inserted.getValue().model());
            String expectedSignature = ModelTaskSigner.ticket(SECRET, ticket.get("taskId").toString(),
                    ticket.get("operationId").toString(), ticket.get("attemptId").toString(), kind, model,
                    ticket.get("inputDigest").toString(), ((Number) ticket.get("expiresAt")).longValue(), APP_ID);
            assertThat(ModelTaskSigner.same(expectedSignature, ticket.get("signature").toString())).isTrue();
        }
    }

    @Test
    void stateModelMappingIsStable() {
        assertEquals("hy4-flash", ModelTaskService.modelFor("RECOGNIZE"));
        assertEquals("deepseek-v4.1-flash", ModelTaskService.modelFor("GENERATE"));
        assertEquals("deepseek-v4.1-flash", ModelTaskService.modelFor("RETRY"));
        assertEquals("deepseek-v4.1-flash", ModelTaskService.modelFor("REPLACE"));
        assertThrows(IllegalArgumentException.class, () -> ModelTaskService.modelFor("UNKNOWN"));
    }

    @Test
    void acceptsSignedFailuresOnlyWhenResultAndStoredTaskModelMatchKind() {
        assertEquals("MODEL", acceptFailure("GENERATE", "deepseek-v4.1-flash", "GENERATE",
                "deepseek-v4.1-flash", "deepseek-v4.1-flash"));
        assertEquals("MODEL", acceptFailure("RECOGNIZE", "hy4-flash", "RECOGNIZE",
                "hy4-flash", "hy4-flash"));
    }

    @Test
    void rejectsResultModelMismatchesAndLegacyRecipeTickets() {
        // Result claims the recognition model for a GENERATE task.
        assertRejected("GENERATE", "deepseek-v4.1-flash", "GENERATE", "hy4-flash", "deepseek-v4.1-flash");
        // Result claims the recipe model for a RECOGNIZE task.
        assertRejected("RECOGNIZE", "hy4-flash", "RECOGNIZE", "deepseek-v4.1-flash", "hy4-flash");
        // Stored task row pairs GENERATE with the old recognition model even if the result is signed with it.
        assertRejected("GENERATE", "hy4-flash", "GENERATE", "hy4-flash", "hy4-flash");
        // Stored task row pairs RECOGNIZE with the recipe model.
        assertRejected("RECOGNIZE", "deepseek-v4.1-flash", "RECOGNIZE", "deepseek-v4.1-flash", "deepseek-v4.1-flash");
        // Cross-kind result signed with the requested model is still rejected.
        assertRejected("RECOGNIZE", "hy4-flash", "GENERATE", "deepseek-v4.1-flash", "deepseek-v4.1-flash");
    }

    private static String acceptFailure(String taskKind, String taskModel, String resultKind, String resultModel,
                                        String signatureModel) {
        var result = runAccept(taskKind, taskModel, resultKind, resultModel, signatureModel);
        assertThat(result.failure()).isEqualTo("MODEL");
        return result.failure();
    }

    private static void assertRejected(String taskKind, String taskModel, String resultKind, String resultModel,
                                       String signatureModel) {
        var failure = assertThrows(ApiException.class,
                () -> runAccept(taskKind, taskModel, resultKind, resultModel, signatureModel));
        assertEquals(ApiError.INVALID_INPUT, failure.error());
    }

    private static CookingModel.Outcome runAccept(String taskKind, String taskModel, String resultKind,
                                                  String resultModel, String signatureModel) {
        var tasks = mock(ModelTaskRepository.class);
        var quota = mock(ModelQuota.class);
        var uploads = mock(UploadService.class);
        var jdbc = mock(JdbcTemplate.class);
        var service = new ModelTaskService(tasks, mock(CookingRepository.class), quota, uploads,
                mock(RecipeValidator.class), jdbc, Clock.fixed(NOW, ZoneOffset.UTC), JSON, SECRET, APP_ID);
        UUID user = UUID.randomUUID();
        UUID flow = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        Instant deadline = NOW.plusSeconds(30);
        boolean recognition = "RECOGNIZE".equals(taskKind);
        byte[] digest = recognition ? new byte[32] : HexFormat.of().parseHex(
                ModelTaskSigner.sha256Hex("鸡蛋".getBytes(StandardCharsets.UTF_8)));
        if (recognition) java.util.Arrays.fill(digest, (byte) 9);
        var operation = operation(taskKind, user, flow, operationId, deadline,
                recognition ? null : JSON.readTree("[\"鸡蛋\"]"));
        var task = new ModelTaskRepository.Task(taskId, operationId, user, flow, attempt, 1, taskKind, taskModel,
                digest, "ISSUED", deadline, null);
        when(tasks.byId(taskId)).thenReturn(task);
        when(uploads.fileHash(user, flow)).thenReturn(digest);
        when(uploads.read(user, flow)).thenReturn(new byte[]{1, 2, 3});
        String inputDigest = HexFormat.of().formatHex(digest);
        String outputDigest = ModelTaskSigner.sha256Hex(new byte[0]);
        String signature = ModelTaskSigner.result(SECRET, taskId.toString(), operationId.toString(), resultKind,
                signatureModel, inputDigest, outputDigest, "MODEL", deadline.toEpochMilli());
        var result = JSON.readTree("{\"taskId\":\"" + taskId + "\",\"result\":{\"taskId\":\"" + taskId
                + "\",\"operationId\":\"" + operationId + "\",\"kind\":\"" + resultKind + "\",\"model\":\""
                + resultModel + "\",\"inputDigest\":\"" + inputDigest + "\",\"failure\":\"MODEL\",\"outputDigest\":\""
                + outputDigest + "\",\"expiresAt\":" + deadline.toEpochMilli() + ",\"signature\":\"" + signature + "\"}}");
        return service.accept(operation, result);
    }

    private static CookingRepository.Operation operation(String kind, UUID user, UUID flow, UUID operationId,
                                                         Instant deadline, tools.jackson.databind.JsonNode payload) {
        return new CookingRepository.Operation(operationId, user, flow, kind, UUID.randomUUID(), new byte[32],
                new byte[32], null, null, 0, null, null, "RUNNING", NOW, deadline, null, null, null, null, null,
                payload);
    }
}
