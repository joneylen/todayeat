package com.todayeat.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class ModelQuotaEnforcementTest {
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID USER = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @TempDir Path temp;

    @Test
    void disabledEnforcementLetsFullUserAndGlobalBucketsThroughAndStillRecordsUsage() {
        var jdbc = new RecordingJdbc(1, 1, 1, 1);
        var quota = quota(jdbc, mock(LocalUserQuotaOverride.class), false);
        var permit = quota.reserve(USER, UUID.randomUUID(), UUID.randomUUID(), 1, "hy4-flash", NOW.plusSeconds(30));
        assertThat(permit.blockedScope()).isNull();
        assertThat(permit.inactive()).isFalse();
        assertThat(jdbc.updates).anyMatch(call -> call.sql.contains("INSERT INTO model_attempt"));
        assertThat(jdbc.updates).anyMatch(call -> call.sql.contains("state='RESERVED'"));
        assertThat(jdbc.updates).noneMatch(call -> call.sql.contains("state='BLOCKED'"));
        assertThat(jdbc.updates.stream().filter(call -> call.sql.contains("UPDATE quota_bucket")).count()).isEqualTo(2);
        assertThat(jdbc.updates.stream().filter(call -> call.sql.contains("UPDATE quota_bucket"))
                .allMatch(call -> Arrays.equals(new Object[]{1, 0}, Arrays.copyOfRange(call.args, 0, 2)))).isTrue();
    }

    @Test
    void enabledEnforcementStillBlocksFullPersonalQuota() {
        var jdbc = new RecordingJdbc(1, 1, 1, 1);
        var override = mock(LocalUserQuotaOverride.class);
        when(override.bypassesPersonalLimit(USER, DAY)).thenReturn(false);
        var quota = quota(jdbc, override, true);
        var permit = quota.reserve(USER, UUID.randomUUID(), UUID.randomUUID(), 1, "hy4-flash", NOW.plusSeconds(30));
        assertThat(permit.blockedScope()).isEqualTo("USER");
        assertThat(jdbc.updates).anyMatch(call -> call.sql.contains("INSERT INTO model_attempt"));
        assertThat(jdbc.updates).anyMatch(call -> call.sql.contains("state='BLOCKED'")
                && Arrays.equals(new Object[]{"USER"}, Arrays.copyOfRange(call.args, 0, 1)));
        assertThat(jdbc.updates).noneMatch(call -> call.sql.contains("UPDATE quota_bucket"));
    }

    @Test
    void enabledEnforcementStillBlocksFullGlobalQuota() {
        var jdbc = new RecordingJdbc(5, 0, 1, 1);
        var override = mock(LocalUserQuotaOverride.class);
        when(override.bypassesPersonalLimit(USER, DAY)).thenReturn(false);
        var quota = quota(jdbc, override, true);
        var permit = quota.reserve(USER, UUID.randomUUID(), UUID.randomUUID(), 1, "hy4-flash", NOW.plusSeconds(30));
        assertThat(permit.blockedScope()).isEqualTo("GLOBAL");
        assertThat(jdbc.updates).anyMatch(call -> call.sql.contains("state='BLOCKED'")
                && Arrays.equals(new Object[]{"GLOBAL"}, Arrays.copyOfRange(call.args, 0, 1)));
    }

    @Test
    void enabledEnforcementStillHonoursExistingDailyPersonalOverrideWhenGlobalHasCapacity() throws Exception {
        Path allowlist = temp.resolve("allowlist.txt");
        Files.writeString(allowlist, USER + "\n");
        Path overrideFile = temp.resolve("quota-override.txt");
        Files.writeString(overrideFile, """
                enabled=true
                day=%s
                account=%s
                mode=unlimited
                """.formatted(DAY, USER));
        var override = new LocalUserQuotaOverride(overrideFile.toString(), true, allowlist.toString());
        var jdbc = new RecordingJdbc(1, 1, 5, 0);
        var quota = quota(jdbc, override, true);
        var permit = quota.reserve(USER, UUID.randomUUID(), UUID.randomUUID(), 1, "hy4-flash", NOW.plusSeconds(30));
        assertThat(permit.blockedScope()).isNull();
        assertThat(jdbc.updates).anyMatch(call -> call.sql.contains("state='RESERVED'"));
        assertThat(jdbc.updates).noneMatch(call -> call.sql.contains("state='BLOCKED'"));
    }

    private static ModelQuota quota(JdbcTemplate jdbc, LocalUserQuotaOverride override, boolean enabled) {
        PlatformTransactionManager manager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {}

            @Override
            public void rollback(TransactionStatus status) {}
        };
        return new ModelQuota(jdbc, new TransactionTemplate(manager), Clock.fixed(NOW, ZoneOffset.UTC), JSON,
                override, 0, 0, enabled);
    }

    private record Call(String sql, Object[] args) {}

    private static final class RecordingJdbc extends JdbcTemplate {
        private final int userLimit;
        private final int userSent;
        private final int globalLimit;
        private final int globalSent;
        final List<Call> updates = new ArrayList<>();

        RecordingJdbc(int userLimit, int userSent, int globalLimit, int globalSent) {
            this.userLimit = userLimit;
            this.userSent = userSent;
            this.globalLimit = globalLimit;
            this.globalSent = globalSent;
        }

        @Override
        public int update(String sql, Object... args) {
            updates.add(new Call(sql, args));
            return 1;
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            return requiredType.cast("RUNNING");
        }

        @Override
        public <T> T queryForObject(String sql, RowMapper<T> rowMapper, Object... args) {
            try {
                boolean user = "USER".equals(args[1]);
                int[] values = user ? new int[]{userLimit, 0, userSent} : new int[]{globalLimit, 0, globalSent};
                return rowMapper.mapRow(resultSet(values), 0);
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            try {
                int[] limits = new int[]{Math.max(userLimit, 1), Math.max(globalLimit, 1)};
                return List.of(rowMapper.mapRow(resultSet(limits), 0));
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            return List.of();
        }

        private static ResultSet resultSet(int... values) throws SQLException {
            ResultSet result = mock(ResultSet.class);
            for (int index = 0; index < values.length; index++) {
                when(result.getInt(index + 1)).thenReturn(values[index]);
            }
            return result;
        }
    }
}
