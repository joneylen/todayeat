package com.todayeat.common;

public final class ApiException extends RuntimeException {
    private final ApiError error;

    ApiException(ApiError error) {
        super(error.name());
        this.error = error;
    }

    public ApiError error() {
        return error;
    }
}
