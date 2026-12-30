package com.todayeat.quota;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalUserQuotaOverrideTest {
    private static final UUID APPROVED = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 29);

    @TempDir Path temp;

    @Test
    void staysOffWhenTheFileIsMissingOrDisabled() throws Exception {
        Path allowlist = allowlist(APPROVED);
        var missing = override(temp.resolve("missing.txt"), true, allowlist);
        assertThat(missing.bypassesPersonalLimit(APPROVED, DAY)).isFalse();

        Path disabled = temp.resolve("disabled.txt");
        Files.writeString(disabled, "enabled=false\n");
        assertThat(override(disabled, true, allowlist).bypassesPersonalLimit(APPROVED, DAY)).isFalse();
    }

    @Test
    void bypassesOnlyTheConfiguredAllowlistedAccountOnTheConfiguredDay() throws Exception {
        Path file = enabledFile("unlimited");
        Path allowlist = allowlist(APPROVED);
        Files.writeString(allowlist, APPROVED + "\n" + OTHER + "\n");
        var override = override(file, true, allowlist);
        assertThat(override.bypassesPersonalLimit(APPROVED, DAY)).isTrue();
        assertThat(override.bypassesPersonalLimit(OTHER, DAY)).isFalse();
        assertThat(override.bypassesPersonalLimit(APPROVED, DAY.plusDays(1))).isFalse();
        Files.writeString(allowlist, OTHER + "\n");
        assertThat(override.bypassesPersonalLimit(APPROVED, DAY)).isFalse();
    }

    @Test
    void refusesClientStyleOrUnapprovedConfiguration() throws Exception {
        Path file = enabledFile("unlimited");
        assertThat(override(file, false, allowlist(APPROVED)).bypassesPersonalLimit(APPROVED, DAY)).isFalse();
        assertThat(override(file, true, allowlist(OTHER)).bypassesPersonalLimit(APPROVED, DAY)).isFalse();
        assertThat(override(enabledFile("extra"), true, allowlist(APPROVED)).bypassesPersonalLimit(APPROVED, DAY)).isFalse();
    }

    private LocalUserQuotaOverride override(Path file, boolean internalAccess, Path allowlist) {
        return new LocalUserQuotaOverride(file.toString(), internalAccess, allowlist.toString());
    }

    private Path allowlist(UUID account) throws Exception {
        Path path = temp.resolve("allowlist-" + account + ".txt");
        Files.writeString(path, account + "\n");
        return path;
    }

    private Path enabledFile(String mode) throws Exception {
        Path path = temp.resolve("override-" + mode + ".txt");
        Files.writeString(path, """
                enabled=true
                day=%s
                account=%s
                mode=%s
                """.formatted(DAY, APPROVED, mode));
        return path;
    }
}
