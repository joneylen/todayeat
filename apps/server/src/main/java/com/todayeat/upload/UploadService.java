package com.todayeat.upload;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class UploadService {
    private static final Logger LOG = LoggerFactory.getLogger(UploadService.class);
    private static final Duration RETENTION = Duration.ofDays(7);
    private static final Duration ORPHAN_DELAY = Duration.ofHours(24);
    private static final Map<ApiError, String> FAILURE_REASONS = Map.of(
            ApiError.IMAGE_EXPIRED, "EXPIRED", ApiError.IMAGE_TOO_LARGE, "SIZE",
            ApiError.IMAGE_UNSUPPORTED, "FORMAT", ApiError.UPLOAD_FAILED, "STORAGE");
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final UploadRepository uploads;
    private final TransactionTemplate transactions;
    private final ObjectProvider<ImageStore> storeProvider;
    private final Clock clock;

    UploadService(UploadRepository uploads, TransactionTemplate transactions, ObjectProvider<ImageStore> storeProvider,
                  Clock clock) {
        this.uploads = uploads;
        this.transactions = transactions;
        this.storeProvider = storeProvider;
        this.clock = clock;
    }

    record Receipt(UUID flowId, int version, Instant expiresAt) {}
    record Cleanup(int expired, int orphaned, int failed) {}

    void start(UUID user, UUID flow, UUID previous) {
        if (flow.equals(previous)) {
            throw ApiError.INVALID_INPUT.exception();
        }
        transactions.executeWithoutResult(status -> {
            uploads.ensureFlow(flow, user, now());
            owned(user, flow, true);
            if (uploads.started(flow)) {
                return;
            }
            if (previous != null) {
                owned(user, previous, true);
                uploads.setState(previous, "CLOSED", now());
            }
            uploads.event(flow, "UPLOAD_START", "");
        });
    }

    Receipt upload(UUID user, UUID flow, Supplier<MultipartFile> part) {
        return receive(user, flow, () -> ImageValidation.validate(part.get()));
    }

    Receipt uploadBytes(UUID user, UUID flow, String filename, String contentType, byte[] bytes) {
        return receive(user, flow, () -> ImageValidation.validateBytes(filename, contentType, bytes));
    }

    private Receipt receive(UUID user, UUID flow, Supplier<ImageValidation.ValidImage> validator) {
        owned(user, flow, false);
        try {
            var prior = checkAccepting(user, flow, false);
            var image = validator.get();
            if (prior != null) {
                return replay(prior, image);
            }
            return write(user, flow, image);
        } catch (ApiException failure) {
            recordFailure(user, flow, failure.error());
            throw failure;
        }
    }

    public byte[] read(UUID user, UUID flow) {
        var image = checkAccepting(user, flow, false);
        if (image == null) {
            throw ApiError.RESOURCE_UNAVAILABLE.exception();
        }
        try {
            byte[] data = store().read(image.key());
            requireFresh(image);
            return data;
        } catch (IOException failure) {
            requireFresh(image);
            throw ApiError.UPLOAD_FAILED.exception();
        }
    }

    public byte[] fileHash(UUID user, UUID flow) {
        var image = checkAccepting(user, flow, false);
        if (image == null || image.hash() == null || image.hash().length != 32) {
            throw ApiError.RESOURCE_UNAVAILABLE.exception();
        }
        requireFresh(image);
        return image.hash().clone();
    }

    private Receipt write(UUID user, UUID flow, ImageValidation.ValidImage image) {
        ImageStore store = store();
        String key = UUID.randomUUID().toString();
        inFlight.add(key);
        try {
            store.put(key, image.data());
            return transactions.execute(status -> {
                var existing = checkAccepting(user, flow, true);
                if (existing != null) {
                    return replay(existing, image);
                }
                Instant uploadedAt = now();
                Instant expires = uploadedAt.plus(RETENTION);
                uploads.insertImage(flow, key, image.hash(), image.mime(), image.data().length, uploadedAt, expires);
                uploads.setState(flow, "UPLOADED", uploadedAt);
                return new Receipt(flow, 0, expires);
            });
        } catch (IOException failure) {
            throw ApiError.UPLOAD_FAILED.exception();
        } finally {
            // 在事务返回后检查数据库引用，避免误删已提交但返回失败的对象。
            try {
                deleteIfUnreferenced(store, key);
            } catch (IOException | RuntimeException failure) {
                LOG.warn("category=UPLOAD_ORPHAN_CLEANUP_PENDING");
            } finally {
                inFlight.remove(key);
            }
        }
    }

    private Receipt replay(UploadRepository.Image prior, ImageValidation.ValidImage image) {
        if (!Arrays.equals(prior.hash(), image.hash())) {
            throw ApiError.KEY_CONFLICT.exception();
        }
        return new Receipt(prior.flow(), 0, prior.expiresAt());
    }

    private UploadRepository.Image checkAccepting(UUID user, UUID flow, boolean lock) {
        var current = owned(user, flow, lock);
        if ("CLOSED".equals(current.state())) {
            throw ApiError.FLOW_CONFLICT.exception();
        }
        var image = uploads.image(flow).orElse(null);
        if (image != null) {
            requireFresh(image);
        }
        return image;
    }

    private void requireFresh(UploadRepository.Image image) {
        if (!"READY".equals(image.state()) || !now().isBefore(image.expiresAt())) {
            throw ApiError.IMAGE_EXPIRED.exception();
        }
    }

    private UploadRepository.Flow owned(UUID user, UUID flow, boolean lock) {
        return uploads.flow(flow, lock).filter(value -> value.owner().equals(user))
                .orElseThrow(ApiError.RESOURCE_UNAVAILABLE::exception);
    }

    private void recordFailure(UUID user, UUID flow, ApiError error) {
        String reason = FAILURE_REASONS.get(error);
        if (reason != null) {
            transactions.executeWithoutResult(status -> {
                owned(user, flow, true);
                uploads.event(flow, "UPLOAD_FAIL", reason);
            });
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3600000, initialDelay = 60000)
    void collectExpiredImages() {
        if (storeProvider.getIfAvailable() == null) return;
        try {
            Cleanup cleanup = cleanImages(100);
            if (cleanup.failed() > 0) LOG.warn("category=IMAGE_CLEANUP_PENDING count={}", cleanup.failed());
        } catch (IOException failure) {
            LOG.warn("category=IMAGE_CLEANUP_PENDING");
        }
    }

    Cleanup cleanImages(int limit) throws IOException {
        if (limit < 1) {
            throw new IllegalArgumentException("Cleanup limit must be positive");
        }
        ImageStore store = store();
        int expired = 0;
        int orphaned = 0;
        int failed = 0;
        Instant now = now();
        for (UUID flow : uploads.expiring(now, limit)) {
            String key = uploads.markPending(flow, now).orElse(null);
            if (key == null) {
                continue;
            }
            try {
                store.delete(key);
                uploads.markDeleted(flow, key);
                expired++;
            } catch (IOException failure) {
                failed++;
            }
        }
        for (String key : store.keysCreatedBefore(now.minus(ORPHAN_DELAY), limit,
                candidate -> !inFlight.contains(candidate) && !uploads.references(candidate))) {
            if (!inFlight.contains(key)) {
                try {
                    if (deleteIfUnreferenced(store, key)) {
                        orphaned++;
                    }
                } catch (IOException failure) {
                    failed++;
                }
            }
        }
        return new Cleanup(expired, orphaned, failed);
    }

    private boolean deleteIfUnreferenced(ImageStore store, String key) throws IOException {
        if (uploads.references(key)) {
            return false;
        }
        store.delete(key);
        return true;
    }

    private ImageStore store() {
        ImageStore store = storeProvider.getIfAvailable();
        if (store == null) {
            throw ApiError.UPLOAD_FAILED.exception();
        }
        return store;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
