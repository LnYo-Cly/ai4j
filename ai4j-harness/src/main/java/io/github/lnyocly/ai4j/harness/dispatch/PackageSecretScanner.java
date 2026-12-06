package io.github.lnyocly.ai4j.harness.dispatch;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java 8 Zero-Credential scanner for declarative identity packages inside {@code ai4j-harness}.
 * Ensures neither REST nor direct Java callers can persist model API keys, Git tokens, or private keys.
 */
final class PackageSecretScanner {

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
    private static final Pattern GIT_PAT_PATTERN =
            Pattern.compile("(?:^|[\\s\"'=:;,({\\[])(?:ghp_[A-Za-z0-9]{10,}|gho_[A-Za-z0-9]{10,}|ghs_[A-Za-z0-9]{10,}|github_pat_[A-Za-z0-9_]{10,}|glpat-[A-Za-z0-9_-]{10,})");
    private static final Pattern PRIVATE_KEY_PATTERN =
            Pattern.compile("-----BEGIN\\s+[A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern BASIC_AUTH_URL_PATTERN =
            Pattern.compile("(?i)https?://[^\\s/:@]+:[^\\s/@]+@[^\\s/]+");

    private PackageSecretScanner() {
    }

    static String findViolation(Object value, String path) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String rawKey = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
                String childPath = path + "." + rawKey;
                if (FORBIDDEN_FIELD_NAMES.contains(normalizeKey(rawKey))) {
                    return "forbidden credential field '" + rawKey + "' at " + childPath;
                }
                String nested = findViolation(entry.getValue(), childPath);
                if (nested != null) {
                    return nested;
                }
            }
            return null;
        }
        if (value instanceof Collection) {
            int idx = 0;
            for (Object item : (Collection<?>) value) {
                String nested = findViolation(item, path + "[" + idx + "]");
                if (nested != null) {
                    return nested;
                }
                idx++;
            }
            return null;
        }
        if (value instanceof String) {
            return scanText((String) value, path);
        }
        return null;
    }

    private static String scanText(String text, String path) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        if (SK_KEY_PATTERN.matcher(text).find()) {
            return "plaintext model API key ('sk-*') detected at " + path;
        }
        if (GIT_PAT_PATTERN.matcher(text).find()) {
            return "plaintext Git PAT detected at " + path;
        }
        if (PRIVATE_KEY_PATTERN.matcher(text).find()) {
            return "PEM/SSH private key material detected at " + path;
        }
        if (BASIC_AUTH_URL_PATTERN.matcher(text).find()) {
            return "credential-embedded HTTP/Git URL detected at " + path;
        }
        return null;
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
