package io.github.lnyocly.ai4j.rag;

import java.util.regex.Pattern;

/**
 * Pluggable text redaction hook invoked before sending document text or user queries
 * to external embedding / VLM / LLM providers.
 */
public interface TextRedactor {

    String redact(String text);

    static TextRedactor noop() {
        return new TextRedactor() {
            @Override
            public String redact(String text) {
                return text;
            }
        };
    }

    /**
     * Built-in baseline PII / secret redactor covering API tokens, emails, China mobile numbers,
     * and 18-digit resident ID numbers.
     */
    static TextRedactor standardPii() {
        return new RegexTextRedactor();
    }

    class RegexTextRedactor implements TextRedactor {
        private static final Pattern API_KEY = Pattern.compile("\\b(sk-[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{20,})\\b");
        private static final Pattern EMAIL = Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
        private static final Pattern CN_MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
        private static final Pattern CN_ID_CARD = Pattern.compile("(?<!\\d)([1-9]\\d{5}(19|20)\\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx])(?!\\d)");

        @Override
        public String redact(String text) {
            if (text == null || text.isEmpty()) {
                return text;
            }
            String out = API_KEY.matcher(text).replaceAll("[REDACTED_KEY]");
            out = EMAIL.matcher(out).replaceAll("[REDACTED_EMAIL]");
            out = CN_ID_CARD.matcher(out).replaceAll("[REDACTED_ID]");
            out = CN_MOBILE.matcher(out).replaceAll("[REDACTED_PHONE]");
            return out;
        }
    }
}
