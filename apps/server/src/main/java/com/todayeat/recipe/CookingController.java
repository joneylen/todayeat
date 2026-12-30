package com.todayeat.recipe;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
class CookingController {
    private final CookingService cooking;

    CookingController(CookingService cooking) {
        this.cooking = cooking;
    }

    @PostMapping(path = "/flows/{flowId}/recognitions", consumes = "application/json")
    ApiResponses.Success<?> recognize(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @RequestHeader(name="Idempotency-Key", required=false) String key,
            @RequestBody JsonNode body, HttpServletRequest request) {
        fields(body, "clientElapsedMs");
        elapsed(body);
        return success(request, cooking.call(new CookingService.Call(user, id(flowId), id(key), "RECOGNIZE",
                null, null, null, null, null)));
    }

    @PostMapping(path = "/flows/{flowId}/recipes", consumes = "application/json")
    ApiResponses.Success<?> recipes(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @RequestHeader(name="Idempotency-Key", required=false) String key,
            @RequestBody JsonNode body, HttpServletRequest request) {
        fields(body, "recognitionId", "items", "version", "retryOf", "clientElapsedMs");
        elapsed(body);
        UUID retry = body.has("retryOf") ? id(body.path("retryOf").stringValue()) : null;
        return success(request, cooking.call(new CookingService.Call(user, id(flowId), id(key),
                retry != null ? "RETRY" : "GENERATE", id(body.path("recognitionId").stringValue()), retry,
                number(body.path("version")), null, RecipeValidator.items(body.path("items"), false))));
    }

    @PostMapping(path = "/flows/{flowId}/replacements", consumes = "application/json")
    ApiResponses.Success<?> replace(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @RequestHeader(name="Idempotency-Key", required=false) String key,
            @RequestBody JsonNode body, HttpServletRequest request) {
        fields(body, "resultId", "version", "clientElapsedMs");
        elapsed(body);
        return success(request, cooking.call(new CookingService.Call(user, id(flowId), id(key), "REPLACE",
                null, null, number(body.path("version")), id(body.path("resultId").stringValue()), null)));
    }

    @PostMapping(path = "/flows/{flowId}/operations/{operationId}/model-result", consumes = "application/json")
    ApiResponses.Success<?> modelResult(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @PathVariable String operationId, @RequestBody JsonNode body,
            HttpServletRequest request) {
        fields(body, "taskId", "result");
        return success(request, cooking.completeModelResult(user, id(flowId), id(operationId), body));
    }

    @PutMapping(path = "/flows/{flowId}/operations/{operationId}/decision", consumes = "application/json")
    ApiResponses.Success<?> decision(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @PathVariable String operationId, @RequestBody JsonNode body,
            HttpServletRequest request) {
        fields(body, "action", "resultId", "baseVersion");
        String action = body.path("action").stringValue();
        if ("CANCEL".equals(action)) {
            fields(body, "action");
            return success(request, cooking.decision(user, id(flowId), id(operationId), false, null, null));
        }
        if (!"ACCEPT".equals(action)) throw ApiError.INVALID_INPUT.exception();
        return success(request, cooking.decision(user, id(flowId), id(operationId), true,
                id(body.path("resultId").stringValue()), number(body.path("baseVersion"))));
    }

    @PutMapping(path = "/saved-recipes/{resultId}", consumes = "application/json")
    ApiResponses.Success<?> save(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String resultId, @RequestBody JsonNode body, HttpServletRequest request) {
        fields(body);
        return success(request, cooking.save(user, id(resultId)));
    }

    @GetMapping("/flows/{flowId}/lookups/{requestKey}")
    ApiResponses.Success<?> lookup(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @PathVariable String requestKey, HttpServletRequest request) {
        return success(request, cooking.lookup(user, id(flowId), id(requestKey)));
    }

    private static void elapsed(JsonNode body) {
        if (body.has("clientElapsedMs")) number(body.path("clientElapsedMs"));
    }

    private static int number(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw ApiError.INVALID_INPUT.exception();
        }
        return value.intValue();
    }

    private static void fields(JsonNode body, String... names) {
        Set<String> allowed = Set.of(names);
        if (!body.isObject() || !allowed.containsAll(body.propertyNames())) throw ApiError.INVALID_INPUT.exception();
    }

    private static UUID id(String value) {
        if (value != null && value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            return UUID.fromString(value);
        }
        throw ApiError.INVALID_INPUT.exception();
    }

    private static ApiResponses.Success<Map<String, Object>> success(HttpServletRequest request, Map<String, Object> data) {
        return new ApiResponses.Success<>("OK", ApiResponses.requestId(request), data);
    }
}
