package com.todayeat.gallery;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiResponses;
import com.todayeat.common.BinaryValues;
import com.todayeat.gallery.GalleryRepository.Entry;
import com.todayeat.gallery.GalleryRepository.Job;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/gallery")
class GalleryController {
    private final GalleryRepository gallery;
    private final String operator;
    private final String operatorKey;
    private final String cloudKey;
    private final String filePrefix;

    GalleryController(GalleryRepository gallery,
            @Value("${todayeat.gallery.operator-id:}") String operator,
            @Value("${todayeat.gallery.operator-key:}") String operatorKey,
            @Value("${todayeat.gallery.cloud-key:}") String cloudKey,
            @Value("${todayeat.gallery.file-prefix:}") String filePrefix) {
        this.gallery = gallery;
        this.operator = operator;
        this.operatorKey = operatorKey;
        this.cloudKey = cloudKey;
        this.filePrefix = filePrefix;
    }

    @PostMapping("/lookup")
    Object lookup(@RequestBody Lookup input, HttpServletRequest request) {
        requireList(input.names());
        var account = request.getAttribute(ApiResponses.ACCOUNT_ID);
        boolean recipe = "RECIPE".equals(input.kind());
        boolean automatic = account instanceof UUID && cloudConfigured();
        if (input.receipts() != null) {
            if (!automatic || input.receipts().size() > (recipe ? 7 : 20)) throw ApiError.INVALID_INPUT.exception();
            for (AutoReceipt result : input.receipts()) {
                if (result == null || !input.names().contains(result.name())) throw ApiError.INVALID_INPUT.exception();
                Entry entry = entry(input.kind(), result.name());
                Receipt receipt = result.receipt();
                validateReceipt(entry.key(), receipt, true);
                gallery.publishAutomatic(entry, receipt.fileId(), receipt.requestId(), receipt.elapsedMs());
            }
        }
        Set<String> allowed = automatic ? automaticNames(input, (UUID) account) : Set.of();
        var images = new ArrayList<Hit>();
        var tasks = new ArrayList<Ticket>();
        for (String name : input.names().stream().distinct().toList()) {
            Entry entry = entry(input.kind(), name);
            boolean canEnrich = allowed.contains(recipe ? name : entry.name()) && supportedName(entry.name());
            Job job = canEnrich ? gallery.findByName(entry.kind(), entry.name())
                    : gallery.findPublished(entry.kind(), entry.name());
            if (job != null && "PUBLISHED".equals(job.state())) {
                images.add(new Hit(name, job.fileId()));
            } else if (job == null && canEnrich) {
                tasks.add(ticket(entry.key(), entry.kind(), entry.name(), name.equals(entry.name()) ? null : name, true));
            }
        }
        return ok(request, tasks.isEmpty() ? Map.of("items", images) : Map.of("items", images, "tasks", tasks));
    }

    private Set<String> automaticNames(Lookup input, UUID account) {
        if ("RECIPE".equals(input.kind()) && input.resultId() != null) {
            return Set.copyOf(gallery.deliveredRecipeNames(account, input.resultId()));
        }
        if ("INGREDIENT".equals(input.kind()) && input.recognitionId() != null) {
            return gallery.deliveredIngredientNames(account, input.recognitionId()).stream()
                    .map(name -> entry("INGREDIENT", name).name()).collect(Collectors.toSet());
        }
        return Set.of();
    }

    @PutMapping("/images/{key}/names")
    Object setAliases(@PathVariable String key, @RequestBody AliasNames input, HttpServletRequest request) {
        requireOperator(request);
        requireImageKey(key);
        if (input == null || input.names() == null) throw ApiError.INVALID_INPUT.exception();
        GalleryRepository.AliasState state = gallery.setAliases(key, normalizeAliases(input.names()));
        return ok(request, new ImageNames(state.key(), state.kind(), state.name(), state.aliases()));
    }

