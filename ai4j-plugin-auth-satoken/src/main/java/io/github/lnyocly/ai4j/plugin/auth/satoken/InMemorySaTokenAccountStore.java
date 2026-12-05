package io.github.lnyocly.ai4j.plugin.auth.satoken;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-memory {@link SaTokenAccountStore} storing per-user salted PBKDF2-HMAC-SHA256
 * password hashes (never plaintext passwords) partitioned strictly by {@code tenantId}.
 */
public final class InMemorySaTokenAccountStore implements SaTokenAccountStore {

    private static final String PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int PBKDF2_ITERATIONS = 10_000;
    private static final int PBKDF2_KEY_BITS = 256;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final Map<String, AccountRecord> byTenantAndUsername = new ConcurrentHashMap<String, AccountRecord>();
    private final Map<String, AuthPrincipal> byTenantAndPrincipalId = new ConcurrentHashMap<String, AuthPrincipal>();

    /** Registers or replaces a tenant account with a salted PBKDF2 password hash. */
    public InMemorySaTokenAccountStore registerAccount(String username, String rawPassword, AuthPrincipal principal) {
        if (principal == null) {
            throw new IllegalArgumentException("principal is required");
        }
        String normUser = HarnessSupport.requireText(username, "username");
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new IllegalArgumentException("password must not be empty");
        }
        byte[] salt = new byte[16];
        SECURE_RANDOM.nextBytes(salt);
        byte[] hash = derivePasswordHash(rawPassword, salt);
        String tenantId = principal.getTenantId();
        AccountRecord record = new AccountRecord(principal, salt, hash);
        byTenantAndUsername.put(compositeKey(tenantId, normUser), record);
        byTenantAndPrincipalId.put(compositeKey(tenantId, principal.getPrincipalId()), principal);
        return this;
    }

    @Override
    public Optional<AuthPrincipal> verifyPassword(String tenantId, String username, String password) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normUser = HarnessSupport.trimToNull(username);
        if (normUser == null || password == null || password.isEmpty()) {
            return Optional.empty();
        }
        AccountRecord record = byTenantAndUsername.get(compositeKey(normTenant, normUser));
        if (record == null) {
            return Optional.empty();
        }
        byte[] candidate = derivePasswordHash(password, record.salt);
        if (!MessageDigest.isEqual(record.passwordHash, candidate)) {
            return Optional.empty();
        }
        return Optional.of(record.principal);
    }

    @Override
    public Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normId = HarnessSupport.trimToNull(principalId);
        if (normId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byTenantAndPrincipalId.get(compositeKey(normTenant, normId)));
    }

    @Override
    public List<AuthPrincipal> listPrincipalsByDepartment(String tenantId, String departmentId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normDept = HarnessSupport.trimToNull(departmentId);
        if (normDept == null) {
            return Collections.emptyList();
        }
        List<AuthPrincipal> result = new ArrayList<AuthPrincipal>();
        for (AuthPrincipal principal : byTenantAndPrincipalId.values()) {
            if (normTenant.equals(principal.getTenantId()) && normDept.equals(principal.getDepartmentId())) {
                result.add(principal);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static String compositeKey(String tenantId, String key) {
        return tenantId + "\u0000" + key;
    }

    private static byte[] derivePasswordHash(String password, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM);
            return factory.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 unavailable", error);
        } finally {
            spec.clearPassword();
        }
    }

    private static final class AccountRecord {
        private final AuthPrincipal principal;
        private final byte[] salt;
        private final byte[] passwordHash;

        private AccountRecord(AuthPrincipal principal, byte[] salt, byte[] passwordHash) {
            this.principal = principal;
            this.salt = salt;
            this.passwordHash = passwordHash;
        }
    }
}
