package io.github.lnyocly.ai4j.plugin.channel;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.ambient.channel.AmbientExtension;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.OutboundChannelMessage;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.extension.ExtensionRuntimeSnapshot;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandRequest;
import io.github.lnyocly.ai4j.extension.validation.ExtensionValidationReport;
import io.github.lnyocly.ai4j.extension.validation.ExtensionValidator;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;
import okhttp3.OkHttpClient;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ChannelPluginExtensionTest {

    @Test
    public void discoversChannelExtensionViaServiceLoaderAndPassesValidation() throws Exception {
        ExtensionRegistry registry = ExtensionRegistry.discover();
        ExtensionValidationReport report = ExtensionValidator.validate(registry, ChannelPluginExtension.EXTENSION_ID);
        assertTrue("ChannelPluginExtension validation issues: " + report.getIssues(), report.isValid());
        registry.close();
    }

    @Test
    public void bindsAdaptersToAmbientChannelGatewayRegardlessOfEnableOrderAndCleansUpOnDisable() throws Exception {
        ChannelPluginConfig pluginConfig = ChannelPluginConfig.builder()
                .feishu(FeishuChannelConfig.builder().endpointId("feishu-ext").build())
                .dingTalk(DingTalkChannelConfig.builder().endpointId("dingtalk-ext").build())
                .telegram(TelegramChannelConfig.builder().endpointId("telegram-ext").botToken("123:XYZ").build())
                .build();

        // Order A: channel enabled BEFORE ambient -> reactive inject binds when ambient appears
        ExtensionRegistry registry = ExtensionRegistry.of(
                new ChannelPluginExtension(pluginConfig, new OkHttpClient(), new AtomicLong(1_700_000_000_000L)::get),
                new AmbientExtension()
        );
        registry.enable(ChannelPluginExtension.EXTENSION_ID)
                .enable(AmbientExtension.EXTENSION_ID);

        ChannelGateway gateway = registry.service(AmbientExtension.CHANNEL_GATEWAY_KEY);
        ChannelAdapterRegistry adapterRegistry = registry.service(ChannelPluginExtension.REGISTRY_KEY);
        assertNotNull(gateway);
        assertNotNull(adapterRegistry);
        assertTrue(gateway.getEndpoints().containsKey("feishu-ext"));
        assertTrue(gateway.getEndpoints().containsKey("dingtalk-ext"));
        assertTrue(gateway.getEndpoints().containsKey("telegram-ext"));
        assertTrue(registry.findService(ChannelPluginExtension.FEISHU_ADAPTER_KEY).isPresent());
        assertTrue(registry.findService(ChannelPluginExtension.DINGTALK_ADAPTER_KEY).isPresent());
        assertTrue(registry.findService(ChannelPluginExtension.TELEGRAM_ADAPTER_KEY).isPresent());

        ExtensionRuntimeSnapshot snapshot = registry.snapshot();
        String listJson = snapshot.getCommandHandlers()
                .get(ChannelPluginExtension.COMMAND_CHANNEL_ENDPOINTS)
                .handle(new ExtensionCommandRequest(ChannelPluginExtension.COMMAND_CHANNEL_ENDPOINTS, "list"));
        JsonNode listArray = JsonCodec.readTree(listJson);
        assertEquals(3, listArray.size());

        String singleJson = snapshot.getCommandHandlers()
                .get(ChannelPluginExtension.COMMAND_CHANNEL_ENDPOINTS)
                .handle(new ExtensionCommandRequest(ChannelPluginExtension.COMMAND_CHANNEL_ENDPOINTS, "feishu-ext"));
        assertEquals("FEISHU", JsonCodec.readTree(singleJson).path("channelType").asText());

        String missingJson = snapshot.getCommandHandlers()
                .get(ChannelPluginExtension.COMMAND_CHANNEL_ENDPOINTS)
                .handle(new ExtensionCommandRequest(ChannelPluginExtension.COMMAND_CHANNEL_ENDPOINTS, "missing"));
        assertFalse(JsonCodec.readTree(missingJson).path("found").asBoolean(true));

        // Disabling channel unregisters endpoints and disposes adapterRegistry cleanly
        registry.disable(ChannelPluginExtension.EXTENSION_ID);
        assertTrue(adapterRegistry.isDisposed());
        assertFalse(gateway.isDisposed());
        assertFalse(gateway.getEndpoints().containsKey("feishu-ext"));
        assertFalse(gateway.getEndpoints().containsKey("dingtalk-ext"));
        assertFalse(gateway.getEndpoints().containsKey("telegram-ext"));

        registry.close();
    }

    @Test
    public void bindsAdaptersWhenAmbientIsEnabledFirstAndSupportsDynamicUnregister() throws Exception {
        ChannelPluginConfig pluginConfig = ChannelPluginConfig.builder()
                .feishu(FeishuChannelConfig.builder().endpointId("feishu-after").build())
                .build();
        ExtensionRegistry registry = ExtensionRegistry.of(
                new AmbientExtension(),
                new ChannelPluginExtension(pluginConfig)
        );
        registry.enable(AmbientExtension.EXTENSION_ID)
                .enable(ChannelPluginExtension.EXTENSION_ID);

        ChannelGateway gateway = registry.service(AmbientExtension.CHANNEL_GATEWAY_KEY);
        ChannelAdapterRegistry adapterRegistry = registry.service(ChannelPluginExtension.REGISTRY_KEY);
        assertTrue(gateway.getEndpoints().containsKey("feishu-after"));

        TelegramChannelAdapter dynamicTg = new TelegramChannelAdapter(
                TelegramChannelConfig.builder().endpointId("tg-dyn").botToken("tok").build()
        );
        Disposable dynReg = adapterRegistry.register(dynamicTg);
        assertTrue(gateway.getEndpoints().containsKey("tg-dyn"));
        assertTrue(adapterRegistry.adapter("tg-dyn").isPresent());

        dynReg.dispose();
        assertFalse(gateway.getEndpoints().containsKey("tg-dyn"));
        assertFalse(adapterRegistry.adapter("tg-dyn").isPresent());

        registry.close();
        assertTrue(adapterRegistry.isDisposed());
        assertEquals(ChannelGateway.class, gateway.getClass());
        // Verify compile-time usage of OutboundChannelMessage doesn't alter anything
        assertNotNull(OutboundChannelMessage.builder().text("ok").build());
    }
}
