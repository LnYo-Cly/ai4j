package io.github.lnyocly.ai4j.config;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @Author : isxuwl
 * @Date: 2024/10/15 16:08
 * @Model Description:
 * @Description:
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MinimaxConfig {
    /**
     * MiniMax 网关。默认指向国内 OpenAI 兼容网关 {@code https://api.minimaxi.com/}，
     * 支持最新模型（MiniMax-M3 等）与 coding-plan key。
     * 海外端点可通过覆盖本字段为 {@code https://api.minimax.io/} 使用；
     * 旧私有 {@code v1/text/chatcompletion_v2} 端点（{@code api.minimax.chat}）对新模型返回
     * plan-not-support / 空 choices；如需回退到旧端点，覆盖本字段与 {@link #chatCompletionUrl}。
     */
    private String apiHost = "https://api.minimaxi.com/";
    private String apiKey = "";
    private String chatCompletionUrl = "v1/chat/completions";
    private String anthropicApiHost = "https://api.minimaxi.com/anthropic/";
    private String anthropicMessagesUrl = "v1/messages";

    public MinimaxConfig(String apiHost, String apiKey, String chatCompletionUrl) {
        this.apiHost = apiHost;
        this.apiKey = apiKey;
        this.chatCompletionUrl = chatCompletionUrl;
    }

    public MinimaxConfig(String apiHost, String apiKey, String chatCompletionUrl,
                         String anthropicApiHost, String anthropicMessagesUrl) {
        this(apiHost, apiKey, chatCompletionUrl);
        this.anthropicApiHost = anthropicApiHost;
        this.anthropicMessagesUrl = anthropicMessagesUrl;
    }

    public MinimaxConfig(String apiHost, String apiKey, String chatCompletionUrl,
                         String videoApiHost, String videoApiKey, String videoCreateUrl,
                         String videoQueryUrl, String fileRetrieveUrl) {
        this(apiHost, apiKey, chatCompletionUrl);
        this.videoApiHost = videoApiHost;
        this.videoApiKey = videoApiKey;
        this.videoCreateUrl = videoCreateUrl;
        this.videoQueryUrl = videoQueryUrl;
        this.fileRetrieveUrl = fileRetrieveUrl;
    }

    /**
     * Hailuo 视频网关。视频 API 与 chat 网关不同域（私有协议 {@code api.minimax.chat}，
     * 非 OpenAI 兼容），故独立配置 host；为空时回退 {@link #apiHost}。
     */
    private String videoApiHost = "https://api.minimax.chat";

    /** 视频网关 key（api.minimax.chat 平台 key）。为空时回退 {@link #apiKey}。 */
    private String videoApiKey = "";

    private String videoCreateUrl = "v1/video_generation";

    private String videoQueryUrl = "v1/query/video_generation";

    private String fileRetrieveUrl = "v1/files/retrieve";
}
