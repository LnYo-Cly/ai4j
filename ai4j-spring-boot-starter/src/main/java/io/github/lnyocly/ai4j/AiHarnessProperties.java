package io.github.lnyocly.ai4j;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spring Boot configuration properties ({@code ai4j.harness.*}) for both standalone
 * Center Control Plane deployments and embedded Spring Boot host applications.
 */
@Data
@ConfigurationProperties(prefix = "ai4j.harness")
public class AiHarnessProperties {

    /** Master switch for Harness auto-configuration. */
    private boolean enabled = true;

    /** Deployment mode: {@code standalone} (default) or {@code center}. */
    private String mode = "standalone";

    /** Logical harness ledger identifier. */
    private String harnessId = "default";

    /** Default tenant id used in non-multi-tenant or single-owner mode. */
    private String defaultTenantId = "default";

    /** When true, enforces fail-closed thread-bound TenantContext on JdbcHarnessStore. */
    private boolean multiTenant = false;

    /** Automatically initializes JDBC tables and PostgreSQL FORCE RLS policies on startup. */
    private boolean autoInitializeSchema = true;

    /** Automatically performs one-time legacy ai4j_harness_state migration in non-multi-tenant mode. */
    private boolean autoMigrateLegacyState = true;

    /** Local directory fallback for FileHarnessStore when no DataSource bean is present. */
    private String localDirectory = ".ai4j/harness";

    /** Minimum accepted edge worker protocol version (requests below fail with HTTP 426). */
    private int minEdgeProtocolVersion = 1;

    /** Offload threshold in bytes for large execution outputs/evidence stored via HarnessBlobStore. */
    private long blobOffloadThresholdBytes = 64L * 1024L;

    /** Opt-in REST &amp; SSE Center Control Plane web settings. */
    private Web web = new Web();

    /** External Claim-Check BlobStore settings ({@code local} or {@code s3}). */
    private Blob blob = new Blob();

    /** Optional tenant-isolated Redis wake-up layer settings. */
    private Redis redis = new Redis();

    /** Explicit fail-closed allowlist settings for cross-tenant ai4j-a2a peer bridging. */
    private PeerBridge peerBridge = new PeerBridge();

    @Data
    public static class Web {
        /** Strictly opt-in switch for exposing Harness Center REST &amp; SSE endpoints. */
        private boolean enabled = false;

        /** Base request path prefix for Harness Control Plane endpoints. */
        private String basePath = "/api/harness";

        /** SseEmitter timeout in milliseconds ({@code 0} means container default / no timeout). */
        private long sseTimeoutMillis = 0L;

        /** Default cursor page size for /works, /tasks, /executions queries. */
        private int defaultPageLimit = 50;

        /** Maximum allowed cursor page size. */
        private int maxPageLimit = 200;
    }

    @Data
    public static class Blob {
        /** Enables auto-configuration of HarnessBlobStore. */
        private boolean enabled = true;

        /** Blob backend type: {@code local} (default) or {@code s3}. */
        private String type = "local";

        /** Root directory for {@code local} blob store. */
        private String localDir = ".ai4j/harness-blobs";

        /** S3/MinIO endpoint URL (e.g. {@code https://s3.example.com}). */
        private String endpoint;

        /** S3/MinIO bucket name. */
        private String bucket;

        /** S3 signing region (default {@code us-east-1}). */
        private String region = "us-east-1";

        /** S3 access key id (configure via env/secret manager, never hardcode). */
        private String accessKey;

        /** S3 secret access key (configure via env/secret manager, never hardcode). */
        private String secretKey;

        /** Optional S3 temporary STS session token. */
        private String sessionToken;

        /** Optional key prefix inside the bucket. */
        private String keyPrefix;

        /** Use path-style S3 addressing (default {@code true} for MinIO compatibility). */
        private boolean pathStyleAccess = true;

        /** HTTP connect timeout in milliseconds for S3 requests. */
        private int connectTimeoutMs = 10_000;

        /** HTTP read timeout in milliseconds for S3 requests. */
        private int readTimeoutMs = 30_000;
    }

    @Data
    public static class Redis {
        /** Opt-in switch for Redis tenant-isolated wake acceleration. */
        private boolean enabled = false;

        private String host = "127.0.0.1";
        private int port = 6379;
        private String password;
        private int database = 0;
        private boolean ssl = false;
        private String keyPrefix = "ai4j:harness:lease:";
        private long ttlSeconds = 300L;
        private long fallbackPollIntervalMs = 1_000L;
        private long recoveryProbeIntervalMs = 5_000L;
        /** Enables multi-replica tenant-isolated Redis Pub/Sub SSE fanout when Redis is enabled. */
        private boolean sseFanoutEnabled = true;
        /** Redis Pub/Sub key prefix for tenant-isolated SSE fanout channels. */
        private String sseKeyPrefix = "ai4j:harness:sse:";
    }

    @Data
    public static class PeerBridge {
        /** Explicit allowlist routes (empty = fail-closed deny-all). */
        private List<RouteRule> routes = new ArrayList<RouteRule>();

        @Data
        public static class RouteRule {
            private String ruleId;
            private String sourceTenantId;
            private String targetTenantId;
            private String targetAgentEndpoint;
            private List<String> allowedScopes = new ArrayList<String>();
            private String tokenEnvRef;
            private Map<String, String> outboundActorMap = new LinkedHashMap<String, String>();
            private Map<String, String> inboundActorMap = new LinkedHashMap<String, String>();
            private List<String> allowedTargetRecipients = new ArrayList<String>();
            private long tokenTtlMillis = 300_000L;
        }
    }
}
