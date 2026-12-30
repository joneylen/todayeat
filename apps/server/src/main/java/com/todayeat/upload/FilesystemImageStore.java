package com.todayeat.upload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/** Private local development storage. It is never exposed as a web resource. */
public final class FilesystemImageStore implements ImageStore {
    private final Path directory;

    public FilesystemImageStore(Path directory) throws IOException {
        this.directory = Files.createDirectories(directory).toRealPath();
    }

    @Override
    public void put(String key, byte[] image) throws IOException {
        Files.write(path(key), image, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    @Override
    public byte[] read(String key) throws IOException {
        Path path = path(key);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Image object is unavailable");
        }
        return Files.readAllBytes(path);
    }

    @Override
    public void delete(String key) throws IOException {
        Path path = path(key);
        Files.deleteIfExists(path);
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Could not confirm image removal");
        }
    }

    @Override
    public List<String> keysCreatedBefore(Instant cutoff, int limit, Predicate<String> eligible) throws IOException {
        var found = new ArrayList<String>();
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (validKey(name)) {
                    try {
                        var attributes = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (attributes.isRegularFile() && attributes.lastModifiedTime().toInstant().isBefore(cutoff)
                                && eligible.test(name)) {
                            found.add(name);
                        }
                    } catch (NoSuchFileException concurrentRemoval) {
                        continue;
                    }
                }
                if (found.size() >= limit) {
                    break;
                }
            }
        }
        return found;
    }

    private Path path(String key) {
        if (!validKey(key)) {
            throw new IllegalArgumentException("Invalid internal object key");
        }
        return directory.resolve(key);
    }

    private boolean validKey(String key) {
        try {
            return UUID.fromString(key).toString().equals(key);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
