package com.todayeat.account;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.common.ApiResponses;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.json.JsonMapper;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class SessionFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(SessionFilter.class);
    private static final PathPattern API_PATH = PathPatternParser.defaultInstance.parse("/api/v1/**");
    private static final PathPattern LOGIN_PATH = PathPatternParser.defaultInstance.parse(SessionController.PATH);
    static final String ACCOUNT_ID = ApiResponses.ACCOUNT_ID;
    private final SessionService sessions;
    private final JsonMapper json;
    private final MeterRegistry metrics;

    SessionFilter(SessionService sessions, JsonMapper json, MeterRegistry metrics) {
        this.sessions = sessions;
        this.json = json;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String requestId = UUID.randomUUID().toString();
        request.setAttribute(ApiResponses.REQUEST_ID, requestId);
        var path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
        boolean login = "POST".equals(request.getMethod()) && LOGIN_PATH.matches(path);
        if (API_PATH.matches(path) && !login) {
            try {
                request.setAttribute(ACCOUNT_ID, sessions.authenticate(request.getHeader("Authorization")));
            } catch (ApiException failure) {
                reject(response, requestId, failure.error());
                return;
            } catch (RuntimeException failure) {
                LOG.error("requestId={} category=SERVICE_UNAVAILABLE", requestId);
                reject(response, requestId, ApiError.SERVICE_UNAVAILABLE);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, String requestId, ApiError error) throws IOException {
        metrics.counter("todayeat.session.access_denied", "reason", error.name()).increment();
        response.setStatus(error.status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        json.writeValue(response.getOutputStream(), error.body(requestId));
    }
}
