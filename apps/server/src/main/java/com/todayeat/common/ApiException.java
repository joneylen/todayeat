package com.todayeat.common;

import java.util.UUID;

public final class ApiException extends RuntimeException {
    private final ApiError error;
    private final UUID operationId;
    private final Object data;

    ApiException(ApiError error) {
        this(error, null, null);
    }

    public ApiException(ApiError error, UUID operationId, Object data) {
        super(error.name());
        this.error = error;
        this.operationId = operationId;
        this.data = data;
    }

    public ApiError error() { return error; }

    public UUID operationId() { return operationId; }

    public Object data() { return data; }
}
