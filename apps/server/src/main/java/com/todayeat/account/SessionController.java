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

    SessionController(SessionService sessions, MeterRegistry metrics) {
        this.sessions = sessions;
        this.metrics = metrics;
    }

    @PostMapping(path = PATH, consumes = "application/json", produces = "application/json")
    ResponseEntity<ApiResponses.Success<SessionService.IssuedSession>> login(
            @RequestBody JsonNode payload, HttpServletRequest request) {
        try {
            if (!payload.isObject() || payload.size() != 1 || !payload.path("code").isString()
                    || payload.path("code").stringValue().isBlank()) {
                throw ApiError.INVALID_INPUT.exception();
            }
            var issued = sessions.login(payload.path("code").stringValue());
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

    private void count(String outcome) {
        metrics.counter("todayeat.session.login", "outcome", outcome).increment();
    }
}
