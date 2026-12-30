package com.todayeat.recipe;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class ModelTaskSigner {
    private ModelTaskSigner() {}

    static String ticket(String secret, String taskId, String operationId, String attemptId, String kind,
                         String model, String inputDigest, long expiresAt, String appId) {
        return hmac(secret, String.join("\n", "todayeat-task-v1", taskId, operationId, attemptId, kind, model,
                inputDigest, Long.toString(expiresAt), appId));
    }

    static String result(String secret, String taskId, String operationId, String kind, String model,
                         String inputDigest, String outputDigest, String failure, long expiresAt) {
        return hmac(secret, String.join("\n", "todayeat-result-v1", taskId, operationId, kind, model, inputDigest,
                outputDigest, failure == null ? "" : failure, Long.toString(expiresAt)));
    }

    static String outputDigest(JsonMapper json, JsonNode output) {
        if (output == null || output.isMissingNode() || output.isNull()) return sha256Hex(new byte[0]);
        return sha256Hex(canonical(json, output).getBytes(StandardCharsets.UTF_8));
    }

    static String canonical(JsonMapper json, JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return "null";
        if (node.isArray()) {
            var parts = new ArrayList<String>();
            node.forEach(child -> parts.add(canonical(json, child)));
            return "[" + String.join(",", parts) + "]";
        }
        if (node.isObject()) {
            List<String> names = new ArrayList<>();
            node.propertyNames().forEach(names::add);
            names.sort(String::compareTo);
            var parts = new ArrayList<String>();
            for (String name : names) {
                parts.add(json.writeValueAsString(name) + ":" + canonical(json, node.get(name)));
            }
            return "{" + String.join(",", parts) + "}";
        }
        if (node.isString()) return json.writeValueAsString(node.stringValue());
        if (node.isBoolean()) return node.booleanValue() ? "true" : "false";
        if (node.isNumber()) return node.toString();
        return "null";
    }

    static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new IllegalStateException("Missing SHA-256", failure);
        }
    }

    static boolean same(String left, String right) {
        if (left == null || right == null) return false;
        byte[] a = left.getBytes(StandardCharsets.US_ASCII);
        byte[] b = right.getBytes(StandardCharsets.US_ASCII);
        return a.length == b.length && MessageDigest.isEqual(a, b);
    }

    private static String hmac(String secret, String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("Missing HMAC", failure);
        }
    }
}
