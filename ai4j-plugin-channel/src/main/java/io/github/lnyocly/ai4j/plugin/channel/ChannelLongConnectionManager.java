package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkStreamReceiver;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuLongConnectionReceiver;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramLongPollingReceiver;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Coordinates lifecycle, hot reload, and health snapshots for outbound no-public-IP IM
 * long-connection receivers configured by {@link ChannelPluginConfig}.
 */
public class ChannelLongConnectionManager implements Disposable, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ChannelLongConnectionManager.class);

    private final OkHttpClient httpClient;
    private final LongSupplier clockEpochMs;
    private final ChannelReconnectBackoff backoff;

    private ChannelPluginConfig config;
    private final Map<String, ChannelInboundReceiver> receivers =
            new LinkedHashMap<String, ChannelInboundReceiver>();
    private final List<ChannelInboundReceiver> customReceivers =
            new ArrayList<ChannelInboundReceiver>();
    private ChannelInboundMessageHandler activeHandler;
    private boolean started;

    public ChannelLongConnectionManager(ChannelPluginConfig config) {
        this(config, null, System::currentTimeMillis, null);
    }

    public ChannelLongConnectionManager(ChannelPluginConfig config, OkHttpClient httpClient) {
        this(config, httpClient, System::currentTimeMillis, null);
    }

    public ChannelLongConnectionManager(ChannelPluginConfig config,
                                        OkHttpClient httpClient,
                                        LongSupplier clockEpochMs,
                                        ChannelReconnectBackoff backoff) {
        this.config = config == null ? new ChannelPluginConfig() : config.toBuilder().build();
        this.httpClient = httpClient == null ? ChannelHttpSupport.defaultClient() : httpClient;
        this.clockEpochMs = clockEpochMs == null ? System::currentTimeMillis : clockEpochMs;
        this.backoff = backoff == null ? new ChannelReconnectBackoff() : backoff;
        rebuildConfiguredReceivers();
    }

    public synchronized void registerReceiver(ChannelInboundReceiver receiver) {
        if (receiver == null) {
            throw new IllegalArgumentException("receiver must not be null");
        }
        String channelId = ChannelHttpSupport.requireNonBlank(receiver.channelId(), "channelId");
        customReceivers.add(receiver);
        receivers.put(channelId, receiver);
        if (started && activeHandler != null && !receiver.isRunning()) {
            receiver.start(activeHandler);
        }
    }

    public synchronized void startAll(ChannelInboundMessageHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        this.activeHandler = handler;
        this.started = true;
        for (ChannelInboundReceiver receiver : receivers.values()) {
            if (!receiver.isRunning()) {
                receiver.start(handler);
            }
        }
    }

    public synchronized void stopAll() {
        this.started = false;
        for (ChannelInboundReceiver receiver : receivers.values()) {
            try {
                receiver.stop();
            } catch (Exception ex) {
                log.warn("Failed to stop channel receiver {}: {}", receiver.channelId(), ex.getMessage());
            }
        }
    }

    public synchronized void reload(ChannelPluginConfig newConfig) {
        boolean wasStarted = this.started;
        ChannelInboundMessageHandler previousHandler = this.activeHandler;
        stopAll();
        this.config = newConfig == null ? new ChannelPluginConfig() : newConfig.toBuilder().build();
        rebuildConfiguredReceivers();
        if (wasStarted && previousHandler != null) {
            startAll(previousHandler);
        }
    }

    public synchronized void reload(ChannelPluginConfig newConfig, ChannelInboundMessageHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        stopAll();
        this.config = newConfig == null ? new ChannelPluginConfig() : newConfig.toBuilder().build();
        rebuildConfiguredReceivers();
        startAll(handler);
    }

    public synchronized List<ChannelReceiverHealth> healthSnapshots() {
        List<ChannelReceiverHealth> snapshots = new ArrayList<ChannelReceiverHealth>(receivers.size());
        for (ChannelInboundReceiver receiver : receivers.values()) {
            snapshots.add(receiver.health());
        }
        return Collections.unmodifiableList(snapshots);
    }

    public synchronized Optional<ChannelInboundReceiver> receiver(String channelId) {
        String key = ChannelHttpSupport.trimToNull(channelId);
        return Optional.ofNullable(key == null ? null : receivers.get(key));
    }

    public synchronized List<ChannelInboundReceiver> receivers() {
        return Collections.unmodifiableList(new ArrayList<ChannelInboundReceiver>(receivers.values()));
    }

    public synchronized boolean isRunning() {
        if (!started) {
            return false;
        }
        for (ChannelInboundReceiver receiver : receivers.values()) {
            if (receiver.isRunning()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void dispose() {
        stopAll();
    }

    @Override
    public void close() {
        stopAll();
    }

    private void rebuildConfiguredReceivers() {
        receivers.clear();

        FeishuChannelConfig feishu = config.getFeishu();
        if (isFeishuReady(feishu)) {
            FeishuLongConnectionReceiver receiver = new FeishuLongConnectionReceiver(
                    feishu, httpClient, clockEpochMs, backoff, new CardCallbackCodec()
            );
            receivers.put(receiver.channelId(), receiver);
        }

        DingTalkChannelConfig dingTalk = config.getDingTalk();
        if (isDingTalkReady(dingTalk)) {
            DingTalkStreamReceiver receiver = new DingTalkStreamReceiver(
                    dingTalk, httpClient, clockEpochMs, backoff, new CardCallbackCodec()
            );
            receivers.put(receiver.channelId(), receiver);
        }

        TelegramChannelConfig telegram = config.getTelegram();
        if (isTelegramReady(telegram)) {
            TelegramLongPollingReceiver receiver = new TelegramLongPollingReceiver(
                    telegram, httpClient, clockEpochMs, backoff, new CardCallbackCodec(), null, null
            );
            receivers.put(receiver.channelId(), receiver);
        }

        for (ChannelInboundReceiver custom : customReceivers) {
            if (custom != null) {
                receivers.put(custom.channelId(), custom);
            }
        }
    }

    private static boolean isFeishuReady(FeishuChannelConfig cfg) {
        return cfg != null
                && cfg.isEnabled()
                && cfg.isLongConnectionEnabled()
                && ChannelHttpSupport.trimToNull(cfg.getAppId()) != null
                && ChannelHttpSupport.trimToNull(cfg.getAppSecret()) != null;
    }

    private static boolean isDingTalkReady(DingTalkChannelConfig cfg) {
        return cfg != null
                && cfg.isEnabled()
                && cfg.isLongConnectionEnabled()
                && ChannelHttpSupport.trimToNull(cfg.getAppKey()) != null
                && ChannelHttpSupport.trimToNull(cfg.getAppSecret()) != null;
    }

    private static boolean isTelegramReady(TelegramChannelConfig cfg) {
        return cfg != null
                && cfg.isEnabled()
                && cfg.isLongConnectionEnabled()
                && ChannelHttpSupport.trimToNull(cfg.getBotToken()) != null;
    }
}
