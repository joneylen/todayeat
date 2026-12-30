package com.todayeat.gallery;

import static org.junit.jupiter.api.Assertions.*;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.common.ApiResponses;
import com.todayeat.common.BinaryValues;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

@EnabledIfEnvironmentVariable(named = "TODAYEAT_TEST_GALLERY_EXISTING", matches = "true")
class GalleryExistingDatabaseTest {
    @Test
    void existingDatabaseLookupReviewAndIdempotency() throws Exception {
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

                UUID batch = UUID.randomUUID();
                String fixture = "酸辣土豆丝测" + batch.toString().substring(0, 8);
                var items = new GalleryController.Batch(List.of(new GalleryController.Item("INGREDIENT", "生抽"),
                        new GalleryController.Item("INGREDIENT", fixture),
                        new GalleryController.Item("RECIPE", fixture)));
                assertEquals(ApiError.INTERNAL_ACCESS_DENIED,
                        assertThrows(ApiException.class, () -> api.submit(batch, items, ordinary)).error());
                assertEquals(ApiError.INTERNAL_ACCESS_DENIED,
                        assertThrows(ApiException.class, () -> api.status(batch, ordinary)).error());
                assertEquals(ApiError.RESOURCE_UNAVAILABLE,
                        assertThrows(ApiException.class, () -> api.status(batch, authorized)).error());

                int rowsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM gallery_image", Integer.class);
                var first = data(api.submit(batch, items, authorized));
                assertEquals(first, data(api.submit(batch, items, authorized)));
                assertEquals(ApiError.FLOW_CONFLICT, assertThrows(ApiException.class, () ->
                        api.submit(batch, new GalleryController.Batch(List.of(new GalleryController.Item("RECIPE",
                                fixture + "改"))), authorized)).error());
                var jobs = repository.status(batch.toString());
                assertEquals(3, jobs.size());
                assertTrue(jobs.stream().anyMatch(job -> job.kind().equals("INGREDIENT") && job.name().equals("酱油")));
                var recipe = jobs.stream().filter(job -> "RECIPE".equals(job.kind())).findFirst().orElseThrow();

                assertEquals(List.of(), data(api.lookup(new GalleryController.Lookup("RECIPE", List.of(fixture)), ordinary)).get("items"));
                assertEquals(ApiError.INTERNAL_ACCESS_DENIED,
                        assertThrows(ApiException.class, () -> api.job(recipe.key(), "ticket", null, ordinary)).error());
                api.job(recipe.key(), "ticket", null, authorized);
                assertEquals("DISPATCHED", repository.find(recipe.key()).state());
                String fileId = prefix + recipe.key() + "-r1.jpg";
                var mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(cloudKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                String signature = HexFormat.of().formatHex(mac.doFinal(("receipt\n" + recipe.key() + "\n" + fileId
                        + "\nmock-trace\n7").getBytes(StandardCharsets.UTF_8)));
                var receipt = new GalleryController.Receipt(fileId, "mock-trace", 7, signature);
                api.job(recipe.key(), "receipt", receipt, authorized);
                assertEquals(List.of(), data(api.lookup(new GalleryController.Lookup("RECIPE", List.of(fixture)), ordinary)).get("items"));
                api.job(recipe.key(), "approve", null, authorized);
                api.job(recipe.key(), "receipt", receipt, authorized);
                String spaced = " " + fixture + " ";
                var exact = new GalleryController.Lookup("RECIPE", List.of(spaced, fixture + "改"));
                assertEquals(List.of(new GalleryController.Hit(spaced, fileId)), data(api.lookup(exact, ordinary)).get("items"));
                assertEquals(List.of(new GalleryController.Hit(spaced, fileId)), data(api.lookup(exact, ordinary)).get("items"));
                assertEquals(List.of(), data(api.lookup(new GalleryController.Lookup("INGREDIENT", List.of(fixture)), ordinary)).get("items"));
                api.submit(UUID.randomUUID(), items, authorized);
                assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM gallery_image", Integer.class) <= rowsBefore + 3);
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void onlyDeliveredRecipeCanStartAutomaticGalleryAndValidReceiptPublishesOnce() throws Exception {
        String secret = "gallery-development-test-signing-key";
        String prefix = "cloud://fixture.gallery/todayeat-gallery/";
        UUID account = UUID.randomUUID();
        UUID result = UUID.randomUUID();
        String name = "自动补图测试" + result.toString().substring(0, 8);
        try (var connection = DriverManager.getConnection(System.getenv("TODAYEAT_DB_URL"),
                System.getenv("TODAYEAT_DB_USER"), System.getenv("TODAYEAT_DB_PASSWORD"))) {
            connection.setAutoCommit(false);
            try {
                var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                var gallery = new GalleryRepository(jdbc);
                var controller = new GalleryController(gallery, "", "", secret, prefix);
                jdbc.update("""
                        INSERT INTO recipe_result (id,user_id,flow_id,operation_id,base_version,state,final_items,recipe,expires_at)
                        VALUES (?, ?, ?, ?, 0, 'CURRENT', JSON_ARRAY(), JSON_OBJECT('dishes', JSON_ARRAY(JSON_OBJECT('name', ?))),
                            UTC_TIMESTAMP(3) + INTERVAL 5 MINUTE)
                        """, BinaryValues.uuid(result), BinaryValues.uuid(account), BinaryValues.uuid(UUID.randomUUID()),
                        BinaryValues.uuid(UUID.randomUUID()), name);
                var owner = new MockHttpServletRequest();
                owner.setAttribute(ApiResponses.ACCOUNT_ID, account);
                var stranger = new MockHttpServletRequest();
                stranger.setAttribute(ApiResponses.ACCOUNT_ID, UUID.randomUUID());
                var lookup = new GalleryController.Lookup("RECIPE", List.of(name, "未在本菜单的菜"), result, null);
                assertFalse(data(controller.lookup(lookup, stranger)).containsKey("tasks"));
                var issued = (List<?>) data(controller.lookup(lookup, owner)).get("tasks");
                assertEquals(1, issued.size());
                var task = assertInstanceOf(GalleryController.Ticket.class, issued.getFirst());
                assertEquals(name, task.name());
                assertNull(gallery.find(task.key()));
                String fileId = prefix + task.key() + "-auto.jpg";
                var mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                var forged = new GalleryController.Receipt(fileId, "commons:123", 7, "bogus");
                var forgery = new GalleryController.Lookup("RECIPE", List.of(name), null,
                        List.of(new GalleryController.AutoReceipt(name, forged)));
                assertEquals(ApiError.INVALID_INPUT, assertThrows(ApiException.class,
                        () -> controller.lookup(forgery, owner)).error());
                String signed = HexFormat.of().formatHex(mac.doFinal(("auto-receipt\n" + task.key() + "\n" + fileId
                        + "\ncommons:123\n7").getBytes(StandardCharsets.UTF_8)));
                var receipt = new GalleryController.Receipt(fileId, "commons:123", 7, signed);
                var publish = new GalleryController.Lookup("RECIPE", List.of(name), null,
                        List.of(new GalleryController.AutoReceipt(name, receipt)));
                var hit = List.of(new GalleryController.Hit(name, fileId));
                assertEquals(hit, data(controller.lookup(publish, owner)).get("items"));
                assertEquals(hit, data(controller.lookup(publish, owner)).get("items"));
                assertEquals("commons:123", gallery.find(task.key()).requestId());
                assertEquals(Map.of("items", hit), data(controller.lookup(lookup, owner)));
            } finally {
                connection.rollback();
            }
        }
    }

    private static Map<?, ?> data(Object result) {
        return (Map<?, ?>) ((ApiResponses.Success<?>) ((ResponseEntity<?>) result).getBody()).data();
    }
}