    @GetMapping("/images/{key}/names")
    Object aliases(@PathVariable String key, HttpServletRequest request) {
        requireOperator(request);
        requireImageKey(key);
        GalleryRepository.AliasState state = gallery.findAliases(key);
        if (state == null) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        return ok(request, new ImageNames(state.key(), state.kind(), state.name(), state.aliases()));
    }

    @PutMapping("/batches/{id}")
    Object submit(@PathVariable UUID id, @RequestBody Batch input, HttpServletRequest request) {
        requireOperator(request);
        requireList(input.items());
        var byKey = new TreeMap<String, Entry>();
        for (Item item : input.items()) {
            if (item == null) throw ApiError.INVALID_INPUT.exception();
            Entry entry = entry(item.kind(), item.name());
            if (!supportedName(entry.name())) throw ApiError.INVALID_INPUT.exception();
            byKey.put(entry.key(), entry);
        }
        return ok(request, Map.of("items", gallery.submit(id.toString(), hash(String.join("\n", byKey.keySet())),
                List.copyOf(byKey.values()))));
    }

    @GetMapping("/batches/{id}")
    Object status(@PathVariable UUID id, HttpServletRequest request) {
        requireOperator(request);
        return ok(request, Map.of("items", gallery.status(id.toString())));
    }

    @PostMapping("/jobs/{key}/{action}")
    Object job(@PathVariable String key, @PathVariable String action,
            @RequestBody(required = false) Receipt receipt, HttpServletRequest request) {
        requireOperator(request);
        if (!key.matches("[0-9a-f]{64}")) throw ApiError.INVALID_INPUT.exception();
        Job job = find(key);
        return switch (action) {
            case "ticket" -> {
                requireCloud();
                gallery.dispatch(key);
                if (!"DISPATCHED".equals(find(key).state())) throw ApiError.FLOW_CONFLICT.exception();
                yield ok(request, ticket(key, job.kind(), job.name(), null, false));
            }
            case "receipt" -> {
                requireCloud();
                validateReceipt(key, receipt, false);
                gallery.receive(key, receipt.fileId(), receipt.requestId(), receipt.elapsedMs());
                Job result = find(key);
                if (!receipt.fileId().equals(result.fileId()) || !receipt.requestId().equals(result.requestId())
                        || !Integer.valueOf(receipt.elapsedMs()).equals(result.elapsedMs())) {
                    throw ApiError.FLOW_CONFLICT.exception();
                }
                yield ok(request, result);
            }
            case "approve", "reject" -> {
                String state = action.equals("approve") ? "PUBLISHED" : "REJECTED";
                gallery.review(key, state);
                Job result = find(key);
                if (!state.equals(result.state())) throw ApiError.FLOW_CONFLICT.exception();
                yield ok(request, result);
            }
            default -> throw ApiError.RESOURCE_UNAVAILABLE.exception();
        };
    }

    private Entry entry(String kind, String raw) {
        if (!"INGREDIENT".equals(kind) && !"RECIPE".equals(kind)) throw ApiError.INVALID_INPUT.exception();
        if (raw == null || raw.length() > 256) throw ApiError.INVALID_INPUT.exception();
        String name = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (name.isBlank() || name.codePointCount(0, name.length()) > 64
                || name.codePoints().anyMatch(Character::isISOControl)) throw ApiError.INVALID_INPUT.exception();
        if ("INGREDIENT".equals(kind)) name = gallery.ingredientName(name);
        return new Entry(hash(kind + "\n" + name), kind, name);
    }

    private Job find(String key) {
        Job job = gallery.find(key);
        if (job == null) throw ApiError.RESOURCE_UNAVAILABLE.exception();
        return job;
    }

    private void requireOperator(HttpServletRequest request) {
        var account = request.getAttribute(ApiResponses.ACCOUNT_ID);
        String supplied = request.getHeader("X-Gallery-Operator-Key");
        if (operator.isBlank() || account == null || !operator.equals(account.toString())
                || operatorKey.length() < 32 || !equal(operatorKey, supplied)) {
            throw ApiError.INTERNAL_ACCESS_DENIED.exception();
        }
    }

