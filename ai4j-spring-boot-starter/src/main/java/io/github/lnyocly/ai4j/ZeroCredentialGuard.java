package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Enforces the Zero-Credential Center red line across all Control Plane write payloads
 * and node responses: actively rejects model API keys, Git tokens/passwords, and SSH
 * private keys without ever echoing rejected secrets in error messages.
 */
final class ZeroCredentialGuard {

    private static final Set<String> FORBIDDEN_FIELD_NAMES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "apikey",
                    "openaiapikey",
                    "anthropicapikey",
                    "deepseekapikey",
                    "dashscopeapikey",
                    "zhipuapikey",
                    "moonshotapikey",
                    "minimaxapikey",
                    "jinaapikey",
                    "modelapikey",
                    "providerapikey",
                    "llmkey",
                    "llmapikey",
                    "gittoken",
                    "githubtoken",
                    "gitlabtoken",
                    "gitpassword",
                    "gitcredentials",
                    "gitcredential",
                    "sshprivatekey",
                    "privatekeypem",
                    "awssecretaccesskey"
            )));

    private static final Pattern SK_KEY_PATTERN =
            Pattern.compile("(?i)(?:^|[\\s\"'=:;,({\\[])sk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{6,}");
    private static final Pattern GITHUB_TOKEN_PATTERN =
            Pattern.compile("(?:^|[\\s\"'=:;,({\\[])(?:ghp_[A-Za-z0-9]{10,}|gho_[A-Za-z0-9]{10,}|ghs_[A-Za-z0-9]{10,}|github_pat_[A-Za-z0-9_]{10,}|glpat-[A-Za-z0-9_-]{10,})");
    private static final Pattern PRIVATE_KEY_HEADER_PATTERN =
            Pattern.compile("-----BEGIN\\s+[A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern BASIC_AUTH_URL_PATTERN =
            Pattern.compile("(?i)https?://[^\\s/:@]+:[^\\s/@]+@[^\\s/]+");

    private ZeroCredentialGuard() {
    }

    /**
     * Recursively inspects a request payload map/list/string and throws
     * {@link HarnessValidationException} with {@code ZERO_CREDENTIAL_VIOLATION}
     * if any forbidden credential key or plaintext secret pattern is detected.
     */
    static void validatePayload(Object payload) {
        validateNode(payload, "$", false);
    }

    /**
     * Validates a login payload where top-level {@code password} / {@code token} are
     * legitimate auth credentials while still rejecting model API keys, Git credentials,
     * SSH private keys, and plaintext {@code sk-} tokens anywhere in the request.
     */
    static void validateLoginPayload(Object payload) {
        validateNode(payload, "$", true);
    }

    /** Ensures no raw node credential token is ever echoed back in HTTP responses. */
    static FleetNodeRecord sanitizeNode(FleetNodeRecord node) {
        if (node == null) {
            return null;
        }
        return node.toBuilder().credentialToken(null).build();
    }

    private static void validateNode(Object node, String path, boolean loginPayload) {
        if (node == null) {
            return;
        }
        if (node instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) node;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String rawKey = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                String normalizedKey = normalizeKey(rawKey);
                String childPath = path + "." + rawKey;
                if (FORBIDDEN_FIELD_NAMES.contains(normalizedKey)) {
                    throw violation("Forbidden credential field '" + rawKey
                            + "' at " + childPath + " rejected by Zero-Credential Center policy");
                }
                Object value = entry.getValue();
                boolean isLoginSecretField = loginPayload
                        && "$".equals(path)
                        && ("password".equals(normalizedKey) || "token".equals(normalizedKey));
                if (isLoginSecretField) {
                    if (value instanceof String) {
                        scanStringForProviderSecrets((String) value, childPath);
                    }
                } else {
                    validateNode(value, childPath, false);
                }
            }
            return;
        }
        if (node instanceof Collection) {
            int idx = 0;
            for (Object item : (Collection<?>) node) {
                validateNode(item, path + "[" + idx + "]", false);
                idx++;
            }
            return;
        }
        if (node instanceof String) {
            scanStringForProviderSecrets((String) node, path);
        }
    }

    private static void scanStringForProviderSecrets(String value, String path) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (SK_KEY_PATTERN.matcher(value).find()) {
            throw violation("Plaintext model API key ('sk-*') at " + path
                    + " rejected by Zero-Credential Center policy");
        }
        if (GITHUB_TOKEN_PATTERN.matcher(value).find()) {
            throw violation("Plaintext Git PAT token at " + path
                    + " rejected by Zero-Credential Center policy");
        }
        if (PRIVATE_KEY_HEADER_PATTERN.matcher(value).find()) {
            throw violation("SSH/PEM private key material at " + path
                    + " rejected by Zero-Credential Center policy");
        }
        if (BASIC_AUTH_URL_PATTERN.matcher(value).find()) {
            throw violation("Credential-embedded Git/HTTP URL at " + path
                    + " rejected by Zero-Credential Center policy");
        }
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

    private static HarnessValidationException violation(String message) {
        return new HarnessValidationException(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION, message);
    }
}
