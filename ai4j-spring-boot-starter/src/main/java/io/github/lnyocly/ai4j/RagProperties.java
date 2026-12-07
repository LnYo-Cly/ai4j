package io.github.lnyocly.ai4j;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring Boot configuration properties for zero-boilerplate Enterprise RAG
 * auto-configuration under {@code ai.rag.*}.
 */
@Data
@ConfigurationProperties(prefix = "ai.rag")
public class RagProperties {

    private boolean enabled = true;

    private String defaultDataset = "default";

    private String embeddingProvider = "openai";

    private String embeddingModel;

    private String chatProvider = "openai";

    private String chatModel;

    private Chunking chunking = new Chunking();

    private Retrieval retrieval = new Retrieval();

    private MultiHop multiHop = new MultiHop();

    private Rerank rerank = new Rerank();

    private Storage storage = new Storage();

    private Multimodal multimodal = new Multimodal();

    private Guardrails guardrails = new Guardrails();

    private Docling docling = new Docling();

    private Mineru mineru = new Mineru();

    private SelfHostedMineru selfHostedMineru = new SelfHostedMineru();

    private Web web = new Web();

    private Mcp mcp = new Mcp();

    @Data
    public static class Chunking {
        /**
         * Chunking strategy: {@code routing}, {@code markdown-parent-child}, {@code markdown},
         * {@code table-aware}, {@code semantic}, {@code sentence}, {@code recursive}, or {@code qa}.
         */
        private String strategy = "routing";
        private int chunkSize = 800;
        private int chunkOverlap = 120;
        private int parentChunkSize = 2400;
        private boolean contextualPrefix = true;
    }

    @Data
    public static class Retrieval {
        private boolean hybridEnabled = true;
        private boolean parentExpansionEnabled = true;
        private boolean entityRoutingEnabled = true;
        /** Entity routing mode: {@code boost} or {@code strict}. */
        private String entityFilterMode = "boost";
        /** Hybrid fusion strategy: {@code rrf}, {@code rsf}, or {@code dbsf}. */
        private String fusionStrategy = "rrf";
        private int topK = 8;
        private int finalTopK = 5;
        private int maxContextTokens = 4096;
        private Float minScore;
        private Float minRerankScore;
        private Float confidenceThreshold;
    }

    @Data
    public static class MultiHop {
        /** Opt-in cross-document iterative multi-hop retrieval with CRAG early-stop gating. */
        private boolean enabled = false;
        private int maxHops = 3;
        private int maxFollowUpQueriesPerHop = 3;
        private int maxAccumulatedHits = 24;
        private long maxTotalDurationMs = 0L;
        /** Optional dedicated model for bridge planning; defaults to {@code ai.rag.chat-model}. */
        private String model;
    }

    @Data
    public static class Rerank {
        private boolean enabled = false;
        /** Rerank provider: {@code jina}, {@code doubao}, {@code ollama}, or {@code standard}. */
        private String provider;
        private String model;
        private boolean multimodal = false;
        /** Optional host for {@code standard} rerank provider. */
        private String apiHost;
        /** Optional API key for {@code standard} rerank provider. */
        private String apiKey;
        /** Optional relative path for {@code standard} rerank provider. */
        private String rerankUrl;
    }

    @Data
    public static class Storage {
        /**
         * Overall local storage mode: {@code memory} (default) or {@code local-file}.
         * When set to {@code local-file}, auto-configures zero-dependency local file-backed
         * {@code LocalFileVectorStore}, {@code LocalFileLexicalIndexStore},
         * {@code LocalFileDocumentChunkStore}, and {@code LocalFileMediaAssetStore} under
         * {@link #localRootDir}.
         */
        private String mode = "memory";
        /** Root directory used when {@code mode=local-file} (or per-store {@code local-file} mode). */
        private String localRootDir = ".ai4j/rag";
        private String mediaRootDir;
        private String mediaUrlPrefix = "/api/rag/assets/";
        /** Parent chunk store mode: {@code memory}, {@code local-file}, or {@code vector-store}. */
        private String parentStoreMode = "memory";
        /** Lexical BM25 store mode: {@code memory}, {@code local-file}, {@code elasticsearch}, {@code postgres}, or {@code none}. */
        private String lexicalStoreMode = "memory";
    }

    @Data
    public static class Multimodal {
        private boolean multimodalEmbedding = false;
        private String visionProvider;
        private String visionModel;
        private int visionMaxConcurrency = 4;
    }

    @Data
    public static class Guardrails {
        private boolean piiRedactionEnabled = false;
        private boolean autoAbstainOnLowConfidence = true;
        private boolean autoDisambiguateEntities = true;
    }

    @Data
    public static class Docling {
        private boolean enabled = false;
        private String baseUrl;
        private String apiKey;
    }

    @Data
    public static class Mineru {
        /**
         * Cloud MinerU ingestion loader mode:
         * {@code auto} (default: enables v4 precise path when {@code ai.mineru.api-key} is configured),
         * {@code precise} (v4 with API key),
         * {@code lite} (explicit token-free v1 agent path via {@code ai.mineru.lite-base-url}),
         * {@code cloud} / {@code enabled} (v4 when API key is configured, otherwise v1 lite),
         * or {@code disabled} / {@code off}.
         */
        private String mode = "auto";
    }

    @Data
    public static class SelfHostedMineru {
        private boolean enabled = false;
        private String baseUrl;
        private String apiKey;
        private long readTimeoutSeconds = 300L;
    }

    @Data
    public static class Web {
        /** Strictly opt-in REST and AG-UI streaming controller switch. */
        private boolean enabled = false;
        private String basePath = "/api/rag";
        /**
         * Whitelisted local root directories allowed for HTTP {@code sourcePath} ingestion.
         * Empty by default to disallow arbitrary local filesystem reads over HTTP.
         */
        private List<String> allowedSourceRoots = new ArrayList<String>();
        /**
         * Optional whitelist of allowed hostnames (exact or {@code .suffix} match) for HTTP
         * {@code sourceUri} ingestion. When empty, only {@code http}/{@code https} URLs with a
         * valid public host (excluding embedded credentials, {@code localhost}/{@code *.localhost},
         * and literal loopback/private/link-local/unspecified/unique-local IPv4/IPv6 addresses)
         * are permitted.
         */
        private List<String> allowedSourceUriHosts = new ArrayList<String>();
    }

    @Data
    public static class Mcp {
        /** Enables auto-configuration of {@code RagMcpServerAdapter} and {@code RagMcpServer} when {@code RagService} is available. */
        private boolean enabled = true;
        private String serverName = "ai4j-rag-mcp";
        private String serverVersion = "1.0.0";
        private int defaultTabularLimit = 50;
    }
}
