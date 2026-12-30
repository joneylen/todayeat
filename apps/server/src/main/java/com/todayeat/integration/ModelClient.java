package com.todayeat.integration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public interface ModelClient {
    enum Dispatch { SENT, NOT_SENT, UNKNOWN }

    record Input(UUID operationId, UUID attemptId, int sequence, String kind, int baseVersion, byte[] image,
                 List<String> items, Instant deadline, String validationFeedback, String schemaVersion, JsonNode context) {}

    record Evidence(Dispatch dispatch, String type, String reference, Instant at) {}

    record Reply(Evidence evidence, JsonNode output, String failure, boolean temporary, JsonNode usage) {}

    // Invoke the guard at outbound handoff, after any local preparation or queue wait.
    Reply call(Input input, Runnable handoffGuard);

    String model();
}
