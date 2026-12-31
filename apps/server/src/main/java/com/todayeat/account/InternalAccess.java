package com.todayeat.account;

import com.todayeat.common.ApiError;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class InternalAccess {
    private final SessionProperties properties;

    InternalAccess(SessionProperties properties) {
        this.properties = properties;
        if (!properties.internalAccessOpen() && properties.internalAccessEnabled()) {
            readAllowlist();
        }
    }

    void requireApproved(UUID accountId) {
        if (properties.internalAccessOpen()) {
            return;
        }
        if (!properties.internalAccessEnabled() || !readAllowlist().contains(accountId)) {
            throw ApiError.INTERNAL_ACCESS_DENIED.exception();
        }
    }

    // 运维原子替换名单文件后，下一次鉴权即使用新名单。格式错误时关闭业务访问。
    private Set<UUID> readAllowlist() {
        try (var lines = Files.lines(properties.internalAllowlistPath())) {
            return lines.map(String::strip).filter(line -> !line.isEmpty()).map(line -> {
                UUID id = UUID.fromString(line);
                if (!id.toString().equalsIgnoreCase(line)) {
                    throw new IllegalArgumentException();
                }
                return id;
            }).collect(Collectors.toUnmodifiableSet());
        } catch (IOException | java.io.UncheckedIOException | IllegalArgumentException failure) {
            throw ApiError.SERVICE_UNAVAILABLE.exception();
        }
    }
}
