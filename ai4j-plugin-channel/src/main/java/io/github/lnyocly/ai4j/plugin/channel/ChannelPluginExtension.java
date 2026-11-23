package io.github.lnyocly.ai4j.plugin.channel;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.channel.AmbientExtension;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceKey;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandSpec;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelAdapter;
import okhttp3.OkHttpClient;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Cordis microkernel extension providing concrete IM channel adapters and binding them
 * to {@link AmbientExtension#CHANNEL_GATEWAY_KEY}.
 */
public class ChannelPluginExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "channel";
    public static final String COMMAND_CHANNEL_ENDPOINTS = "channel-endpoints";

    public static final ServiceKey<ChannelPluginConfig> CONFIG_KEY =
            ServiceKey.of("ai4j.plugin.channel.config", ChannelPluginConfig.class);
    public static final ServiceKey<ChannelAdapterRegistry> REGISTRY_KEY =
            ServiceKey.of("ai4j.plugin.channel.registry", ChannelAdapterRegistry.class);
    public static final ServiceKey<FeishuChannelAdapter> FEISHU_ADAPTER_KEY =
            ServiceKey.of("ai4j.plugin.channel.feishu", FeishuChannelAdapter.class);
    public static final ServiceKey<DingTalkChannelAdapter> DINGTALK_ADAPTER_KEY =
            ServiceKey.of("ai4j.plugin.channel.dingtalk", DingTalkChannelAdapter.class);
    public static final ServiceKey<TelegramChannelAdapter> TELEGRAM_ADAPTER_KEY =
            ServiceKey.of("ai4j.plugin.channel.telegram", TelegramChannelAdapter.class);

    private static final ExtensionManifest MANIFEST = ExtensionManifest.builder()
            .id(EXTENSION_ID)
            .name("AI4J IM Channel Plugin")
            .version("2.8.2-SNAPSHOT")
            .vendor("ai4j")
            .configPrefix("ai4j.plugin.channel")
            .capability(ExtensionCapability.COMMAND)
            .build();

    private final ChannelPluginConfig defaultConfig;
    private final OkHttpClient httpClient;
    private final LongSupplier clockEpochMs;

    private final AtomicReference<ChannelAdapterRegistry> activeRegistry = new AtomicReference<ChannelAdapterRegistry>();

    public ChannelPluginExtension() {
        this(new ChannelPluginConfig(), null, System::currentTimeMillis);
    }

    public ChannelPluginExtension(ChannelPluginConfig config) {
        this(config, null, System::currentTimeMillis);
    }

    public ChannelPluginExtension(ChannelPluginConfig config,
                                  OkHttpClient httpClient,
                                  LongSupplier clockEpochMs) {
        this.defaultConfig = config == null ? new ChannelPluginConfig() : config;
        this.httpClient = httpClient;
        this.clockEpochMs = clockEpochMs == null ? System::currentTimeMillis : clockEpochMs;
    }

    @Override
    public ExtensionManifest manifest() {
        return MANIFEST;
    }

    @Override
    public void apply(ExtensionContext context) {
        ChannelPluginConfig effective = context.findService(CONFIG_KEY).orElse(defaultConfig);
        final ChannelAdapterRegistry registry = new ChannelAdapterRegistry();
        this.activeRegistry.set(registry);
        context.effect(registry);
        context.provide(REGISTRY_KEY, registry);

        OkHttpClient sharedClient = this.httpClient == null ? ChannelHttpSupport.defaultClient() : this.httpClient;
        if (effective.getFeishu() != null && effective.getFeishu().isEnabled()) {
            FeishuChannelAdapter feishu = new FeishuChannelAdapter(effective.getFeishu(), sharedClient, clockEpochMs);
            registry.register(feishu);
            context.provide(FEISHU_ADAPTER_KEY, feishu);
        }
        if (effective.getDingTalk() != null && effective.getDingTalk().isEnabled()) {
            DingTalkChannelAdapter dingTalk = new DingTalkChannelAdapter(effective.getDingTalk(), sharedClient, clockEpochMs);
            registry.register(dingTalk);
            context.provide(DINGTALK_ADAPTER_KEY, dingTalk);
        }
        if (effective.getTelegram() != null && effective.getTelegram().isEnabled()) {
            TelegramChannelAdapter telegram = new TelegramChannelAdapter(effective.getTelegram(), sharedClient, clockEpochMs);
            registry.register(telegram);
            context.provide(TELEGRAM_ADAPTER_KEY, telegram);
        }
        if (effective.getCustomAdapters() != null) {
            for (ChannelEndpointAdapter adapter : effective.getCustomAdapters()) {
                if (adapter != null) {
                    registry.register(adapter);
                }
            }
        }

        context.inject(AmbientExtension.CHANNEL_GATEWAY_KEY, registry::bindGateway);

        context.commands().register(
                ExtensionCommandSpec.builder()
                        .name(COMMAND_CHANNEL_ENDPOINTS)
                        .description("List or inspect active IM channel endpoint adapters")
                        .usage("/" + COMMAND_CHANNEL_ENDPOINTS + " [list|<endpointId>]")
                        .build(),
                request -> formatEndpointsCommand(registry, request == null ? null : request.getArguments())
        );
    }

    @Override
    public void onStop() {
        ChannelAdapterRegistry current = activeRegistry.getAndSet(null);
        if (current != null) {
            current.dispose();
        }
    }

    private static String formatEndpointsCommand(ChannelAdapterRegistry registry, String arguments) {
        String arg = ChannelHttpSupport.trimToNull(arguments);
        if (arg != null && !"list".equalsIgnoreCase(arg)) {
            Optional<ChannelEndpointAdapter> match = registry.adapter(arg);
            if (!match.isPresent()) {
                ObjectNode err = JsonCodec.createObjectNode();
                err.put("found", false);
                err.put("endpointId", arg);
                return JsonCodec.toJson(err);
            }
            return JsonCodec.toJson(toEndpointSummary(match.get()));
        }
        ArrayNode list = JsonCodec.createArrayNode();
        for (ChannelEndpointAdapter adapter : registry.adapters()) {
            list.add(toEndpointSummary(adapter));
        }
        return JsonCodec.toJson(list);
    }

    private static ObjectNode toEndpointSummary(ChannelEndpointAdapter adapter) {
        ObjectNode node = JsonCodec.createObjectNode();
        node.put("endpointId", adapter.endpointId());
        node.put("channelType", adapter.channelType().name());
        node.put("displayName", adapter.toChannelEndpoint().getDisplayName());
        node.put("enabled", adapter.toChannelEndpoint().isEnabled());
        return node;
    }
}
