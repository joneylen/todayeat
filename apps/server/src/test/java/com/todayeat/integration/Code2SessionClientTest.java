package com.todayeat.integration;

import com.sun.net.httpserver.HttpServer;
import com.todayeat.account.SessionProperties;
import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Code2SessionClientTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void exchangesEncodedCodeAndOnlyReturnsIdentity() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var query = new AtomicReference<String>();
        server.createContext("/sns/jscode2session", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            byte[] reply = """
                    {"openid":"synthetic-open-id","session_key":"synthetic-upstream-key"}
                    """.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            var props = new SessionProperties("fixture-app", "synthetic&test-secret",
                    "1:" + Base64.getEncoder().encodeToString(new byte[32]), 1, false, false, null);
            var client = new Code2SessionClient(HttpClient.newHttpClient(), json, props,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/sns/jscode2session"));
            assertThat(client.exchange("a+b&c")).isEqualTo("synthetic-open-id");
            assertThat(query.get()).contains("appid=fixture-app", "secret=synthetic%26test-secret",
                    "js_code=a%2Bb%26c", "grant_type=authorization_code");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void classifiesInvalidCodeTemporaryFailureAndConfigurationFailure() {
        assertError("{\"errcode\":40029,\"errmsg\":\"raw-upstream-detail\"}", ApiError.LOGIN_CODE_INVALID);
        assertError("{\"errcode\":40163}", ApiError.LOGIN_CODE_INVALID);
        assertError("{\"errcode\":-1}", ApiError.LOGIN_UNAVAILABLE);
        assertError("{\"errcode\":45011}", ApiError.LOGIN_UNAVAILABLE);
        assertError("{\"errcode\":40013}", ApiError.SERVICE_UNAVAILABLE);
        assertError("{\"errcode\":0}", ApiError.SERVICE_UNAVAILABLE);
        assertError("{\"errcode\":\"40029\"}", ApiError.SERVICE_UNAVAILABLE);
    }

    private void assertError(String response, ApiError error) {
        assertThatThrownBy(() -> Code2SessionClient.openid(json.readTree(response)))
                .isInstanceOfSatisfying(ApiException.class, failure -> {
                    assertThat(failure.error()).isEqualTo(error);
                    assertThat(failure.getMessage()).isEqualTo(error.name());
                });
    }
}
