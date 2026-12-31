package com.todayeat.account;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.common.ApiResponses;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class SessionController {
    static final String PATH = "/api/v1/sessions";
    private final SessionService sessions;
    private final MeterRegistry metrics;
    private final CloudRunProperties cloudRun;

    SessionController(SessionService sessions, MeterRegistry metrics, CloudRunProperties cloudRun) {
        this.sessions = sessions;
        this.metrics = metrics;
        this.cloudRun = cloudRun;
    }

    @PostMapping(path = PATH, consumes = "application/json", produces = "application/json")
    ResponseEntity<ApiResponses.Success<SessionService.IssuedSession>> login(
            @RequestBody JsonNode payload, HttpServletRequest request) {
        try {
            if (!payload.isObject() || payload.size() != 1 || !payload.path("code").isString()
                    || payload.path("code").stringValue().isBlank()) {
                throw ApiError.INVALID_INPUT.exception();
            }
            String openid = trustedOpenid(request);
            var issued = openid != null ? sessions.loginWithOpenid(openid)
                    : sessions.login(payload.path("code").stringValue());
            count("OK");
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(new ApiResponses.Success<>("OK", ApiResponses.requestId(request), issued));
        } catch (ApiException failure) {
            count(failure.error().name());
            throw failure;
        } catch (RuntimeException failure) {
            count(ApiError.SERVICE_UNAVAILABLE.name());
            throw failure;
        }
    }

    private String trustedOpenid(HttpServletRequest request) {
        if (!cloudRun.openidLoginEnabled() || request.getHeader("X-WX-SOURCE") == null) {
            return null;
        }
        String expectedAppid = cloudRun.expectedAppid();
        if (!expectedAppid.isEmpty() && !expectedAppid.equals(request.getHeader("X-WX-APPID"))) {
            return null;
        }
        String openid = request.getHeader("X-WX-OPENID");
        return openid == null || openid.isBlank() ? null : openid.strip();
    }

    private void count(String outcome) {
        metrics.counter("todayeat.session.login", "outcome", outcome).increment();
    }
}
