package io.github.lnyocly.ai4j.systemone;

import io.github.lnyocly.ai4j.config.TypeSafeConfig;
import io.github.lnyocly.ai4j.platform.typesafe.systemone.TypeSafeSystemOneService;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneModelCard;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;
import okhttp3.OkHttpClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Unified factory for constructing multi-vendor {@link ISystemOneService} instances
 * and executing end-to-end connectivity/evaluation probes.
 *
 * <p>Preserves full backward compatibility with {@link TypeSafeSystemOneService}
 * while routing all seven {@link DecisionsVendor} implementations through one API.</p>
 */
public class SystemOneServiceFactory {

    private static final String PROBE_QUESTION_NAME = "health_check";

    private final OkHttpClient baseClient;

    public SystemOneServiceFactory() {
        this(new OkHttpClient());
    }

    public SystemOneServiceFactory(OkHttpClient baseClient) {
        this.baseClient = baseClient == null ? new OkHttpClient() : baseClient;
    }

    /**
     * Creates a vendor-adapted {@link ISystemOneService} from {@code spec}.
     */
    public ISystemOneService create(SystemOneProviderSpec spec) {
        if (spec == null || spec.getVendor() == null) {
            throw new IllegalArgumentException("SystemOneProviderSpec with vendor is required");
        }
        DecisionsVendor vendor = spec.getVendor();
        if (vendor == DecisionsVendor.TYPESAFE) {
            return createTypeSafe(spec);
        }
        if (vendor == DecisionsVendor.DECISIONS_HTTP) {
            return new DecisionsHttpSystemOneService(baseClient, spec);
        }
        return new ChatBackedSystemOneService(baseClient, spec);
    }

    /**
     * Executes a lightweight single-question Choice evaluation probe against the
     * configured provider to verify URL reachability, authentication, model validity,
     * and structured decision parsing.
     */
    public SystemOneProbeResult probe(SystemOneProviderSpec spec) {
        long startNanos = System.nanoTime();
        if (spec == null || spec.getVendor() == null) {
            return SystemOneProbeResult.builder()
                    .ok(false)
                    .vendor(null)
                    .model(null)
                    .latencyMs(0L)
                    .statusCode(0)
                    .message("decisions vendor is required")
                    .build();
        }
        DecisionsVendor vendor = spec.getVendor();
        String expectedModel = spec.resolveModel();
        try {
            ISystemOneService service = create(spec);
            Map<String, Object> options = new LinkedHashMap<String, Object>();
            options.put("ok", "Service is reachable and returning valid decision JSON");
            options.put("fail", "Service is unhealthy");
            SystemOneRequest probeRequest = SystemOneRequest.builder()
                    .state("Connectivity health check. Respond with option ok.")
                    .model(expectedModel)
                    .choice(PROBE_QUESTION_NAME, "Select ok to confirm decision evaluation health.", options)
                    .build();

            SystemOneResponse response = service.evaluate(probeRequest);
            long latencyMs = elapsedMs(startNanos);
            String picked = response == null ? null : response.choice(PROBE_QUESTION_NAME);
            if (picked == null || (!"ok".equals(picked) && !"fail".equals(picked))) {
                return SystemOneProbeResult.builder()
                        .ok(false)
                        .vendor(vendor)
                        .model(expectedModel)
                        .latencyMs(latencyMs)
                        .statusCode(200)
                        .message("Probe received missing or invalid choice answer")
                        .build();
            }
            String resolvedModel = response.getModel() != null && !response.getModel().trim().isEmpty()
                    ? response.getModel().trim() : expectedModel;
            return SystemOneProbeResult.builder()
                    .ok(true)
                    .vendor(vendor)
                    .model(resolvedModel)
                    .latencyMs(latencyMs)
                    .statusCode(200)
                    .message("ok")
                    .build();
        } catch (Exception error) {
            long latencyMs = elapsedMs(startNanos);
            int statusCode = SystemOneRetrySupport.extractStatusCode(error);
            String safeMessage = SystemOneRetrySupport.redactSecret(error.getMessage(), spec.getApiKey());
            return SystemOneProbeResult.builder()
                    .ok(false)
                    .vendor(vendor)
                    .model(expectedModel)
                    .latencyMs(latencyMs)
                    .statusCode(statusCode)
                    .message(safeMessage)
                    .build();
        }
    }

    private ISystemOneService createTypeSafe(final SystemOneProviderSpec spec) {
        Configuration configuration = new Configuration();
        configuration.setOkHttpClient(SystemOneRetrySupport.deriveClient(
                baseClient, spec.resolveRequestTimeoutMs(), spec.resolveHeaders(), false));
        TypeSafeConfig config = new TypeSafeConfig();
        String baseUrl = spec.resolveBaseUrl();
        if (baseUrl != null) {
            String stripped = SystemOneRetrySupport.stripTrailingSegment(baseUrl, "/v1/systemone");
            config.setApiHost(SystemOneRetrySupport.stripTrailingSegment(stripped, "/v1") + "/");
        }
        if (spec.getApiKey() != null) {
            config.setApiKey(spec.getApiKey().trim());
        }
        String model = spec.resolveModel();
        if (model != null) {
            config.setDefaultModel(model);
        }
        final TypeSafeSystemOneService delegate = new TypeSafeSystemOneService(configuration, config);
        final int maxRetries = spec.resolveMaxRetries();
        if (maxRetries <= 0) {
            return delegate;
        }
        return new ISystemOneService() {
            @Override
            public SystemOneResponse evaluate(final String baseUrlOverride,
                                              final String apiKeyOverride,
                                              final SystemOneRequest request) throws Exception {
                return SystemOneRetrySupport.executeWithRetry(maxRetries,
                        new SystemOneRetrySupport.RetryableCall<SystemOneResponse>() {
                            @Override
                            public SystemOneResponse run() throws Exception {
                                return delegate.evaluate(baseUrlOverride, apiKeyOverride, request);
                            }
                        });
            }

            @Override
            public SystemOneResponse evaluate(SystemOneRequest request) throws Exception {
                return evaluate(null, null, request);
            }

            @Override
            public List<SystemOneModelCard> listModels() throws Exception {
                return delegate.listModels();
            }
        };
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }
}
