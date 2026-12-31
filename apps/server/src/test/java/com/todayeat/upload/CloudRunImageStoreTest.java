package com.todayeat.upload;

import com.sun.net.httpserver.HttpServer;
import com.todayeat.account.SessionProperties;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CloudRunImageStoreTest {
    private static final String ENV = "todayeat-d7ggt4eagb2b40415";
    private static final String BUCKET = "746f-todayeat-d7ggt4eagb2b40415-1586954990";
    private static final String LOOKUP_KEYS = "1:" + Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void downloadsAcceptedUploadAndRejectsForeignFileId() throws Exception {
        byte[] image = "png-bytes".getBytes(StandardCharsets.US_ASCII);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var downloadQuery = new AtomicReference<String>();
        server.createContext("/cgi-bin/token", exchange -> reply(exchange, 200,
                "{\"access_token\":\"tok\",\"expires_in\":7200}"));
        server.createContext("/tcb/batchdownloadfile", exchange -> {
            downloadQuery.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/object";
            reply(exchange, 200, "{\"errcode\":0,\"file_list\":[{\"fileid\":\"x\",\"download_url\":\""
                    + url + "\",\"status\":0}]}");
        });
        server.createContext("/object", exchange -> {
            exchange.sendResponseHeaders(200, image.length);
            exchange.getResponseBody().write(image);
            exchange.close();
        });
        server.start();
        try {
            var store = store(server);
            String fileId = "cloud://" + ENV + "." + BUCKET + "/todayeat-uploads/photo.png";
            assertThat(store.fetchUpload(fileId)).isEqualTo(image);
            assertThat(downloadQuery.get()).contains(fileId);
            assertThatThrownBy(() -> store.fetchUpload("cloud://other-env.bucket/todayeat-uploads/photo.png"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.fetchUpload("cloud://" + ENV + "." + BUCKET + "/../secret"))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void uploadsReencodedImageThroughOfficialLinkFields() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var uploaded = new AtomicReference<String>();
        server.createContext("/cgi-bin/token", exchange -> reply(exchange, 200,
                "{\"access_token\":\"tok\",\"expires_in\":7200}"));
        server.createContext("/tcb/uploadfile", exchange -> {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/put";
            reply(exchange, 200, "{\"errcode\":0,\"url\":\"" + url
                    + "\",\"token\":\"cos-token\",\"authorization\":\"cos-sign\",\"cos_file_id\":\"meta-id\","
                    + "\"file_id\":\"cloud://x\"}");
        });
        server.createContext("/put", exchange -> {
            uploaded.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            var store = store(server);
            store.put("00000000-0000-4000-8000-000000000001", "stored".getBytes(StandardCharsets.US_ASCII));
            assertThat(uploaded.get()).contains("name=\"key\"", "todayeat-images/00000000-0000-4000-8000-000000000001",
                    "name=\"Signature\"", "cos-sign", "name=\"x-cos-security-token\"", "cos-token",
                    "name=\"x-cos-meta-fileid\"", "meta-id", "stored");
        } finally {
            server.stop(0);
        }
    }

    private static CloudRunImageStore store(HttpServer server) {
        var session = new SessionProperties("wx0000000000000000", "synthetic-secret",
                LOOKUP_KEYS, 1, false, false, null);
        var client = new CloudRunStorageClient(HttpClient.newHttpClient(), JsonMapper.builder().build(), session, ENV,
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), true);
        return new CloudRunImageStore(client, BUCKET);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
