package com.todayeat.account;

import com.todayeat.common.ApiError;
import com.todayeat.common.BinaryValues;
import com.todayeat.database.TestDatabase;
import com.todayeat.integration.WeChatClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "todayeat.model.maintenance-enabled=false")
@Import(SessionIT.Probe.class)
class SessionIT {
    private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");
    private static final Path ALLOWLIST = temporaryAllowlist();
    private static final String OLD_KEY = key(1);
    private static final String NEW_KEY = key(2);

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountRepository accounts;
    @Autowired TransactionTemplate transactions;
    @Autowired JsonMapper json;
    @Autowired Probe probe;
    @MockitoBean WeChatClient weChat;
    @MockitoBean Clock clock;
    private RestClient client;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        settings.add("spring.datasource.url", () -> TestDatabase.URL);
        settings.add("spring.datasource.username", () -> TestDatabase.USER);
        settings.add("spring.datasource.password", () -> TestDatabase.PASSWORD);
        settings.add("todayeat.session.app-id", () -> "fixture-app");
        settings.add("todayeat.session.app-secret", () -> "synthetic-test-value");
        settings.add("todayeat.session.lookup-keys", () -> "1:" + OLD_KEY + ",2:" + NEW_KEY);
        settings.add("todayeat.session.write-version", () -> "2");
        settings.add("todayeat.session.internal-access-enabled", () -> "true");
        settings.add("todayeat.session.internal-allowlist-path", ALLOWLIST::toString);
    }

    @BeforeEach
    void prepare() throws Exception {
        TestDatabase.migrate();
        jdbc.update("DELETE FROM session_token");
        jdbc.update("DELETE FROM account");
        Files.writeString(ALLOWLIST, "");
        probe.calls.set(0);
        when(clock.instant()).thenReturn(NOW);
        when(weChat.exchange(anyString())).thenReturn("synthetic-openid");
        client = RestClient.create("http://127.0.0.1:" + port);
    }

    @AfterAll
    static void clean() throws Exception {
        Files.deleteIfExists(ALLOWLIST);
    }

    @Test
    void rejectsUnlistedLoginWithoutSessionAndEnforcesMembershipOnExistingSession() throws Exception {
        error(login("{\"code\":\"fresh-code\"}"), 403, "INTERNAL_ACCESS_DENIED");
        assertThat(count("account")).isEqualTo(1);
        assertThat(count("session_token")).isZero();
        UUID account = onlyAccount();
        Files.writeString(ALLOWLIST, account.toString());
        Reply first = login("{\"code\":\"next-code\"}");
        Reply second = login("{\"code\":\"third-code\"}");
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.body().path("data").size()).isEqualTo(2);
        assertThat(first.body().path("data").path("expiresAt").stringValue()).isEqualTo("2026-12-29T00:00:00Z");
        assertThat(first.body().toString()).doesNotContain("openid", account.toString(), "session_key");
        assertThat(first.token()).isNotEqualTo(second.token());
        assertThat(count("account")).isEqualTo(1);
        assertThat(count("session_token")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM session_token WHERE token_hash = ?", Integer.class,
                BinaryValues.sha256(first.token().getBytes(StandardCharsets.US_ASCII)))).isEqualTo(1);
        assertThat(access(first.token()).body().path("account").stringValue()).isEqualTo(account.toString());
        Files.writeString(ALLOWLIST, "");
        error(access(first.token()), 403, "INTERNAL_ACCESS_DENIED");
        assertThat(probe.calls.get()).isEqualTo(1);
        assertThat(count("session_token")).isEqualTo(2);
    }

    @Test
    void rejectsMissingInvalidExpiredAndRevokedSessionsWithAnOpaqueError() throws Exception {
        error(access(null), 401, "SESSION_EXPIRED");
        error(access("invalid"), 401, "SESSION_EXPIRED");
        error(access("/api/v1;tag=fixture/test-probe", null), 401, "SESSION_EXPIRED");
        error(access("/api/%76%31/test-probe", null), 401, "SESSION_EXPIRED");
        login("{\"code\":\"initial\"}");
        Files.writeString(ALLOWLIST, onlyAccount().toString());
        String token = login("{\"code\":\"retry\"}").token();
        when(clock.instant()).thenReturn(NOW.plus(24, ChronoUnit.HOURS).minusMillis(1));
        assertThat(access(token).status()).isEqualTo(200);
        when(clock.instant()).thenReturn(NOW.plus(24, ChronoUnit.HOURS));
        error(access(token), 401, "SESSION_EXPIRED");
        when(clock.instant()).thenReturn(NOW);
        jdbc.update("UPDATE session_token SET revoked_at = CURRENT_TIMESTAMP(3)");
        error(access(token), 401, "SESSION_EXPIRED");
        assertThat(probe.calls.get()).isEqualTo(1);
    }

    @Test
    void mapsInvalidInputAndWeChatFailuresWithoutLeaksOrDatabaseWrites() {
        error(login("{\"code\":17}"), 400, "INVALID_INPUT");
        error(login("{\"code\":\" \"}"), 400, "INVALID_INPUT");
        error(login("{\"code\":\"valid\",\"extra\":1}"), 400, "INVALID_INPUT");
        when(weChat.exchange("consumed")).thenThrow(ApiError.LOGIN_CODE_INVALID.exception());
        when(weChat.exchange("unavailable")).thenThrow(ApiError.LOGIN_UNAVAILABLE.exception());
        when(weChat.exchange("broken")).thenThrow(ApiError.SERVICE_UNAVAILABLE.exception());
        error(login("{\"code\":\"consumed\"}"), 401, "LOGIN_CODE_INVALID");
        error(login("{\"code\":\"unavailable\"}"), 503, "LOGIN_UNAVAILABLE");
        error(login("{\"code\":\"broken\"}"), 503, "SERVICE_UNAVAILABLE");
        assertThat(count("account")).isZero();
        assertThat(count("session_token")).isZero();
    }

    @Test
    void rotatesTheLookupKeyInPlaceAndDeniesLoginWhenTheSwitchIsOff() throws Exception {
        var old = new SessionProperties("fixture-app", "synthetic-test-value", "1:" + OLD_KEY, 1, false, false, null);
        UUID account = new AccountService(old, accounts, transactions).resolve("synthetic-openid");
        var service = new SessionService(weChat, new AccountService(old, accounts, transactions),
                new InternalAccess(old), new SessionRepository(jdbc), clock);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.login("switch-off"))
                .hasMessage("INTERNAL_ACCESS_DENIED");
        assertThat(count("session_token")).isZero();
        Files.writeString(ALLOWLIST, account.toString());
        Reply reply = login("{\"code\":\"rotate\"}");
        assertThat(reply.status()).isEqualTo(200);
        assertThat(onlyAccount()).isEqualTo(account);
        assertThat(jdbc.queryForObject("SELECT lookup_key_version FROM account", Long.class)).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.authenticate("Bearer " + reply.token()))
                .hasMessage("INTERNAL_ACCESS_DENIED");
    }

    @Test
    void twoApprovedWeChatIdentitiesMapToSeparateAccounts() throws Exception {
        when(weChat.exchange("first")).thenReturn("fixture-first");
        when(weChat.exchange("second")).thenReturn("fixture-second");
        error(login("{\"code\":\"first\"}"), 403, "INTERNAL_ACCESS_DENIED");
        error(login("{\"code\":\"second\"}"), 403, "INTERNAL_ACCESS_DENIED");
        var ids = jdbc.query("SELECT id FROM account", (row, index) -> BinaryValues.uuid(row.getBytes(1)).toString());
        assertThat(ids).hasSize(2);
        Files.writeString(ALLOWLIST, String.join("\n", ids));
        String first = login("{\"code\":\"first\"}").token();
        String second = login("{\"code\":\"second\"}").token();
        assertThat(List.of(access(first).body().path("account").stringValue(),
                access(second).body().path("account").stringValue())).containsExactlyInAnyOrderElementsOf(ids);
    }

    @Test
    void concurrentFirstLoginsConvergeOnOneAccountEvenWhenNotAdmitted() throws Exception {
        try (var executor = Executors.newFixedThreadPool(6)) {
            var results = executor.invokeAll(List.<Callable<Reply>>of(
                    () -> login("{\"code\":\"parallel-1\"}"), () -> login("{\"code\":\"parallel-2\"}"),
                    () -> login("{\"code\":\"parallel-3\"}"), () -> login("{\"code\":\"parallel-4\"}"),
                    () -> login("{\"code\":\"parallel-5\"}"), () -> login("{\"code\":\"parallel-6\"}")));
            for (var result : results) {
                error(result.get(), 403, "INTERNAL_ACCESS_DENIED");
            }
        }
        assertThat(count("account")).isEqualTo(1);
        assertThat(count("session_token")).isZero();
    }

    private Reply login(String payload) {
        return client.post().uri("/api/v1/sessions").header("Content-Type", "application/json").body(payload)
                .exchange((request, response) -> new Reply(response.getStatusCode().value(), json.readTree(response.getBody())));
    }

    private Reply access(String token) {
        return access("/api/v1/test-probe", token);
    }

    private Reply access(String path, String token) {
        var request = client.get().uri(java.net.URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.exchange((sent, response) -> new Reply(response.getStatusCode().value(), json.readTree(response.getBody())));
    }

    private static void error(Reply reply, int status, String code) {
        assertThat(reply.status()).isEqualTo(status);
        assertThat(reply.body().path("code").stringValue()).isEqualTo(code);
        assertThat(reply.body().size()).isEqualTo(4);
        assertThat(UUID.fromString(reply.body().path("requestId").stringValue())).isNotNull();
        assertThat(reply.body().path("retryable").booleanValue()).isEqualTo(status == 503);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private UUID onlyAccount() {
        return BinaryValues.uuid(jdbc.queryForObject("SELECT id FROM account", byte[].class));
    }

    private record Reply(int status, JsonNode body) {
        String token() { return body.path("data").path("token").stringValue(); }
    }

    @RestController
    static class Probe {
        final AtomicInteger calls = new AtomicInteger();

        @GetMapping("/api/v1/test-probe")
        java.util.Map<String, UUID> access(@RequestAttribute(SessionFilter.ACCOUNT_ID) UUID account) {
            calls.incrementAndGet();
            return java.util.Map.of("account", account);
        }
    }

    private static Path temporaryAllowlist() {
        try {
            return Files.createTempFile("todayeat-allowlist", ".txt");
        } catch (java.io.IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String key(int marker) {
        byte[] bytes = new byte[32];
        bytes[0] = (byte) marker;
        return Base64.getEncoder().encodeToString(bytes);
    }
}
