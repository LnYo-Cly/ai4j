package io.github.lnyocly.ai4j.harness.peer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared cryptographic integrity, least-privilege capability, loopback bind, and non-monetary
 * quota validation utilities for cross-employee single-expert A2A services ({@code T20/T21/T22}).
 */
public final class A2aPayloadIntegrityGuard {

    public static final String ERROR_SHARED_INSTANCE_FORBIDDEN = "SHARED_INSTANCE_FORBIDDEN";
    public static final String ERROR_EXPERT_OFFLINE = "EXPERT_OFFLINE";
    public static final String ERROR_GRANT_REVOKED = "GRANT_REVOKED";
    public static final String ERROR_GRANT_EXPIRED = "GRANT_EXPIRED";
    public static final String ERROR_GRANT_NOT_FOUND = "GRANT_NOT_FOUND";
    public static final String ERROR_QUOTA_EXHAUSTED = "QUOTA_EXHAUSTED";
    public static final String ERROR_CONCURRENCY_LIMIT_EXCEEDED = "CONCURRENCY_LIMIT_EXCEEDED";
    public static final String ERROR_PAYLOAD_DIGEST_MISMATCH = "PAYLOAD_DIGEST_MISMATCH";
    public static final String ERROR_CAPABILITY_FORBIDDEN = "CAPABILITY_FORBIDDEN";
    public static final String ERROR_NON_LOOPBACK_BIND_FORBIDDEN = "NON_LOOPBACK_BIND_FORBIDDEN";
    public static final String ERROR_MONETARY_FIELD_FORBIDDEN = "MONETARY_FIELD_FORBIDDEN";
    public static final String ERROR_IDEMPOTENCY_KEY_REQUIRED = "IDEMPOTENCY_KEY_REQUIRED";
    public static final String ERROR_IDEMPOTENCY_PAYLOAD_MISMATCH = "IDEMPOTENCY_PAYLOAD_MISMATCH";
    public static final String ERROR_SERVICE_NOT_FOUND = "SERVICE_NOT_FOUND";
    public static final String ERROR_SERVICE_OWNER_REQUIRED = "SERVICE_OWNER_REQUIRED";
    public static final String ERROR_INVOCATION_NOT_FOUND = "INVOCATION_NOT_FOUND";
    public static final String ERROR_INVOCATION_FORBIDDEN = "INVOCATION_FORBIDDEN";
    public static final String ERROR_INVOCATION_ALREADY_TERMINAL = "INVOCATION_ALREADY_TERMINAL";
    public static final String ERROR_DEFINITION_SHARE_NOT_INVOKABLE = "DEFINITION_SHARE_NOT_INVOKABLE";
    public static final String ERROR_PROJECT_MEMBERSHIP_REQUIRED = "PROJECT_MEMBERSHIP_REQUIRED";

    private static final Pattern HEX_64 = Pattern.compile("^[0-9a-f]{64}$");

