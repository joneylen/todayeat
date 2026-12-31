package com.todayeat.upload;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiResponses;
import com.todayeat.recipe.CookingService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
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
    private static final Logger LOG = LoggerFactory.getLogger(UploadController.class);
    private final UploadService service;

    private final CookingService cooking;
    private final ObjectProvider<CloudObjectFetcher> cloudObjects;

    UploadController(UploadService service, CookingService cooking, ObjectProvider<CloudObjectFetcher> cloudObjects) {
        this.cooking = cooking;
        this.service = service;
        this.cloudObjects = cloudObjects;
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

    @PostMapping(path = "/api/v1/flows/{flowId}/image", consumes = "application/json")
    ApiResponses.Success<UploadService.Receipt> uploadFromCloudStorage(
            @RequestAttribute(ApiResponses.ACCOUNT_ID) UUID user, @PathVariable String flowId,
            @RequestBody JsonNode body, HttpServletRequest request) {
        if (!body.isObject() || body.size() != 1 || !body.path("fileId").isString()
                || body.path("fileId").stringValue().isBlank()) {
            throw ApiError.INVALID_INPUT.exception();
        }
        UUID flow = uuid(flowId);
        String fileId = body.path("fileId").stringValue();
        CloudObjectFetcher fetcher = cloudObjects.getIfAvailable();
        if (fetcher == null) {
            throw ApiError.UPLOAD_FAILED.exception();
        }
        byte[] bytes;
        try {
            bytes = fetcher.fetchUpload(fileId);
        } catch (IllegalArgumentException invalid) {
            throw ApiError.INVALID_INPUT.exception();
        } catch (IOException failure) {
            throw ApiError.UPLOAD_FAILED.exception();
        }
        String[] media = imageType(bytes);
        UploadService.Receipt receipt = service.uploadBytes(user, flow, media[0], media[1], bytes);
        try {
            fetcher.deleteUpload(fileId);
        } catch (IOException | IllegalArgumentException failure) {
            LOG.warn("category=UPLOAD_ORIGINAL_CLEANUP_PENDING");
        }
        return success(request, receipt);
    }

    private static String[] imageType(byte[] bytes) {
        if (bytes.length >= 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N'
                && bytes[3] == 'G' && bytes[4] == 0x0d && bytes[5] == 0x0a && bytes[6] == 0x1a && bytes[7] == 0x0a) {
            return new String[]{"image-" + UUID.randomUUID() + ".png", "image/png"};
        }
        return new String[]{"image-" + UUID.randomUUID() + ".jpg", "image/jpeg"};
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
