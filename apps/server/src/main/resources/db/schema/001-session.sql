CREATE TABLE account (
    id BINARY(16) NOT NULL PRIMARY KEY,
    app_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    openid_lookup BINARY(32) NOT NULL,
    lookup_key_version INT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY account_identity (app_id, lookup_key_version, openid_lookup)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE session_token (
    token_hash BINARY(32) NOT NULL PRIMARY KEY,
    user_id BINARY(16) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    revoked_at DATETIME(3) DEFAULT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY session_user (user_id),
    KEY session_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
