package io.github.lnyocly.ai4j.rag.distill;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic desensitization engine for preview-to-commit experience distillation.
 * Detects and redacts secrets, tokens, emails, phone numbers, internal IPv4 addresses,
 * and machine-local filesystem paths while returning a structured diff summary.
 */
public final class KnowledgeDistillDesensitizer {

    public static final String EFFECT_TYPE_REFERENCE_ONLY = "REFERENCE_EVIDENCE_ONLY";

    private static final Pattern API_KEY_PATTERN = Pattern.compile(
            "(?:sk-[A-Za-z0-9_-]{12,}|ghp_[A-Za-z0-9]{16,}|AIza[0-9A-Za-z_-]{20,}|Bearer\\s+[A-Za-z0-9._-]{12,})");
    private static final Pattern SECRET_ASSIGN_PATTERN = Pattern.compile(
            "(?i)\\b(api[_-]?key|secret|token|password|passwd)\\s*[:=]\\s*['\"]?([A-Za-z0-9._/+=-]{6,})['\"]?");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)");
    private static final Pattern PRIVATE_IPV4_PATTERN = Pattern.compile(
            "(?<!\\d)(?:10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|192\\.168\\.\\d{1,3}\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})(?!\\d)");
    private static final Pattern LOCAL_PATH_PATTERN = Pattern.compile(
            "(?:[A-Za-z]:\\\\Users\\\\[^\\s\"'<>|]+|/Users/[^\\s\"'<>|]+|/home/[^\\s\"'<>|]+)");

    private KnowledgeDistillDesensitizer() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class RedactedItem {
        private String category;
        private String originalMasked;
        private String replacement;
        private String field;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DesensitizeResult {
        private String desensitizedText;
        @Builder.Default
        private List<RedactedItem> redactedItems = Collections.emptyList();
    }

    public static DesensitizeResult desensitize(String field, String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return DesensitizeResult.builder()
                    .desensitizedText(rawText == null ? "" : rawText)
                    .redactedItems(Collections.<RedactedItem>emptyList())
                    .build();
        }
        String fieldName = field == null || field.trim().isEmpty() ? "content" : field.trim();
        List<RedactedItem> items = new ArrayList<RedactedItem>();
        String working = rawText;

        working = applyPattern(working, API_KEY_PATTERN, "SECRET_TOKEN", "[REDACTED_TOKEN]", fieldName, items);
        working = applySecretAssignment(working, fieldName, items);
        working = applyPattern(working, EMAIL_PATTERN, "EMAIL", "[REDACTED_EMAIL]", fieldName, items);
        working = applyPattern(working, PHONE_PATTERN, "PHONE", "[REDACTED_PHONE]", fieldName, items);
        working = applyPattern(working, PRIVATE_IPV4_PATTERN, "INTERNAL_IP", "[REDACTED_IP]", fieldName, items);
        working = applyPattern(working, LOCAL_PATH_PATTERN, "LOCAL_PATH", "[REDACTED_PATH]", fieldName, items);

        // Apply standard PII redactor as defense-in-depth for any remaining patterns.
        String piiRedacted = TextRedactor.standardPii().redact(working);
        if (!piiRedacted.equals(working)) {
            items.add(RedactedItem.builder()
                    .category("PII")
                    .originalMasked("***")
                    .replacement("[REDACTED_PII]")
                    .field(fieldName)
                    .build());
            working = piiRedacted;
        }

        return DesensitizeResult.builder()
                .desensitizedText(working)
                .redactedItems(Collections.unmodifiableList(items))
                .build();
    }

    private static String applyPattern(String input,
                                       Pattern pattern,
                                       String category,
                                       String replacement,
                                       String field,
                                       List<RedactedItem> items) {
        Matcher matcher = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean matched = false;
        while (matcher.find()) {
            matched = true;
            String found = matcher.group();
            items.add(RedactedItem.builder()
                    .category(category)
                    .originalMasked(maskCore(found))
                    .replacement(replacement)
                    .field(field)
                    .build());
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        if (!matched) {
            return input;
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String applySecretAssignment(String input, String field, List<RedactedItem> items) {
        Matcher matcher = SECRET_ASSIGN_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean matched = false;
        while (matcher.find()) {
            matched = true;
            String key = matcher.group(1);
            String val = matcher.group(2);
            String replacement = key + "=[REDACTED_SECRET]";
            items.add(RedactedItem.builder()
                    .category("SECRET_CREDENTIAL")
                    .originalMasked(key + "=" + maskCore(val))
                    .replacement(replacement)
                    .field(field)
                    .build());
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        if (!matched) {
            return input;
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    static String maskCore(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "***";
        }
        if (raw.length() <= 6) {
            return "***";
        }
        return raw.substring(0, 2) + "***" + raw.substring(raw.length() - 2);
    }
}
