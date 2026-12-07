package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.document.mineru.MinerUConfig;
import io.github.lnyocly.ai4j.document.mineru.MinerUService;
import io.github.lnyocly.ai4j.rag.DbsfFusionStrategy;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.EntityAwareRetrievalRouter;
import io.github.lnyocly.ai4j.rag.FusionStrategy;
import io.github.lnyocly.ai4j.rag.InMemoryLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.NoopReranker;
import io.github.lnyocly.ai4j.rag.RagContextAssembler;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.Reranker;
import io.github.lnyocly.ai4j.rag.Retriever;
import io.github.lnyocly.ai4j.rag.RrfFusionStrategy;
import io.github.lnyocly.ai4j.rag.RsfFusionStrategy;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.rag.ingestion.DocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MinerUDocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.VectorStoreDocumentChunkStore;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Package-private factory and default-query support for {@link RagAutoConfiguration}.
 * Keeps core auto-configuration independent of optional {@code ai4j-rag} classes.
 */
final class RagAutoConfigurationSupport {

    private RagAutoConfigurationSupport() {
    }

    static RagQuery applyQueryDefaults(RagQuery query, RagProperties properties) {
        if (query == null || properties == null) {
            return query;
        }
        String defaultDataset = trimToNull(properties.getDefaultDataset());
        String defaultEmbeddingModel = trimToNull(properties.getEmbeddingModel());
        RagProperties.Retrieval retrieval = properties.getRetrieval();
        Integer defaultTopK = retrieval != null && retrieval.getTopK() > 0
                ? Integer.valueOf(retrieval.getTopK())
                : null;
        Integer defaultFinalTopK = retrieval != null && retrieval.getFinalTopK() > 0
                ? Integer.valueOf(retrieval.getFinalTopK())
                : null;
        Float defaultMinScore = retrieval == null ? null : retrieval.getMinScore();
        Float defaultMinRerankScore = retrieval == null ? null : retrieval.getMinRerankScore();
        Float defaultConfidenceThreshold = retrieval == null ? null : retrieval.getConfidenceThreshold();
        boolean defaultParentExpansion = retrieval == null || retrieval.isParentExpansionEnabled();

        RagQuery.RagQueryBuilder builder = query.toBuilder();
        if (trimToNull(query.getDataset()) == null && defaultDataset != null) {
            builder.dataset(defaultDataset);
        }
        if (trimToNull(query.getEmbeddingModel()) == null && defaultEmbeddingModel != null) {
            builder.embeddingModel(defaultEmbeddingModel);
        }
        if (query.getTopK() == null && defaultTopK != null) {
            builder.topK(defaultTopK);
        }
        if (query.getFinalTopK() == null && defaultFinalTopK != null) {
            builder.finalTopK(defaultFinalTopK);
        }
        if (query.getMinScore() == null && defaultMinScore != null) {
            builder.minScore(defaultMinScore);
        }
        if (query.getMinRerankScore() == null && defaultMinRerankScore != null) {
            builder.minRerankScore(defaultMinRerankScore);
        }
        if (query.getConfidenceThreshold() == null && defaultConfidenceThreshold != null) {
            builder.confidenceThreshold(defaultConfidenceThreshold);
        }
        if (!defaultParentExpansion) {
            builder.expandParent(false);
        }
        return builder.build();
    }

    static final class RagServiceFactory {

        private final Retriever retriever;
        private final Reranker reranker;
        private final RagContextAssembler contextAssembler;
        private final RagQueryPlanner queryPlanner;
        private final TextRedactor textRedactor;
        private final RagProperties properties;

        RagServiceFactory(Retriever retriever,
                          Reranker reranker,
                          RagContextAssembler contextAssembler,
                          RagQueryPlanner queryPlanner,
                          TextRedactor textRedactor,
                          RagProperties properties) {
            this.retriever = retriever;
            this.reranker = reranker;
            this.contextAssembler = contextAssembler;
            this.queryPlanner = queryPlanner;
            this.textRedactor = textRedactor;
            this.properties = properties;
        }

        ConfiguredRagService createWithConfiguredReranker() {
            return new ConfiguredRagService(
                    retriever, reranker, contextAssembler, queryPlanner, textRedactor, properties);
        }

        DefaultRagService createWithoutReranker() {
            return new DefaultRagService(
                    retriever, new NoopReranker(), contextAssembler, queryPlanner, textRedactor);
        }
    }

