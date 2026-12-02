package io.github.lnyocly.ai4j;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * MiniMax OpenAI-compatible and Anthropic-compatible configuration properties.
 * <p>
 * Defaults to the CN endpoints ({@code https://api.minimaxi.com/}). Override
 * {@code ai.minimax.api-host} and {@code ai.minimax.anthropic-api-host} for the
 * global endpoints ({@code https://api.minimax.io/}) when needed.
 */

@Data
@ConfigurationProperties(prefix = "ai.minimax")
public class MinimaxConfigProperties {
    private String apiHost = "https://api.minimaxi.com/";
    private String apiKey = "";
    private String chatCompletionUrl = "v1/chat/completions";
    private String anthropicApiHost = "https://api.minimaxi.com/anthropic/";
    private String anthropicMessagesUrl = "v1/messages";
}
