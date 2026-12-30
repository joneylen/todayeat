package com.todayeat.upload;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiResponses;
import com.todayeat.recipe.CookingService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import tools.jackson.databind.JsonNode;

@RestController
class UploadController {
    private final UploadService service;

    private final CookingService cooking;

    UploadController(UploadService service, CookingService cooking) {
        this.cooking = cooking;
        this.service = service;
    }

    @PutMapping(path = "/api/v1/flows/{flowId}/events/{kind}", consumes = "application/json")
    ApiResponses.Success<Map<String, Boolean>> event(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, @PathVariable String kind, @RequestBody JsonNode body,
            HttpServletRequest request) {
        UUID flow = uuid(flowId);
        return switch (kind) {
            case "UPLOAD_START" -> {
                if (!body.isObject() || (body.size() != 0 && (body.size() != 1
                        || !body.path("previousFlowId").isString()))) {
                    throw ApiError.INVALID_INPUT.exception();
                }
                UUID previous = body.size() == 0 ? null : uuid(body.path("previousFlowId").stringValue());
                service.start(user, flow, previous);
                yield success(request, Map.of("recorded", true));
            }
            case "LIST_SHOWN", "RECIPE_SHOWN" -> {
                boolean recipe = kind.equals("RECIPE_SHOWN");
                if (!body.isObject() || body.size() != (recipe ? 2 : 1) ||
                        !body.path("operationId").isString() || (recipe && !body.path("resultId").isString())) {
                    throw ApiError.INVALID_INPUT.exception();
                }
                cooking.shown(user, flow, kind, uuid(body.path("operationId").stringValue()),
                        recipe ? uuid(body.path("resultId").stringValue()) : null);
                yield success(request, Map.of("recorded", true));
            }
            default -> throw ApiError.INVALID_INPUT.exception();
        };
    }

    @PostMapping(path = "/api/v1/flows/{flowId}/image", consumes = "multipart/form-data")
    ApiResponses.Success<UploadService.Receipt> upload(@RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user,
            @PathVariable String flowId, MultipartHttpServletRequest request) {
        return success(request, service.upload(user, uuid(flowId), () -> singleFile(request)));
    }

    private MultipartFile singleFile(MultipartHttpServletRequest request) {
        try {
            var parts = request.getMultiFileMap();
            var files = parts.get("file");
            if (parts.size() != 1 || files == null || files.size() != 1 || !request.getParameterMap().isEmpty()) {
                throw ApiError.INVALID_INPUT.exception();
            }
            return files.getFirst();
        } catch (MaxUploadSizeExceededException failure) {
            throw ApiError.IMAGE_TOO_LARGE.exception();
        }
    }

    private UUID uuid(String text) {
        try {
            UUID id = UUID.fromString(text);
            if (id.toString().equalsIgnoreCase(text)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            // 对外只返回契约错误。
        }
        throw ApiError.INVALID_INPUT.exception();
    }

    private <T> ApiResponses.Success<T> success(HttpServletRequest request, T data) {
        return new ApiResponses.Success<>("OK", ApiResponses.requestId(request), data);
    }
}
