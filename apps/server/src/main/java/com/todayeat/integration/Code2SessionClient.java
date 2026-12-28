package com.todayeat.integration;

import com.todayeat.account.SessionProperties;
import com.todayeat.common.ApiError;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("!local-session")
class Code2SessionClient implements WeChatClient {
    private final HttpClient http;
    private final JsonMapper json;
    private final URI endpoint;
    private final SessionProperties properties;

    @Autowired
    Code2SessionClient(JsonMapper json, SessionProperties properties) {
        this(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(3)).build(), json, properties,
                URI.create("https://api.weixin.qq.com/sns/jscode2session"));
    }

    Code2SessionClient(HttpClient http, JsonMapper json, SessionProperties properties, URI endpoint) {
        this.http = http;
        this.json = json;
        this.properties = properties;
        this.endpoint = endpoint;
    }

    @Override
    public String exchange(String code) {
        URI uri = URI.create(endpoint + "?appid=" + encode(properties.appId())
                + "&secret=" + encode(properties.appSecret()) + "&js_code=" + encode(code)
                + "&grant_type=authorization_code");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 429 || response.statusCode() >= 500) {
                throw ApiError.LOGIN_UNAVAILABLE.exception();
            }
            if (response.statusCode() != 200) {
                throw ApiError.SERVICE_UNAVAILABLE.exception();
            }
            return openid(json.readTree(response.body()));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw ApiError.LOGIN_UNAVAILABLE.exception();
        } catch (IOException failure) {
            throw ApiError.LOGIN_UNAVAILABLE.exception();
        } catch (JacksonException failure) {
            throw ApiError.SERVICE_UNAVAILABLE.exception();
        }
    }

    static String openid(JsonNode response) {
        if (!response.isObject()) {
            throw ApiError.SERVICE_UNAVAILABLE.exception();
        }
        JsonNode error = response.get("errcode");
        if (error != null && (!error.isIntegralNumber() || !error.canConvertToInt())) {
            throw ApiError.SERVICE_UNAVAILABLE.exception();
        }
        int code = error == null ? 0 : error.intValue();
        return switch (code) {
            case 0 -> {
                JsonNode id = response.path("openid");
                if (!id.isString() || id.stringValue().isBlank()) {
                    throw ApiError.SERVICE_UNAVAILABLE.exception();
                }
                yield id.stringValue();
            }
            case 40029, 40163 -> throw ApiError.LOGIN_CODE_INVALID.exception();
            case -1, 45011 -> throw ApiError.LOGIN_UNAVAILABLE.exception();
            default -> throw ApiError.SERVICE_UNAVAILABLE.exception();
        };
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
