package com.todayeat.quota;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalUserQuotaOverride {
    private final Path overridePath;
    private final boolean internalAccess;
    private final Path allowlistPath;

    public LocalUserQuotaOverride(
            @Value("${todayeat.model.quota-override-path:}") String overridePath,
            @Value("${todayeat.session.internal-access-enabled:false}") boolean internalAccess,
            @Value("${todayeat.session.internal-allowlist-path:}") String allowlistPath) {
        this.overridePath = blank(overridePath) ? null : Path.of(overridePath);
        this.internalAccess = internalAccess;
        this.allowlistPath = blank(allowlistPath) ? null : Path.of(allowlistPath);
    }

    boolean bypassesPersonalLimit(UUID user, LocalDate day) {
        if (!internalAccess || overridePath == null || allowlistPath == null || !Files.isRegularFile(overridePath)) {
            return false;
        }
        Map<String, String> values = read(overridePath);
        return values != null && values.size() == 4
                && "true".equals(values.get("enabled"))
                && "unlimited".equals(values.get("mode"))
                && day.toString().equals(values.get("day"))
                && user.toString().equalsIgnoreCase(values.get("account"))
                && allowlisted(user);
    }

    private boolean allowlisted(UUID account) {
        try (var lines = Files.lines(allowlistPath)) {
            Set<UUID> approved = lines.map(String::strip).filter(line -> !line.isEmpty()).map(line -> {
                UUID id = UUID.fromString(line);
                if (!id.toString().equalsIgnoreCase(line)) {
                    throw new IllegalArgumentException();
                }
                return id;
            }).collect(Collectors.toUnmodifiableSet());
            return approved.contains(account);
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    private static Map<String, String> read(Path path) {
        try {
            var values = new LinkedHashMap<String, String>();
            for (String raw : Files.readAllLines(path)) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int split = line.indexOf('=');
                if (split < 1) {
                    return null;
                }
                String key = line.substring(0, split).strip();
                String value = line.substring(split + 1).strip();
                if (key.isEmpty() || value.isEmpty() || values.put(key, value) != null) {
                    return null;
                }
            }
            return values;
        } catch (IOException failure) {
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
