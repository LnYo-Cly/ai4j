package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.TenantContext;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Cryptographic helpers for Hub managed account passwords (PBKDF2-HMAC-SHA256),
 * temporary bootstrap {@code root} passwords, PKCE challenges, and tenant-tagged opaque session tokens.
 */
final class HubPasswordCrypto {

    static final String SESSION_TOKEN_PREFIX = "ahub_";
    private static final String PBKDF2_ALGO = "PBKDF2WithHmacSHA256";
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int PBKDF2_KEY_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final char[] PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%^&*".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private HubPasswordCrypto() {
    }

    static String hashPassword(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new IllegalArgumentException("password must not be empty");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(rawPassword.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS);
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        return "pbkdf2_sha256$" + PBKDF2_ITERATIONS + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(derived);
    }

    static boolean verifyPassword(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null || !storedHash.startsWith("pbkdf2_sha256$")) {
            return false;
        }
        String[] parts = storedHash.split("\\$");
        if (parts.length != 4) {
            return false;
        }
        int iterations;
        try {
            iterations = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            return false;
        }
        if (iterations < 10_000 || iterations > 1_000_000) {
            return false;
        }
        byte[] salt;
        byte[] expected;
        try {
            Base64.Decoder dec = Base64.getUrlDecoder();
            salt = dec.decode(parts[2]);
            expected = dec.decode(parts[3]);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        byte[] actual = pbkdf2(rawPassword.toCharArray(), salt, iterations, expected.length * 8);
        return MessageDigest.isEqual(expected, actual);
    }

    static String generateInitialPassword(int length) {
        int len = Math.max(12, length);
        char[] out = new char[len];
        for (int i = 0; i < len; i++) {
            out[i] = PASSWORD_ALPHABET[RANDOM.nextInt(PASSWORD_ALPHABET.length)];
        }
        return new String(out);
    }

    static String generateOpaqueSecret(String prefix, int numBytes) {
        byte[] bytes = new byte[Math.max(16, numBytes)];
        RANDOM.nextBytes(bytes);
        return (prefix == null ? "" : prefix) + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Mints a tenant-tagged session token ({@code ahub_<b64(tenantId)>.<secret>}) so RLS lookup always has tenantId. */
    static String issueSessionToken(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String tenantPart = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(normTenant.getBytes(StandardCharsets.UTF_8));
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String secretPart = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return SESSION_TOKEN_PREFIX + tenantPart + "." + secretPart;
    }

    /** Extracts the normalized tenant ID from an {@code ahub_*} token, or returns {@code null} if not a Hub token. */
    static String extractTenantFromSessionToken(String rawToken) {
        if (rawToken == null) {
            return null;
        }
        String trimmed = rawToken.trim();
        if (!trimmed.startsWith(SESSION_TOKEN_PREFIX)) {
            return null;
        }
        int dot = trimmed.indexOf('.', SESSION_TOKEN_PREFIX.length());
        if (dot <= SESSION_TOKEN_PREFIX.length() || dot >= trimmed.length() - 1) {
            return null;
        }
        String encodedTenant = trimmed.substring(SESSION_TOKEN_PREFIX.length(), dot);
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(encodedTenant);
            String decoded = new String(bytes, StandardCharsets.UTF_8);
            return TenantContext.normalizeTenantId(decoded);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String sha256Hex(String value) {
        return HarnessDigests.sha256Hex(value == null ? "" : value);
    }

    static String pkceS256Challenge(String codeVerifier) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int keyBits) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBits);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance(PBKDF2_ALGO);
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("PBKDF2 password hashing failed", ex);
        } finally {
            spec.clearPassword();
        }
    }
}
