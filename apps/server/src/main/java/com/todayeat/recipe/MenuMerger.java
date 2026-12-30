package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import java.util.HashSet;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class MenuMerger {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MenuMerger() {}

    static RecipeValidator.Menu checkRefresh(RecipeValidator.Menu menu, JsonNode previous) {
        if (previous.isArray() && previous.size() == menu.dishes().size()) {
            var names = new HashSet<String>();
            for (JsonNode name : previous) names.add(RecipeValidator.dishNameKey(name.asText("")));
            var next = menu.dishes().stream().map(dish -> RecipeValidator.dishNameKey(dish.name()))
                    .collect(Collectors.toSet());
            if (names.equals(next)) throw new RecipeValidator.Invalid("DISH_NAME");
        }
        return menu;
    }

    static JsonNode merge(JsonNode oldRecipe, RecipeValidator.Recipe replacement, JsonNode context) {
        ObjectNode newDish = (ObjectNode) JSON.readTree(JSON.writeValueAsString(replacement));
        String targetId = context.path("replaceDishId").asText(replacement.dishId());
        if (oldRecipe != null && oldRecipe.path("dishes").isArray()) {
            ObjectNode menu = (ObjectNode) oldRecipe.deepCopy();
            ArrayNode dishes = (ArrayNode) menu.path("dishes");
            boolean replaced = false;
            for (int index = 0; index < dishes.size(); index++) {
                JsonNode dish = dishes.get(index);
                if (RecipeValidator.dishNameKey(dish.path("name").asText(""))
                        .equals(RecipeValidator.dishNameKey(replacement.name()))) {
                    throw new RecipeValidator.Invalid("DISH_NAME");
                }
            }
            for (int index = 0; index < dishes.size(); index++) {
                JsonNode dish = dishes.get(index);
                String id = dish.path("dishId").asText("d" + (index + 1));
                if (id.equals(targetId)) {
                    newDish.put("dishId", targetId);
                    dishes.set(index, newDish);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) throw ApiError.FLOW_CONFLICT.exception();
            return menu;
        }
        if (!"d1".equals(targetId)) throw ApiError.FLOW_CONFLICT.exception();
        if (oldRecipe != null && RecipeValidator.dishNameKey(oldRecipe.path("name").asText(""))
                .equals(RecipeValidator.dishNameKey(replacement.name()))) {
            throw new RecipeValidator.Invalid("DISH_NAME");
        }
        ObjectNode menu = JSON.createObjectNode();
        menu.put("diners", context.path("diners").asInt(2));
        menu.put("minDishes", 1);
        menu.put("maxDishes", 1);
        ArrayNode dishes = JSON.createArrayNode();
        newDish.put("dishId", "d1");
        dishes.add(newDish);
        menu.set("dishes", dishes);
        return menu;
    }
}
