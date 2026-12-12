package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.AiHarnessProperties;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.S3HarnessBlobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Wires the hub's {@link HarnessBlobStore} for cross-machine artifact exposure,
 * honoring {@code ai4j.harness.hub.blob.*} overrides on top of {@code ai4j.harness.blob.*}
 * and defaulting to a {@link LocalHarnessBlobStore} under {@code <data-dir>/blobs}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ai4j.harness.blob", name = "enabled", havingValue = "true", matchIfMissing = true)
public class HarnessHubBlobConfiguration {

    private static final Logger log = LoggerFactory.getLogger(HarnessHubBlobConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(HarnessBlobStore.class)
    @ConditionalOnProperty(prefix = "ai4j.harness.hub.blob", name = "enabled", havingValue = "true", matchIfMissing = true)
    public HarnessBlobStore harnessHubBlobStore(HarnessHubProperties hubProperties,
                                                ObjectProvider<AiHarnessProperties> harnessPropertiesProvider) {
        HarnessHubProperties.Blob hubBlob = hubProperties == null || hubProperties.getBlob() == null
                ? new HarnessHubProperties.Blob() : hubProperties.getBlob();
        AiHarnessProperties harnessProperties = harnessPropertiesProvider == null
                ? null : harnessPropertiesProvider.getIfAvailable();
        AiHarnessProperties.Blob starterBlob = harnessProperties == null || harnessProperties.getBlob() == null
                ? new AiHarnessProperties.Blob() : harnessProperties.getBlob();

        String type = firstNonBlank(hubBlob.getType(), firstNonBlank(starterBlob.getType(), "local"));
        if ("s3".equalsIgnoreCase(type)) {
            String endpoint = firstNonBlank(hubBlob.getEndpoint(), starterBlob.getEndpoint());
            String bucket = firstNonBlank(hubBlob.getBucket(), starterBlob.getBucket());
            String region = firstNonBlank(hubBlob.getRegion(), firstNonBlank(starterBlob.getRegion(), "us-east-1"));
            boolean pathStyle = hubBlob.getPathStyleAccess() != null
                    ? hubBlob.getPathStyleAccess().booleanValue()
                    : starterBlob.isPathStyleAccess();
            log.info("Initializing ai4j-harness-hub S3HarnessBlobStore (bucket={}, region={})", bucket, region);
            return S3HarnessBlobStore.builder()
                    .endpoint(endpoint)
                    .bucket(bucket)
                    .region(region)
                    .accessKey(firstNonBlank(hubBlob.getAccessKey(), starterBlob.getAccessKey()))
                    .secretKey(firstNonBlank(hubBlob.getSecretKey(), starterBlob.getSecretKey()))
                    .sessionToken(firstNonBlank(hubBlob.getSessionToken(), starterBlob.getSessionToken()))
                    .keyPrefix(firstNonBlank(hubBlob.getKeyPrefix(), starterBlob.getKeyPrefix()))
                    .pathStyleAccess(pathStyle)
                    .connectTimeoutMs(starterBlob.getConnectTimeoutMs())
                    .readTimeoutMs(starterBlob.getReadTimeoutMs())
                    .build();
        }

        String configuredDir = firstNonBlank(hubBlob.getLocalDir(), starterBlob.getLocalDir());
        Path blobDir = configuredDir != null
                ? Paths.get(configuredDir).toAbsolutePath().normalize()
                : HarnessHubDataSourceConfiguration.resolveDataDir(hubProperties).resolve("blobs").toAbsolutePath().normalize();
        ensureDirectoryExists(blobDir);
        log.info("Initializing ai4j-harness-hub LocalHarnessBlobStore (dir={})", blobDir);
        return new LocalHarnessBlobStore(blobDir);
    }

    private static void ensureDirectoryExists(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot create ai4j-harness-hub blob directory: " + dir, ex);
        }
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.trim().isEmpty()) {
            return primary.trim();
        }
        if (fallback != null && !fallback.trim().isEmpty()) {
            return fallback.trim();
        }
        return null;
    }
}
