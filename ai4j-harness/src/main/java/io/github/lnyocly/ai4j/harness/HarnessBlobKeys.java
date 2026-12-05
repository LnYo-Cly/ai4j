package io.github.lnyocly.ai4j.harness;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Strict key validation, tenant isolation enforcement, and SHA-256 addressing
 * helpers for {@link HarnessBlobStore}.
 *
 * <p>Every blob is addressed by canonical key
 * {@code <tenantId>/<harnessId>/<sha256>} where each path segment is validated
 * against path separators, {@code ..}, leading dots, and control characters to
 * prevent path traversal and cross-tenant reads.</p>
 */
public final class HarnessBlobKeys {

    public static final String ERROR_BLOB_TENANT_VIOLATION = "BLOB_TENANT_VIOLATION";
    public static final String ERROR_BLOB_PATH_TRAVERSAL = "BLOB_PATH_TRAVERSAL";
    public static final String ERROR_BLOB_NOT_FOUND = "BLOB_NOT_FOUND";

    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:@-]{0,127}$");
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private HarnessBlobKeys() {
    }

    public static String requireSafeTenantId(String tenantId) {
        return requireSafeSegment(tenantId, "tenantId");
    }

    public static String requireSafeHarnessId(String harnessId) {
        return requireSafeSegment(harnessId, "harnessId");
    }

    public static String requireSafeSha256(String sha256) {
        if (sha256 == null) {
            throw new HarnessValidationException("blob sha256 is required");
        }
        String normalized = sha256.trim().toLowerCase(Locale.ROOT);
        if (containsTraversalChars(normalized) || !SHA256_HEX.matcher(normalized).matches()) {
            throw new HarnessConflictException(ERROR_BLOB_PATH_TRAVERSAL,
                    "illegal blob sha256 digest: " + sha256);
        }
        return normalized;
    }

    public static String requireSafeSegment(String raw, String label) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new HarnessValidationException(label + " is required");
        }
        String trimmed = raw.trim();
        if (containsTraversalChars(trimmed) || !SAFE_SEGMENT.matcher(trimmed).matches()) {
            throw new HarnessConflictException(ERROR_BLOB_PATH_TRAVERSAL,
                    "illegal blob path segment for " + label + ": " + raw);
        }
        return trimmed;
    }

    public static String storageKey(String tenantId, String harnessId, String sha256) {
        return requireSafeTenantId(tenantId) + "/"
                + requireSafeHarnessId(harnessId) + "/"
                + requireSafeSha256(sha256);
    }

    /**
     * Verifies that {@code record} belongs to {@code expectedTenantId} and that
     * its {@code storageKey} matches the canonical {@code tenantId/harnessId/sha256}.
     */
    public static void assertTenantMatch(String expectedTenantId, HarnessBlobRecord record) {
        String callerTenant = requireSafeTenantId(expectedTenantId);
        if (record == null) {
            throw new HarnessValidationException("blob record is required");
        }
        String recordTenant = requireSafeTenantId(record.getTenantId());
        if (!callerTenant.equals(recordTenant)) {
            throw new HarnessConflictException(ERROR_BLOB_TENANT_VIOLATION,
                    "cross-tenant blob access denied: caller tenant " + callerTenant
                            + " cannot access blob owned by tenant " + recordTenant);
        }
        String expectedKey = storageKey(recordTenant, record.getHarnessId(), record.getSha256());
        if (record.getStorageKey() != null && !expectedKey.equals(record.getStorageKey())) {
            if (containsTraversalChars(record.getStorageKey())
                    || !record.getStorageKey().startsWith(callerTenant + "/")) {
                throw new HarnessConflictException(ERROR_BLOB_TENANT_VIOLATION,
                        "blob storage key violates tenant boundary: " + record.getStorageKey());
            }
        }
    }

    public static String sha256Hex(byte[] content) {
        byte[] bytes = content == null ? new byte[0] : content;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(bytes);
            char[] out = new char[hashed.length * 2];
            for (int i = 0; i < hashed.length; i++) {
                int v = hashed[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    static boolean containsTraversalChars(String value) {
        if (value == null) {
            return true;
        }
        if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0
                || value.indexOf('\0') >= 0 || value.contains("..")
                || value.startsWith(".")) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }
}
