package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.HarnessCenterSseHub;
import io.github.lnyocly.ai4j.HarnessSseFanoutBridge;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.function.ToDoubleFunction;

/**
 * Exposes safe, non-sensitive {@code ai4j-harness-hub} runtime metadata and SSE
 * fanout gauges to Micrometer / {@code /actuator/prometheus}.
 */
@Configuration(proxyBeanMethods = false)
public class HarnessHubObservabilityConfiguration {

    private static final Object GAUGE_ANCHOR = new Object();

    @Bean
    public MeterBinder harnessHubInfoMeterBinder(final HarnessHubStorageInfo storageInfo,
                                                 final HarnessHubProperties properties,
                                                 final ObjectProvider<HarnessCenterSseHub> sseHubProvider) {
        return new MeterBinder() {
            @Override
            public void bindTo(MeterRegistry registry) {
                boolean uiEnabled = properties == null || properties.getUi() == null || properties.getUi().isEnabled();
                boolean publicBoardEnabled = properties != null && properties.getPublicBoard() != null
                        && properties.getPublicBoard().isEnabled();
                String storageMode = storageInfo == null ? "unknown" : storageInfo.getMode();
                String dialect = storageInfo == null ? "UNKNOWN" : storageInfo.getDialect();
                final HarnessCenterSseHub sseHub = sseHubProvider == null ? null : sseHubProvider.getIfAvailable();
                String sseFanoutMode = sseHub == null
                        ? HarnessSseFanoutBridge.MODE_LOCAL_ONLY
                        : sseHub.getFanoutMode();

                Gauge.builder("ai4j.harness.hub.status", GAUGE_ANCHOR, new ToDoubleFunction<Object>() {
                            @Override
                            public double applyAsDouble(Object ignored) {
                                return 1.0d;
                            }
                        })
                        .description("AI4J Harness Hub runtime status and capability metadata gauge")
                        .tag("storage_mode", storageMode)
                        .tag("dialect", dialect)
                        .tag("ui_enabled", String.valueOf(uiEnabled))
                        .tag("public_board_enabled", String.valueOf(publicBoardEnabled))
                        .tag("sse_fanout_mode", sseFanoutMode)
                        .register(registry);

                Gauge.builder("ai4j.harness.hub.sse.subscribers", GAUGE_ANCHOR, new ToDoubleFunction<Object>() {
                            @Override
                            public double applyAsDouble(Object ignored) {
                                return sseHub == null ? 0.0d : (double) sseHub.totalSubscriberCount();
                            }
                        })
                        .description("Active tenant-isolated Harness SSE subscribers connected to this Hub replica")
                        .register(registry);

                Gauge.builder("ai4j.harness.hub.sse.fanout.degraded", GAUGE_ANCHOR, new ToDoubleFunction<Object>() {
                            @Override
                            public double applyAsDouble(Object ignored) {
                                if (sseHub == null) {
                                    return 0.0d;
                                }
                                return HarnessSseFanoutBridge.MODE_REDIS_DEGRADED.equalsIgnoreCase(sseHub.getFanoutMode())
                                        ? 1.0d : 0.0d;
                            }
                        })
                        .description("Live runtime SSE fanout degradation indicator (1 = REDIS_DEGRADED, 0 = healthy/local)")
                        .register(registry);
            }
        };
    }
}
