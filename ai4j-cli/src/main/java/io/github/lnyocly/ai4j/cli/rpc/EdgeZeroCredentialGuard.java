package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Edge-side pre-upload credential guard and private-memory isolation gate.
 *
 * <p>Mirrors the Hub {@code ZeroCredentialGuard} red line locally so plaintext model API keys,
 * Git PAT/passwords, SSH private keys and credential-embedded URLs never leave the Edge machine
 * in progress reports, evidence payloads, outcomes or escalation questions. Private personal
 * memory records are stripped before any remote upload.</p>
 */
final class EdgeZeroCredentialGuard {

    static final String ERROR_CODE = "ZERO_CREDENTIAL_VIOLATION";

    private static final Set<String> FORBIDDEN_FIELD_NAMES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "apikey", "openaiapikey", "anthropicapikey", "deepseekapikey", "dashscopeapikey",
                    "zhipuapikey", "moonshotapikey", "minimaxapikey", "jinaapikey", "modelapikey",
                    "providerapikey", "llmkey", "llmapikey", "gittoken", "githubtoken", "gitlabtoken",
                    "gitpassword", "gitcredentials", "gitcredential", "sshprivatekey", "privatekeypem",
                    "awssecretaccesskey")));

    private static final Pattern SK_KEY_PATTERN =
            Pattern.compile("(?i)(?:^|[\\s\"'=:;,({\\[])sk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{6,}");
    private static final Pattern GITHUB_TOKEN_PATTERN =
            Pattern.compile("(?:^|[\\s\"'=:;,({\\[])(?:ghp_[A-Za-z0-9]{10,}|gho_[A-Za-z0-9]{10,}|ghs_[A-Za-z0-9]{10,}|github_pat_[A-Za-z0-9_]{10,}|glpat-[A-Za-z0-9_-]{10,})");
    private static final Pattern PRIVATE_KEY_HEADER_PATTERN =
            Pattern.compile("-----BEGIN\\s+[A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern BASIC_AUTH_URL_PATTERN =
            Pattern.compile("(?i)https?://[^\\s/:@]+:[^\\s/@]+@[^\\s/]+");

    private EdgeZeroCredentialGuard() {
    }

    static final class CredentialViolationException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String errorCode;

        CredentialViolationException(String message) {
            super(message);
            this.errorCode = ERROR_CODE;
        }

        String getErrorCode() {
            return errorCode;
        }
    }

    /** Recursively rejects forbidden credential field names or plaintext secret patterns. */
    static void validatePayload(Object payload) {
        validateNode(payload, "$");
    }

    /**
     * Validates the payload and returns a deep copy with private personal-memory records filtered
     * out so they cannot be uploaded to a Hub center. Throws on any credential violation.
     */
    static Map<String, Object> sanitizeForUpload(Map<String, Object> payload) {
        if (payload == null) {
            return new LinkedHashMap<String, Object>();
        }
        validatePayload(payload);
        Object sanitized = sanitizeNode(payload);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) sanitized;
        return out;
    }

    static boolean isPrivateMemoryRecord(Object record) {
        if (!(record instanceof Map)) {
            return false;
        }
        Map<?, ?> map = (Map<?, ?>) record;
        if (isTruthy(map.get("private")) || isTruthy(map.get("privateSession"))
                || isTruthy(map.get("personal")) || isTruthy(map.get("personalMemory"))) {
            return true;
        }
        if (isPrivateString(map.get("scope")) || isPrivateString(map.get("visibility"))) {
            return true;
        }
        Object scopeKey = map.get("scopeKey");
        if (scopeKey != null) {
            String lower = String.valueOf(scopeKey).trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("private:") || lower.startsWith("personal:")
                    || lower.startsWith("local-private:") || lower.startsWith("local::")) {
                return true;
            }
        }
        Object metadata = map.get("metadata");
        return metadata instanceof Map && isPrivateMemoryRecord(metadata);
    }

    private static Object sanitizeNode(Object node) {
        if (node instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) node;
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                String norm = normalizeKey(key);
                if ("privatememory".equals(norm) || "personalmemory".equals(norm)) {
                    continue;
                }
                Object value = entry.getValue();
                if (value instanceof List) {
                    List<Object> filtered = new ArrayList<Object>();
                    for (Object item : (List<?>) value) {
                        if (isPrivateMemoryRecord(item)) {
                            continue;
                        }
                        filtered.add(sanitizeNode(item));
                    }
                    out.put(key, filtered);
                } else if (isPrivateMemoryRecord(value)) {
                    continue;
                } else {
                    out.put(key, sanitizeNode(value));
                }
            }
            return out;
        }
        if (node instanceof Collection) {
            List<Object> out = new ArrayList<Object>();
            for (Object item : (Collection<?>) node) {
                if (isPrivateMemoryRecord(item)) {
                    continue;
                }
                out.add(sanitizeNode(item));
            }
            return out;
        }
        return node;
    }

    private static void validateNode(Object node, String path) {
        if (node == null) {
            return;
        }
        if (node instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) node;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String rawKey = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                if (FORBIDDEN_FIELD_NAMES.contains(normalizeKey(rawKey))) {
                    throw new CredentialViolationException("Forbidden credential field '" + rawKey
                            + "' at " + path + " blocked before Edge upload");
                }
                validateNode(entry.getValue(), path + "." + rawKey);
            }
            return;
        }
        if (node instanceof Collection) {
            int idx = 0;
            for (Object item : (Collection<?>) node) {
                validateNode(item, path + "[" + idx + "]");
                idx++;
            }
            return;
        }
        if (node instanceof String) {
            scanString((String) node, path);
        }
    }

    private static void scanString(String value, String path) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (SK_KEY_PATTERN.matcher(value).find()) {
            throw new CredentialViolationException("Plaintext model API key ('sk-*') at " + path
                    + " blocked before Edge upload");
        }
        if (GITHUB_TOKEN_PATTERN.matcher(value).find()) {
            throw new CredentialViolationException("Plaintext Git PAT token at " + path
                    + " blocked before Edge upload");
        }
        if (PRIVATE_KEY_HEADER_PATTERN.matcher(value).find()) {
            throw new CredentialViolationException("SSH/PEM private key material at " + path
                    + " blocked before Edge upload");
        }
        if (BASIC_AUTH_URL_PATTERN.matcher(value).find()) {
            throw new CredentialViolationException("Credential-embedded Git/HTTP URL at " + path
                    + " blocked before Edge upload");
        }
    }

    private static boolean isTruthy(Object val) {
        return (val instanceof Boolean && ((Boolean) val).booleanValue())
                || (val != null && "true".equalsIgnoreCase(String.valueOf(val).trim()));
    }

    private static boolean isPrivateString(Object val) {
        if (val == null) {
            return false;
        }
        String s = String.valueOf(val).trim().toUpperCase(Locale.ROOT);
        return "PRIVATE".equals(s) || "PERSONAL".equals(s) || "LOCAL_PRIVATE".equals(s);
    }

    private static String normalizeKey(String key) {
        StringBuilder sb = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c != '_' && c != '-' && c != ' ') {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }
}