    static final class ConfiguredRagService extends DefaultRagService {

        private final RagProperties properties;

        ConfiguredRagService(Retriever retriever,
                             Reranker reranker,
                             RagContextAssembler contextAssembler,
                             RagQueryPlanner queryPlanner,
                             TextRedactor textRedactor,
                             RagProperties properties) {
            super(retriever, reranker, contextAssembler, queryPlanner, textRedactor);
            this.properties = properties;
        }

        @Override
        public RagResult search(RagQuery query) throws Exception {
            if (query == null) {
                return super.search(null);
            }
            return super.search(applyQueryDefaults(query, properties));
        }
    }

    static FusionStrategy resolveFusionStrategy(String strategy) {
        String normalized = strategy == null ? "rrf" : strategy.trim().toLowerCase(Locale.ROOT);
        if ("rsf".equals(normalized)) {
            return new RsfFusionStrategy();
        }
        if ("dbsf".equals(normalized)) {
            return new DbsfFusionStrategy();
        }
        return new RrfFusionStrategy();
    }

    static EntityAwareRetrievalRouter.Mode resolveEntityMode(String mode) {
        String normalized = mode == null ? "boost" : mode.trim().toLowerCase(Locale.ROOT);
        if ("strict".equals(normalized) || "strict_filter".equals(normalized)) {
            return EntityAwareRetrievalRouter.Mode.STRICT_FILTER;
        }
        return EntityAwareRetrievalRouter.Mode.BOOST_AND_PENALIZE;
    }

    static boolean isLocalFileStorageMode(RagProperties properties) {
        RagProperties.Storage storage = properties == null ? null : properties.getStorage();
        String mode = storage == null ? null : trimToNull(storage.getMode());
        return "local-file".equalsIgnoreCase(mode);
    }

    static Path resolveLocalSubdir(RagProperties properties, String childDir) {
        RagProperties.Storage storage = properties == null ? null : properties.getStorage();
        String root = storage == null ? null : trimToNull(storage.getLocalRootDir());
        if (root == null) {
            root = ".ai4j/rag";
        }
        return Paths.get(root).resolve(childDir);
    }

    static MediaAssetStore createMediaAssetStore(RagProperties properties) {
        RagProperties.Storage storage = properties == null ? null : properties.getStorage();
        String urlPrefix = storage == null
                ? InMemoryMediaAssetStore.DEFAULT_URL_PREFIX
                : storage.getMediaUrlPrefix();
        String rootDir = storage == null ? null : trimToNull(storage.getMediaRootDir());
        if (rootDir != null) {
            return new LocalFileMediaAssetStore(Paths.get(rootDir), urlPrefix);
        }
        if (isLocalFileStorageMode(properties)) {
            return new LocalFileMediaAssetStore(resolveLocalSubdir(properties, "media"), urlPrefix);
        }
        return new InMemoryMediaAssetStore(urlPrefix);
    }

    static DocumentChunkStore createDocumentChunkStore(RagProperties properties,
                                                       ObjectProvider<VectorStore> vectorStoreProvider) {
        RagProperties.Storage storage = properties == null ? null : properties.getStorage();
        String mode = storage == null ? null : trimToNull(storage.getParentStoreMode());
        if ("vector-store".equalsIgnoreCase(mode)) {
            VectorStore vectorStore = vectorStoreProvider == null ? null : vectorStoreProvider.getIfAvailable();
            if (vectorStore != null) {
                return new VectorStoreDocumentChunkStore(vectorStore);
            }
        }
        if ("local-file".equalsIgnoreCase(mode)
                || (isLocalFileStorageMode(properties) && (mode == null || "memory".equalsIgnoreCase(mode)))) {
            return new LocalFileDocumentChunkStore(resolveLocalSubdir(properties, "chunks"));
        }
        return new InMemoryDocumentChunkStore();
    }

    static LexicalIndexStore createDefaultOrLocalLexicalStore(RagProperties properties) {
        RagProperties.Storage storage = properties == null ? null : properties.getStorage();
        String lexicalMode = storage == null ? null : trimToNull(storage.getLexicalStoreMode());
        if ("local-file".equalsIgnoreCase(lexicalMode)
                || (isLocalFileStorageMode(properties)
                && (lexicalMode == null || "memory".equalsIgnoreCase(lexicalMode)))) {
            return new LocalFileLexicalIndexStore(resolveLocalSubdir(properties, "lexical"));
        }
        return new InMemoryLexicalIndexStore();
    }

