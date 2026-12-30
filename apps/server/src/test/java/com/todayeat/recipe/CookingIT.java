package com.todayeat.recipe;

import com.todayeat.database.TestDatabase;
import com.todayeat.integration.ModelClient;
import com.todayeat.integration.WeChatClient;
import com.todayeat.quota.ModelQuota;
import com.todayeat.upload.FilesystemImageStore;
import com.todayeat.upload.ImageStore;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"todayeat.model.maintenance-enabled=false","todayeat.model.bootstrap-user-limit=10","todayeat.model.bootstrap-global-limit=50"})
@Import(CookingIT.Storage.class)
class CookingIT {
    private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");
    private static final Path TEMP = temporary();
    private static final Path ALLOWLIST = allowlist();

    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired ModelQuota quota;
    @MockitoBean Clock clock;
    @MockitoBean WeChatClient wechat;
    @MockitoBean ModelClient model;
    @LocalServerPort int port;
    private RestClient http;
    private String token;
    private final AtomicInteger sent = new AtomicInteger();

    @DynamicPropertySource
    static void setup(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> TestDatabase.URL);
        properties.add("spring.datasource.username", () -> TestDatabase.USER);
        properties.add("spring.datasource.password", () -> TestDatabase.PASSWORD);
        properties.add("todayeat.session.app-id", () -> "cooking-fixture");
        properties.add("todayeat.session.app-secret", () -> "synthetic");
        properties.add("todayeat.session.lookup-keys", () -> "1:" + Base64.getEncoder().encodeToString(new byte[32]));
        properties.add("todayeat.session.write-version", () -> 1);
        properties.add("todayeat.session.internal-access-enabled", () -> true);
        properties.add("todayeat.session.internal-allowlist-path", ALLOWLIST::toString);
    }

    @BeforeEach
    void init() throws Exception {
        TestDatabase.migrate();
        for (String table : new String[]{"quota_correction","model_attempt","quota_bucket","quota_policy",
                "saved_recipe","recipe_result","model_operation","metric_event","image_object","flow","session_token","account"}) {
            jdbc.update("DELETE FROM " + table);
        }
        Files.writeString(ALLOWLIST, "");
        when(clock.instant()).thenReturn(NOW);
        when(wechat.exchange(anyString())).thenAnswer(call -> "synthetic-" + call.getArgument(0));
        when(model.model()).thenReturn("fixture");
        stub(call -> fixture(call.getArgument(0), call.getArgument(1)));
        http = RestClient.create("http://127.0.0.1:" + port);
        call("POST", "/sessions", null, null, Map.of("code", "owner")).expect(403, "INTERNAL_ACCESS_DENIED");
        Files.writeString(ALLOWLIST, jdbc.queryForObject("SELECT BIN_TO_UUID(id) FROM account", String.class));
        token = login();
    }

    @Test
    void realHttpFlowUploadRecognitionGenerateReplaceSaveAndReplay() throws Exception {
        String flow = upload();
        UUID key = UUID.randomUUID();
        assertThat(lookup(flow, key).path("lookupState").stringValue()).isEqualTo("NOT_ACCEPTED");
        assertThat(count("model_operation")).isZero();
        assertThat(count("model_attempt")).isZero();
        JsonNode recognition = post(flow, "recognitions", key, Map.of()).expect(200, "OK");
        assertThat(post(flow, "recognitions", key, Map.of("clientElapsedMs", 12)).expect(200, "OK")
                .path("operationId")).isEqualTo(recognition.path("operationId"));
        assertThat(count("metric_event WHERE event_kind='LIST_SHOWN'")).isZero();
        event(flow, "LIST_SHOWN", Map.of("operationId", id(recognition, "operationId"))).expect(200, "OK");
        var input = Map.of("recognitionId", id(recognition, "operationId"), "version", 0,
                "items", new String[]{" 鸡蛋 ", "鸡蛋", "番茄"});
        UUID generateKey = UUID.randomUUID();
        JsonNode candidate = post(flow, "recipes", generateKey, input).expect(200, "OK");
        String original = id(candidate, "resultId");
        assertThat(candidate.path("finalItems").size()).isEqualTo(2);
        assertThat(lookup(flow, generateKey).has("recipe")).isFalse();
        assertThat(lookup(flow, generateKey).path("lookupState").stringValue()).isEqualTo("CANDIDATE");
        save(original, token).expect(409, "FLOW_CONFLICT");
        accept(flow, candidate, 0).expect(200, "OK");
        assertThat(count("metric_event WHERE event_kind='RECIPE_SHOWN'")).isZero();
        event(flow, "RECIPE_SHOWN", Map.of("operationId", id(candidate, "operationId"), "resultId", original))
                .expect(200, "OK");
        JsonNode delivered = post(flow, "recipes", generateKey, input).expect(200, "OK");
        assertThat(delivered.path("deliveryState").stringValue()).isEqualTo("DELIVERED");
        assertThat(lookup(flow, generateKey).path("recipe")).isEqualTo(delivered.path("recipe"));
        UUID replaceKey = UUID.randomUUID();
        JsonNode replacement = post(flow, "replacements", replaceKey, Map.of("resultId", original, "version", 1))
                .expect(200, "OK");
        assertThat(replacement.path("recipe").path("name")).isNotEqualTo(candidate.path("recipe").path("name"));
        assertThat(replacement.path("finalItems")).isEqualTo(candidate.path("finalItems"));
        accept(flow, replacement, 1).expect(200, "OK");
        accept(flow, candidate, 0).expect(200, "OK");
        assertThat(post(flow, "recipes", generateKey, input).expectError(409, "FLOW_CONFLICT")
                .path("data").path("resultId")).isEqualTo(replacement.path("resultId"));
        save(original, token).expect(409, "FLOW_CONFLICT");
        String latest = id(replacement, "resultId");
        assertThat(count("saved_recipe")).isZero();
        save(latest, token).expect(200, "OK");
        when(clock.instant()).thenReturn(NOW.plusSeconds(1800));
        save(latest, login()).expect(200, "OK");
        save(original, token).expect(410, "RESULT_EXPIRED");
        assertThat(count("saved_recipe")).isEqualTo(1);
        assertThat(count("model_attempt WHERE state='SENT'")).isEqualTo(3);
        assertThat(count("metric_event WHERE event_kind='CALL_REQUEST'")).isEqualTo(1);
        assertThat(sent.get()).isEqualTo(3);
    }

    @Test
    void concurrentRecognitionAndTimeoutLookupDoNotSendOrReplaceTheOriginalOperation() throws Exception {
        String flow = upload();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        stub(call -> {
            ModelClient.Input input = call.getArgument(0);
            Runnable guard = call.getArgument(1);
            guard.run();
            Instant handoff = clock.instant();
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("fixture timed out");
            sent.incrementAndGet();
            return new ModelClient.Reply(new ModelClient.Evidence(ModelClient.Dispatch.SENT, "OUTBOUND_HANDOFF",
                    input.attemptId().toString(), handoff), json.readTree("{\"items\":[\"鸡蛋\"]}"), null, false, null);
        });
        UUID key = UUID.randomUUID();
        try (var pool = Executors.newSingleThreadExecutor()) {
            var original = pool.submit(() -> post(flow, "recognitions", key, Map.of()));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(409, "FLOW_CONFLICT");
                post(flow, "recognitions", key, Map.of()).expect(409, "OP_RUNNING");
                assertThat(lookup(flow, key).path("lookupState").stringValue()).isEqualTo("RUNNING");
                when(clock.instant()).thenReturn(NOW.plusSeconds(30));
            } finally {
                release.countDown();
            }
            original.get(12, TimeUnit.SECONDS).expect(504, "RECOGNITION_TIMEOUT");
        }
        assertThat(lookup(flow, key).path("lookupState").stringValue()).isEqualTo("TIMEOUT");
        assertThat(lookup(flow, UUID.randomUUID()).path("lookupState").stringValue()).isEqualTo("NOT_ACCEPTED");
        assertThat(count("model_operation")).isEqualTo(1);
        assertThat(count("model_attempt WHERE state='SENT'")).isEqualTo(1);
        assertThat(count("flow WHERE last_recognition_id IS NULL AND active_op_id IS NULL")).isEqualTo(1);
        assertThat(count("metric_event WHERE event_kind='STAGE_FAIL_RECOGNIZE' AND reason='TIMEOUT'")).isEqualTo(1);
    }

    @Test
    void internalRetryBlockedIsStageFailureWhileUserQuotaBlockIs429() throws Exception {
        jdbc.update("INSERT INTO quota_policy VALUES('2026-12-26',1,1)");
        String flow = upload();
        stub(call -> {
            ModelClient.Input input = call.getArgument(0);
            ((Runnable) call.getArgument(1)).run();
            sent.incrementAndGet();
            return new ModelClient.Reply(evidence(input), null, "NETWORK", true, null);
        });
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(502, "RECOGNITION_FAILED");
        assertThat(count("model_attempt WHERE state='BLOCKED' AND blocked_by='INTERNAL_RETRY'")).isEqualTo(1);
        assertThat(count("metric_event WHERE event_kind='BLOCKED'")).isZero();
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(429, "PERSONAL_LIMIT");
        assertThat(count("metric_event WHERE event_kind='BLOCKED' AND reason='USER'")).isEqualTo(1);
        assertThat(sent.get()).isEqualTo(1);
    }

    @Test
    void unknownSendFreezesDayAndCorrectionReleasesReservationOnce() throws Exception {
        String flow = upload();
        stub(call -> {
            ((Runnable) call.getArgument(1)).run();
            throw new IllegalStateException("synthetic uncertain handoff");
        });
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(502, "RECOGNITION_FAILED");
        assertThat(count("model_attempt WHERE state='UNKNOWN'")).isEqualTo(1);
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(503, "SERVICE_UNAVAILABLE");
        UUID attempt = UUID.fromString(jdbc.queryForObject("SELECT BIN_TO_UUID(id) FROM model_attempt", String.class));
        var correction = new ModelQuota.Correction(UUID.randomUUID(), attempt, "fixture-reviewer",
                "Verified synthetic transport evidence", "NOT_SENT", "fixture-evidence", NOW);
        quota.correct(correction);
        quota.correct(correction);
        assertThat(count("quota_correction")).isEqualTo(1);
        assertThat(count("quota_bucket WHERE reserved=0 AND sent=0")).isEqualTo(2);
        stub(call -> fixture(call.getArgument(0), call.getArgument(1)));
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(200, "OK");
    }

    @Test
    void globalDayLimitResetsInShanghaiAndFuturePolicyKeepsCurrentDayLimit() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-26T15:59:50Z"));
        jdbc.update("INSERT INTO quota_policy VALUES('2026-12-26',10,1)");
        var tomorrow = java.time.LocalDate.of(2026, 12, 27);
        quota.publishPolicy(tomorrow, 20, 2);
        quota.publishPolicy(tomorrow, 20, 2);
        String flow = upload();
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(200, "OK");
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(429, "GLOBAL_LIMIT");
        when(clock.instant()).thenReturn(Instant.parse("2026-12-26T16:00:00Z"));
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(200, "OK");
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(200, "OK");
        post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(429, "GLOBAL_LIMIT");
        assertThat(sent.get()).isEqualTo(3);
        assertThat(jdbc.queryForList("""
                SELECT sent FROM quota_bucket WHERE scope='GLOBAL' ORDER BY bucket_day
                """, Integer.class)).containsExactly(1, 2);
    }

    @Test
    void candidateDeadlineIsStrictAndReleasedForTheExistingFlow() throws Exception {
        String flow = upload();
        var recognition = post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(200, "OK");
        UUID key = UUID.randomUUID();
        var input = Map.of("recognitionId", id(recognition, "operationId"), "version", 0,
                "items", new String[]{"鸡蛋"});
        var candidate = post(flow, "recipes", key, input).expect(200, "OK");
        when(clock.instant()).thenReturn(NOW.plusMillis(28500));
        accept(flow, candidate, 0).expect(504, "GENERATION_TIMEOUT");
        assertThat(lookup(flow, key).path("lookupState").stringValue()).isEqualTo("TIMEOUT");
        assertThat(count("flow WHERE version=0 AND active_op_id IS NULL AND current_result_id IS NULL")).isEqualTo(1);
        assertThat(count("recipe_result WHERE state='INVALID'")).isEqualTo(1);
        var retried = post(flow, "recipes", UUID.randomUUID(),
                Map.of("recognitionId", id(recognition, "operationId"), "version", 0,
                        "items", new String[]{"鸡蛋"}, "retryOf", id(candidate, "operationId"))).expect(200, "OK");
        accept(flow, retried, 0).expect(200, "OK");
    }

    @Test
    void zeroGenerationBudgetWritesTimeoutWithoutReservingAndAllowsExplicitRetry() throws Exception {
        String flow = upload();
        var recognition = post(flow, "recognitions", UUID.randomUUID(), Map.of()).expect(200, "OK");
        jdbc.update("UPDATE flow SET recognition_ms=28500 WHERE id=UUID_TO_BIN(?)", flow);
        UUID key = UUID.randomUUID();
        var input = Map.of("recognitionId", id(recognition, "operationId"), "version", 0,
                "items", new String[]{"鸡蛋"});
        var timeout = post(flow, "recipes", key, input).expectError(504, "GENERATION_TIMEOUT");
        assertThat(count("model_attempt")).isEqualTo(1);
        assertThat(lookup(flow, key).path("lookupState").stringValue()).isEqualTo("TIMEOUT");
        post(flow, "recipes", UUID.randomUUID(), Map.of("recognitionId", id(recognition, "operationId"),
                "version", 0, "items", new String[]{"鸡蛋"}, "retryOf", id(timeout, "operationId"))).expect(200, "OK");
        assertThat(count("model_attempt")).isEqualTo(2);
    }

    private void stub(org.mockito.stubbing.Answer<ModelClient.Reply> answer) {
        doAnswer(answer).when(model).call(any(), any());
    }

    private ModelClient.Reply fixture(ModelClient.Input input, Runnable guard) {
        guard.run();
        sent.incrementAndGet();
        String payload = switch (input.kind()) {
            case "RECOGNIZE" -> "{\"items\":[\"鸡蛋\",\"青椒\"]}";
            default -> """
                    {"name":"%s","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"1 个"}],
                    "steps":[{"method":"%s","ingredientKeys":["egg"]}]}
                    """.formatted(input.kind().equals("REPLACE") ? "清蒸鸡蛋" : "清煮鸡蛋",
                    input.kind().equals("REPLACE") ? "STEAM" : "SIMMER");
        };
        return new ModelClient.Reply(evidence(input), json.readTree(payload), null, false, null);
    }

    private ModelClient.Evidence evidence(ModelClient.Input input) {
        return new ModelClient.Evidence(ModelClient.Dispatch.SENT, "OUTBOUND_HANDOFF",
                input.attemptId().toString(), clock.instant());
    }

    private String login() {
        return id(call("POST", "/sessions", null, null, Map.of("code", "owner")).expect(200, "OK"), "token");
    }

    private String upload() throws IOException {
        String flow = UUID.randomUUID().toString();
        event(flow, "UPLOAD_START", Map.of()).expect(200, "OK");
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var file = new ByteArrayResource(bytes.toByteArray()) {
            @Override public String getFilename() { return "fixture.png"; }
        };
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("file", new HttpEntity<>(file, headers));
        read(http.post().uri("/api/v1/flows/{flow}/image", flow).headers(h -> h.setBearerAuth(token))
                .contentType(MediaType.MULTIPART_FORM_DATA).body(form)).expect(200, "OK");
        return flow;
    }

    private JsonNode lookup(String flow, UUID key) {
        return call("GET", "/flows/" + flow + "/lookups/" + key, token, null, null).expect(200, "OK");
    }

    private Reply accept(String flow, JsonNode candidate, int base) {
        return call("PUT", "/flows/" + flow + "/operations/" + id(candidate,"operationId") + "/decision", token,
                null, Map.of("action", "ACCEPT", "resultId", id(candidate, "resultId"), "baseVersion", base));
    }

    private Reply save(String result, String session) {
        return call("PUT", "/saved-recipes/" + result, session, null, Map.of());
    }

    private Reply event(String flow, String kind, Object body) {
        return call("PUT", "/flows/" + flow + "/events/" + kind, token, null, body);
    }

    private Reply post(String flow, String path, UUID key, Object body) {
        return call("POST", "/flows/" + flow + "/" + path, token, key, body);
    }

    private Reply call(String method, String path, String session, UUID key, Object body) {
        var request = http.method(org.springframework.http.HttpMethod.valueOf(method)).uri("/api/v1" + path);
        if (session != null) request.headers(h -> h.setBearerAuth(session));
        if (key != null) request.header("Idempotency-Key", key.toString());
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body);
        return read(request);
    }

    private Reply read(RestClient.RequestHeadersSpec<?> request) {
        return request.exchange((sent, response) -> new Reply(response.getStatusCode().value(), json.readTree(response.getBody())));
    }

    private record Reply(int status, JsonNode body) {
        JsonNode expectError(int expected, String code) {
            assertThat(status).as("Response %s", body).isEqualTo(expected);
            assertThat(body.path("code").stringValue()).isEqualTo(code);
            assertThat(body.path("requestId").stringValue()).isNotBlank();
            return body;
        }

        JsonNode expect(int expected, String code) { return expectError(expected, code).path("data"); }
    }

    private int count(String tableAndCondition) { return jdbc.queryForObject("SELECT COUNT(*) FROM " + tableAndCondition, Integer.class); }
    private static String id(JsonNode node, String field) { return node.path(field).stringValue(); }

    private static Path allowlist() {
        try {
            return Files.createFile(TEMP.resolve("allowlist.txt"));
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static Path temporary() {
        try {
            return Files.createTempDirectory("todayeat-cooking-test");
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Storage {
        @Bean ImageStore store() throws IOException { return new FilesystemImageStore(TEMP.resolve("images")); }
    }
}
