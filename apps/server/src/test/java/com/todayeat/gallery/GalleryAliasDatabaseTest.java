package com.todayeat.gallery;

import static org.junit.jupiter.api.Assertions.*;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.common.ApiResponses;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

@EnabledIfEnvironmentVariable(named = "TODAYEAT_TEST_GALLERY_EXISTING", matches = "true")
class GalleryAliasDatabaseTest {
    @Test
    void aliasesRespectKindsConflictsPublicationAndOperatorAuthorization() throws Exception {
        String operator = UUID.randomUUID().toString();
        String operatorKey = "gallery-operator-test-key-min-length";
        String cloudKey = "gallery-development-test-signing-key";
        String prefix = "cloud://fixture.gallery/todayeat-gallery/";
        try (var connection = DriverManager.getConnection(System.getenv("TODAYEAT_DB_URL"),
                System.getenv("TODAYEAT_DB_USER"), System.getenv("TODAYEAT_DB_PASSWORD"))) {
            connection.setAutoCommit(false);
            try {
                var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                var repository = new GalleryRepository(jdbc);
                var api = new GalleryController(repository, operator, operatorKey, cloudKey, prefix);
                var authorized = new MockHttpServletRequest();
                authorized.setAttribute(ApiResponses.ACCOUNT_ID, UUID.fromString(operator));
                authorized.addHeader("X-Gallery-Operator-Key", operatorKey);
                var ordinary = new MockHttpServletRequest();
                ordinary.setAttribute(ApiResponses.ACCOUNT_ID, UUID.randomUUID());
                ordinary.addHeader("X-Gallery-Operator-Key", operatorKey);
                var noKey = new MockHttpServletRequest();
                noKey.setAttribute(ApiResponses.ACCOUNT_ID, UUID.fromString(operator));

                String suffix = UUID.randomUUID().toString().substring(0, 8);
                String ingredientA = "测试食材甲" + suffix;
                String ingredientB = "测试食材乙" + suffix;
                String queued = "测试待审" + suffix;
                String recipe = "测试菜谱" + suffix;
                UUID batch = UUID.randomUUID();
                var items = new GalleryController.Batch(List.of(
                        new GalleryController.Item("INGREDIENT", ingredientA),
                        new GalleryController.Item("INGREDIENT", ingredientB),
                        new GalleryController.Item("INGREDIENT", queued),
                        new GalleryController.Item("RECIPE", recipe)));
                data(api.submit(batch, items, authorized));
                var jobs = repository.status(batch.toString());
                var ingredientAJob = job(jobs, "INGREDIENT", ingredientA);
                var ingredientBJob = job(jobs, "INGREDIENT", ingredientB);
                var queuedJob = job(jobs, "INGREDIENT", queued);
                var recipeJob = job(jobs, "RECIPE", recipe);
                String ingredientAFile = publish(api, ingredientAJob.key(), prefix, cloudKey, authorized);
                String ingredientBFile = publish(api, ingredientBJob.key(), prefix, cloudKey, authorized);
                String recipeFile = publish(api, recipeJob.key(), prefix, cloudKey, authorized);

                int imageRows = count(jdbc, "SELECT COUNT(*) FROM gallery_image");
                int batchRows = count(jdbc, "SELECT COUNT(*) FROM gallery_batch");
                int batchItemRows = count(jdbc, "SELECT COUNT(*) FROM gallery_batch_item");

                // Ordinary sessions cannot read or write alias lists, even with the operator key header.
                assertError(ApiError.INTERNAL_ACCESS_DENIED,
                        () -> api.setAliases(ingredientAJob.key(), new GalleryController.AliasNames(List.of("别名")), ordinary));
                assertError(ApiError.INTERNAL_ACCESS_DENIED,
                        () -> api.aliases(ingredientAJob.key(), ordinary));
                assertError(ApiError.INTERNAL_ACCESS_DENIED,
                        () -> api.setAliases(ingredientAJob.key(), new GalleryController.AliasNames(List.of("别名")), noKey));
                assertError(ApiError.INTERNAL_ACCESS_DENIED, () -> api.aliases(ingredientAJob.key(), noKey));

                String unknownKey = "0".repeat(64);
                assertError(ApiError.RESOURCE_UNAVAILABLE,
                        () -> api.setAliases(unknownKey, new GalleryController.AliasNames(List.of("别名")), authorized));
                assertEquals(imageRows, count(jdbc, "SELECT COUNT(*) FROM gallery_image"));

                // Primary name hit before any alias exists.
                assertEquals(List.of(new GalleryController.Hit(ingredientA, ingredientAFile)),
                        lookup(api, ordinary, "INGREDIENT", ingredientA));

                String aliasA = "常用名甲" + suffix;
                String aliasB = "常用名乙" + suffix;
                String sharedAlias = "共用名" + suffix;
                GalleryController.ImageNames first = data(api.setAliases(ingredientAJob.key(),
                        new GalleryController.AliasNames(List.of(aliasA, aliasB)), authorized));
                assertEquals(ingredientAJob.key(), first.key());
                assertEquals("INGREDIENT", first.kind());
                assertEquals(ingredientA, first.name());
                assertTrue(first.aliases().containsAll(List.of(aliasA, aliasB)));
                assertEquals(2, first.aliases().size());

                // Repeating the same names, duplicates and own primary is idempotent and leaves row count stable.
                GalleryController.ImageNames repeated = data(api.setAliases(ingredientAJob.key(),
                        new GalleryController.AliasNames(List.of(aliasB, aliasA, aliasA, ingredientA)), authorized));
                assertEquals(first.aliases(), repeated.aliases());
                assertEquals(2, count(jdbc, "SELECT COUNT(*) FROM gallery_image_name WHERE image_key = '"
                        + ingredientAJob.key() + "'"));

                // Multiple aliases hit the same image; a combined list returns primary and aliases with one file ID.
                assertEquals(List.of(
                                new GalleryController.Hit(aliasA, ingredientAFile),
                                new GalleryController.Hit(aliasB, ingredientAFile)),
                        lookup(api, ordinary, "INGREDIENT", aliasA, aliasB));
                assertEquals(List.of(
                                new GalleryController.Hit(ingredientA, ingredientAFile),
                                new GalleryController.Hit(aliasA, ingredientAFile)),
                        lookup(api, ordinary, "INGREDIENT", ingredientA, aliasA));

                // NFC normalization is applied on write and read.
                GalleryController.ImageNames nfc = data(api.setAliases(ingredientBJob.key(),
                        new GalleryController.AliasNames(List.of("Cafe\u0301")), authorized));
                assertEquals(List.of("Caf\u00e9"), nfc.aliases());
                GalleryController.ImageNames nfcRead = data(api.aliases(ingredientBJob.key(), authorized));
                assertEquals(List.of("Caf\u00e9"), nfcRead.aliases());
                assertEquals(List.of(new GalleryController.Hit("Cafe\u0301", ingredientBFile)),
                        lookup(api, ordinary, "INGREDIENT", "Cafe\u0301"));

                // Conflicts against another image's primary or alias are rejected without changing saved aliases.
                assertError(ApiError.FLOW_CONFLICT, () -> api.setAliases(ingredientBJob.key(),
                        new GalleryController.AliasNames(List.of(ingredientA)), authorized));
                assertError(ApiError.FLOW_CONFLICT, () -> api.setAliases(ingredientBJob.key(),
                        new GalleryController.AliasNames(List.of(aliasA)), authorized));
                assertEquals(List.of("Caf\u00e9"), ((GalleryController.ImageNames) data(api.aliases(ingredientBJob.key(), authorized))).aliases());

                // Same alias name may exist once per kind; lookups stay isolated by kind.
                String recipeAlias = "菜谱别名" + suffix;
                data(api.setAliases(ingredientAJob.key(),
                        new GalleryController.AliasNames(List.of(aliasA, aliasB, sharedAlias)), authorized));
                data(api.setAliases(recipeJob.key(),
                        new GalleryController.AliasNames(List.of(sharedAlias, recipeAlias)), authorized));
                assertEquals(List.of(new GalleryController.Hit(sharedAlias, ingredientAFile)),
                        lookup(api, ordinary, "INGREDIENT", sharedAlias));
                assertEquals(List.of(new GalleryController.Hit(sharedAlias, recipeFile)),
                        lookup(api, ordinary, "RECIPE", sharedAlias));
                assertEquals(List.of(new GalleryController.Hit(recipeAlias, recipeFile)),
                        lookup(api, ordinary, "RECIPE", recipeAlias));
                assertEquals(List.of(), lookup(api, ordinary, "INGREDIENT", recipeAlias));
                assertEquals(List.of(), lookup(api, ordinary, "RECIPE", aliasA));

                // Aliases may be attached to an existing non-published image, but it never becomes a lookup hit
                // and attaching names neither creates tasks nor changes its queued state.
                String queuedAlias = "待审别名" + suffix;
                data(api.setAliases(queuedJob.key(),
                        new GalleryController.AliasNames(List.of(queuedAlias)), authorized));
                assertEquals("QUEUED", repository.find(queuedJob.key()).state());
                assertEquals(List.of(), lookup(api, ordinary, "INGREDIENT", queued, queuedAlias));
                assertEquals(imageRows, count(jdbc, "SELECT COUNT(*) FROM gallery_image"));
                assertEquals(batchRows, count(jdbc, "SELECT COUNT(*) FROM gallery_batch"));
                assertEquals(batchItemRows, count(jdbc, "SELECT COUNT(*) FROM gallery_batch_item"));

                // Existing dictionary canonicalization still runs before gallery matching: 生抽/老抽 -> 酱油.
                var soy = lookup(api, ordinary, "INGREDIENT", "酱油", "生抽", "老抽");
                assertEquals(3, soy.size());
                assertTrue(soy.stream().allMatch(hit -> hit.fileId().equals(soy.getFirst().fileId())));
                assertEquals("酱油", repository.findPublished("INGREDIENT", "生抽").name());

                // Unknown names are omitted rather than returned empty.
                assertEquals(List.of(), lookup(api, ordinary, "INGREDIENT", ingredientA + "未收录"));
                assertEquals(List.of(), lookup(api, ordinary, "RECIPE", "香葱煎蛋" + suffix));

                // Setup failure guard: lookup remains read-only and leaves stored timestamps untouched.
                String updatedBefore = jdbc.queryForObject(
                        "SELECT MAX(updated_at) FROM gallery_image", String.class);
                lookup(api, ordinary, "INGREDIENT", ingredientA, aliasA);
                lookup(api, ordinary, "RECIPE", recipe, sharedAlias);
                String updatedAfter = jdbc.queryForObject(
                        "SELECT MAX(updated_at) FROM gallery_image", String.class);
                assertEquals(updatedBefore, updatedAfter);
            } finally {
                connection.rollback();
            }
        }
    }

