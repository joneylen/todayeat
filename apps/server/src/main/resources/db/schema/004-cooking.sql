CREATE TABLE model_operation (
    id BINARY(16) PRIMARY KEY,
    user_id BINARY(16) NOT NULL,
    flow_id BINARY(16) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    request_key BINARY(16) NOT NULL,
    input_hash BINARY(32) NOT NULL,
    items_hash BINARY(32),
    recognition_id BINARY(16),
    retry_of BINARY(16),
    base_version INT UNSIGNED NOT NULL,
    result_id BINARY(16),
    result_expires_at DATETIME(3),
    state VARCHAR(16) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    deadline DATETIME(3) NOT NULL,
    response_at DATETIME(3),
    outcome VARCHAR(16),
    failure_category VARCHAR(16),
    public_error VARCHAR(32),
    blocked_scope VARCHAR(8),
    blocked_by VARCHAR(16),
    payload JSON,
    UNIQUE KEY operation_request (user_id,request_key),
    UNIQUE KEY operation_result (result_id),
    KEY operation_flow (flow_id,state),
    KEY operation_deadline (deadline)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE model_attempt (
    id BINARY(16) PRIMARY KEY,
    user_id BINARY(16) NOT NULL,
    operation_id BINARY(16) NOT NULL,
    seq TINYINT UNSIGNED NOT NULL,
    state VARCHAR(16) NOT NULL,
    bucket_day DATE NOT NULL,
    send_epoch INT UNSIGNED NOT NULL DEFAULT 0,
    intent_at DATETIME(3),
    sent_at DATETIME(3),
    evidence_ref VARCHAR(64),
    evidence_type VARCHAR(32),
    evidence_at DATETIME(3),
    outcome VARCHAR(16),
    failure_category VARCHAR(16),
    blocked_scope VARCHAR(8),
    blocked_by VARCHAR(16),
    model VARCHAR(64) NOT NULL,
    timing JSON,
    usage_data JSON,
    amount DECIMAL(16,6),
    currency CHAR(3),
    price_version VARCHAR(32),
    validation VARCHAR(24),
    updated_at DATETIME(3) NOT NULL,
    CONSTRAINT valid_attempt_sequence CHECK (seq IN (1,2)),
    UNIQUE KEY attempt_sequence (user_id,operation_id,seq),
    KEY attempt_recovery (state,updated_at),
    KEY attempt_bucket (bucket_day,state,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE quota_bucket (
    bucket_day DATE NOT NULL,
    scope VARCHAR(8) NOT NULL,
    owner_id BINARY(16) NOT NULL,
    limit_count INT UNSIGNED NOT NULL,
    reserved INT UNSIGNED NOT NULL DEFAULT 0,
    sent INT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (bucket_day,scope,owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE quota_policy (
    effective_day DATE PRIMARY KEY,
    user_limit INT UNSIGNED NOT NULL,
    global_limit INT UNSIGNED NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE recipe_result (
    id BINARY(16) PRIMARY KEY,
    user_id BINARY(16) NOT NULL,
    flow_id BINARY(16) NOT NULL,
    operation_id BINARY(16) NOT NULL UNIQUE,
    base_version INT UNSIGNED NOT NULL,
    state VARCHAR(16) NOT NULL,
    final_items JSON NOT NULL,
    recipe JSON NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    KEY result_flow (flow_id,state),
    KEY result_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE saved_recipe (
    user_id BINARY(16) NOT NULL,
    result_id BINARY(16) NOT NULL,
    final_items JSON NOT NULL,
    recipe JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id,result_id),
    KEY saved_user_created (user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE quota_correction (
    correction_id BINARY(16) PRIMARY KEY,
    attempt_id BINARY(16) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    old_state VARCHAR(16) NOT NULL,
    new_state VARCHAR(16) NOT NULL,
    old_day DATE NOT NULL,
    new_day DATE NOT NULL,
    evidence_ref VARCHAR(64) NOT NULL,
    evidence_type VARCHAR(32) NOT NULL,
    evidence_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY correction_attempt (attempt_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
