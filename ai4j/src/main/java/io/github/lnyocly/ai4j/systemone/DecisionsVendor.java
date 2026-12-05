package io.github.lnyocly.ai4j.systemone;

import java.util.Locale;

/**
 * Supported decision-model provider vendors unified under {@code ISystemOneService}.
 *
 * <p>Covers TypeSafe AI's native System One endpoint, HA's generic Decisions HTTP
 * protocol, and five mainstream LLM vendors adapted via {@code ai4j}'s native
 * protocol clients without introducing third-party dependencies.</p>
 */
public enum DecisionsVendor {

    TYPESAFE("typesafe", "https://api.typesafe.ai", "jev-latest", false),
    DECISIONS_HTTP("decisions-http", null, "decisions-default", false),
    OPENAI_COMPATIBLE("openai-compatible", "https://api.openai.com", "gpt-4o-mini", true),
    OPENROUTER("openrouter", "https://openrouter.ai/api", "openai/gpt-4o-mini", true),
    PERPLEXITY("perplexity", "https://api.perplexity.ai", "sonar", true),
    ANTHROPIC("anthropic", "https://api.anthropic.com", "claude-3-5-haiku-latest", true),
    GOOGLE("google", "https://generativelanguage.googleapis.com", "gemini-2.5-flash", true);

    private final String code;
    private final String defaultBaseUrl;
    private final String defaultModel;
    private final boolean chatBacked;

    DecisionsVendor(String code, String defaultBaseUrl, String defaultModel, boolean chatBacked) {
        this.code = code;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.chatBacked = chatBacked;
    }

    public String getCode() {
        return code;
    }

    public String getDefaultBaseUrl() {
        return defaultBaseUrl;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public boolean isChatBacked() {
        return chatBacked;
    }

    /**
     * Parses a vendor code or enum name (case-insensitive; underscores and hyphens equivalent).
     */
    public static DecisionsVendor fromCode(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("decisions vendor is required");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (DecisionsVendor vendor : values()) {
            if (vendor.code.equals(normalized)) {
                return vendor;
            }
        }
        throw new IllegalArgumentException("Unsupported decisions vendor: " + raw);
    }
}
