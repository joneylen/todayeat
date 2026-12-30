package com.todayeat.integration;

import java.time.Clock;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("local-session")
@ConditionalOnProperty(name = "todayeat.model.mode", havingValue = "fixture", matchIfMissing = true)
class LocalModelClient implements ModelClient {
    private final Clock clock;
    private final JsonMapper json;
    private static final List<String> METHODS = List.of("SIMMER", "STEAM", "FRY");
    private static final List<String> STYLES = List.of("清煮", "清蒸", "清炒");

    LocalModelClient(Clock clock, JsonMapper json) {
        this.clock = clock;
        this.json = json;
    }

    @Override
    public String model() {
        return "local-fixture-v1";
    }

    @Override
    public Reply call(Input input, Runnable handoffGuard) {
        handoffGuard.run();
        var sent = new Evidence(Dispatch.SENT, "OUTBOUND_HANDOFF", input.attemptId().toString(), clock.instant());
        var output = json.createObjectNode();
        if ("RECOGNIZE".equals(input.kind())) {
            output.set("items", json.valueToTree(List.of("鸡蛋", "番茄")));
        } else if (input.context() != null) {
            var context = input.context();
            var dishes = output.putArray("dishes");
            boolean replace = "REPLACE".equals(context.path("mode").asText());
            int count = replace ? 1 : context.path("minDishes").asInt();
            int sequence = input.baseVersion() * 7;
            for (int index = 0; index < count; index++) {
                int style = (sequence + index) % METHODS.size();
                String item = input.items().get(index % input.items().size());
                var dish = dishes.addObject().put("name", STYLES.get(style) + item + "（测试" + (sequence + index + 1) + "）");
                dish.putArray("ingredients").addObject()
                        .put("key", "main").put("name", item).put("role", "MAIN").put("amount", "1 份");
                dish.putArray("steps").addObject().put("method", METHODS.get(style)).putArray("ingredientKeys").add("main");
            }
        } else {
            boolean replace = "REPLACE".equals(input.kind()) && input.baseVersion() % 2 == 1;
            String item = input.items().getFirst();
            output.put("name", (replace ? "清蒸" : "清煮") + item);
            output.putArray("ingredients").addObject()
                    .put("key", "main").put("name", item).put("role", "MAIN").put("amount", "1 份");
            output.putArray("steps").addObject().put("method", replace ? "STEAM" : "SIMMER")
                    .putArray("ingredientKeys").add("main");
        }
        return new Reply(sent, output, null, false, null);
    }
}
