package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class RecipeValidator {
    private static final Map<String, String> METHODS = Map.of(
            "SIMMER", "将%s放入锅中煮至熟透。",
            "STEAM", "将%s放入蒸锅蒸至熟透。",
            "FRY", "将%s翻炒至熟透。",
            "MIX", "将%s拌匀。",
            "PREPARE", "备好%s。");
    private final JdbcTemplate jdbc;

    RecipeValidator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static List<String> items(JsonNode node, boolean allowEmpty) {
        if (!node.isArray()) throw ApiError.INVALID_INPUT.exception();
        var result = new LinkedHashSet<String>();
        for (JsonNode value : node) {
            if (!value.isString()) throw ApiError.INVALID_INPUT.exception();
            String text = value.stringValue().strip();
            if (text.isEmpty() || text.codePointCount(0, text.length()) > 20 ||
                    text.codePoints().noneMatch(Character::isLetterOrDigit) ||
                    text.codePoints().anyMatch(Character::isISOControl)) throw ApiError.INVALID_INPUT.exception();
            result.add(text);
        }
        if (result.size() > 20 || (!allowEmpty && result.isEmpty())) throw ApiError.INVALID_INPUT.exception();
        return List.copyOf(result);
    }

    record Ingredient(String key, String name, String role, String amount, boolean bring) {}
    record Step(String text, List<String> ingredientKeys) {}
    record Recipe(String name, List<Ingredient> ingredients, List<Step> steps) {}
    static final class Invalid extends RuntimeException {
        final String category;
        Invalid(String category) { this.category = category; }
    }

    Recipe recipe(JsonNode node, List<String> items) {
        if (node == null || !node.isObject()) throw new Invalid("SCHEMA");
        String name = required(node, "name", 64);
        var aliases = jdbc.query("""
                SELECT a.match_name, i.canonical, s.ingredient_id IS NOT NULL AS approved
                  FROM ingredient_alias a JOIN ingredient i ON i.id=a.ingredient_id
                  LEFT JOIN seasoning s ON s.ingredient_id=i.id
                """, (row, i) -> new Alias(row.getString(1), row.getString(2), row.getBoolean(3)))
                .stream().collect(Collectors.toMap(Alias::match, a -> a));
        Set<String> available = items.stream().map(item -> canonical(aliases, item)).collect(Collectors.toSet());
        var ingredients = new LinkedHashMap<String, Ingredient>();
        Set<String> names = new HashSet<>();
        for (JsonNode raw : array(node, "ingredients")) {
            String key = required(raw, "key", 32);
            String ingredient = required(raw, "name", 20);
            String canonical = canonical(aliases, ingredient);
            String role = required(raw, "role", 16);
            String amount = required(raw, "amount", 24);
            // Amounts are data, never a channel for prose or another ingredient.
            if (!amount.matches("[0-9０-９一二三四五六七八九十半./–— -]*(?:个|克|千克|毫升|升|份|勺|茶匙|汤匙|撮|片|根|颗|段|块|适量)")) {
                throw new Invalid("SCHEMA");
            }
            boolean main = role.equals("MAIN");
            if (main ? !available.contains(canonical) : !role.equals("SEASONING")
                    || !aliases.containsKey(ingredient) || !aliases.get(ingredient).approved()) {
                throw new Invalid("ELIGIBILITY");
            }
            if (!names.add(canonical) || ingredients.putIfAbsent(key,
                    new Ingredient(key, canonical, role, amount, !main && !available.contains(canonical))) != null) {
                throw new Invalid("SCHEMA");
            }
        }
        if (ingredients.values().stream().noneMatch(i -> i.role().equals("MAIN"))) throw new Invalid("ELIGIBILITY");
        var steps = new ArrayList<Step>();
        var used = new HashSet<String>();
        for (JsonNode raw : array(node, "steps")) {
            String pattern = METHODS.get(required(raw, "method", 16));
            if (pattern == null || raw.has("text")) throw new Invalid("TEXT_REFERENCE");
            var keys = new ArrayList<String>();
            for (JsonNode key : array(raw, "ingredientKeys")) {
                if (!key.isString() || !ingredients.containsKey(key.stringValue()) || keys.contains(key.stringValue())) {
                    throw new Invalid("STEP_CLOSURE");
                }
                keys.add(key.stringValue());
            }
            used.addAll(keys);
            steps.add(new Step(pattern.formatted(keys.stream().map(k -> ingredients.get(k).name())
                    .collect(Collectors.joining("、"))), List.copyOf(keys)));
        }
        if (!used.equals(ingredients.keySet())) throw new Invalid("STEP_CLOSURE");
        for (Alias alias : aliases.values()) {
            if (name.contains(alias.match()) && !names.contains(alias.canonical())) throw new Invalid("TEXT_REFERENCE");
        }
        return new Recipe(name, List.copyOf(ingredients.values()), List.copyOf(steps));
    }

    private record Alias(String match, String canonical, boolean approved) {}

    private static String canonical(Map<String, Alias> aliases, String name) {
        Alias alias = aliases.get(name);
        return alias == null ? name : alias.canonical();
    }

    private static JsonNode array(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (!value.isArray() || value.isEmpty() || value.size() > 32) throw new Invalid("SCHEMA");
        return value;
    }

    private static String required(JsonNode node, String key, int limit) {
        JsonNode value = node.path(key);
        if (!value.isString() || value.stringValue().isBlank() ||
                value.stringValue().codePointCount(0, value.stringValue().length()) > limit ||
                value.stringValue().codePoints().anyMatch(Character::isISOControl)) throw new Invalid("SCHEMA");
        return value.stringValue().strip();
    }
}
