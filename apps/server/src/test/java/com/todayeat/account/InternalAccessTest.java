package com.todayeat.account;

import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatCode;

class InternalAccessTest {
    private static final String LOOKUP_KEYS = "1:" + Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void openAccessAllowsAnyAuthenticatedAccountWithoutAllowlist() {
        var properties = new SessionProperties("wx0000000000000000", "synthetic-secret",
                LOOKUP_KEYS, 1, false, true, null);
        var access = new InternalAccess(properties);
        assertThatCode(() -> access.requireApproved(UUID.randomUUID())).doesNotThrowAnyException();
    }
}
