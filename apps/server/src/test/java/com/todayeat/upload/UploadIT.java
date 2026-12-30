package com.todayeat.upload;

import com.todayeat.common.ApiException;
import com.todayeat.database.TestDatabase;
import com.todayeat.integration.WeChatClient;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "todayeat.model.maintenance-enabled=false")
@Import(UploadIT.StorageFixture.class)
class UploadIT {
    private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");
    @TempDir static Path fixtureDirectory;
    private static final Path ALLOWLIST = allowlist();

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired UploadService uploadService;
    @Autowired FailingStore store;
    @MockitoBean WeChatClient weChat;
    @MockitoBean Clock clock;
    private RestClient client;
    private String owner;
    private String other;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        settings.add("spring.datasource.url", () -> TestDatabase.URL);
        settings.add("spring.datasource.username", () -> TestDatabase.USER);
        settings.add("spring.datasource.password", () -> TestDatabase.PASSWORD);
        settings.add("todayeat.session.app-id", () -> "upload-fixture-app");
        settings.add("todayeat.session.app-secret", () -> "synthetic-upload-fixture");
        settings.add("todayeat.session.lookup-keys", () -> "1:" + Base64.getEncoder().encodeToString(new byte[32]));
        settings.add("todayeat.session.write-version", () -> 1);
        settings.add("todayeat.session.internal-access-enabled", () -> true);
        settings.add("todayeat.session.internal-allowlist-path", ALLOWLIST::toString);
    }

    @BeforeEach
    void prepare() throws Exception {
        TestDatabase.migrate();
        for (String table : List.of("metric_event", "image_object", "flow", "session_token", "account")) {
            jdbc.update("DELETE FROM " + table);
        }
        try (var entries = Files.list(fixtureDirectory)) {
            for (Path entry : entries.toList()) {
                Files.delete(entry);
            }
        }
        Files.writeString(ALLOWLIST, "");
        when(clock.instant()).thenReturn(NOW);
        when(weChat.exchange(anyString())).thenAnswer(call -> "synthetic-" + call.getArgument(0));
        client = RestClient.create("http://127.0.0.1:" + port);
        outcome(login("owner"), 403, "INTERNAL_ACCESS_DENIED");
        outcome(login("other"), 403, "INTERNAL_ACCESS_DENIED");
        Files.writeString(ALLOWLIST, String.join("\n",
                jdbc.queryForList("SELECT BIN_TO_UUID(id) FROM account", String.class)));
        owner = login("owner").body().path("data").path("token").stringValue();
        other = login("other").body().path("data").path("token").stringValue();
        store.failWrite.set(false);
        store.failDelete.set(false);
    }

    @Test
    void createsAndReplaysUploadWhileRejectingAnotherAccountAndChangedBytes() throws Exception {
        UUID flow = UUID.randomUUID();
        byte[] png = png(0x123456);
        outcome(upload(owner, flow, png, "photo.png", "image/png"), 404, "RESOURCE_UNAVAILABLE");
        outcome(start(owner, flow, "{}"), 200, "OK");
        outcome(start(other, flow, "{}"), 404, "RESOURCE_UNAVAILABLE");
        outcome(upload(other, flow, png, "photo.png", "image/png"), 404, "RESOURCE_UNAVAILABLE");
        Reply first = upload(owner, flow, png, "photo.png", "image/png");
        outcome(first, 200, "OK");
        assertThat(first.body().path("data").path("flowId").stringValue()).isEqualTo(flow.toString());
        assertThat(first.body().path("data").path("expiresAt").stringValue()).isEqualTo("2027-01-04T00:00:00Z");
        assertThat(first.body().path("data").size()).isEqualTo(3);
        assertThat(upload(owner, flow, png, "photo.png", "image/png").body().path("data"))
                .isEqualTo(first.body().path("data"));
        outcome(upload(owner, flow, png(0xfedcba), "new.png", "image/png"), 409, "KEY_CONFLICT");
        assertThat(count("image_object")).isEqualTo(1);
        assertThat(count("metric_event")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT state FROM flow", String.class)).isEqualTo("UPLOADED");
        assertThat(fileCount()).isEqualTo(1);
    }

    @Test
    void reselectClosesOnlyTheOwnedPreviousFlowAndReplayHasNoNewSideEffects() throws Exception {
        UUID previous = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        outcome(start(owner, previous, "{}"), 200, "OK");
        outcome(start(other, foreign, "{}"), 200, "OK");
        outcome(start(owner, next, previous(foreign)), 404, "RESOURCE_UNAVAILABLE");
        assertThat(count("flow")).isEqualTo(2);
        outcome(start(owner, next, previous(UUID.randomUUID())), 404, "RESOURCE_UNAVAILABLE");
        outcome(start(owner, next, previous(next)), 400, "INVALID_INPUT");
        outcome(start(owner, next, "{\"reason\":\"SIZE\"}"), 400, "INVALID_INPUT");
        outcome(start(owner, next, previous(previous)), 200, "OK");
        outcome(upload(owner, previous, png(0), "old.png", "image/png"), 409, "FLOW_CONFLICT");
        UUID unrelated = UUID.randomUUID();
        outcome(start(owner, unrelated, "{}"), 200, "OK");
        outcome(start(owner, next, previous(unrelated)), 200, "OK");
        assertThat(jdbc.queryForObject("SELECT state FROM flow WHERE id=UUID_TO_BIN(?)",
                String.class, unrelated.toString())).isEqualTo("NEW");
        assertThat(count("metric_event")).isEqualTo(4);
    }

    @Test
    void rejectsMultipartShapeFormatsAndSizeAndRecordsObservableFailures() throws Exception {
        UUID flow = UUID.randomUUID();
        outcome(start(owner, flow, "{}"), 200, "OK");
        byte[] png = png(1);
        var duplicate = new LinkedMultiValueMap<String, Object>();
        addPart(duplicate, "file", png, "one.png", "image/png");
        addPart(duplicate, "file", png, "two.png", "image/png");
        outcome(sendMultipart(owner, flow, duplicate), 400, "INVALID_INPUT");
        var extra = new LinkedMultiValueMap<String, Object>();
        addPart(extra, "file", png, "one.png", "image/png");
        extra.add("reason", "SIZE");
        outcome(sendMultipart(owner, flow, extra), 400, "INVALID_INPUT");
        outcome(upload(owner, flow, png, "fake.jpg", "image/jpeg"), 415, "IMAGE_UNSUPPORTED");
        outcome(upload(owner, flow, new byte[] {1, 2}, "bad.png", "image/png"), 415, "IMAGE_UNSUPPORTED");
        outcome(upload(owner, flow, new byte[8 * 1024 * 1024 + 1], "large.png", "image/png"), 413, "IMAGE_TOO_LARGE");
        assertThat(jdbc.queryForList("SELECT reason FROM metric_event WHERE event_kind='UPLOAD_FAIL'", String.class))
                .containsExactlyInAnyOrder("FORMAT", "SIZE");
        assertThat(count("image_object")).isZero();
        assertThat(fileCount()).isZero();
    }

    @Test
    void retriesStorageFailureExpiresAtSevenDaysAndResumesFailedCleanup() throws Exception {
        UUID flow = UUID.randomUUID();
        byte[] png = png(0xabc);
        outcome(start(owner, flow, "{}"), 200, "OK");
        store.failWrite.set(true);
        outcome(upload(owner, flow, png, "photo.png", "image/png"), 503, "UPLOAD_FAILED");
        assertThat(count("image_object")).isZero();
        store.failWrite.set(false);
        outcome(upload(owner, flow, png, "photo.png", "image/png"), 200, "OK");
        UUID user = UUID.fromString(jdbc.queryForObject("SELECT BIN_TO_UUID(user_id) FROM flow", String.class));
        when(clock.instant()).thenReturn(NOW.plus(7, ChronoUnit.DAYS).minusMillis(1));
        assertThat(uploadService.read(user, flow)).isNotEmpty();
        assertThatThrownBy(() -> uploadService.read(UUID.randomUUID(), flow))
                .isInstanceOf(ApiException.class).hasMessage("RESOURCE_UNAVAILABLE");
        when(clock.instant()).thenReturn(NOW.plus(7, ChronoUnit.DAYS));
        assertThatThrownBy(() -> uploadService.read(user, flow))
                .isInstanceOf(ApiException.class).hasMessage("IMAGE_EXPIRED");
        owner = login("owner").body().path("data").path("token").stringValue();
        outcome(upload(owner, flow, png, "photo.png", "image/png"), 410, "IMAGE_EXPIRED");
        String orphan = UUID.randomUUID().toString();
        store.put(orphan, png);
        Files.setLastModifiedTime(fixtureDirectory.resolve(orphan), FileTime.from(NOW));
        store.failDelete.set(true);
        assertThat(uploadService.cleanImages(10)).isEqualTo(new UploadService.Cleanup(0, 0, 2));
        assertThat(jdbc.queryForObject("SELECT state FROM image_object", String.class)).isEqualTo("DELETE_PENDING");
        store.failDelete.set(false);
        assertThat(uploadService.cleanImages(10)).isEqualTo(new UploadService.Cleanup(1, 1, 0));
        assertThat(jdbc.queryForObject("SELECT state FROM image_object", String.class)).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("SELECT object_key FROM image_object", String.class)).isNull();
        assertThat(fileCount()).isZero();
        outcome(upload(owner, flow, png, "photo.png", "image/png"), 410, "IMAGE_EXPIRED");
    }

    @Test
    void concurrentIdenticalUploadsConvergeOnOnePrivateObject() throws Exception {
        UUID flow = UUID.randomUUID();
        byte[] png = png(1);
        outcome(start(owner, flow, "{}"), 200, "OK");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> upload(owner, flow, png, "one.png", "image/png"));
            var two = pool.submit(() -> upload(owner, flow, png, "two.png", "image/png"));
            Reply first = one.get();
            Reply second = two.get();
            outcome(first, 200, "OK");
            outcome(second, 200, "OK");
            assertThat(first.body().path("data")).isEqualTo(second.body().path("data"));
        }
        assertThat(fileCount()).isEqualTo(1);
        assertThat(count("image_object")).isEqualTo(1);
    }

    @Test
    void deniedSessionNeverCreatesFlowAndReleasedAccessBlocksAlreadyIssuedToken() throws Exception {
        UUID flow = UUID.randomUUID();
        outcome(start("invalid", flow, "{}"), 401, "SESSION_EXPIRED");
        Files.writeString(ALLOWLIST, "");
        outcome(start(owner, flow, "{}"), 403, "INTERNAL_ACCESS_DENIED");
        outcome(upload(owner, flow, png(1), "one.png", "image/png"), 403, "INTERNAL_ACCESS_DENIED");
        assertThat(count("flow")).isZero();
        assertThat(count("image_object")).isZero();
        assertThat(count("metric_event")).isZero();
    }

    private Reply login(String code) {
        return send(client.post().uri("/api/v1/sessions").contentType(MediaType.APPLICATION_JSON)
                .body(java.util.Map.of("code", code)));
    }

    private Reply start(String token, UUID flow, String payload) {
        return send(client.put().uri("/api/v1/flows/{flow}/events/UPLOAD_START", flow)
                .headers(headers -> headers.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).body(payload));
    }

    private Reply upload(String token, UUID flow, byte[] data, String name, String mime) {
        var multipart = new LinkedMultiValueMap<String, Object>();
        addPart(multipart, "file", data, name, mime);
        return sendMultipart(token, flow, multipart);
    }

    private static void addPart(LinkedMultiValueMap<String, Object> parts, String field, byte[] bytes,
                                String name, String mime) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(mime));
        var resource = new ByteArrayResource(bytes) {
            @Override public String getFilename() { return name; }
        };
        parts.add(field, new HttpEntity<>(resource, headers));
    }

    private Reply sendMultipart(String token, UUID flow, LinkedMultiValueMap<String, Object> body) {
        return send(client.post().uri("/api/v1/flows/{flow}/image", flow).headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.MULTIPART_FORM_DATA).body(body));
    }

    private Reply send(RestClient.RequestHeadersSpec<?> request) {
        return request.exchange((sent, response) -> new Reply(response.getStatusCode().value(), json.readTree(response.getBody())));
    }

    private static void outcome(Reply reply, int status, String code) {
        assertThat(reply.status()).as("response: %s", reply.body().path("code")).isEqualTo(status);
        assertThat(reply.body().path("code").stringValue()).isEqualTo(code);
        assertThat(reply.body().path("requestId").stringValue()).isNotBlank();
    }

    private static String previous(UUID previous) {
        return "{\"previousFlowId\":\"" + previous + "\"}";
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private long fileCount() throws IOException {
        try (var files = Files.list(fixtureDirectory)) {
            return files.count();
        }
    }

    static byte[] png(int color) throws IOException {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, color);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private static Path allowlist() {
        try {
            var path = Files.createTempFile("todayeat-upload-allowlist", ".txt");
            path.toFile().deleteOnExit();
            return path;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Reply(int status, JsonNode body) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageFixture {
        @Bean FailingStore fixtureImageStore() throws IOException {
            return new FailingStore(new FilesystemImageStore(fixtureDirectory));
        }
    }

    private record FailingStore(FilesystemImageStore delegate, AtomicBoolean failWrite, AtomicBoolean failDelete)
            implements ImageStore {
        FailingStore(FilesystemImageStore delegate) {
            this(delegate, new AtomicBoolean(), new AtomicBoolean());
        }
        @Override public void put(String key, byte[] image) throws IOException {
            if (failWrite.get()) throw new IOException("Synthetic write error");
            delegate.put(key, image);
        }
        @Override public byte[] read(String key) throws IOException { return delegate.read(key); }
        @Override public void delete(String key) throws IOException {
            if (failDelete.get()) throw new IOException("Synthetic delete error");
            delegate.delete(key);
        }
        @Override public List<String> keysCreatedBefore(Instant cutoff, int limit, Predicate<String> eligible)
                throws IOException {
            return delegate.keysCreatedBefore(cutoff, limit, eligible);
        }
    }
}