    private void requireCloud() {
        if (!cloudConfigured()) throw ApiError.SERVICE_UNAVAILABLE.exception();
    }

    private boolean cloudConfigured() {
        return cloudKey.length() >= 32 && filePrefix.matches("cloud://[a-zA-Z0-9.-]+/todayeat-gallery/");
    }

    private Ticket ticket(String key, String kind, String name, String lookupName, boolean automatic) {
        long expires = Instant.now().plusSeconds(300).getEpochSecond();
        String context = automatic ? "auto-ticket" : "ticket";
        return new Ticket(key, kind, name, expires,
                sign(context + "\n" + key + "\n" + kind + "\n" + name + "\n" + expires), lookupName);
    }

    private void validateReceipt(String key, Receipt receipt, boolean automatic) {
        String suffix = automatic ? "-auto" : "(?:-r1)?";
        String context = automatic ? "auto-receipt" : "receipt";
        if (receipt == null || receipt.fileId() == null || receipt.requestId() == null
                || !receipt.fileId().matches(java.util.regex.Pattern.quote(filePrefix + key) + suffix + "\\.(?:jpg|png)")
                || !receipt.requestId().matches("[a-zA-Z0-9_:-]{1,128}") || receipt.elapsedMs() < 0
                || !equal(sign(context + "\n" + key + "\n" + receipt.fileId() + "\n" + receipt.requestId()
                        + "\n" + receipt.elapsedMs()), receipt.signature())) {
            throw ApiError.INVALID_INPUT.exception();
        }
    }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(cloudKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hash(String value) {
        return HexFormat.of().formatHex(BinaryValues.sha256(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static boolean equal(String expected, String supplied) {
        return supplied != null && supplied.length() <= 256 && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static void requireList(List<?> items) {
        if (items == null || items.isEmpty() || items.size() > 60) throw ApiError.INVALID_INPUT.exception();
    }

    private static void requireImageKey(String key) {
        if (key == null || !key.matches("[0-9a-f]{64}")) throw ApiError.INVALID_INPUT.exception();
    }

    private static boolean supportedName(String name) {
        return name.matches("[\\p{L}\\p{N}（）()·、 +\\-]{1,64}");
    }

    private static List<String> normalizeAliases(List<String> names) {
        if (names.size() > 60) throw ApiError.INVALID_INPUT.exception();
        var normalized = new java.util.LinkedHashSet<String>();
        for (String raw : names) {
            if (raw == null || raw.length() > 256) throw ApiError.INVALID_INPUT.exception();
            String name = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
            if (name.isBlank() || name.codePointCount(0, name.length()) > 64
                    || name.codePoints().anyMatch(Character::isISOControl)) {
                throw ApiError.INVALID_INPUT.exception();
            }
            normalized.add(name);
        }
        return List.copyOf(normalized);
    }

    private static <T> ResponseEntity<ApiResponses.Success<T>> ok(HttpServletRequest request, T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ApiResponses.Success<>("OK", ApiResponses.requestId(request), data));
    }

    record Lookup(String kind, List<String> names, UUID resultId, UUID recognitionId, List<AutoReceipt> receipts) {
        Lookup(String kind, List<String> names) { this(kind, names, null, null, null); }
        Lookup(String kind, List<String> names, UUID resultId, List<AutoReceipt> receipts) {
            this(kind, names, resultId, null, receipts);
        }
    }
    record Hit(String name, String fileId) {}
    record AliasNames(List<String> names) {}
    record ImageNames(String key, String kind, String name, List<String> aliases) {}
    record Item(String kind, String name) {}
    record Batch(List<Item> items) {}
    record Ticket(String key, String kind, String name, long expires, String signature, String lookupName) {}
    record Receipt(String fileId, String requestId, int elapsedMs, String signature) {}
    record AutoReceipt(String name, Receipt receipt) {}
}
