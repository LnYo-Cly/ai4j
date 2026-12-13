package io.github.lnyocly.ai4j.harness.docsync;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fail-closed sanitizer for open-source public ledger exports (D12).
 * Detects and strips/rejects secrets, credentials, bearer tokens, private keys,
 * and developer-specific absolute filesystem paths so private machine/auth state
 * can never leak into a shared Git repository.
 */
public final class PublicLedgerSanitizer {

    public static final String REDACTED_SECRET = "[REDACTED_SECRET]";
    public static final String REDACTED_PATH = "[REDACTED_LOCAL_PATH]";

    private static final Pattern OPENAI_KEY_PATTERN =
            Pattern.compile("\\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{20,}\\b");
    private static final Pattern GOOGLE_KEY_PATTERN =
            Pattern.compile("\\bAIza[0-9A-Za-z_-]{25,}\\b");
    private static final Pattern GITHUB_TOKEN_PATTERN =
            Pattern.compile("\\b(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{20,}\\b|\\bgithub_pat_[A-Za-z0-9_]{20,}\\b");
    private static final Pattern SLACK_TOKEN_PATTERN =
            Pattern.compile("\\bxox[baprs]-[A-Za-z0-9-]{16,}\\b");
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{12,}");
    private static final Pattern PEM_KEY_PATTERN =
            Pattern.compile("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern SENSITIVE_KV_PATTERN =
            Pattern.compile("(?i)(\"?(?:api[_-]?key|secret|password|credentialToken|credentialTokenHash|inviteCodeHash|delegatedToken|access[_-]?token|private[_-]?key)\"?\\s*[:=]\\s*\"?)([^\"\\s,;\\n}]+)(\"?)");

    // Matches Windows drive paths (backslash or forward-slash) and POSIX home/user paths.
    private static final Pattern WINDOWS_ABS_PATH_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9_])[A-Za-z]:(?:\\\\|/)[^\\s\"'`,;\\)\\]}>]+");
    private static final Pattern POSIX_HOME_PATH_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9_])/(?:Users|home|root)/[^\\s\"'`,;\\)\\]}>]+");

    private PublicLedgerSanitizer() {
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SanitizeResult {
        private String sanitizedText;
        private boolean modified;

        @Builder.Default
        private List<String> findings = new ArrayList<String>();
    }

    /** Detects all secret/path findings without modifying {@code input}. */
    public static List<String> detectViolations(String input) {
        List<String> findings = new ArrayList<String>();
        if (input == null || input.isEmpty()) {
            return findings;
        }
        checkPattern(OPENAI_KEY_PATTERN, input, "SECRET_OPENAI_OR_ANTHROPIC_KEY", findings);
        checkPattern(GOOGLE_KEY_PATTERN, input, "SECRET_GOOGLE_API_KEY", findings);
        checkPattern(GITHUB_TOKEN_PATTERN, input, "SECRET_GITHUB_TOKEN", findings);
        checkPattern(SLACK_TOKEN_PATTERN, input, "SECRET_SLACK_TOKEN", findings);
        checkPattern(BEARER_PATTERN, input, "SECRET_BEARER_TOKEN", findings);
        checkPattern(PEM_KEY_PATTERN, input, "SECRET_PRIVATE_KEY_BLOCK", findings);
        checkSensitiveKv(input, findings);
        checkPattern(WINDOWS_ABS_PATH_PATTERN, input, "LOCAL_WINDOWS_PATH", findings);
        checkPattern(POSIX_HOME_PATH_PATTERN, input, "LOCAL_POSIX_HOME_PATH", findings);
        return findings;
    }

    /**
     * Redacts all detected secrets and developer local paths, then runs a fail-closed
     * post-verification pass to guarantee zero secrets or local paths remain.
     */
    public static SanitizeResult sanitize(String input, boolean strictReject) {
        if (input == null) {
            return SanitizeResult.builder().sanitizedText("").modified(false).build();
        }
        List<String> initialFindings = detectViolations(input);
        if (strictReject && !initialFindings.isEmpty()) {
            throw new IllegalArgumentException(
                    "Fail-closed public ledger sanitizer rejected content with violations: " + initialFindings);
        }
        if (initialFindings.isEmpty()) {
            return SanitizeResult.builder()
                    .sanitizedText(input)
                    .modified(false)
                    .findings(initialFindings)
                    .build();
        }
        String out = input;
        out = PEM_KEY_PATTERN.matcher(out).replaceAll(REDACTED_SECRET);
        out = OPENAI_KEY_PATTERN.matcher(out).replaceAll(REDACTED_SECRET);
        out = GOOGLE_KEY_PATTERN.matcher(out).replaceAll(REDACTED_SECRET);
        out = GITHUB_TOKEN_PATTERN.matcher(out).replaceAll(REDACTED_SECRET);
        out = SLACK_TOKEN_PATTERN.matcher(out).replaceAll(REDACTED_SECRET);
        out = BEARER_PATTERN.matcher(out).replaceAll("Bearer " + REDACTED_SECRET);
        out = redactSensitiveKv(out);
        out = WINDOWS_ABS_PATH_PATTERN.matcher(out).replaceAll(REDACTED_PATH);
        out = POSIX_HOME_PATH_PATTERN.matcher(out).replaceAll(REDACTED_PATH);

        // Fail-closed post-redaction audit: refuse to emit if any finding survived.
        List<String> residual = detectViolations(out);
        if (!residual.isEmpty()) {
            throw new IllegalStateException(
                    "Fail-closed sanitizer post-check detected residual sensitive markers: " + residual);
        }
        return SanitizeResult.builder()
                .sanitizedText(out)
                .modified(!out.equals(input))
                .findings(initialFindings)
                .build();
    }

    /** Checks whether a relative path is strictly inside the allowed public export whitelist. */
    public static boolean isWhitelistedPublicPath(String relativePath) {
        if (relativePath == null) {
            return false;
        }
        String norm = relativePath.replace('\\', '/').trim();
        if (norm.contains("..") || norm.startsWith("/") || norm.contains(":")) {
            return false;
        }
        if (norm.matches("decisions/dec_[A-Za-z0-9._-]+\\.md")) {
            return true;
        }
        if (norm.matches("rules/rule_[A-Za-z0-9._-]+\\.md")) {
            return true;
        }
        if (norm.matches("facts/fact_[A-Za-z0-9._-]+\\.md")) {
            return true;
        }
        if (norm.matches("works/work_[A-Za-z0-9._-]+/summary\\.md")) {
            return true;
        }
        return norm.matches("certificates/cert_[A-Za-z0-9._-]+\\.json");
    }

    /** Sanitizes an entity ID into a safe filename token with guaranteed canonical prefix. */
    public static String prefixedFileStem(String prefix, String rawId) {
        String clean = rawId == null ? "unknown" : rawId.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        if (clean.isEmpty()) {
            clean = "unknown";
        }
        if (clean.startsWith(prefix)) {
            return clean;
        }
        return prefix + clean;
    }

    private static void checkPattern(Pattern pattern, String input, String code, List<String> findings) {
        if (pattern.matcher(input).find()) {
            findings.add(code);
        }
    }

    private static void checkSensitiveKv(String input, List<String> findings) {
        Matcher m = SENSITIVE_KV_PATTERN.matcher(input);
        while (m.find()) {
            String value = m.group(2);
            if (!isAlreadyRedacted(value)) {
                findings.add("SECRET_KEY_VALUE_FIELD");
                return;
            }
        }
    }

    private static String redactSensitiveKv(String input) {
        Matcher m = SENSITIVE_KV_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String value = m.group(2);
            if (isAlreadyRedacted(value)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else {
                String replacement = m.group(1) + REDACTED_SECRET + m.group(3);
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isAlreadyRedacted(String value) {
        if (value == null) {
            return true;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return true;
        }
        return REDACTED_SECRET.equals(trimmed)
                || trimmed.toUpperCase(Locale.ROOT).startsWith("[REDACTED");
    }
}
