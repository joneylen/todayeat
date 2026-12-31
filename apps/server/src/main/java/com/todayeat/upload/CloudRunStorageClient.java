package com.todayeat.upload;

import com.todayeat.account.SessionProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Uses the mini program access token and WeChat Cloud storage HTTP APIs. */
final class CloudRunStorageClient {
    private static final int MAX_DOWNLOAD_BYTES = 9 * 1024 * 1024;
    private final HttpClient http;
    private final JsonMapper json;
    private final SessionProperties session;
    private final String cloudEnv;
    private final URI apiBase;
    private final boolean allowLoopbackDownloads;
    private volatile Token token;

    private record Token(String value, long expiresAtEpochSeconds) {}

    CloudRunStorageClient(JsonMapper json, SessionProperties session, String cloudEnv) {
        this(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(3)).build(),
                json, session, cloudEnv, URI.create("https://api.weixin.qq.com"), false);
    }

    CloudRunStorageClient(HttpClient http, JsonMapper json, SessionProperties session, String cloudEnv,
                          URI apiBase, boolean allowLoopbackDownloads) {
        if (cloudEnv == null || cloudEnv.isBlank()) {
            throw new IllegalArgumentException("Missing object storage cloud environment id");
        }
        this.http = http;
        this.json = json;
        this.session = session;
        this.cloudEnv = cloudEnv.strip();
        this.apiBase = apiBase;
        this.allowLoopbackDownloads = allowLoopbackDownloads;
    }

    String cloudEnv() {
        return cloudEnv;
    }

    byte[] download(String fileId) throws IOException {
        JsonNode body = post("/tcb/batchdownloadfile",
                "{\"env\":\"" + escape(cloudEnv) + "\",\"file_list\":[{\"fileid\":\""
                        + escape(fileId) + "\",\"max_age\":600}]}");
        JsonNode item = first(body.path("file_list"));
        if (!item.path("status").isNumber() || item.path("status").intValue() != 0) {
            throw new IOException("Cloud storage download link failed");
        }
        URI download = downloadUri(required(item, "download_url"));
        HttpRequest request = HttpRequest.newBuilder(download).timeout(Duration.ofSeconds(15)).GET().build();
        HttpResponse<byte[]> response = sendBytes(request);
        if (response.statusCode() != 200) {
            throw new IOException("Cloud storage download returned HTTP " + response.statusCode());
        }
        byte[] bytes = response.body();
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_DOWNLOAD_BYTES) {
            throw new IOException("Cloud storage download size is invalid");
        }
        return bytes;
    }

    void upload(String path, byte[] image) throws IOException {
        JsonNode link = post("/tcb/uploadfile",
                "{\"env\":\"" + escape(cloudEnv) + "\",\"path\":\"" + escape(path) + "\"}");
        String boundary = "todayeat" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = multipart(boundary, path, required(link, "authorization"), required(link, "token"),
                required(link, "cos_file_id"), image);
        HttpRequest request = HttpRequest.newBuilder(URI.create(required(link, "url")))
                .timeout(Duration.ofSeconds(20))
                .header("content-type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<String> response = sendText(request);
        if (response.statusCode() != 200 && response.statusCode() != 204) {
            throw new IOException("Cloud storage upload returned HTTP " + response.statusCode());
        }
    }

    void delete(String fileId) throws IOException {
        JsonNode body = post("/tcb/batchdeletefile",
                "{\"env\":\"" + escape(cloudEnv) + "\",\"fileid_list\":[\"" + escape(fileId) + "\"]}");
        JsonNode item = first(body.path("delete_list"));
        int status = item.path("status").isNumber() ? item.path("status").intValue() : -1;
        if (status != 0) {
            String message = item.path("errmsg").isTextual() ? item.path("errmsg").stringValue() : "";
            if (!message.toLowerCase(Locale.ROOT).contains("not exist")
                    && !message.toLowerCase(Locale.ROOT).contains("not found")) {
                throw new IOException("Cloud storage delete failed");
            }
        }
    }

    private JsonNode post(String path, String payload) throws IOException {
        return post(path, payload, true);
    }

    private JsonNode post(String path, String payload, boolean retry) throws IOException {
        URI uri = URI.create(apiBase + path + "?access_token=" + encode(token()));
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(8))
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        JsonNode body = read(sendText(request));
        int errcode = body.path("errcode").isNumber() ? body.path("errcode").intValue() : 0;
        if ((errcode == 40001 || errcode == 42001) && retry) {
            token = null;
            return post(path, payload, false);
        }
        if (errcode != 0) {
            throw new IOException("Cloud storage API returned " + errcode);
        }
        return body;
    }

    private String token() throws IOException {
        Token current = token;
        long now = Instant.now().getEpochSecond();
        if (current != null && now < current.expiresAtEpochSeconds() - 60) {
            return current.value();
        }
        synchronized (this) {
            current = token;
            if (current != null && now < current.expiresAtEpochSeconds() - 60) {
                return current.value();
            }
            URI uri = URI.create(apiBase + "/cgi-bin/token?grant_type=client_credential&appid="
                    + encode(session.appId()) + "&secret=" + encode(session.appSecret()));
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build();
            JsonNode body = read(sendText(request));
            String value = required(body, "access_token");
            int expiresIn = body.path("expires_in").isNumber() ? body.path("expires_in").intValue() : 0;
            if (expiresIn < 120) {
                throw new IOException("Cloud storage access token lifetime is invalid");
            }
            token = new Token(value, Instant.now().getEpochSecond() + expiresIn);
            return value;
        }
    }

    private URI downloadUri(String value) throws IOException {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Cloud storage download URL is invalid", invalid);
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = allowLoopbackDownloads && ("127.0.0.1".equals(host) || "localhost".equals(host));
        boolean allowed = "https".equalsIgnoreCase(uri.getScheme())
                && (host.endsWith(".tcb.qcloud.la") || host.endsWith(".myqcloud.com"));
        if (!loopback && !allowed) {
            throw new IOException("Cloud storage download URL is not allowed");
        }
        return uri;
    }

    private JsonNode read(HttpResponse<String> response) throws IOException {
        if (response.statusCode() != 200) {
            throw new IOException("Cloud storage API returned HTTP " + response.statusCode());
        }
        try {
            JsonNode body = json.readTree(response.body());
            if (body == null || !body.isObject()) {
                throw new IOException("Cloud storage API response is invalid");
            }
            return body;
        } catch (RuntimeException failure) {
            throw new IOException("Cloud storage API response is invalid", failure);
        }
    }

    private HttpResponse<String> sendText(HttpRequest request) throws IOException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("Cloud storage request interrupted", failure);
        }
    }

    private HttpResponse<byte[]> sendBytes(HttpRequest request) throws IOException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("Cloud storage download interrupted", failure);
        }
    }

    private static JsonNode first(JsonNode list) throws IOException {
        if (!list.isArray() || list.size() != 1 || !list.get(0).isObject()) {
            throw new IOException("Cloud storage API list is invalid");
        }
        return list.get(0);
    }

    private static String required(JsonNode body, String field) throws IOException {
        JsonNode value = body.path(field);
        if (!value.isTextual() || value.stringValue().isBlank()) {
            throw new IOException("Cloud storage API missing " + field);
        }
        return value.stringValue();
    }

    private static byte[] multipart(String boundary, String path, String authorization, String token,
                                    String cosFileId, byte[] image) throws IOException {
        var out = new ByteArrayOutputStream();
        writeField(out, boundary, "key", path);
        writeField(out, boundary, "Signature", authorization);
        writeField(out, boundary, "x-cos-security-token", token);
        writeField(out, boundary, "x-cos-meta-fileid", cosFileId);
        out.writeBytes(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"image.bin\"\r\n"
                .getBytes(StandardCharsets.US_ASCII));
        out.writeBytes("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        out.write(image);
        out.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static void writeField(ByteArrayOutputStream out, String boundary, String name, String value) {
        out.writeBytes(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(value.getBytes(StandardCharsets.UTF_8));
        out.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
