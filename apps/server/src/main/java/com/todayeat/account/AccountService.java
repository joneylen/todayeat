package com.todayeat.account;

import com.todayeat.common.ApiError;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AccountService {
    private final SessionProperties properties;
    private final AccountRepository accounts;
    private final TransactionTemplate transactions;

    AccountService(SessionProperties properties, AccountRepository accounts, TransactionTemplate transactions) {
        this.properties = properties;
        this.accounts = accounts;
        this.transactions = transactions;
    }

    UUID resolve(String openid) {
        var lookups = new LinkedHashMap<Long, byte[]>();
        properties.keys().forEach((version, key) -> lookups.put(version, digest(key, openid)));
        try {
            return transactions.execute(status -> resolveInTransaction(lookups));
        } catch (DuplicateKeyException conflict) {
            // 读取新事务的已提交账户，避免 REPEATABLE READ 下继续使用冲突前的快照。
            return transactions.execute(status -> resolveInTransaction(lookups));
        }
    }

    private UUID resolveInTransaction(Map<Long, byte[]> lookups) {
        String appId = properties.appId();
        long writeVersion = properties.writeVersion();
        var matches = lookups.entrySet().stream()
                .flatMap(entry -> accounts.find(appId, entry.getKey(), entry.getValue()).stream()).toList();
        if (matches.size() > 1) {
            throw ApiError.SERVICE_UNAVAILABLE.exception();
        }
        if (matches.isEmpty()) {
            UUID id = UUID.randomUUID();
            accounts.insert(id, appId, writeVersion, lookups.get(writeVersion));
            return id;
        }
        var existing = matches.getFirst();
        if (existing.version() != writeVersion) {
            accounts.rotate(existing, writeVersion, lookups.get(writeVersion));
        }
        return existing.id();
    }

    private byte[] digest(byte[] key, String openid) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal((properties.appId() + "\n" + openid).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Identity digest unavailable", failure);
        }
    }
}
