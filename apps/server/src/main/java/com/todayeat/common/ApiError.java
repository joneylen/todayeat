package com.todayeat.common;

public enum ApiError {
    INVALID_INPUT(400, "请求参数无效", false),
    LOGIN_CODE_INVALID(401, "登录凭证无效，请重新登录", false),
    SESSION_EXPIRED(401, "会话已失效，请重新登录", false),
    INTERNAL_ACCESS_DENIED(403, "仅向受邀账户开放。", false),
    RESOURCE_UNAVAILABLE(404, "资源不可用", false),
    FLOW_CONFLICT(409, "当前流程状态已变化", false),
    KEY_CONFLICT(409, "当前流程已使用其他图片，请重新选择", false),
    OP_RUNNING(409, "操作正在处理", true),
    RESULT_EXPIRED(410, "菜谱已过期，请返回确认食材", false),
    PERSONAL_LIMIT(429, "今日个人额度已用完", false),
    GLOBAL_LIMIT(429, "今日全局额度已用完", false),
    RECOGNITION_FAILED(502, "识别失败，请重试", true),
    GENERATION_FAILED(502, "生成失败，请重试", true),
    RECOGNITION_TIMEOUT(504, "识别超时", true),
    GENERATION_TIMEOUT(504, "生成超时", true),
    SAVE_FAILED(503, "保存失败，请重试", true),
    IMAGE_EXPIRED(410, "原图已过期，请重新选图", false),
    IMAGE_TOO_LARGE(413, "图片字节或像素超限，请重新选图", false),
    IMAGE_UNSUPPORTED(415, "图片格式无效，请选择 JPEG 或 PNG", false),
    UPLOAD_FAILED(503, "图片上传暂未完成，请重试", true),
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