    private static final Set<String> FORBIDDEN_WRITE_TOOLS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "sql_write", "sql_mutate", "sql_exec", "db_mutate", "db_write", "db_delete",
                    "file_write", "write_file", "delete_file", "fs_write", "fs_delete",
                    "shell_exec", "exec_shell", "bash_exec", "run_command", "run_shell",
                    "git_push", "deploy_prod", "mutate_state"
            )));

    private static final Set<String> FORBIDDEN_WRITE_TOKENS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "write", "mutate", "delete", "drop", "truncate", "shell", "exec", "chmod", "chown"
            )));

    private static final Set<String> FORBIDDEN_MONETARY_KEYS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "price", "unitprice", "cost", "budget", "currency", "billingrate",
                    "fee", "amountusd", "amountcny", "creditcost", "monetarylimit", "pricetag"
            )));

    private A2aPayloadIntegrityGuard() {
    }

    /** Computes lowercase 64-char hex SHA-256 over raw bytes. */
    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes == null ? new byte[0] : bytes);
            char[] out = new char[digest.length * 2];
            final char[] hex = "0123456789abcdef".toCharArray();
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                out[i * 2] = hex[v >>> 4];
                out[i * 2 + 1] = hex[v & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable in JVM", ex);
        }
    }

    /** Computes lowercase 64-char hex SHA-256 over UTF-8 string bytes. */
    public static String sha256Hex(String utf8) {
        return sha256Hex(utf8 == null ? new byte[0] : utf8.getBytes(StandardCharsets.UTF_8));
    }

    /** Formats a canonical {@code sha256:<64-hex>} digest for raw bytes. */
    public static String formatDigest(byte[] bytes) {
        return "sha256:" + sha256Hex(bytes);
    }

    /** Normalizes a digest string by stripping optional {@code sha256:} prefix and validating 64 hex chars. */
    public static String normalizeDigestHex(String rawDigest) {
        if (rawDigest == null) {
            return null;
        }
        String trimmed = rawDigest.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("sha256:")) {
            trimmed = trimmed.substring("sha256:".length()).trim();
        }
        return HEX_64.matcher(trimmed).matches() ? trimmed : null;
    }

    /** Constant-time SHA-256 verification over the exact received payload bytes. */
    public static boolean verifyPayloadDigest(byte[] payloadBytes, String expectedDigest) {
        String expectedHex = normalizeDigestHex(expectedDigest);
        if (expectedHex == null) {
            return false;
        }
        String actualHex = sha256Hex(payloadBytes);
        return MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.US_ASCII),
                actualHex.getBytes(StandardCharsets.US_ASCII));
    }

    /** Constant-time SHA-256 verification over exact UTF-8 string bytes. */
    public static boolean verifyPayloadDigest(String utf8Payload, String expectedDigest) {
        byte[] bytes = utf8Payload == null ? new byte[0] : utf8Payload.getBytes(StandardCharsets.UTF_8);
        return verifyPayloadDigest(bytes, expectedDigest);
    }

    /** Returns true if a tool name represents a forbidden write, mutation, or shell execution capability. */
    public static boolean isForbiddenWriteTool(String toolName) {
        if (toolName == null) {
            return true;
        }
        String normalized = toolName.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (normalized.isEmpty()) {
            return true;
        }
        if (FORBIDDEN_WRITE_TOOLS.contains(normalized)) {
            return true;
        }
        String[] segments = normalized.split("[_.:/]+");
        for (String segment : segments) {
            if (FORBIDDEN_WRITE_TOKENS.contains(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether a requested tool is permitted under a read-only {@code allowedTools} allowlist.
     * Both explicit write/mutation tools and tools absent from the allowlist are rejected.
     */
    public static boolean isToolPermitted(String requestedTool, Collection<String> allowedTools) {
        if (requestedTool == null || requestedTool.trim().isEmpty()) {
            return false;
        }
        if (isForbiddenWriteTool(requestedTool)) {
            return false;
        }
        if (allowedTools == null || allowedTools.isEmpty()) {
            return false;
        }
        String target = requestedTool.trim().toLowerCase(Locale.ROOT);
        for (String allowed : allowedTools) {
            if (allowed != null && target.equals(allowed.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Enforces strict {@code 127.0.0.1} loopback-only bind addresses for local inbound A2A servers.
     * Rejects {@code 0.0.0.0}, {@code ::}, wildcard, LAN, and external hosts.
     */
    public static String requireLoopbackBindHost(String requestedHost) {
        if (requestedHost == null || requestedHost.trim().isEmpty()) {
            return "127.0.0.1";
        }
        String trimmed = requestedHost.trim().toLowerCase(Locale.ROOT);
        if ("127.0.0.1".equals(trimmed) || "localhost".equals(trimmed)) {
            return "127.0.0.1";
        }
        if ("::1".equals(trimmed) || "[::1]".equals(trimmed)) {
            return "::1";
        }
        throw new IllegalArgumentException(
                ERROR_NON_LOOPBACK_BIND_FORBIDDEN
                        + ": Inbound A2A server must bind strictly to 127.0.0.1 loopback (rejected host: "
                        + requestedHost + ")");
    }

    /** Returns true if a host string is strictly loopback ({@code 127.0.0.1}, {@code localhost}, {@code ::1}). */
    public static boolean isLoopbackHost(String host) {
        if (host == null || host.trim().isEmpty()) {
            return false;
        }
        String trimmed = host.trim().toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(trimmed)
                || "localhost".equals(trimmed)
                || "::1".equals(trimmed)
                || "[::1]".equals(trimmed);
    }

    /**
     * Enforces D22 non-monetary quota honesty: returns the offending key name if any monetary/pricing
     * field is present in the request map, or {@code null} when clean.
     */
    public static String findForbiddenMonetaryField(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String canonical = entry.getKey().trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
            if (FORBIDDEN_MONETARY_KEYS.contains(canonical)) {
                return entry.getKey();
            }
        }
        return null;
    }
}