    static DocumentLoader resolveCloudMinerULoader(RagProperties properties,
                                                   ObjectProvider<MinerUService> minerUServiceProvider,
                                                   OkHttpClient okHttpClient) {
        RagProperties.Mineru mineru = properties == null ? null : properties.getMineru();
        String rawMode = mineru == null ? null : trimToNull(mineru.getMode());
        String mode = rawMode == null ? "auto" : rawMode.toLowerCase(Locale.ROOT);
        if ("disabled".equals(mode) || "off".equals(mode) || "false".equals(mode) || "none".equals(mode)) {
            return null;
        }
        MinerUService existing = minerUServiceProvider == null ? null : minerUServiceProvider.getIfAvailable();
        if ("lite".equals(mode)) {
            if (existing != null && !existing.hasApiKey()) {
                return new MinerUDocumentLoader(existing);
            }
            MinerUConfig liteConfig = copyMinerUConfigWithoutApiKey(existing == null ? null : existing.getConfig());
            io.github.lnyocly.ai4j.service.Configuration cfg = new io.github.lnyocly.ai4j.service.Configuration();
            cfg.setMineruConfig(liteConfig);
            cfg.setOkHttpClient(okHttpClient);
            return new MinerUDocumentLoader(new MinerUService(cfg));
        }
        if ("cloud".equals(mode) || "enabled".equals(mode) || "true".equals(mode)) {
            if (existing != null) {
                return new MinerUDocumentLoader(existing);
            }
            io.github.lnyocly.ai4j.service.Configuration cfg = new io.github.lnyocly.ai4j.service.Configuration();
            cfg.setMineruConfig(new MinerUConfig());
            cfg.setOkHttpClient(okHttpClient);
            return new MinerUDocumentLoader(new MinerUService(cfg));
        }
        if ("auto".equals(mode) || "precise".equals(mode) || "v4".equals(mode)) {
            if (existing != null && existing.hasApiKey()) {
                return new MinerUDocumentLoader(existing);
            }
            return null;
        }
        return null;
    }

    private static MinerUConfig copyMinerUConfigWithoutApiKey(MinerUConfig source) {
        MinerUConfig copy = new MinerUConfig();
        if (source == null) {
            return copy;
        }
        copy.setApiKey(null);
        copy.setBaseUrl(source.getBaseUrl());
        copy.setLiteBaseUrl(source.getLiteBaseUrl());
        copy.setModelVersion(source.getModelVersion());
        copy.setIsOcr(source.getIsOcr());
        copy.setEnableFormula(source.getEnableFormula());
        copy.setEnableTable(source.getEnableTable());
        copy.setLanguage(source.getLanguage());
        copy.setPageRanges(source.getPageRanges());
        copy.setExtraFormats(source.getExtraFormats());
        copy.setDataId(source.getDataId());
        copy.setPollIntervalMs(source.getPollIntervalMs());
        copy.setPollTimeoutMs(source.getPollTimeoutMs());
        return copy;
    }

    @Configuration(proxyBeanMethods = false)
    static class LocalFileVectorStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean(VectorStore.class)
        @ConditionalOnProperty(prefix = "ai.rag.storage", name = "mode", havingValue = "local-file")
        public VectorStore localFileVectorStore(RagProperties properties) {
            return new LocalFileVectorStore(resolveLocalSubdir(properties, "vectors"));
        }
    }

    static final class DefaultOrLocalLexicalStoreCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            boolean hybridEnabled = context.getEnvironment()
                    .getProperty("ai.rag.retrieval.hybrid-enabled", Boolean.class, Boolean.TRUE)
                    .booleanValue();
            if (!hybridEnabled) {
                return ConditionOutcome.noMatch("ai.rag.retrieval.hybrid-enabled is false");
            }
            String mode = trimToNull(context.getEnvironment().getProperty("ai.rag.storage.lexical-store-mode"));
            if (mode == null || "memory".equalsIgnoreCase(mode) || "local-file".equalsIgnoreCase(mode)) {
                return ConditionOutcome.match("Default/local lexical store enabled (mode=" + (mode == null ? "default" : mode) + ")");
            }
            return ConditionOutcome.noMatch("External/disabled lexical-store-mode=" + mode);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
