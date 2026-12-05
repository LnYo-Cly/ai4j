package io.github.lnyocly.ai4j.harness.hub;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Exposes safe, non-sensitive {@code ai4j-harness-hub} runtime metadata gauges
 * to Micrometer / {@code /actuator/prometheus}.
 */
@Configuration(proxyBeanMethods = false)
public class HarnessHubObservabilityConfiguration {

    private static final Object GAUGE_ANCHOR = new Object();

    @Bean
    public MeterBinder harnessHubInfoMeterBinder(final HarnessHubStorageInfo storageInfo,
                                                 final HarnessHubProperties properties) {
        return new MeterBinder() {
            @Override
            public void bindTo(MeterRegistry registry) {
                boolean uiEnabled = properties == null || properties.getUi() == null || properties.getUi().isEnabled();
                boolean publicBoardEnabled = properties != null && properties.getPublicBoard() != null
                        && properties.getPublicBoard().isEnabled();
                String storageMode = storageInfo == null ? "unknown" : storageInfo.getMode();
                String dialect = storageInfo == null ? "UNKNOWN" : storageInfo.getDialect();

                Gauge.builder("ai4j.harness.hub.status", GAUGE_ANCHOR, new java.util.function.ToDoubleFunction<Object>() {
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
                        .register(registry);
            }
        };
    }
}
