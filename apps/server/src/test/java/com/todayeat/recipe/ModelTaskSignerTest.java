package com.todayeat.recipe;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class ModelTaskSignerTest {
    private static final String SECRET = "unit-test-model-task-secret-value";

    @Test
    void acceptsMatchingTicketAndRejectsTampering() {
        String signature = ModelTaskSigner.ticket(SECRET, "task", "operation", "attempt", "RECOGNIZE",
                "hy4-flash", "abc", 1000L, "wx3d07daa33a436854");
        assertThat(ModelTaskSigner.same(signature, ModelTaskSigner.ticket(SECRET, "task", "operation", "attempt",
                "RECOGNIZE", "hy4-flash", "abc", 1000L, "wx3d07daa33a436854"))).isTrue();
        assertThat(ModelTaskSigner.same(signature, ModelTaskSigner.ticket(SECRET, "task", "operation", "attempt",
                "RECOGNIZE", "hy4-flash", "abd", 1000L, "wx3d07daa33a436854"))).isFalse();
        assertThat(ModelTaskSigner.same(signature, ModelTaskSigner.ticket("other-secret-value-not-the-same!!",
                "task", "operation", "attempt", "RECOGNIZE", "hy4-flash", "abc", 1000L, "wx3d07daa33a436854"))).isFalse();
    }

    @Test
    void canonicalOutputDigestIgnoresKeyOrder() {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var left = json.readTree("{\"name\":\"蛋\",\"items\":[\"鸡蛋\"]}");
        var right = json.readTree("{\"items\":[\"鸡蛋\"],\"name\":\"蛋\"}");
        assertThat(ModelTaskSigner.outputDigest(json, left)).isEqualTo(ModelTaskSigner.outputDigest(json, right));
        assertThat(ModelTaskSigner.canonical(json, left)).isEqualTo("{\"items\":[\"鸡蛋\"],\"name\":\"蛋\"}");
    }

    @Test
    void resultSignatureBindsOutputAndFailure() {
        String signature = ModelTaskSigner.result(SECRET, "task", "operation", "GENERATE", "hy4-flash",
                "digest", "outdigest", "", 2000L);
        assertThat(ModelTaskSigner.same(signature, ModelTaskSigner.result(SECRET, "task", "operation", "GENERATE",
                "hy4-flash", "digest", "outdigest", "", 2000L))).isTrue();
        assertThat(ModelTaskSigner.same(signature, ModelTaskSigner.result(SECRET, "task", "operation", "GENERATE",
                "hy4-flash", "digest", "changed", "", 2000L))).isFalse();
        assertThat(ModelTaskSigner.same(signature, ModelTaskSigner.result(SECRET, "task", "operation", "GENERATE",
                "deepseek-v4.1-flash", "digest", "outdigest", "", 2000L))).isFalse();
    }
}
