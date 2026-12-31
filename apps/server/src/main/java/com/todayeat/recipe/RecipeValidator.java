package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import java.util.ArrayList;
import java.util.Comparator;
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
    private static final Map<String, String> STEP_ACTIONS = Map.ofEntries(
            Map.entry("PREPARE", "备好%s"),
            Map.entry("RINSE", "将%s洗净并沥干"),
            Map.entry("SLICE", "将%s切成薄片"),
            Map.entry("DICE", "将%s切成小丁"),
            Map.entry("SHRED", "将%s切成细丝"),
            Map.entry("CUT", "将%s切成大小均匀的小块"),
            Map.entry("BEAT", "将%s打入碗中搅匀"),
            Map.entry("MIX", "将%s拌匀"),
            Map.entry("MARINATE", "将%s拌匀后腌制"),
            Map.entry("HEAT_OIL", "将%s倒入锅中加热"),
            Map.entry("ADD", "往锅中加入%s"),
            Map.entry("STIR_FRY", "将%s下锅翻炒"),
            Map.entry("PAN_FRY", "将%s放入锅中煎"),
            Map.entry("FLIP", "将%s翻面继续煎"),
            Map.entry("SCRAMBLE", "将%s倒入锅中，用锅铲从边缘向中间推炒"),
            Map.entry("BOIL", "将%s放入锅中煮"),
            Map.entry("BLANCH", "将%s下锅焯烫"),
            Map.entry("SIMMER", "将%s放入锅中继续煮"),
            Map.entry("STEAM", "将%s放入蒸锅，加盖蒸制"),
            Map.entry("SEASON", "加入%s调味并拌匀"),
            Map.entry("REMOVE", "将%s盛出备用"),
            Map.entry("SERVE", "将%s装盘"));
    private static final Map<String, String> HEAT = Map.of("LOW", "小火", "MEDIUM", "中火", "HIGH", "大火");
    private static final Map<String, String> END_STATES = Map.ofEntries(
            Map.entry("HOT", "表面微微流动"),
            Map.entry("BOILING", "持续冒泡"),
            Map.entry("SET", "凝固且无流动液体"),
            Map.entry("GOLDEN", "表面呈金黄色"),
            Map.entry("AROMATIC", "闻到香味"),
            Map.entry("SOFTENED", "质地变软"),
            Map.entry("TENDER", "能用筷子轻松扎透"),
            Map.entry("THICKENED", "汤汁变稠"),
            Map.entry("REDUCED", "汤汁明显收少"),
            Map.entry("COOKED_THROUGH", "完全熟透"));
    private final JdbcTemplate jdbc;

    private static final java.util.regex.Pattern AMOUNT = java.util.regex.Pattern.compile(
            "(?:[0-9０-９一二三四五六七八九十百半两约~./–— -]*(?:(?:小|大|中)?"
                    + "(?:个|只|枚|把|杯|瓶|袋|包|盒|盘|碟|条|粒|朵|棵|头|颗|根|段|块|片|瓣|碗|两|斤|克|千克|公斤|毫升|升|份|勺|茶匙|汤匙|撮)|人份)(?:左右)?"
                    + "|适量|少许|少量|若干)");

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
    record Recipe(String dishId, String name, List<Ingredient> ingredients, List<Step> steps, String method,
                  List<String> pantry) {}
    record Menu(int diners, int minDishes, int maxDishes, List<Recipe> dishes) {}
    static final class Invalid extends RuntimeException {
        final String category;
        Invalid(String category) { this.category = category; }
    }

    Recipe recipe(JsonNode node, List<String> items) {
        return recipe(node, items, "d1", false);
    }

    private Recipe recipe(JsonNode node, List<String> items, String dishId, boolean menuDish) {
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
        int mains = 0;
        for (JsonNode raw : array(node, "ingredients")) {
            if (!raw.isObject()) throw new Invalid("SCHEMA");
            String key = required(raw, "key", 32);
            String ingredient = required(raw, "name", 20);
            String canonical = canonical(aliases, ingredient);
            String role = required(raw, "role", 16);
            String amount = required(raw, "amount", 24);
            // Amounts are data, never a channel for prose or another ingredient.
            if (!AMOUNT.matcher(amount).matches()) {
                throw new Invalid("SCHEMA");
            }
            if (raw.has("bring") && !raw.path("bring").isBoolean()) throw new Invalid("SCHEMA");
            boolean requestedBring = raw.path("bring").isBoolean() && raw.path("bring").booleanValue();
            boolean availableItem = available.contains(canonical);
            Alias alias = aliases.get(ingredient);
            boolean approvedSeasoning = alias != null && alias.approved();
            if (menuDish && availableItem && role.equals("SEASONING") && !approvedSeasoning) role = "MAIN";
            if (role.equals("MAIN")) {
                mains++;
                if (!availableItem && !(menuDish && requestedBring)) throw new Invalid("ELIGIBILITY");
            } else if (!role.equals("SEASONING") || !approvedSeasoning) {
                throw new Invalid("ELIGIBILITY");
            }
            boolean bring = !availableItem;
            if (!names.add(canonical) || ingredients.putIfAbsent(key,
                    new Ingredient(key, canonical, role, amount, bring)) != null) {
                throw new Invalid("SCHEMA");
            }
        }
        if (mains == 0 || ingredients.values().stream().filter(i -> i.role().equals("MAIN")).noneMatch(i -> !i.bring())) {
            throw new Invalid("ELIGIBILITY");
        }
        if (menuDish && mains > 3) throw new Invalid("MAIN_COUNT");
        var steps = new ArrayList<Step>();
        var used = new HashSet<String>();
        String primaryMethod = null;
        for (JsonNode raw : array(node, "steps")) {
            if (!raw.isObject()) throw new Invalid("SCHEMA");
            if (raw.has("text")) throw new Invalid("TEXT_REFERENCE");
            boolean detailed = raw.has("action");
            String action = required(raw, detailed ? "action" : "method", 20);
            String pattern = (detailed ? STEP_ACTIONS : METHODS).get(action);
            if (pattern == null) throw new Invalid("TEXT_REFERENCE");
            if (primaryMethod == null) {
                String dishMethod = node.path("method").asText("");
                primaryMethod = detailed && METHODS.containsKey(dishMethod) ? dishMethod : action;
            }
            var keys = new ArrayList<String>();
            for (JsonNode key : array(raw, "ingredientKeys")) {
                if (!key.isString() || !ingredients.containsKey(key.stringValue()) || keys.contains(key.stringValue())) {
                    throw new Invalid("STEP_CLOSURE");
                }
                keys.add(key.stringValue());
            }
            used.addAll(keys);
            String food = keys.stream().map(k -> ingredients.get(k).name()).collect(Collectors.joining("、"));
            steps.add(new Step(detailed ? detailedStep(raw, pattern.formatted(food)) : pattern.formatted(food),
                    List.copyOf(keys)));
        }
        if (!used.equals(ingredients.keySet())) throw new Invalid("STEP_CLOSURE");
        validateNameReferences(name, names, aliases);
        List<String> pantry = ingredients.values().stream().filter(Ingredient::bring).map(Ingredient::name).toList();
        return new Recipe(dishId, name, List.copyOf(ingredients.values()), List.copyOf(steps), primaryMethod, pantry);
    }

    private static void validateNameReferences(String name, Set<String> ingredients, Map<String, Alias> aliases) {
        var listedNames = new HashSet<>(ingredients);
        for (Alias alias : aliases.values()) {
            if (ingredients.contains(alias.canonical())) listedNames.add(alias.match());
        }
        String remaining = name;
        for (String listed : listedNames.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
            remaining = remaining.replace(listed, " ");
        }
        for (Alias alias : aliases.values()) {
            if (!ingredients.contains(alias.canonical()) && remaining.contains(alias.match())) {
                throw new Invalid("TEXT_REFERENCE");
            }
        }
    }

    private static String detailedStep(JsonNode raw, String instruction) {
        String heat = optionalOption(raw, "heat", HEAT);
        String until = optionalOption(raw, "until", END_STATES);
        var text = new StringBuilder();
        if (!heat.isEmpty()) text.append("用").append(heat);
        text.append(instruction);
        if (raw.has("seconds")) {
            JsonNode seconds = raw.path("seconds");
            if (!seconds.isIntegralNumber() || !seconds.canConvertToInt()
                    || seconds.intValue() < 1 || seconds.intValue() > 7200) throw new Invalid("SCHEMA");
            int duration = seconds.intValue();
            text.append("约");
            if (duration >= 60) text.append(duration / 60).append("分钟");
            if (duration % 60 != 0) text.append(duration % 60).append("秒");
        }
        if (!until.isEmpty()) text.append("，至").append(until);
        return text.append("。").toString();
    }

    private static String optionalOption(JsonNode raw, String key, Map<String, String> options) {
        if (!raw.has(key)) return "";
        String option = options.get(required(raw, key, 20));
        if (option == null) throw new Invalid("SCHEMA");
        return option;
    }

    Menu menu(JsonNode node, List<String> items, int diners, int minDishes, int maxDishes) {
        if (node == null || !node.isObject() || !node.path("dishes").isArray()) throw new Invalid("SCHEMA");
        JsonNode dishes = node.path("dishes");
        if (dishes.size() < minDishes || dishes.size() > maxDishes) throw new Invalid("DISH_COUNT");
        List<Recipe> recipes = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int index = 0; index < dishes.size(); index++) {
            Recipe dish = recipe(dishes.get(index), items, "d" + (index + 1), true);
            if (!names.add(dishNameKey(dish.name()))) throw new Invalid("DISH_NAME");
            recipes.add(dish);
        }
        return new Menu(diners, minDishes, maxDishes, List.copyOf(recipes));
    }

    Recipe replacement(JsonNode node, List<String> items, String dishId) {
        if (node == null || !node.isObject() || !node.path("dishes").isArray()) throw new Invalid("SCHEMA");
        JsonNode dishes = node.path("dishes");
        if (dishes.size() != 1) throw new Invalid("DISH_COUNT");
        return recipe(dishes.get(0), items, dishId, true);
    }

    static String dishNameKey(String name) {
        return java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC)
                .replaceAll("\\p{Z}|\\s", "").toLowerCase(java.util.Locale.ROOT);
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
