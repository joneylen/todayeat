package com.todayeat.account;

import com.todayeat.common.ApiError;
import com.todayeat.common.BinaryValues;
import com.todayeat.integration.WeChatClient;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
class SessionService {
    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final WeChatClient weChat;
    private final AccountService accounts;
    private final InternalAccess access;
    private final SessionRepository sessions;
    private final Clock clock;

    SessionService(WeChatClient weChat, AccountService accounts, InternalAccess access, SessionRepository sessions,
                   Clock clock) {
        this.weChat = weChat;
        this.accounts = accounts;
        this.access = access;
        this.sessions = sessions;
        this.clock = clock;
    }

    record IssuedSession(String token, Instant expiresAt) {}

    IssuedSession login(String code) {
        return issue(accounts.resolve(weChat.exchange(code)));
    }

    // Cloud run trusted openid: only reachable when explicitly enabled and only for requests carrying
    // WeChat-injected headers; ordinary logins still exchange the code through WeChatClient.
    IssuedSession loginWithOpenid(String openid) {
        if (openid == null || openid.isBlank() || openid.length() > 128) {
            throw ApiError.LOGIN_CODE_INVALID.exception();
        }
        return issue(accounts.resolve(openid.strip()));
    }

    private IssuedSession issue(UUID account) {
        access.requireApproved(account);
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant expiresAt = clock.instant().truncatedTo(ChronoUnit.MILLIS).plus(LIFETIME);
        sessions.insert(hash(token), account, expiresAt);
        return new IssuedSession(token, expiresAt);
    }

    UUID authenticate(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw ApiError.SESSION_EXPIRED.exception();
        }
        String token = authorization.substring(7);
        if (!TOKEN.matcher(token).matches()) {
            throw ApiError.SESSION_EXPIRED.exception();
        }
        UUID account = sessions.findActive(hash(token), clock.instant())
                .orElseThrow(ApiError.SESSION_EXPIRED::exception);
        access.requireApproved(account);
        return account;
    }

    private byte[] hash(String token) {
        return BinaryValues.sha256(token.getBytes(StandardCharsets.US_ASCII));
    }
}
