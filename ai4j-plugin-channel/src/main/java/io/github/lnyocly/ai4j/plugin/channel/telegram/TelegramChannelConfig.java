package io.github.lnyocly.ai4j.plugin.channel.telegram;

import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for Telegram Bot API webhook and {@code getUpdates} polling endpoints.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TelegramChannelConfig {

    @Builder.Default
    private String endpointId = "telegram";
    @Builder.Default
    private String displayName = "Telegram";
    @Builder.Default
    private String apiBaseUrl = "https://api.telegram.org";
    private String botToken;
    private String webhookSecretToken;
    private String defaultChatId;
    @Builder.Default
    private List<String> allowedChatIds = new ArrayList<String>();
    @Builder.Default
    private TrustLevel defaultTrustLevel = TrustLevel.EXTERNAL_UNTRUSTED;
    @Builder.Default
    private List<String> trustedOwnerIds = new ArrayList<String>();
    @Builder.Default
    private int pollTimeoutSeconds = 0;
    @Builder.Default
    private int pollLimit = 50;
    @Builder.Default
    private boolean answerCallbackQueries = true;
    @Builder.Default
    private boolean enabled = true;
    @Builder.Default
    private boolean longConnectionEnabled = false;
    @Builder.Default
    private int longPollTimeoutSeconds = 25;
}
