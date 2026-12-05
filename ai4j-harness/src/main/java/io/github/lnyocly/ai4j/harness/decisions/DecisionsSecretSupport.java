package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Secret masking, reference validation, and non-secret header filtering helpers
 * ensuring plaintext API keys never enter {@code HarnessState} or audit events.
 */
public final class DecisionsSecretSupport {

    private DecisionsSecretSupport() {
    }

    /**
     * Produces a safe display mask for an API key (never returning the full secret).
     */
    public static String maskSecret(String rawSecret) {
        String value = HarnessSupport.trimToNull(rawSecret);
        if (value == null) {
            return null;
        }
        int len = value.length();
        if (len <= 8) {
            return "****";
        }
        int prefixLen = Math.min(3, len - 6);
        String prefix = value.substring(0, prefixLen);
        String suffix = value.substring(len - 4);
        return prefix + "****" + suffix;
    }

    /**
     * Validates that {@code credentialRef} uses an external reference scheme
     * ({@code env:<VAR>} or {@code credential:v1:<id>}) rather than a raw API key.
     */
    public static String validateCredentialRef(String credentialRef) {
        String ref = HarnessSupport.trimToNull(credentialRef);
        if (ref == null) {
            return null;
        }
        if (ref.startsWith(InMemoryDecisionsCredentialStore.ENV_PREFIX)) {
            String varName = ref.substring(InMemoryDecisionsCredentialStore.ENV_PREFIX.length()).trim();
            if (varName.isEmpty() || !varName.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new HarnessValidationException("invalid env credentialRef: " + ref);
            }
            return InMemoryDecisionsCredentialStore.ENV_PREFIX + varName;
        }
        if (ref.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
            String id = ref.substring(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX.length()).trim();
            if (id.isEmpty() || !id.matches("[A-Za-z0-9._-]+")) {
                throw new HarnessValidationException("invalid credential:v1 reference: " + ref);
            }
            return InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX + id;
        }
        throw new HarnessValidationException(
                "credentialRef must use 'env:<VAR>' or 'credential:v1:<id>' (plaintext secrets are forbidden)");
    }

    /**
     * Copies non-secret custom HTTP headers and rejects auth headers that would leak credentials.
     */
    public static Map<String, String> sanitizeHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return new LinkedHashMap<String, String>();
        }
        Map<String, String> cleaned = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = HarnessSupport.trimToNull(entry.getKey());
            String val = HarnessSupport.trimToNull(entry.getValue());
            if (key == null || val == null) {
                continue;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            if ("authorization".equals(lower)
                    || "x-api-key".equals(lower)
                    || "x-goog-api-key".equals(lower)
                    || "api-key".equals(lower)) {
                throw new HarnessValidationException(
                        "secret authentication header '" + key + "' is forbidden in DecisionsProviderRecord.headers; "
                                + "use credentialRef instead");
            }
            cleaned.put(key, val);
        }
        return cleaned;
    }

    public static String redact(String message, String secret) {
        if (message == null) {
            return null;
        }
        String trimmedSecret = HarnessSupport.trimToNull(secret);
        if (trimmedSecret == null) {
            return message;
        }
        return message.replace(trimmedSecret, "****");
    }
}
