package io.github.lnyocly.ai4j.plugin.channel.dingtalk;

import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for DingTalk Enterprise Robot OpenAPI and Custom Group Robot Webhook endpoints.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DingTalkChannelConfig {

    @Builder.Default
    private String endpointId = "dingtalk";
    @Builder.Default
    private String displayName = "DingTalk";
    @Builder.Default
    private String apiBaseUrl = "https://api.dingtalk.com";
    private String appKey;
    private String appSecret;
    private String robotCode;
    private String webhookUrl;
    private String webhookSecret;
    private String defaultOpenConversationId;
    private String defaultUserId;
    @Builder.Default
    private TrustLevel defaultTrustLevel = TrustLevel.EXTERNAL_UNTRUSTED;
    @Builder.Default
    private List<String> trustedOwnerIds = new ArrayList<String>();
    @Builder.Default
    private long replayWindowMs = 3_600_000L;
    @Builder.Default
    private long tokenRefreshSkewMs = 60_000L;
    @Builder.Default
    private boolean requireWebhookSignature = true;
    @Builder.Default
    private boolean enabled = true;
    @Builder.Default
    private boolean longConnectionEnabled = false;
    private String streamBaseUrl;
    @Builder.Default
    private List<String> streamSubscriptions = new ArrayList<String>();
}
