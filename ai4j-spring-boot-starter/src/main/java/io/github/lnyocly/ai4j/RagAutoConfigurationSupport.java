package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.rag.DbsfFusionStrategy;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.EntityAwareRetrievalRouter;
import io.github.lnyocly.ai4j.rag.FusionStrategy;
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

        ConfiguredRagService createWithoutReranker() {
            return new ConfiguredRagService(
                    retriever, new NoopReranker(), contextAssembler, queryPlanner, textRedactor, properties);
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

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
