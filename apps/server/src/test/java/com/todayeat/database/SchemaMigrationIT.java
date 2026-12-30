package com.todayeat.database;

import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaMigrationIT {
    @BeforeEach
    void cleanFixtures() throws Exception {
        try (var db = TestDatabase.connect(); var statement = db.createStatement()) {
            statement.execute("""
                    DROP TABLE IF EXISTS model_task, quota_correction, saved_recipe, recipe_result, quota_bucket, quota_policy,
                    model_attempt, model_operation, metric_event, image_object, flow,
                    gallery_image_name, seasoning, ingredient_alias, ingredient, session_token, account, schema_version
                    """);
        }
    }

    @Test
    void initializesEmptyDatabaseAndSkipsAppliedScripts() throws Exception {
        try (var db = TestDatabase.connect()) {
            SchemaMigration.apply(db);
            assertThat(count(db, "SELECT COUNT(*) FROM schema_version WHERE state='APPLIED'")).isEqualTo(8);
            execute(db, "UPDATE schema_version SET applied_at = '2001-01-01 00:00:00'");
            SchemaMigration.apply(db);
            assertThat(count(db, "SELECT COUNT(*) FROM schema_version WHERE applied_at = '2001-01-01'")).isEqualTo(8);
        }
    }

    @Test
    void upgradesSessionSchemaAndPreservesExistingData() throws Exception {
        try (var db = TestDatabase.connect()) {
            SchemaMigration.applyThrough(db, "001-session");
            execute(db, "INSERT INTO account (id, app_id, openid_lookup, lookup_key_version) VALUES "
                    + "(UUID_TO_BIN(UUID()), 'fixture', UNHEX(SHA2('fixture', 256)), 1)");
            SchemaMigration.apply(db);
            assertThat(count(db, "SELECT COUNT(*) FROM account")).isEqualTo(1);
            assertThat(count(db, "SELECT COUNT(*) FROM ingredient")).isZero();
        }
    }

    @Test
    void recoversVerifiedPartialDdlAndRefusesUnexpectedStructure() throws Exception {
        try (var db = TestDatabase.connect()) {
            SchemaMigration.applyThrough(db, "001-session");
            execute(db, "UPDATE schema_version SET state='STARTED', applied_at=NULL WHERE version='001-session'");
            execute(db, "DROP TABLE session_token");
            execute(db, "ALTER TABLE account DROP INDEX account_identity");
            assertThatThrownBy(() -> SchemaMigration.apply(db))
                    .isInstanceOf(SchemaMigration.StructureException.class)
                    .hasMessageContaining("account");
            assertThat(count(db, "SELECT COUNT(*) FROM schema_version WHERE state='STARTED'")).isEqualTo(1);
            assertThat(count(db, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() "
                    + "AND table_name='session_token'")).isZero();
            execute(db, "ALTER TABLE account ADD UNIQUE KEY account_identity(app_id, lookup_key_version, openid_lookup)");
            SchemaMigration.apply(db);
            assertThat(count(db, "SELECT COUNT(*) FROM schema_version WHERE state='APPLIED'")).isEqualTo(8);
            assertThat(count(db, "SELECT COUNT(*) FROM session_token")).isZero();
        }
    }

    @Test
    void stopsOnChangedStoredChecksum() throws Exception {
        try (var db = TestDatabase.connect()) {
            SchemaMigration.applyThrough(db, "001-session");
            execute(db, "UPDATE schema_version SET checksum = UNHEX(SHA2('different', 256)) "
                    + "WHERE version = '001-session'");
            assertThatThrownBy(() -> SchemaMigration.apply(db))
                    .isInstanceOf(SchemaMigration.StructureException.class)
                    .hasMessageContaining("checksum");
        }
    }

    @Test
    void importsVersionTwiceAndRollsBackOnConflictingAlias() throws Exception {
        try (var db = TestDatabase.connect()) {
            SchemaMigration.apply(db);
            execute(db, "INSERT INTO ingredient_alias VALUES ('老抽', UUID_TO_BIN(UUID()), 'conflict-fixture', DEFAULT)");
            assertThatThrownBy(() -> IngredientSeed.apply(db, "CI 编制人", "仅用于自动化验收的合成元数据"))
                    .isInstanceOf(SQLException.class);
            assertThat(count(db, "SELECT COUNT(*) FROM ingredient")).isZero();
            assertThat(count(db, "SELECT COUNT(*) FROM seasoning")).isZero();
            assertThat(count(db, "SELECT COUNT(*) FROM ingredient_alias")).isEqualTo(1);
            execute(db, "DELETE FROM ingredient_alias WHERE seed_version='conflict-fixture'");
            IngredientSeed.apply(db, "CI 编制人", "仅用于自动化验收的合成元数据");
            IngredientSeed.apply(db, "CI 编制人", "仅用于自动化验收的合成元数据");
            assertThat(count(db, "SELECT COUNT(*) FROM ingredient")).isEqualTo(11);
            assertThat(count(db, "SELECT COUNT(*) FROM seasoning")).isEqualTo(11);
            assertThat(count(db, "SELECT COUNT(*) FROM ingredient_alias")).isEqualTo(13);
            assertThat(count(db, """
                    SELECT COUNT(*) FROM ingredient_alias a JOIN ingredient i ON a.ingredient_id = i.id
                    WHERE a.match_name IN ('生抽', '老抽') AND i.canonical = '酱油'
                    """)).isEqualTo(2);
        }
    }

    private int count(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement(); var row = statement.executeQuery(sql)) {
            row.next();
            return row.getInt(1);
        }
    }

    private void execute(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.execute(sql);
        }
    }
}
