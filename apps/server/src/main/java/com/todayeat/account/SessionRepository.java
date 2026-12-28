package com.todayeat.account;

import com.todayeat.common.BinaryValues;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SessionRepository {
    private final JdbcTemplate jdbc;

    SessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void insert(byte[] hash, UUID userId, Instant expiresAt) {
        jdbc.update("INSERT INTO session_token(token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                hash, BinaryValues.uuid(userId), LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
    }

    Optional<UUID> findActive(byte[] hash, Instant now) {
        return jdbc.query("""
                SELECT s.user_id FROM session_token s JOIN account a ON a.id = s.user_id
                WHERE s.token_hash = ? AND s.revoked_at IS NULL AND s.expires_at > ?
                """, (row, index) -> BinaryValues.uuid(row.getBytes("user_id")),
                hash, LocalDateTime.ofInstant(now, ZoneOffset.UTC)).stream().findFirst();
    }
}
