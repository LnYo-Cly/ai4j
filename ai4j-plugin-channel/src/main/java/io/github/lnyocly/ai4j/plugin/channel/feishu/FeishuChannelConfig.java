package io.github.lnyocly.ai4j.plugin.channel.feishu;

import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for Feishu OpenAPI App Bot and Custom Group Bot Webhook endpoints.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class FeishuChannelConfig {

    @Builder.Default
    private String endpointId = "feishu";
    @Builder.Default
    private String displayName = "Feishu";
    @Builder.Default
    private String apiBaseUrl = "https://open.feishu.cn";
    private String appId;
    private String appSecret;
    private String webhookUrl;
    private String webhookSecret;
    private String encryptKey;
    private String verificationToken;
    private String defaultReceiveId;
    @Builder.Default
    private String defaultReceiveIdType = "chat_id";
    @Builder.Default
    private TrustLevel defaultTrustLevel = TrustLevel.EXTERNAL_UNTRUSTED;
    @Builder.Default
    private List<String> trustedOwnerIds = new ArrayList<String>();
    @Builder.Default
    private long replayWindowMs = 300_000L;
    @Builder.Default
    private long tokenRefreshSkewMs = 60_000L;
    @Builder.Default
    private boolean requireEventSignature = true;
    @Builder.Default
    private boolean enabled = true;
    @Builder.Default
    private boolean longConnectionEnabled = false;
    private String wsEndpointBaseUrl;
    @Builder.Default
    private int wsPingIntervalSeconds = 120;
}
