CREATE TABLE ingredient (
    id BINARY(16) NOT NULL PRIMARY KEY,
    canonical VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    seed_version VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    source VARCHAR(160) NOT NULL,
    license_note VARCHAR(160) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY ingredient_name (canonical)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE ingredient_alias (
    match_name VARCHAR(64) COLLATE utf8mb4_bin NOT NULL PRIMARY KEY,
    ingredient_id BINARY(16) NOT NULL,
    seed_version VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY alias_ingredient (ingredient_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE seasoning (
    ingredient_id BINARY(16) NOT NULL PRIMARY KEY,
    seed_version VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
