package com.todayeat.recipe;

import static com.todayeat.common.BinaryValues.uuid;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfEnvironmentVariable(named = "TODAYEAT_TEST_MENU_EXISTING", matches = "true")
class MenuExistingDatabaseTest {
    @Test
    void candidateDeliveryReplacementRefreshAndSavedDishesUseTheExistingSchema() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("TODAYEAT_DB_URL"),
                System.getenv("TODAYEAT_DB_USER"), System.getenv("TODAYEAT_DB_PASSWORD"))) {
            assertEquals("todayeat", connection.getCatalog());
            var source = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(source);
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
            transaction.executeWithoutResult(status -> {
                status.setRollbackOnly();
                exerciseMenu(jdbc, transaction);
            });
        }
    }

    private void exerciseMenu(JdbcTemplate jdbc, TransactionTemplate transaction) {
        var json = JsonMapper.builder().build();
        var now = Instant.now();
        var user = UUID.randomUUID();
        var flow = UUID.randomUUID();
        var recognition = UUID.randomUUID();
        var items = List.of("鸡蛋");
        var repository = new CookingRepository(jdbc, json);
        var task = mock(ModelTaskService.class);
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(now);
        var beans = new StaticListableBeanFactory(Map.of("task", task));
        var cooking = new CookingService(repository, null, beans.getBeanProvider(ModelTaskService.class),
                null, transaction, clock, json, 1500);
        var controller = new CookingController(cooking);
        var request = new MockHttpServletRequest();
        when(task.issue(any(), isNull(), anyList())).thenAnswer(call -> {
            CookingRepository.Operation operation = call.getArgument(0);
            return Map.of("operationId", operation.id(), "context", operation.payload());
        });
        jdbc.update("INSERT INTO flow(id,user_id,state,updated_at) VALUES(?,?,'UPLOADED',?)",
                uuid(flow), uuid(user), Timestamp.from(now));
        repository.insert(recognition, repository.flow(user, flow, true), "RECOGNIZE", UUID.randomUUID(),
                new byte[32], null, null, null, now, now.plusSeconds(30), null);
        repository.completeRecognition(repository.operation(recognition), items, now, 9529);

        var generate = new CookingService.Call(user, flow, UUID.randomUUID(), "GENERATE", recognition, null, 0,
                null, items, 1, null, null);
        UUID firstOp = (UUID) cooking.call(generate).get("operationId");
        var admitted = repository.operation(firstOp);
        assertEquals(admitted.received().plusMillis(53500), admitted.deadline());
        when(clock.instant()).thenReturn(now.plusSeconds(35));
        var firstMenu = json.readTree("""
                {"diners":1,"minDishes":2,"maxDishes":3,"dishes":[
                   {"dishId":"d1","name":"水煮蛋"},{"dishId":"d2","name":"蒸蛋"},{"dishId":"d3","name":"煎蛋"}]}
                """);
        when(task.accept(any(), any())).thenReturn(new CookingModel.Outcome(null, firstMenu, null, null, null));
        UUID first = (UUID) cooking.completeModelResult(user, flow, firstOp, json.createObjectNode()).get("resultId");
        cooking.decision(user, flow, firstOp, true, first, 0);
        cooking.save(user, first, "d2");
        cooking.save(user, first, null);
        cooking.save(user, first, "d1");
        cooking.save(user, first, "d2");
        assertEquals(List.of("水煮蛋", "蒸蛋"), jdbc.queryForList("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(recipe,'$.name')) FROM saved_recipe WHERE user_id=?
                """, String.class, uuid(user)).stream().sorted().toList());

        var refresh = new CookingService.Call(user, flow, UUID.randomUUID(), "REPLACE", null, null, 1,
                first, null, null, null, "MENU");
        var replace = new CookingService.Call(user, flow, UUID.randomUUID(), "REPLACE", null, null, 1,
                first, null, null, "d2", null);
        var refreshBody = json.createObjectNode().put("resultId", first.toString()).put("version", 1).put("scope", "MENU");
        assertEquals(ApiError.INVALID_INPUT, assertThrows(ApiException.class, () -> controller.replace(user,
                flow.toString(), refresh.key().toString(), refreshBody.deepCopy().put("dishId", "d2"), request)).error());
        var refreshReply = json.valueToTree(controller.replace(user, flow.toString(), refresh.key().toString(),
                refreshBody, request).data());
        UUID abandoned = UUID.fromString(refreshReply.path("operationId").asText());
        assertEquals(ApiError.FLOW_CONFLICT, assertThrows(ApiException.class, () -> cooking.call(replace)).error());
        assertEquals("CANCELLED", cooking.decision(user, flow, abandoned, false, null, null).get("state"));
        assertEquals(first, repository.flow(user, flow, false).current());

        var replaceBody = json.createObjectNode().put("resultId", first.toString()).put("version", 1).put("dishId", "d2");
        var replacement = json.valueToTree(controller.replace(user, flow.toString(), replace.key().toString(),
                replaceBody, request).data());
        UUID replaceOp = UUID.fromString(replacement.path("operationId").asText());
        var context = repository.operation(replaceOp).payload();
        assertEquals("d2", context.path("replaceDishId").asText());
        var newDish = new RecipeValidator.Recipe("d2", "鸡蛋汤", List.of(), List.of(), "SIMMER", List.of());
        var merged = MenuMerger.merge(firstMenu, newDish, context);
        when(task.accept(any(), any())).thenReturn(new CookingModel.Outcome(null, merged, null, null, null));
        var candidate = cooking.completeModelResult(user, flow, replaceOp, json.createObjectNode());
        var second = (UUID) candidate.get("resultId");
        assertEquals(first, repository.flow(user, flow, false).current());
        assertEquals(firstMenu.path("dishes").get(0), merged.path("dishes").get(0));
        assertEquals(firstMenu.path("dishes").get(2), merged.path("dishes").get(2));
        cooking.decision(user, flow, replaceOp, true, second, 1);
        assertEquals(second, cooking.lookup(user, flow, replace.key()).get("resultId"));
        assertEquals(ApiError.FLOW_CONFLICT, assertThrows(ApiException.class, () -> cooking.save(user, first, "d3")).error());
        cooking.save(user, first, "d2");
        var stale = new CookingService.Call(user, flow, UUID.randomUUID(), "REPLACE", null, null, 1,
                first, null, null, null, "MENU");
        assertEquals(ApiError.FLOW_CONFLICT, assertThrows(ApiException.class, () -> cooking.call(stale)).error());
        assertEquals(2, repository.flow(user, flow, false).version());

        var failing = new CookingService.Call(user, flow, UUID.randomUUID(), "REPLACE", null, null, 2,
                second, null, null, null, "MENU");
        UUID failingOp = (UUID) cooking.call(failing).get("operationId");
        when(task.accept(any(), any())).thenReturn(CookingModel.Outcome.failed("VALIDATION"));
        assertEquals(ApiError.GENERATION_FAILED, assertThrows(ApiException.class,
                () -> cooking.completeModelResult(user, flow, failingOp, json.createObjectNode())).error());
        assertEquals("FAILED", cooking.lookup(user, flow, failing.key()).get("lookupState"));
        assertEquals(second, repository.flow(user, flow, false).current());
        var refreshAgain = new CookingService.Call(user, flow, UUID.randomUUID(), "REPLACE", null, null, 2,
                second, null, null, null, "MENU");
        UUID refreshOp = (UUID) cooking.call(refreshAgain).get("operationId");
        var refreshed = json.readTree("""
                {"diners":1,"minDishes":2,"maxDishes":3,"dishes":[
                   {"dishId":"d1","name":"番茄炒蛋"},{"dishId":"d2","name":"蛋羹"}]}
                """);
        when(task.accept(any(), any())).thenReturn(new CookingModel.Outcome(null, refreshed, null, null, null));
        UUID third = (UUID) cooking.completeModelResult(user, flow, refreshOp, json.createObjectNode()).get("resultId");
        cooking.decision(user, flow, refreshOp, true, third, 2);
        assertEquals(refreshed.path("dishes"), cooking.lookup(user, flow, refreshAgain.key()).get("dishes"));
    }
}