    private static String publish(GalleryController api, String key, String prefix, String cloudKey,
                                  MockHttpServletRequest authorized) throws Exception {
        api.job(key, "ticket", null, authorized);
        String fileId = prefix + key + ".jpg";
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(cloudKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(mac.doFinal(("receipt\n" + key + "\n" + fileId
                + "\nmock-trace\n7").getBytes(StandardCharsets.UTF_8)));
        api.job(key, "receipt", new GalleryController.Receipt(fileId, "mock-trace", 7, signature), authorized);
        api.job(key, "approve", null, authorized);
        return fileId;
    }

    private static GalleryRepository.Job job(List<GalleryRepository.Job> jobs, String kind, String name) {
        return jobs.stream().filter(job -> job.kind().equals(kind) && job.name().equals(name)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<GalleryController.Hit> lookup(GalleryController api, MockHttpServletRequest request,
                                                      String kind, String... names) {
        var body = (java.util.Map<String, List<GalleryController.Hit>>) data(
                api.lookup(new GalleryController.Lookup(kind, List.of(names)), request));
        return body.get("items");
    }

    private static void assertError(ApiError expected, Runnable call) {
        assertEquals(expected, assertThrows(ApiException.class, call::run).error());
    }

    private static int count(JdbcTemplate jdbc, String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T data(Object result) {
        return (T) ((ApiResponses.Success<?>) ((ResponseEntity<?>) result).getBody()).data();
    }
}
