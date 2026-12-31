package com.todayeat.recipe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class RecipeValidatorTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void rendersOrderedCookingActionsWithHeatTimeAndDoneness() {
        var recipe = validator().recipe(detailedRecipe(), List.of("鸡蛋"));

        assertThat(recipe.method()).isEqualTo("FRY");
        assertThat(recipe.steps()).extracting(RecipeValidator.Step::text).containsExactly(
                "将鸡蛋打入碗中搅匀。",
                "用中火将食用油倒入锅中加热约30秒，至表面微微流动。",
                "用小火将鸡蛋倒入锅中，用锅铲从边缘向中间推炒约1分钟30秒，至凝固且无流动液体。",
                "加入盐调味并拌匀。",
                "将鸡蛋装盘。");
        assertThat(recipe.steps().get(2).ingredientKeys()).containsExactly("egg");
    }

    @Test
    void detailedStepsRejectUnlistedIngredientsAndInvalidCookingDetails() {
        var validator = validator();
        var unlisted = detailedRecipe();
        ((ObjectNode) unlisted.path("steps").get(3)).putArray("ingredientKeys").add("pepper");
        assertThat(assertThrows(RecipeValidator.Invalid.class,
                () -> validator.recipe(unlisted, List.of("鸡蛋"))).category).isEqualTo("STEP_CLOSURE");

        var unused = detailedRecipe();
        ((ObjectNode) unused.path("steps").get(3)).putArray("ingredientKeys").add("egg");
        assertThat(assertThrows(RecipeValidator.Invalid.class,
                () -> validator.recipe(unused, List.of("鸡蛋"))).category).isEqualTo("STEP_CLOSURE");

        for (String patch : List.of("{\"text\":\"加入辣椒\"}", "{\"action\":\"OTHER\"}")) {
            var invalid = detailedRecipe();
            ((ObjectNode) invalid.path("steps").get(0)).setAll((ObjectNode) JSON.readTree(patch));
            assertThat(assertThrows(RecipeValidator.Invalid.class,
                    () -> validator.recipe(invalid, List.of("鸡蛋"))).category).isEqualTo("TEXT_REFERENCE");
        }
        for (String patch : List.of("{\"heat\":\"MAX\"}", "{\"until\":\"加辣椒\"}",
                "{\"seconds\":0}", "{\"seconds\":7201}", "{\"seconds\":\"30\"}")) {
            var invalid = detailedRecipe();
            ((ObjectNode) invalid.path("steps").get(2)).setAll((ObjectNode) JSON.readTree(patch));
            assertThat(assertThrows(RecipeValidator.Invalid.class,
                    () -> validator.recipe(invalid, List.of("鸡蛋"))).category).isEqualTo("SCHEMA");
        }
    }

    @Test
    void acceptsCommonDeepSeekRecipeAmountUnitsIncludingBowlCloveAndPinch() {
        var recipe = validator().recipe(JSON.readTree("""
                {"name":"橘子蛋炒饭","ingredients":[
                  {"key":"rice","name":"米饭","role":"MAIN","amount":"1碗"},
                  {"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"},
                  {"key":"orange","name":"橘子","role":"MAIN","amount":"2瓣"},
                  {"key":"salt","name":"盐","role":"SEASONING","amount":"少许"},
                  {"key":"oil","name":"食用油","role":"SEASONING","amount":"1小勺"}
                ],"steps":[{"method":"FRY","ingredientKeys":["rice","egg","orange","salt","oil"]}]}
                """), List.of("娃娃菜", "米饭", "鸡蛋", "橘子"));
        assertThat(recipe.name()).isEqualTo("橘子蛋炒饭");
        assertThat(recipe.ingredients()).extracting(RecipeValidator.Ingredient::name)
                .containsExactly("米饭", "鸡蛋", "橘子", "盐", "食用油");
        assertThat(recipe.steps()).hasSize(1);
        assertThat(recipe.steps().getFirst().text()).isEqualTo("将米饭、鸡蛋、橘子、盐、食用油翻炒至熟透。");
    }

    @Test
    void acceptsCommonModelWrittenAmountsButStillRejectsProseOrOtherIngredients() throws Exception {
        for (String amount : List.of("1碗", "2瓣", "少许", "少量", "适量", "1小把", "1/2个", "约200克", "2-3个",
                "半颗", "1人份", "2两", "200毫升", "1小勺")) {
            var recipe = validator().recipe(recipeWithSeasoningAmount(amount), List.of("鸡蛋"));
            assertThat(recipe.ingredients()).hasSize(2);
        }
        for (String amount : List.of("2个鸡蛋", "少许盐", "适量就好", "1碗（约200克）", "大量")) {
            assertThrows(RecipeValidator.Invalid.class,
                    () -> validator().recipe(recipeWithSeasoningAmount(amount), List.of("鸡蛋")));
        }
    }

    @Test
    void mapsDinersToHardDishRanges() {
        assertThat(new int[]{MenuRules.minDishes(1), MenuRules.maxDishes(1)}).containsExactly(2, 3);
        assertThat(new int[]{MenuRules.minDishes(2), MenuRules.maxDishes(2)}).containsExactly(3, 4);
        assertThat(new int[]{MenuRules.minDishes(3), MenuRules.maxDishes(3)}).containsExactly(4, 5);
        assertThat(new int[]{MenuRules.minDishes(4), MenuRules.maxDishes(4)}).containsExactly(5, 6);
        assertThat(new int[]{MenuRules.minDishes(5), MenuRules.maxDishes(5)}).containsExactly(6, 7);
        assertThat(new int[]{MenuRules.minDishes(6), MenuRules.maxDishes(6)}).containsExactly(6, 7);
        assertThat(MenuRules.diners(null)).isEqualTo(2);
        var invalid = assertThrows(com.todayeat.common.ApiException.class, () -> MenuRules.diners(0));
        assertThat(invalid.error()).isEqualTo(com.todayeat.common.ApiError.INVALID_INPUT);
        assertThrows(com.todayeat.common.ApiException.class, () -> MenuRules.diners(7));
    }

    @Test
    void menuValidationEnforcesDishRangeMainCountAndPantryRules() throws Exception {
        String egg = """
                {"name":"炒鸡蛋","method":"FRY","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"}],
                "steps":[{"method":"FRY","ingredientKeys":["egg"]}]}
                """;
        String pantry = """
                {"name":"冬瓜炒蛋","method":"FRY","ingredients":[
                  {"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"},
                  {"key":"melon","name":"冬瓜","role":"MAIN","amount":"200克","bring":true},
                  {"key":"salt","name":"盐","role":"SEASONING","amount":"少许"}],
                "steps":[{"method":"FRY","ingredientKeys":["egg","melon","salt"]}]}
                """;
        String fourMains = """
                {"name":"杂烩","method":"FRY","ingredients":[
                  {"key":"a","name":"鸡蛋","role":"MAIN","amount":"1个"},
                  {"key":"b","name":"冬瓜","role":"MAIN","amount":"1块","bring":true},
                  {"key":"c","name":"米饭","role":"MAIN","amount":"1碗","bring":true},
                  {"key":"d","name":"豆腐","role":"MAIN","amount":"1块","bring":true}],
                "steps":[{"method":"FRY","ingredientKeys":["a","b","c","d"]}]}
                """;
        String missingBring = """
                {"name":"冬瓜炒蛋","method":"FRY","ingredients":[
                  {"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"},
                  {"key":"melon","name":"冬瓜","role":"MAIN","amount":"200克"}],
                "steps":[{"method":"FRY","ingredientKeys":["egg","melon"]}]}
                """;
        String onlyBring = """
                {"name":"清炒冬瓜","method":"FRY","ingredients":[
                  {"key":"melon","name":"冬瓜","role":"MAIN","amount":"200克","bring":true}],
                "steps":[{"method":"FRY","ingredientKeys":["melon"]}]}
                """;
        String menu3 = "{\"dishes\":[" + egg + "," + pantry + "," + egg.replace("炒鸡蛋", "蒸蛋") + "]}";
        var menu = validator().menu(JSON.readTree(menu3), List.of("鸡蛋"), 2, 3, 4);
        assertThat(menu.diners()).isEqualTo(2);
        assertThat(menu.minDishes()).isEqualTo(3);
        assertThat(menu.maxDishes()).isEqualTo(4);
        assertThat(menu.dishes()).extracting(RecipeValidator.Recipe::dishId).containsExactly("d1", "d2", "d3");
        assertThat(menu.dishes().getFirst().method()).isEqualTo("FRY");
        assertThat(menu.dishes().get(1).pantry()).containsExactly("冬瓜", "盐");
        assertThat(menu.dishes().get(1).ingredients()).extracting(RecipeValidator.Ingredient::bring)
                .containsExactly(false, true, true);

        var below = assertThrows(RecipeValidator.Invalid.class, () -> validator().menu(
                JSON.readTree("{\"dishes\":[" + egg + "," + egg + "]}"), List.of("鸡蛋"), 2, 3, 4));
        assertThat(below.category).isEqualTo("DISH_COUNT");
        var above = assertThrows(RecipeValidator.Invalid.class, () -> validator().menu(
                JSON.readTree("{\"dishes\":[" + egg + "," + egg + "," + egg + "," + egg + "," + egg + "]}"),
                List.of("鸡蛋"), 2, 3, 4));
        assertThat(above.category).isEqualTo("DISH_COUNT");
        var tooMany = assertThrows(RecipeValidator.Invalid.class, () -> validator().menu(
                JSON.readTree("{\"dishes\":[" + fourMains + "," + egg + "," + egg + "]}"),
                List.of("鸡蛋"), 2, 3, 4));
        assertThat(tooMany.category).isEqualTo("MAIN_COUNT");
        var missing = assertThrows(RecipeValidator.Invalid.class, () -> validator().menu(
                JSON.readTree("{\"dishes\":[" + missingBring + "," + egg + "," + egg + "]}"),
                List.of("鸡蛋"), 2, 3, 4));
        assertThat(missing.category).isEqualTo("ELIGIBILITY");
        var only = assertThrows(RecipeValidator.Invalid.class, () -> validator().menu(
                JSON.readTree("{\"dishes\":[" + onlyBring + "," + egg + "," + egg + "]}"),
                List.of("鸡蛋"), 2, 3, 4));
        assertThat(only.category).isEqualTo("ELIGIBILITY");
    }

    @Test
    void confirmedDressingStaysAWholeIngredientInMenuNamesAndSteps() {
        var validator = validator();
        var candidate = JSON.readTree("""
                {"dishes":[{"name":"油醋汁拌生菜","method":"MIX","ingredients":[
                  {"key":"lettuce","name":"生菜","role":"MAIN","amount":"1棵"},
                  {"key":"dressing","name":"油醋汁","role":"SEASONING","amount":"1勺"}],
                  "steps":[{"action":"RINSE","ingredientKeys":["lettuce"]},
                    {"action":"MIX","ingredientKeys":["lettuce","dressing"]}]}]}
                """);
        var confirmed = List.of("生菜", "油醋汁");
        var recipe = validator.replacement(candidate, confirmed, "d1");
        assertThat(recipe.ingredients().get(1)).isEqualTo(
                new RecipeValidator.Ingredient("dressing", "油醋汁", "MAIN", "1勺", false));
        assertThat(recipe.steps().getLast().text()).isEqualTo("将生菜、油醋汁拌匀。");
        assertThat(recipe.pantry()).isEmpty();

        var missingDressing = assertThrows(RecipeValidator.Invalid.class,
                () -> validator.replacement(candidate, List.of("生菜"), "d1"));
        assertThat(missingDressing.category).isEqualTo("ELIGIBILITY");

        ((ObjectNode) candidate.path("dishes").get(0)).put("name", "油醋汁拌生菜加醋");
        var unlistedVinegar = assertThrows(RecipeValidator.Invalid.class,
                () -> validator.replacement(candidate, confirmed, "d1"));
        assertThat(unlistedVinegar.category).isEqualTo("TEXT_REFERENCE");
    }

    @Test
    void allDinerRangesAreHardBoundsAndDishNamesAreUnique() {
        var validator = validator();
        var dish = JSON.readTree("""
                {"name":"鸡蛋","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"1个"}],
                 "steps":[{"method":"SIMMER","ingredientKeys":["egg"]}]}
                """);
        int[] expectedMin = {2, 3, 4, 5, 6, 6};
        for (int diners = 1; diners <= expectedMin.length; diners++) {
            int people = diners;
            int min = MenuRules.minDishes(people);
            int max = MenuRules.maxDishes(people);
            assertThat(min).isEqualTo(expectedMin[people - 1]);
            assertThat(max).isEqualTo(min + 1);
            var node = JSON.createObjectNode();
            var dishes = node.putArray("dishes");
            for (int index = 0; index < min - 1; index++) dishes.addObject().setAll(
                    ((tools.jackson.databind.node.ObjectNode) dish.deepCopy()).put("name", "鸡蛋" + index));
            assertThat(assertThrows(RecipeValidator.Invalid.class,
                    () -> validator.menu(node, List.of("鸡蛋"), people, min, max)).category).isEqualTo("DISH_COUNT");
            dishes.add(((tools.jackson.databind.node.ObjectNode) dish.deepCopy()).put("name", "鸡蛋甲"));
            assertThat(validator.menu(node, List.of("鸡蛋"), people, min, max).dishes()).hasSize(min);
            dishes.add(((tools.jackson.databind.node.ObjectNode) dish.deepCopy()).put("name", "鸡蛋乙"));
            assertThat(validator.menu(node, List.of("鸡蛋"), people, min, max).dishes()).hasSize(max);
            dishes.add(dish);
            assertThat(assertThrows(RecipeValidator.Invalid.class,
                    () -> validator.menu(node, List.of("鸡蛋"), people, min, max)).category).isEqualTo("DISH_COUNT");
            dishes.remove(max);
            dishes.set(max - 1, ((tools.jackson.databind.node.ObjectNode) dish.deepCopy()).put("name", "鸡蛋 甲"));
            assertThat(assertThrows(RecipeValidator.Invalid.class,
                    () -> validator.menu(node, List.of("鸡蛋"), people, min, max)).category).isEqualTo("DISH_NAME");
        }
    }

    @Test
    void replacementValidatesSingleDishAndMergePreservesOtherDishes() throws Exception {
        var dish = validator().replacement(JSON.readTree("""
                {"dishes":[{"name":"炒鸡蛋","method":"FRY",
                  "ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"}],
                  "steps":[{"method":"FRY","ingredientKeys":["egg"]}]}]}
                """), List.of("鸡蛋"), "d2");
        assertThat(dish.dishId()).isEqualTo("d2");
        assertThat(dish.name()).isEqualTo("炒鸡蛋");
        var invalid = assertThrows(RecipeValidator.Invalid.class, () -> validator().replacement(JSON.readTree("""
                {"dishes":[{"name":"a","method":"FRY","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"}],
                "steps":[{"method":"FRY","ingredientKeys":["egg"]}]},
                {"name":"b","method":"FRY","ingredients":[{"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"}],
                "steps":[{"method":"FRY","ingredientKeys":["egg"]}]}]}
                """), List.of("鸡蛋"), "d2"));
        assertThat(invalid.category).isEqualTo("DISH_COUNT");

        var old = JSON.readTree("""
                {"diners":2,"minDishes":3,"maxDishes":4,"dishes":[
                  {"dishId":"d1","name":"旧一"},{"dishId":"d2","name":"旧二"},{"dishId":"d3","name":"旧三"}]}
                """);
        var context = JSON.readTree("""
                {"mode":"REPLACE","replaceDishId":"d2","diners":2}
                """);
        var merged = MenuMerger.merge(old, dish, context);
        assertThat(merged.path("dishes").size()).isEqualTo(3);
        assertThat(merged.path("dishes").get(0).path("name").stringValue()).isEqualTo("旧一");
        assertThat(merged.path("dishes").get(1).path("dishId").stringValue()).isEqualTo("d2");
        assertThat(merged.path("dishes").get(1).path("name").stringValue()).isEqualTo("炒鸡蛋");
        assertThat(merged.path("dishes").get(2).path("name").stringValue()).isEqualTo("旧三");
        assertThat(merged.path("diners").asInt()).isEqualTo(2);
    }

    private static ObjectNode detailedRecipe() {
        return (ObjectNode) JSON.readTree("""
                {"name":"炒鸡蛋","method":"FRY","ingredients":[
                  {"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"},
                  {"key":"oil","name":"食用油","role":"SEASONING","amount":"1小勺"},
                  {"key":"salt","name":"盐","role":"SEASONING","amount":"少许"}
                ],"steps":[
                  {"action":"BEAT","ingredientKeys":["egg"]},
                  {"action":"HEAT_OIL","ingredientKeys":["oil"],"heat":"MEDIUM","seconds":30,"until":"HOT"},
                  {"action":"SCRAMBLE","ingredientKeys":["egg"],"heat":"LOW","seconds":90,"until":"SET"},
                  {"action":"SEASON","ingredientKeys":["salt"]},
                  {"action":"SERVE","ingredientKeys":["egg"]}
                ]}
                """);
    }

    private static tools.jackson.databind.JsonNode recipeWithSeasoningAmount(String amount) throws Exception {
        return JSON.readTree("""
                {"name":"炒鸡蛋","ingredients":[
                  {"key":"egg","name":"鸡蛋","role":"MAIN","amount":"2个"},
                  {"key":"salt","name":"盐","role":"SEASONING","amount":"%s"}
                ],"steps":[{"method":"FRY","ingredientKeys":["egg","salt"]}]}
                """.formatted(amount));
    }

    private static RecipeValidator validator() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<String[]> rows = List.of(
                new String[]{"盐", "盐", "true"},
                new String[]{"食用油", "食用油", "true"},
                new String[]{"醋", "醋", "true"},
                new String[]{"酱油", "酱油", "true"},
                new String[]{"生抽", "酱油", "true"},
                new String[]{"老抽", "酱油", "true"});
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            List<Object> mapped = new ArrayList<>();
            for (String[] row : rows) {
                ResultSet result = mock(ResultSet.class);
                when(result.getString(1)).thenReturn(row[0]);
                when(result.getString(2)).thenReturn(row[1]);
                when(result.getBoolean(3)).thenReturn(Boolean.parseBoolean(row[2]));
                mapped.add(mapper.mapRow(result, 0));
            }
            return mapped;
        });
        return new RecipeValidator(jdbc);
    }
}
