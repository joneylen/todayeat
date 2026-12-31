package com.todayeat.upload;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

final class CloudRunImageStore implements ImageStore, CloudObjectFetcher {
    private static final String IMAGE_PREFIX = "todayeat-images/";
    private final CloudRunStorageClient client;
    private final String cloudPrefix;

    CloudRunImageStore(CloudRunStorageClient client, String bucket) {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("Missing object storage bucket");
        }
        this.client = client;
        this.cloudPrefix = "cloud://" + client.cloudEnv() + "." + bucket.strip() + "/";
    }

    @Override
    public void put(String key, byte[] image) throws IOException {
        client.upload(IMAGE_PREFIX + checkedKey(key), image);
    }

    @Override
    public byte[] read(String key) throws IOException {
        return client.download(fileId(IMAGE_PREFIX + checkedKey(key)));
    }

    @Override
    public void delete(String key) throws IOException {
        client.delete(fileId(IMAGE_PREFIX + checkedKey(key)));
    }

    @Override
    public List<String> keysCreatedBefore(Instant cutoff, int limit, Predicate<String> eligible) {
        return List.of();
    }

    @Override
    public byte[] fetchUpload(String fileId) throws IOException {
        return client.download(checkedUpload(fileId));
    }

    @Override
    public void deleteUpload(String fileId) throws IOException {
        client.delete(checkedUpload(fileId));
    }

    private String fileId(String path) {
        return cloudPrefix + path;
    }

    private String checkedUpload(String fileId) {
        if (fileId == null || fileId.length() > 512 || !fileId.startsWith(cloudPrefix)) {
            throw new IllegalArgumentException("Invalid object fileId");
        }
        String path = fileId.substring(cloudPrefix.length());
        if (path.isEmpty() || path.startsWith("/") || path.contains("//") || path.contains("..")
                || path.indexOf('\0') >= 0 || path.length() > 300) {
            throw new IllegalArgumentException("Invalid object path");
        }
        return fileId;
    }

    private static String checkedKey(String key) {
        try {
            if (UUID.fromString(key).toString().equals(key)) {
                return key;
            }
        } catch (IllegalArgumentException invalid) {
            // 内部对象键只接受标准 UUID。
        }
        throw new IllegalArgumentException("Invalid internal object key");
    }
}
