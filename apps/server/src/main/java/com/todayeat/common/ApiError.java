package com.todayeat.common;

public enum ApiError {
    INVALID_INPUT(400, "请求参数无效", false),
    LOGIN_CODE_INVALID(401, "登录凭证无效，请重新登录", false),
    SESSION_EXPIRED(401, "会话已失效，请重新登录", false),
    INTERNAL_ACCESS_DENIED(403, "仅向受邀账户开放。", false),
    RESOURCE_UNAVAILABLE(404, "资源不可用", false),
    LOGIN_UNAVAILABLE(503, "暂时无法登录，请稍后重试", true),
    SERVICE_UNAVAILABLE(503, "服务暂时不可用，请稍后重试", true);

    public final int status;
    public final String message;
    public final boolean retryable;

    ApiError(int status, String message, boolean retryable) {
        this.status = status;
        this.message = message;
        this.retryable = retryable;
    }

    public ApiException exception() {
        return new ApiException(this);
    }

    public record Body(String code, String requestId, String message, boolean retryable) {}

    public Body body(String requestId) {
        return new Body(name(), requestId, message, retryable);
    }
}
