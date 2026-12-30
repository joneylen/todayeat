CREATE TABLE model_task (
    id BINARY(16) PRIMARY KEY,
    operation_id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    flow_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    seq TINYINT UNSIGNED NOT NULL,
    kind VARCHAR(16) NOT NULL,
    model VARCHAR(64) NOT NULL,
    input_digest BINARY(32) NOT NULL,
    state VARCHAR(16) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    result_digest BINARY(32),
    created_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3),
    UNIQUE KEY task_operation_seq (operation_id,seq),
    KEY task_flow (flow_id,state),
    KEY task_expiry (expires_at,state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
