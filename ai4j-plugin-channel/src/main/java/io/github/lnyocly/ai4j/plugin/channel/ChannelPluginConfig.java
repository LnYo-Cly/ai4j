package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Top-level configuration aggregate for {@link ChannelPluginExtension}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ChannelPluginConfig {

    private FeishuChannelConfig feishu;
    private DingTalkChannelConfig dingTalk;
    private TelegramChannelConfig telegram;
    @Builder.Default
    private List<ChannelEndpointAdapter> customAdapters = new ArrayList<ChannelEndpointAdapter>();
}
