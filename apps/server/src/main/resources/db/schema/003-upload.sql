CREATE TABLE flow (
    id BINARY(16) NOT NULL PRIMARY KEY,
    user_id BINARY(16) NOT NULL,
    state VARCHAR(64) NOT NULL,
    last_recognition_id BINARY(16) DEFAULT NULL,
    recognition_ms INT UNSIGNED DEFAULT NULL,
    active_op_id BINARY(16) DEFAULT NULL,
    current_result_id BINARY(16) DEFAULT NULL,
    version INT UNSIGNED NOT NULL DEFAULT 0,
    updated_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY flow_user_updated (user_id, updated_at),
    KEY flow_updated (updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE image_object (
    flow_id BINARY(16) NOT NULL PRIMARY KEY,
    object_key VARCHAR(255) DEFAULT NULL,
    file_hash BINARY(32) NOT NULL,
    mime VARCHAR(64) NOT NULL,
    byte_size INT UNSIGNED NOT NULL,
    uploaded_at DATETIME(3) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    state VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY image_storage_key (object_key),
    KEY image_cleanup (state, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE metric_event (
    flow_id BINARY(16) NOT NULL,
    event_kind VARCHAR(64) NOT NULL,
    reason VARCHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (flow_id, event_kind, reason),
    KEY metric_kind_created_flow (event_kind, created_at, flow_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
