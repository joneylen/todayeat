package com.todayeat.account;

import com.todayeat.common.BinaryValues;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class AccountRepository {
    private final JdbcTemplate jdbc;

    AccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Identity(UUID id, long version) {}

    List<Identity> find(String appId, long version, byte[] lookup) {
        return jdbc.query("""
                SELECT id, lookup_key_version FROM account
                WHERE app_id = ? AND lookup_key_version = ? AND openid_lookup = ?
                """, (row, index) -> new Identity(BinaryValues.uuid(row.getBytes("id")),
                row.getLong("lookup_key_version")), appId, version, lookup);
    }

    void insert(UUID id, String appId, long version, byte[] lookup) {
        jdbc.update("INSERT INTO account(id, app_id, lookup_key_version, openid_lookup) VALUES (?, ?, ?, ?)",
                BinaryValues.uuid(id), appId, version, lookup);
    }

    void rotate(Identity existing, long version, byte[] lookup) {
        jdbc.update("""
                UPDATE account SET lookup_key_version = ?, openid_lookup = ?
                WHERE id = ? AND lookup_key_version = ?
                """, version, lookup, BinaryValues.uuid(existing.id()), existing.version());
    }
}
