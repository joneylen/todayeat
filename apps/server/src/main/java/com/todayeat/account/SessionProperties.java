package com.todayeat.account;

import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("todayeat.session")
public final class SessionProperties {
    private final String appId;
    private final String appSecret;
    private final Map<Long, byte[]> keys;
    private final long writeVersion;
    private final boolean internalAccessEnabled;
    private final boolean internalAccessOpen;
    private final Path internalAllowlistPath;

    // Lookup keys use comma-separated version:base64 entries. The write version must be among them.
    public SessionProperties(String appId, String appSecret, String lookupKeys, long writeVersion,
                             boolean internalAccessEnabled, boolean internalAccessOpen, Path internalAllowlistPath) {
        if (appId == null || appId.isBlank() || appId.length() > 64 || appSecret == null || appSecret.isBlank()) {
            throw new IllegalArgumentException("Missing or invalid WeChat application configuration");
        }
        if (internalAccessEnabled && internalAllowlistPath == null) {
            throw new IllegalArgumentException("Internal access requires an allowlist path");
        }
        var parsed = new LinkedHashMap<Long, byte[]>();
        try {
            for (String entry : lookupKeys.split(",", -1)) {
                String[] parts = entry.strip().split(":", 2);
                long version = Long.parseLong(parts[0]);
                byte[] key = Base64.getDecoder().decode(parts[1]);
                if (version < 1 || version > 0xffffffffL || key.length < 32
                        || parsed.putIfAbsent(version, key) != null) {
                    throw new IllegalArgumentException();
                }
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException | NullPointerException failure) {
            throw new IllegalArgumentException("Invalid identity lookup key configuration");
        }
        if (!parsed.containsKey(writeVersion)) {
            throw new IllegalArgumentException("Lookup write version is missing from active keys");
        }
        this.appId = appId;
        this.appSecret = appSecret;
        this.keys = Map.copyOf(parsed);
        this.writeVersion = writeVersion;
        this.internalAccessEnabled = internalAccessEnabled;
        this.internalAccessOpen = internalAccessOpen;
        this.internalAllowlistPath = internalAllowlistPath;
    }

    public String appId() { return appId; }
    public String appSecret() { return appSecret; }
    Map<Long, byte[]> keys() { return keys; }
    long writeVersion() { return writeVersion; }
    boolean internalAccessEnabled() { return internalAccessEnabled; }
    boolean internalAccessOpen() { return internalAccessOpen; }
    Path internalAllowlistPath() { return internalAllowlistPath; }
}
