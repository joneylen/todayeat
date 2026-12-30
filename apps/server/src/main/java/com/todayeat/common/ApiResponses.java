package com.todayeat.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiResponses {
    private static final Logger LOG = LoggerFactory.getLogger(ApiResponses.class);
    public static final String REQUEST_ID = "todayeat.requestId";
    public static final String ACCOUNT_ID = "todayeat.accountId";

    public record Success<T>(String code, String requestId, T data) {}

    public static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(REQUEST_ID);
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> known(ApiException failure, HttpServletRequest request) {
        if (failure.error() == ApiError.SERVICE_UNAVAILABLE) {
            LOG.error("requestId={} category=SERVICE_UNAVAILABLE", requestId(request));
        }
        if (failure.operationId() != null || failure.data() != null) {
            var error = failure.error();
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("code", error.name());
            body.put("requestId", requestId(request));
            body.put("message", error.message);
            body.put("retryable", error.retryable);
            if (failure.operationId() != null) body.put("operationId", failure.operationId());
            if (failure.data() != null) body.put("data", failure.data());
            return ResponseEntity.status(error.status).cacheControl(CacheControl.noStore()).body(body);
        }
        return respond(failure.error(), request);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class,
            MultipartException.class})
    ResponseEntity<ApiError.Body> invalid(HttpServletRequest request) {
        return respond(ApiError.INVALID_INPUT, request);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class,
            HttpRequestMethodNotSupportedException.class})
    ResponseEntity<ApiError.Body> unavailable(HttpServletRequest request) {
        return respond(ApiError.RESOURCE_UNAVAILABLE, request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError.Body> unexpected(HttpServletRequest request) {
        LOG.error("requestId={} category=SERVICE_UNAVAILABLE", requestId(request));
        return respond(ApiError.SERVICE_UNAVAILABLE, request);
    }

    private ResponseEntity<ApiError.Body> respond(ApiError error, HttpServletRequest request) {
        return ResponseEntity.status(error.status).cacheControl(CacheControl.noStore())
                .body(error.body(requestId(request)));
    }
}
