package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import java.util.List;
import tools.jackson.databind.JsonNode;

final class MenuRules {
    static final int MIN_DINERS = 1;
    static final int MAX_DINERS = 6;
    static final int MIN_DISHES_PER_MEAL = 2;
    static final int MAX_DISHES_PER_MEAL = 7;

    private MenuRules() {}

    static int diners(Integer raw) {
        int diners = raw == null ? 2 : raw;
        if (diners < MIN_DINERS || diners > MAX_DINERS) throw ApiError.INVALID_INPUT.exception();
        return diners;
    }

    static int minDishes(int diners) {
        diners(diners);
        return Math.min(diners + 1, 6);
    }

    static int maxDishes(int diners) {
        diners(diners);
        return Math.min(diners + 2, 7);
    }

    static boolean isMenuPayload(JsonNode payload) {
        return payload != null && payload.isObject() && payload.path("items").isArray();
    }

    static List<String> payloadItems(JsonNode payload, boolean allowEmpty) {
        if (payload == null) throw ApiError.INVALID_INPUT.exception();
        return RecipeValidator.items(payload.isObject() ? payload.path("items") : payload, allowEmpty);
    }

    static JsonNode selectDish(JsonNode recipe, String dishId) {
        if (recipe == null || recipe.isNull()) throw ApiError.FLOW_CONFLICT.exception();
        JsonNode dishes = recipe.path("dishes");
        if (!dishes.isArray()) {
            if (dishId == null || "d1".equals(dishId)) return recipe;
            throw ApiError.FLOW_CONFLICT.exception();
        }
        if (dishes.isEmpty()) throw ApiError.FLOW_CONFLICT.exception();
        if (dishId == null) return dishes.get(0);
        for (int index = 0; index < dishes.size(); index++) {
            JsonNode dish = dishes.get(index);
            String id = dish.path("dishId").asText("d" + (index + 1));
            if (id.equals(dishId)) return dish;
        }
        throw ApiError.FLOW_CONFLICT.exception();
    }
}
