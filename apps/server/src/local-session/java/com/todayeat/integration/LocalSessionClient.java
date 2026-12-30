package com.todayeat.integration;

import com.todayeat.common.ApiError;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("local-session")
final class LocalSessionClient implements WeChatClient {
    @Override
    public String exchange(String code) {
        return switch (code) {
            case "local-approved" -> "local-session-approved";
            case "local-denied" -> "local-session-denied";
            default -> throw ApiError.LOGIN_CODE_INVALID.exception();
        };
    }
}
