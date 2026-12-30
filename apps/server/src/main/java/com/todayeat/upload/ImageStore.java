package com.todayeat.upload;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

public interface ImageStore {
    void put(String key, byte[] image) throws IOException;
    byte[] read(String key) throws IOException;

    /** Returns only after the object is confirmed absent. */
    void delete(String key) throws IOException;

    List<String> keysCreatedBefore(Instant cutoff, int limit, Predicate<String> eligible) throws IOException;
}
