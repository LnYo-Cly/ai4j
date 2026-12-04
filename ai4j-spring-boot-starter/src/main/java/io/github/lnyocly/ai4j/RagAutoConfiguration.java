package io.github.lnyocly.ai4j;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.agent.rag.RagToolset;
import io.github.lnyocly.ai4j.agent.rag.TabularDataSource;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.ElasticsearchConfig;
import io.github.lnyocly.ai4j.config.PgVectorConfig;
import io.github.lnyocly.ai4j.document.docling.DoclingConfig;
import io.github.lnyocly.ai4j.mcp.rag.RagMcpServer;
import io.github.lnyocly.ai4j.mcp.rag.RagMcpServerAdapter;
import io.github.lnyocly.ai4j.mcp.server.McpAuthProvider;
import io.github.lnyocly.ai4j.rag.Bm25Retriever;
import io.github.lnyocly.ai4j.rag.DbsfFusionStrategy;
import io.github.lnyocly.ai4j.rag.DefaultRagContextAssembler;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.DenseRetriever;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ElasticsearchLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.EmbeddingInputAdapter;
import io.github.lnyocly.ai4j.rag.EntityAliasRegistry;
import io.github.lnyocly.ai4j.rag.EntityAwareRetrievalRouter;
import io.github.lnyocly.ai4j.rag.FusionStrategy;
import io.github.lnyocly.ai4j.rag.HybridRetriever;
import io.github.lnyocly.ai4j.rag.InMemoryLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.ModelReranker;
import io.github.lnyocly.ai4j.rag.NoopReranker;
import io.github.lnyocly.ai4j.rag.ParentExpandingRetriever;
import io.github.lnyocly.ai4j.rag.PostgresLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagContextAssembler;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.Reranker;
import io.github.lnyocly.ai4j.rag.Retriever;
import io.github.lnyocly.ai4j.rag.RrfFusionStrategy;
import io.github.lnyocly.ai4j.rag.RsfFusionStrategy;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.rag.TokenAwareRagContextAssembler;
import io.github.lnyocly.ai4j.rag.distill.InMemoryKnowledgeCandidateStore;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidateStore;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.eval.AnnotationStore;
import io.github.lnyocly.ai4j.rag.eval.AuditSampler;
import io.github.lnyocly.ai4j.rag.eval.FeedbackStore;
import io.github.lnyocly.ai4j.rag.eval.InMemoryAnnotationStore;
import io.github.lnyocly.ai4j.rag.eval.InMemoryFeedbackStore;
import io.github.lnyocly.ai4j.rag.eval.OnlineCaseHarvester;
import io.github.lnyocly.ai4j.rag.ingestion.Chunker;
import io.github.lnyocly.ai4j.rag.ingestion.ContextualPrefixChunker;
import io.github.lnyocly.ai4j.rag.ingestion.DefaultMetadataEnricher;
import io.github.lnyocly.ai4j.rag.ingestion.DelimiterQaChunker;
import io.github.lnyocly.ai4j.rag.ingestion.DoclingDocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.DocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocumentProcessor;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MarkdownStructureChunker;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MetadataEnricher;
import io.github.lnyocly.ai4j.rag.ingestion.ParentChildChunker;
import io.github.lnyocly.ai4j.rag.ingestion.RecursiveTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.RoutingChunker;
import io.github.lnyocly.ai4j.rag.ingestion.SelfHostedMinerUDocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.SemanticTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.SentenceTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TableAwareChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TabularSchemaChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TextDocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.TikaDocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.VectorStoreDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.VisionDescriptionDocumentProcessor;
import io.github.lnyocly.ai4j.rag.ingestion.WhitespaceNormalizingDocumentProcessor;
import io.github.lnyocly.ai4j.rag.multihop.ChatMultiHopBridgePlanner;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopBridgePlanner;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopRagService;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import io.github.lnyocly.ai4j.service.PlatformType;
import io.github.lnyocly.ai4j.service.factory.AiService;
import io.github.lnyocly.ai4j.service.factory.AiServiceRegistration;
import io.github.lnyocly.ai4j.service.factory.AiServiceRegistry;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.rag.RagAguiAdapter;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.AllNestedConditions;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.type.AnnotatedTypeMetadata;

import javax.sql.DataSource;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Zero-boilerplate Enterprise RAG auto-configuration driven by {@code ai.rag.*} properties.
 *
 * <p>Boot 2/3/4 compatible, safely backing off whenever optional modules
 * ({@code ai4j-rag}, {@code ai4j-agent}, {@code ai4j-web}) or a {@link VectorStore} are absent.</p>
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter({AiConfigAutoConfiguration.class, AiWebAutoConfiguration.class})
@ConditionalOnProperty(prefix = "ai.rag", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(RagProperties.class)
public class RagAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    static class RagCoreConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public TextRedactor ragTextRedactor(RagProperties properties) {
            RagProperties.Guardrails guardrails = properties.getGuardrails();
            if (guardrails != null && guardrails.isPiiRedactionEnabled()) {
                return TextRedactor.standardPii();
            }
            return TextRedactor.noop();
        }

        @Bean
        @ConditionalOnMissingBean
        public EntityAliasRegistry entityAliasRegistry() {
            return new EntityAliasRegistry();
        }

        @Bean
        @ConditionalOnMissingBean
        public MediaAssetStore mediaAssetStore(RagProperties properties) {
            RagProperties.Storage storage = properties.getStorage();
            String urlPrefix = storage == null
                    ? InMemoryMediaAssetStore.DEFAULT_URL_PREFIX
                    : storage.getMediaUrlPrefix();
            String rootDir = storage == null ? null : trimToNull(storage.getMediaRootDir());
            if (rootDir != null) {
                return new LocalFileMediaAssetStore(Paths.get(rootDir), urlPrefix);
            }
            return new InMemoryMediaAssetStore(urlPrefix);
        }

        @Bean
        @ConditionalOnMissingBean
        public DocumentChunkStore documentChunkStore(RagProperties properties,
                                                     ObjectProvider<VectorStore> vectorStoreProvider) {
            RagProperties.Storage storage = properties.getStorage();
            String mode = storage == null ? null : trimToNull(storage.getParentStoreMode());
            if ("vector-store".equalsIgnoreCase(mode)) {
                VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
                if (vectorStore != null) {
                    return new VectorStoreDocumentChunkStore(vectorStore);
                }
            }
            return new InMemoryDocumentChunkStore();
        }

        @Bean
        @ConditionalOnMissingBean(LexicalIndexStore.class)
        @Conditional(InMemoryLexicalStoreCondition.class)
        public LexicalIndexStore lexicalIndexStore() {
            return new InMemoryLexicalIndexStore();
        }

        @Bean
        @ConditionalOnMissingBean(LexicalIndexStore.class)
        @Conditional(ElasticsearchLexicalStoreCondition.class)
        public LexicalIndexStore elasticsearchLexicalIndexStore(
                ObjectProvider<OkHttpClient> okHttpClientProvider,
                ObjectProvider<ElasticsearchConfig> elasticsearchConfigProvider,
                ObjectProvider<ElasticsearchConfigProperties> elasticsearchPropertiesProvider,
                ObjectProvider<AiService> aiServiceProvider) {
            AiService aiService = aiServiceProvider.getIfAvailable();
            OkHttpClient okHttpClient = okHttpClientProvider.getIfAvailable();
            if (okHttpClient == null && aiService != null && aiService.getConfiguration() != null) {
                okHttpClient = aiService.getConfiguration().getOkHttpClient();
            }
            if (okHttpClient == null) {
                okHttpClient = new OkHttpClient();
            }
            ElasticsearchConfig config = elasticsearchConfigProvider.getIfAvailable();
            if (config == null && aiService != null && aiService.getConfiguration() != null) {
                config = aiService.getConfiguration().getElasticsearchConfig();
            }
            if (config == null) {
                ElasticsearchConfigProperties props = elasticsearchPropertiesProvider.getIfAvailable();
                if (props != null) {
                    config = new ElasticsearchConfig();
                    config.setEnabled(props.isEnabled());
                    config.setHost(props.getHost());
                    config.setApiKey(props.getApiKey());
                    config.setUsername(props.getUsername());
                    config.setPassword(props.getPassword());
                    config.setIndexName(props.getIndexName());
                    config.setVectorDim(props.getVectorDim());
                }
            }
            if (config == null) {
                config = new ElasticsearchConfig();
            }
            return new ElasticsearchLexicalIndexStore(okHttpClient, config);
        }

        @Bean
        @ConditionalOnMissingBean(LexicalIndexStore.class)
        @Conditional(PostgresLexicalStoreCondition.class)
        public LexicalIndexStore postgresLexicalIndexStore(
                ObjectProvider<DataSource> dataSourceProvider,
                ObjectProvider<PgVectorConfig> pgVectorConfigProvider,
                ObjectProvider<PgVectorConfigProperties> pgVectorPropertiesProvider,
                ObjectProvider<AiService> aiServiceProvider) {
            DataSource dataSource = dataSourceProvider.getIfAvailable();
            if (dataSource != null) {
                return new PostgresLexicalIndexStore(dataSource);
            }
            PgVectorConfig config = pgVectorConfigProvider.getIfAvailable();
            if (config == null) {
                AiService aiService = aiServiceProvider.getIfAvailable();
                if (aiService != null && aiService.getConfiguration() != null) {
                    config = aiService.getConfiguration().getPgVectorConfig();
                }
            }
            if (config == null) {
                PgVectorConfigProperties props = pgVectorPropertiesProvider.getIfAvailable();
                if (props != null) {
                    config = new PgVectorConfig();
                    config.setEnabled(props.isEnabled());
                    config.setJdbcUrl(props.getJdbcUrl());
                    config.setUsername(props.getUsername());
                    config.setPassword(props.getPassword());
                    config.setTableName(props.getTableName());
                    config.setIdColumn(props.getIdColumn());
                    config.setDatasetColumn(props.getDatasetColumn());
                    config.setVectorColumn(props.getVectorColumn());
                    config.setContentColumn(props.getContentColumn());
                    config.setMetadataColumn(props.getMetadataColumn());
                    config.setDistanceOperator(props.getDistanceOperator());
                }
            }
            if (config == null) {
                throw new IllegalStateException(
                        "DataSource or PgVectorConfig is required when ai.rag.storage.lexical-store-mode=postgres");
            }
            return new PostgresLexicalIndexStore(config);
        }

        @Bean
        @ConditionalOnMissingBean
        public EmbeddingInputAdapter ragEmbeddingInputAdapter(RagProperties properties) {
            RagProperties.Multimodal multimodal = properties.getMultimodal();
            if (multimodal != null && multimodal.isMultimodalEmbedding()) {
                return EmbeddingInputAdapter.multimodal();
            }
            return EmbeddingInputAdapter.textOnly();
        }

        @Bean
        @Primary
        @Conditional(MissingCustomRagContextAssemblerCondition.class)
        public RagContextAssembler tokenAwareRagContextAssembler(RagProperties properties) {
            RagProperties.Retrieval retrieval = properties.getRetrieval();
            int maxTokens = retrieval == null ? 4096 : retrieval.getMaxContextTokens();
            if (maxTokens > 0) {
                return new TokenAwareRagContextAssembler(trimToNull(properties.getChatModel()), maxTokens);
            }
            return new DefaultRagContextAssembler();
        }

        @Bean
        @Primary
        @ConditionalOnProperty(prefix = "ai.rag.rerank", name = "enabled", havingValue = "true")
        @Conditional(MissingCustomRerankerCondition.class)
        public Reranker ragModelReranker(RagProperties properties,
                                         ObjectProvider<IRerankService> rerankServiceProvider,
                                         ObjectProvider<AiService> aiServiceProvider,
                                         ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
            RagProperties.Rerank rerank = properties.getRerank();
            String model = rerank == null ? null : trimToNull(rerank.getModel());
            IRerankService rerankService = resolveRerankService(
                    properties, rerankServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
            if (rerankService == null || model == null) {
                return new NoopReranker();
            }
            return new ModelReranker(rerankService, model, rerank.isMultimodal());
        }

        @Bean
        @ConditionalOnMissingBean(Reranker.class)
        public Reranker defaultRagReranker() {
            return new NoopReranker();
        }

        @Bean
        @ConditionalOnMissingBean
        public Chunker ragChunker(RagProperties properties,
                                  ObjectProvider<IEmbeddingService> embeddingServiceProvider,
                                  ObjectProvider<AiService> aiServiceProvider,
                                  ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
            RagProperties.Chunking chunking = properties.getChunking();
            String strategy = chunking == null || trimToNull(chunking.getStrategy()) == null
                    ? "routing"
                    : chunking.getStrategy().trim().toLowerCase(Locale.ROOT);
            int chunkSize = chunking == null || chunking.getChunkSize() <= 0 ? 800 : chunking.getChunkSize();
            int rawOverlap = chunking == null ? 120 : chunking.getChunkOverlap();
            int chunkOverlap = Math.max(0, Math.min(rawOverlap, Math.max(0, chunkSize - 1)));
            int parentSize = chunking == null || chunking.getParentChunkSize() <= 0 ? 2400 : chunking.getParentChunkSize();
            int parentOverlap = Math.max(0, Math.min(chunkOverlap, Math.max(0, parentSize - 1)));
            boolean parentEnabled = properties.getRetrieval() == null || properties.getRetrieval().isParentExpansionEnabled();

            Chunker base;
            if ("markdown-parent-child".equals(strategy)) {
                base = new ParentChildChunker(
                        new MarkdownStructureChunker(parentSize, parentOverlap),
                        new RecursiveTextChunker(chunkSize, chunkOverlap));
            } else if ("markdown".equals(strategy)) {
                base = new MarkdownStructureChunker(chunkSize, chunkOverlap);
            } else if ("table-aware".equals(strategy)) {
                base = new TableAwareChunker(chunkSize, new RecursiveTextChunker(chunkSize, chunkOverlap));
            } else if ("semantic".equals(strategy)) {
                IEmbeddingService embeddingService = tryResolveEmbeddingService(
                        properties, embeddingServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
                if (embeddingService != null) {
                    base = new SemanticTextChunker(embeddingService, trimToNull(properties.getEmbeddingModel()), chunkSize, 0.95d);
                } else {
                    base = new SentenceTextChunker(chunkSize, chunkOverlap);
                }
            } else if ("sentence".equals(strategy)) {
                base = new SentenceTextChunker(chunkSize, chunkOverlap);
            } else if ("recursive".equals(strategy)) {
                base = new RecursiveTextChunker(chunkSize, chunkOverlap);
            } else if ("qa".equals(strategy)) {
                base = DelimiterQaChunker.byQaHeadings();
            } else {
                Chunker markdownChunker = parentEnabled
                        ? new ParentChildChunker(
                                new MarkdownStructureChunker(parentSize, parentOverlap),
                                new RecursiveTextChunker(chunkSize, chunkOverlap))
                        : new MarkdownStructureChunker(chunkSize, chunkOverlap);
                Chunker fallbackChunker = new TableAwareChunker(chunkSize, new RecursiveTextChunker(chunkSize, chunkOverlap));
                base = new RoutingChunker(fallbackChunker)
                        .addRule(RoutingChunker.byLargeTable(), new TabularSchemaChunker())
                        .addRule(RoutingChunker.byMetadataEquals(RagMetadataKeys.KNOWLEDGE_LAYER, "VERIFIED_QA"),
                                DelimiterQaChunker.byQaHeadings())
                        .addRule(RoutingChunker.byMetadataEquals("docType", "faq"),
                                DelimiterQaChunker.byQaHeadings())
                        .addRule(RoutingChunker.byMarkdownHeadings(), markdownChunker)
                        .addRule(RoutingChunker.byMimeType("text/markdown"), markdownChunker);
            }

            if (chunking == null || chunking.isContextualPrefix()) {
                return new ContextualPrefixChunker(base);
            }
            return base;
        }

        @Bean
        @ConditionalOnBean(VectorStore.class)
        @ConditionalOnMissingBean
        public IngestionPipeline ingestionPipeline(RagProperties properties,
                                                   VectorStore vectorStore,
                                                   Chunker chunker,
                                                   EmbeddingInputAdapter embeddingInputAdapter,
                                                   ObjectProvider<IEmbeddingService> embeddingServiceProvider,
                                                   ObjectProvider<IChatService> chatServiceProvider,
                                                   ObjectProvider<AiService> aiServiceProvider,
                                                   ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider,
                                                   ObjectProvider<LexicalIndexStore> lexicalIndexStoreProvider,
                                                   ObjectProvider<DocumentChunkStore> documentChunkStoreProvider,
                                                   ObjectProvider<MediaAssetStore> mediaAssetStoreProvider,
                                                   ObjectProvider<TextRedactor> textRedactorProvider,
                                                   ObjectProvider<DocumentLoader> customDocumentLoaders,
                                                   ObjectProvider<LoadedDocumentProcessor> customProcessors,
                                                   ObjectProvider<MetadataEnricher> customEnrichers) {
            IEmbeddingService embeddingService = requireEmbeddingService(
                    properties, embeddingServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
            MediaAssetStore mediaAssetStore = mediaAssetStoreProvider.getIfAvailable();
            AiService aiService = aiServiceProvider.getIfAvailable();
            OkHttpClient okHttpClient = aiService != null && aiService.getConfiguration() != null
                    ? aiService.getConfiguration().getOkHttpClient()
                    : null;

            List<DocumentLoader> loaders = new ArrayList<DocumentLoader>();
            loaders.add(new TextDocumentLoader());
            for (DocumentLoader custom : customDocumentLoaders) {
                if (custom != null) {
                    loaders.add(custom);
                }
            }
            RagProperties.Docling docling = properties.getDocling();
            if (docling != null && docling.isEnabled() && trimToNull(docling.getBaseUrl()) != null) {
                DoclingConfig doclingConfig = DoclingConfig.builder()
                        .baseUrl(docling.getBaseUrl().trim())
                        .apiKey(trimToNull(docling.getApiKey()))
                        .build();
                loaders.add(new DoclingDocumentLoader(doclingConfig, okHttpClient));
            }
            RagProperties.SelfHostedMineru mineru = properties.getSelfHostedMineru();
            if (mineru != null && mineru.isEnabled() && trimToNull(mineru.getBaseUrl()) != null) {
                loaders.add(SelfHostedMinerUDocumentLoader.builder()
                        .baseUrl(mineru.getBaseUrl().trim())
                        .apiKey(trimToNull(mineru.getApiKey()))
                        .okHttpClient(okHttpClient)
                        .build());
            }
            loaders.add(new TikaDocumentLoader());

            List<LoadedDocumentProcessor> processors = new ArrayList<LoadedDocumentProcessor>();
            processors.add(new WhitespaceNormalizingDocumentProcessor());
            RagProperties.Multimodal multimodal = properties.getMultimodal();
            if (multimodal != null && trimToNull(multimodal.getVisionModel()) != null) {
                IChatService visionChat = resolveVisionChatService(
                        properties, chatServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
                if (visionChat != null) {
                    processors.add(VisionDescriptionDocumentProcessor.builder()
                            .chatService(visionChat)
                            .model(multimodal.getVisionModel().trim())
                            .mediaAssetStore(mediaAssetStore)
                            .maxConcurrency(Math.max(1, multimodal.getVisionMaxConcurrency()))
                            .build());
                }
            }
            for (LoadedDocumentProcessor custom : customProcessors) {
                if (custom != null) {
                    processors.add(custom);
                }
            }

            List<MetadataEnricher> enrichers = new ArrayList<MetadataEnricher>();
            enrichers.add(new DefaultMetadataEnricher());
            for (MetadataEnricher custom : customEnrichers) {
                if (custom != null) {
                    enrichers.add(custom);
                }
            }

            return IngestionPipeline.builder()
                    .embeddingService(embeddingService)
                    .vectorStore(vectorStore)
                    .lexicalIndexStore(lexicalIndexStoreProvider.getIfAvailable())
                    .documentChunkStore(documentChunkStoreProvider.getIfAvailable())
                    .mediaAssetStore(mediaAssetStore)
                    .textRedactor(textRedactorProvider.getIfAvailable())
                    .embeddingInputAdapter(embeddingInputAdapter)
                    .defaultEmbeddingModel(trimToNull(properties.getEmbeddingModel()))
                    .documentLoaders(loaders)
                    .defaultChunker(chunker)
                    .defaultDocumentProcessors(processors)
                    .defaultMetadataEnrichers(enrichers)
                    .build();
        }

        @Bean
        @ConditionalOnBean(VectorStore.class)
        @ConditionalOnMissingBean
        public RagService ragService(RagProperties properties,
                                     VectorStore vectorStore,
                                     EmbeddingInputAdapter embeddingInputAdapter,
                                     Reranker reranker,
                                     RagContextAssembler contextAssembler,
                                     ObjectProvider<IEmbeddingService> embeddingServiceProvider,
                                     ObjectProvider<AiService> aiServiceProvider,
                                     ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider,
                                     ObjectProvider<LexicalIndexStore> lexicalIndexStoreProvider,
                                     ObjectProvider<DocumentChunkStore> documentChunkStoreProvider,
                                     ObjectProvider<EntityAliasRegistry> entityAliasRegistryProvider,
                                     ObjectProvider<RagQueryPlanner> queryPlannerProvider,
                                     ObjectProvider<TextRedactor> textRedactorProvider) {
            IEmbeddingService embeddingService = requireEmbeddingService(
                    properties, embeddingServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
            TextRedactor redactor = textRedactorProvider.getIfAvailable();
            TextRedactor effectiveRedactor = redactor == null ? TextRedactor.noop() : redactor;
            RagProperties.Retrieval retrieval = properties.getRetrieval();

            Retriever retriever = new DenseRetriever(
                    embeddingService,
                    vectorStore,
                    trimToNull(properties.getEmbeddingModel()),
                    embeddingInputAdapter,
                    effectiveRedactor);

            LexicalIndexStore lexicalStore = lexicalIndexStoreProvider.getIfAvailable();
            if ((retrieval == null || retrieval.isHybridEnabled()) && lexicalStore != null) {
                FusionStrategy fusionStrategy = resolveFusionStrategy(retrieval == null ? null : retrieval.getFusionStrategy());
                retriever = new HybridRetriever(
                        Arrays.<Retriever>asList(retriever, Bm25Retriever.fromStore(lexicalStore)),
                        fusionStrategy);
            }

            if (retrieval == null || retrieval.isEntityRoutingEnabled()) {
                EntityAliasRegistry aliasRegistry = entityAliasRegistryProvider.getIfAvailable();
                EntityAwareRetrievalRouter.Mode mode = resolveEntityMode(
                        retrieval == null ? null : retrieval.getEntityFilterMode());
                retriever = new EntityAwareRetrievalRouter(retriever, aliasRegistry, mode);
            }

            DocumentChunkStore chunkStore = documentChunkStoreProvider.getIfAvailable();
            if ((retrieval == null || retrieval.isParentExpansionEnabled()) && chunkStore != null) {
                retriever = new ParentExpandingRetriever(retriever, chunkStore);
            }

            return new ConfiguredRagService(
                    retriever,
                    reranker,
                    contextAssembler,
                    queryPlannerProvider.getIfAvailable(),
                    effectiveRedactor,
                    properties);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RagPipeline.class)
    @Import(RagCoreConfiguration.class)
    static class RagPipelineConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "ai.rag.multi-hop", name = "enabled", havingValue = "true")
        public MultiHopBridgePlanner multiHopBridgePlanner(
                RagProperties properties,
                ObjectProvider<IChatService> chatServiceProvider,
                ObjectProvider<AiService> aiServiceProvider,
                ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
            IChatService chatService = resolveChatService(
                    properties, chatServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
            RagProperties.MultiHop multiHop = properties.getMultiHop();
            String model = firstNonBlank(
                    multiHop == null ? null : multiHop.getModel(),
                    trimToNull(properties.getChatModel()));
            if (chatService == null || model == null) {
                return null;
            }
            return ChatMultiHopBridgePlanner.builder()
                    .chatService(chatService)
                    .model(model)
                    .build();
        }

        @Bean
        @ConditionalOnBean({IngestionPipeline.class, RagService.class})
        @ConditionalOnMissingBean
        public RagPipeline ragPipeline(RagProperties properties,
                                       IngestionPipeline ingestionPipeline,
                                       RagService ragService,
                                       Reranker reranker,
                                       RagContextAssembler contextAssembler,
                                       ObjectProvider<MultiHopBridgePlanner> multiHopBridgePlannerProvider,
                                       ObjectProvider<IChatService> chatServiceProvider,
                                       ObjectProvider<AiService> aiServiceProvider,
                                       ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider,
                                       ObjectProvider<DocumentChunkStore> documentChunkStoreProvider,
                                       ObjectProvider<MediaAssetStore> mediaAssetStoreProvider,
                                       ObjectProvider<LexicalIndexStore> lexicalIndexStoreProvider,
                                       ObjectProvider<EntityAliasRegistry> entityAliasRegistryProvider,
                                       ObjectProvider<TextRedactor> textRedactorProvider) {
            IChatService chatService = resolveChatService(
                    properties, chatServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
            RagProperties.Guardrails guardrails = properties.getGuardrails();
            RagProperties.Retrieval retrieval = properties.getRetrieval();
            RagProperties.MultiHop multiHop = properties.getMultiHop();

            RagService effectiveRagService = ragService;
            MultiHopBridgePlanner bridgePlanner = multiHopBridgePlannerProvider.getIfAvailable();
            if (multiHop != null && multiHop.isEnabled()
                    && bridgePlanner != null
                    && !(ragService instanceof MultiHopRagService)) {
                effectiveRagService = MultiHopRagService.builder()
                        .delegate(ragService)
                        .bridgePlanner(bridgePlanner)
                        .reranker(reranker)
                        .contextAssembler(contextAssembler)
                        .maxHops(multiHop.getMaxHops())
                        .maxFollowUpQueriesPerHop(multiHop.getMaxFollowUpQueriesPerHop())
                        .maxAccumulatedHits(multiHop.getMaxAccumulatedHits())
                        .maxTotalDurationMs(multiHop.getMaxTotalDurationMs())
                        .build();
            }

            return RagPipeline.builder()
                    .ingestionPipeline(ingestionPipeline)
                    .ragService(effectiveRagService)
                    .chatService(chatService)
                    .defaultChatModel(trimToNull(properties.getChatModel()))
                    .defaultDataset(trimToNull(properties.getDefaultDataset()))
                    .defaultEmbeddingModel(trimToNull(properties.getEmbeddingModel()))
                    .autoAbstainOnLowConfidence(guardrails == null || guardrails.isAutoAbstainOnLowConfidence())
                    .autoDisambiguateEntities(guardrails == null || guardrails.isAutoDisambiguateEntities())
                    .defaultConfidenceThreshold(retrieval == null ? null : retrieval.getConfidenceThreshold())
                    .documentChunkStore(documentChunkStoreProvider.getIfAvailable())
                    .mediaAssetStore(mediaAssetStoreProvider.getIfAvailable())
                    .lexicalIndexStore(lexicalIndexStoreProvider.getIfAvailable())
                    .entityAliasRegistry(entityAliasRegistryProvider.getIfAvailable())
                    .textRedactor(textRedactorProvider.getIfAvailable())
                    .build();
        }

        @Bean
        @ConditionalOnMissingBean
        public KnowledgeDistiller knowledgeDistiller() {
            return new KnowledgeDistiller();
        }

        @Bean
        @ConditionalOnMissingBean
        public OnlineCaseHarvester onlineCaseHarvester() {
            return new OnlineCaseHarvester();
        }

        @Bean
        @ConditionalOnMissingBean
        public AuditSampler auditSampler() {
            return new AuditSampler();
        }

        @Bean
        @ConditionalOnMissingBean
        public FeedbackStore ragFeedbackStore() {
            return new InMemoryFeedbackStore();
        }

        @Bean
        @ConditionalOnMissingBean
        public AnnotationStore ragAnnotationStore() {
            return new InMemoryAnnotationStore();
        }

        @Bean
        @ConditionalOnMissingBean
        public KnowledgeCandidateStore ragKnowledgeCandidateStore() {
            return new InMemoryKnowledgeCandidateStore();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RagToolset.class)
    @Import(RagCoreConfiguration.class)
    static class RagToolsetConfiguration {

        @Bean
        @ConditionalOnBean(RagService.class)
        @ConditionalOnMissingBean
        public RagToolset ragToolset(RagProperties properties,
                                     RagService ragService,
                                     ObjectProvider<DocumentChunkStore> documentChunkStoreProvider,
                                     ObjectProvider<MediaAssetStore> mediaAssetStoreProvider,
                                     ObjectProvider<IChatService> chatServiceProvider,
                                     ObjectProvider<AiService> aiServiceProvider,
                                     ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider,
                                     ObjectProvider<TabularDataSource> tabularDataSourceProvider,
                                     ObjectProvider<RagFilterExpressionResolver> filterExpressionResolverProvider) {
            String dataset = firstNonBlank(properties.getDefaultDataset(), "default");
            String embeddingModel = firstNonBlank(properties.getEmbeddingModel(), "default");
            RagProperties.Retrieval retrieval = properties.getRetrieval();
            int topK = retrieval != null && retrieval.getTopK() > 0 ? retrieval.getTopK() : 8;

            RagToolset.Builder builder = RagToolset.builder(ragService)
                    .dataset(dataset)
                    .embeddingModel(embeddingModel)
                    .topK(topK)
                    .minRerankScore(retrieval == null ? null : retrieval.getMinRerankScore())
                    .confidenceThreshold(retrieval == null ? null : retrieval.getConfidenceThreshold());

            RagFilterExpressionResolver filterResolver = filterExpressionResolverProvider.getIfAvailable();
            if (filterResolver != null) {
                builder.filterExpressionSupplier(filterResolver::resolve);
            }
            DocumentChunkStore chunkStore = documentChunkStoreProvider.getIfAvailable();
            if (chunkStore != null) {
                builder.documentChunkStore(chunkStore);
            }
            MediaAssetStore mediaAssetStore = mediaAssetStoreProvider.getIfAvailable();
            RagProperties.Multimodal multimodal = properties.getMultimodal();
            if (mediaAssetStore != null && multimodal != null && trimToNull(multimodal.getVisionModel()) != null) {
                IChatService visionChat = resolveVisionChatService(
                        properties, chatServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
                if (visionChat != null) {
                    builder.visionChatService(visionChat)
                            .visionModel(multimodal.getVisionModel().trim())
                            .mediaAssetStore(mediaAssetStore);
                }
            }
            TabularDataSource tabularDataSource = tabularDataSourceProvider.getIfAvailable();
            if (tabularDataSource != null) {
                builder.tabularDataSource(tabularDataSource);
            }
            return builder.build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RagMcpServerAdapter.class, TabularDataSource.class})
    static class RagMcpTabularBridgeConfiguration {

        @Bean
        @ConditionalOnBean(TabularDataSource.class)
        @ConditionalOnMissingBean(RagMcpServerAdapter.TabularQueryHandler.class)
        public RagMcpServerAdapter.TabularQueryHandler ragMcpTabularQueryHandler(
                final TabularDataSource tabularDataSource) {
            return new RagMcpServerAdapter.TabularQueryHandler() {
                @Override
                public RagMcpServerAdapter.TabularQueryResponse query(
                        String tableId,
                        String queryOrFilter,
                        int limit,
                        RagMcpServerAdapter.McpRequestContext requestContext) {
                    TabularDataSource.TabularQuery query = buildTabularQuery(tableId, queryOrFilter, limit);
                    TabularDataSource.TabularQueryResult result = tabularDataSource.query(query);
                    return RagMcpServerAdapter.TabularQueryResponse.builder()
                            .tableId(result.getTable())
                            .columns(result.getColumns())
                            .rows(result.getRows())
                            .totalRowCount(result.getTotalRowCount())
                            .truncated(result.isTruncated())
                            .summary("matched=" + result.getMatchedRowCount() + "/" + result.getTotalRowCount())
                            .build();
                }
            };
        }

        private static TabularDataSource.TabularQuery buildTabularQuery(String tableId,
                                                                        String queryOrFilter,
                                                                        int limit) {
            TabularDataSource.TabularQuery.TabularQueryBuilder qb = TabularDataSource.TabularQuery.builder()
                    .table(tableId)
                    .limit(limit > 0 ? Integer.valueOf(limit) : null);
            String trimmed = trimToNull(queryOrFilter);
            if (trimmed == null || "*".equals(trimmed) || "all".equalsIgnoreCase(trimmed)) {
                return qb.build();
            }
            if (trimmed.startsWith("{")) {
                try {
                    JsonNode root = JsonCodec.readTree(trimmed);
                    if (root != null && root.isObject()) {
                        qb.select(readStringList(root.get("select")));
                        qb.filters(readFilterConditions(root.get("filters")));
                        List<String> groupBy = readStringList(root.has("group_by") ? root.get("group_by") : root.get("groupBy"));
                        qb.groupBy(groupBy);
                        qb.aggregations(readAggregations(root.get("aggregations")));
                        String sortBy = readText(root.has("sort_by") ? root.get("sort_by") : root.get("sortBy"));
                        if (sortBy != null) {
                            qb.sortBy(sortBy);
                        }
                        JsonNode descNode = root.get("descending");
                        if (descNode != null && descNode.isBoolean()) {
                            qb.descending(descNode.asBoolean());
                        }
                        JsonNode limitNode = root.get("limit");
                        if (limitNode != null && limitNode.isNumber() && limitNode.asInt() > 0) {
                            qb.limit(Integer.valueOf(limitNode.asInt()));
                        }
                        return qb.build();
                    }
                } catch (RuntimeException ignored) {
                    // Fall through to simple predicate parsing when input is not a JSON query object.
                }
            }
            List<TabularDataSource.FilterCondition> predicates = parseSimplePredicates(trimmed);
            if (!predicates.isEmpty()) {
                qb.filters(predicates);
            }
            return qb.build();
        }

        private static List<String> readStringList(JsonNode node) {
            if (node == null || !node.isArray() || node.size() == 0) {
                return null;
            }
            List<String> values = new ArrayList<String>(node.size());
            for (int i = 0; i < node.size(); i++) {
                String text = readText(node.get(i));
                if (text != null) {
                    values.add(text);
                }
            }
            return values.isEmpty() ? null : values;
        }

        private static List<TabularDataSource.FilterCondition> readFilterConditions(JsonNode node) {
            if (node == null || !node.isArray() || node.size() == 0) {
                return null;
            }
            List<TabularDataSource.FilterCondition> filters = new ArrayList<TabularDataSource.FilterCondition>(node.size());
            for (int i = 0; i < node.size(); i++) {
                JsonNode item = node.get(i);
                if (item == null || !item.isObject()) {
                    continue;
                }
                String col = readText(item.get("column"));
                if (col == null) {
                    continue;
                }
                String op = firstNonBlank(readText(item.get("op")), "eq");
                Object value = extractJsonScalar(item.get("value"));
                filters.add(TabularDataSource.FilterCondition.builder()
                        .column(col)
                        .op(op)
                        .value(value)
                        .build());
            }
            return filters.isEmpty() ? null : filters;
        }

        private static List<TabularDataSource.AggregationSpec> readAggregations(JsonNode node) {
            if (node == null || !node.isArray() || node.size() == 0) {
                return null;
            }
            List<TabularDataSource.AggregationSpec> specs = new ArrayList<TabularDataSource.AggregationSpec>(node.size());
            for (int i = 0; i < node.size(); i++) {
                JsonNode item = node.get(i);
                if (item == null || !item.isObject()) {
                    continue;
                }
                String op = readText(item.get("op"));
                if (op == null) {
                    continue;
                }
                String col = firstNonBlank(readText(item.get("column")), "*");
                String alias = readText(item.get("alias"));
                specs.add(TabularDataSource.AggregationSpec.builder()
                        .op(op)
                        .column(col)
                        .alias(alias)
                        .build());
            }
            return specs.isEmpty() ? null : specs;
        }

        private static List<TabularDataSource.FilterCondition> parseSimplePredicates(String raw) {
            String[] parts = raw.split("\\s+AND\\s+|\\s+and\\s+|;");
            List<TabularDataSource.FilterCondition> list = new ArrayList<TabularDataSource.FilterCondition>();
            String[] ops = new String[]{">=", "<=", "!=", "<>", "==", "=", ">", "<", "~"};
            for (String part : parts) {
                String token = trimToNull(part);
                if (token == null) {
                    continue;
                }
                for (String op : ops) {
                    int idx = token.indexOf(op);
                    if (idx > 0 && idx + op.length() < token.length()) {
                        String col = trimToNull(token.substring(0, idx));
                        String val = trimToNull(token.substring(idx + op.length()));
                        if (col != null && val != null) {
                            if ((val.startsWith("'") && val.endsWith("'") && val.length() >= 2)
                                    || (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2)) {
                                val = val.substring(1, val.length() - 1);
                            }
                            String normalizedOp = "~".equals(op) ? "contains" : op;
                            list.add(TabularDataSource.FilterCondition.builder()
                                    .column(col)
                                    .op(normalizedOp)
                                    .value(val)
                                    .build());
                        }
                        break;
                    }
                }
            }
            return list;
        }

        private static Object extractJsonScalar(JsonNode node) {
            if (node == null || node.isNull()) {
                return null;
            }
            if (node.isBoolean()) {
                return Boolean.valueOf(node.asBoolean());
            }
            if (node.isIntegralNumber()) {
                return Long.valueOf(node.asLong());
            }
            if (node.isFloatingPointNumber()) {
                return Double.valueOf(node.asDouble());
            }
            return node.asText();
        }

        private static String readText(JsonNode node) {
            if (node == null || node.isNull()) {
                return null;
            }
            return trimToNull(node.asText());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RagMcpServerAdapter.class)
    @Import(RagCoreConfiguration.class)
    static class RagMcpConfiguration {

        @Bean
        @ConditionalOnBean(RagService.class)
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "ai.rag.mcp", name = "enabled", havingValue = "true", matchIfMissing = true)
        public RagMcpServerAdapter ragMcpServerAdapter(
                RagProperties properties,
                RagService ragService,
                ObjectProvider<DocumentChunkStore> documentChunkStoreProvider,
                ObjectProvider<MediaAssetStore> mediaAssetStoreProvider,
                ObjectProvider<IChatService> chatServiceProvider,
                ObjectProvider<AiService> aiServiceProvider,
                ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider,
                ObjectProvider<RagMcpServerAdapter.TenantFilterResolver> tenantFilterResolverProvider,
                ObjectProvider<RagFilterExpressionResolver> filterExpressionResolverProvider,
                ObjectProvider<RagMcpServerAdapter.TabularQueryHandler> tabularQueryHandlerProvider) {
            String dataset = firstNonBlank(properties.getDefaultDataset(), "default");
            String embeddingModel = firstNonBlank(properties.getEmbeddingModel(), "default");
            RagProperties.Retrieval retrieval = properties.getRetrieval();
            int topK = retrieval != null && retrieval.getTopK() > 0 ? retrieval.getTopK() : 8;
            RagProperties.Mcp mcp = properties.getMcp();

            RagMcpServerAdapter.Builder builder = RagMcpServerAdapter.builder(ragService)
                    .serverName(firstNonBlank(mcp == null ? null : mcp.getServerName(), "ai4j-rag-mcp"))
                    .serverVersion(firstNonBlank(mcp == null ? null : mcp.getServerVersion(), "1.0.0"))
                    .dataset(dataset)
                    .embeddingModel(embeddingModel)
                    .topK(topK)
                    .minRerankScore(retrieval == null ? null : retrieval.getMinRerankScore())
                    .confidenceThreshold(retrieval == null ? null : retrieval.getConfidenceThreshold())
                    .defaultTabularLimit(mcp != null && mcp.getDefaultTabularLimit() > 0
                            ? mcp.getDefaultTabularLimit()
                            : RagMcpServerAdapter.DEFAULT_TABULAR_LIMIT);

            DocumentChunkStore chunkStore = documentChunkStoreProvider.getIfAvailable();
            if (chunkStore != null) {
                builder.documentChunkStore(chunkStore);
            }

            MediaAssetStore mediaAssetStore = mediaAssetStoreProvider.getIfAvailable();
            RagProperties.Multimodal multimodal = properties.getMultimodal();
            if (mediaAssetStore != null && multimodal != null && trimToNull(multimodal.getVisionModel()) != null) {
                IChatService visionChat = resolveVisionChatService(
                        properties, chatServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
                if (visionChat != null) {
                    builder.visionChatService(visionChat)
                            .visionModel(multimodal.getVisionModel().trim())
                            .mediaAssetStore(mediaAssetStore);
                }
            }

            RagMcpServerAdapter.TenantFilterResolver tenantResolver = tenantFilterResolverProvider.getIfAvailable();
            if (tenantResolver != null) {
                builder.tenantFilterResolver(tenantResolver);
            } else {
                final RagFilterExpressionResolver filterResolver = filterExpressionResolverProvider.getIfAvailable();
                if (filterResolver != null) {
                    builder.tenantFilterResolver(new RagMcpServerAdapter.TenantFilterResolver() {
                        @Override
                        public FilterExpression resolve(RagMcpServerAdapter.McpRequestContext context) {
                            return filterResolver.resolve();
                        }
                    });
                }
            }

            RagMcpServerAdapter.TabularQueryHandler tabularQueryHandler = tabularQueryHandlerProvider.getIfAvailable();
            if (tabularQueryHandler != null) {
                builder.tabularQueryHandler(tabularQueryHandler);
            }

            return builder.build();
        }

        @Bean
        @ConditionalOnBean(RagMcpServerAdapter.class)
        @ConditionalOnMissingBean
        public RagMcpServer ragMcpServer(
                RagMcpServerAdapter adapter,
                ObjectProvider<McpAuthProvider> authProvider,
                ObjectProvider<RagMcpServer.RequestContextResolver> requestContextResolverProvider) {
            RagMcpServer.Builder builder = RagMcpServer.builder(adapter);
            McpAuthProvider auth = authProvider.getIfAvailable();
            if (auth != null) {
                builder.authProvider(auth);
            }
            RagMcpServer.RequestContextResolver contextResolver = requestContextResolverProvider.getIfAvailable();
            if (contextResolver != null) {
                builder.requestContextResolver(contextResolver);
            }
            return builder.build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RagAguiAdapter.class, AguiSseCodec.class})
    static class RagAguiConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public RagAguiAdapter ragAguiAdapter(ObjectProvider<AguiSseCodec> aguiSseCodecProvider) {
            AguiSseCodec codec = aguiSseCodecProvider.getIfAvailable();
            return codec != null ? new RagAguiAdapter(codec) : new RagAguiAdapter();
        }
    }

    static final class InMemoryLexicalStoreCondition extends AllNestedConditions {

        InMemoryLexicalStoreCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(prefix = "ai.rag.retrieval", name = "hybrid-enabled", havingValue = "true", matchIfMissing = true)
        static class HybridEnabled {
        }

        @ConditionalOnProperty(prefix = "ai.rag.storage", name = "lexical-store-mode", havingValue = "memory", matchIfMissing = true)
        static class MemoryLexicalMode {
        }
    }

    static final class ElasticsearchLexicalStoreCondition extends AllNestedConditions {

        ElasticsearchLexicalStoreCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(prefix = "ai.rag.retrieval", name = "hybrid-enabled", havingValue = "true", matchIfMissing = true)
        static class HybridEnabled {
        }

        @ConditionalOnProperty(prefix = "ai.rag.storage", name = "lexical-store-mode", havingValue = "elasticsearch")
        static class ElasticsearchLexicalMode {
        }
    }

    static final class PostgresLexicalStoreCondition extends AllNestedConditions {

        PostgresLexicalStoreCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(prefix = "ai.rag.retrieval", name = "hybrid-enabled", havingValue = "true", matchIfMissing = true)
        static class HybridEnabled {
        }

        @ConditionalOnProperty(prefix = "ai.rag.storage", name = "lexical-store-mode", havingValue = "postgres")
        static class PostgresLexicalMode {
        }
    }

    static final class MissingCustomRagContextAssemblerCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return checkMissingCustomBean(context, RagContextAssembler.class, "ragContextAssembler");
        }
    }

    static final class MissingCustomRerankerCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return checkMissingCustomBean(context, Reranker.class, "ragReranker");
        }
    }

    private static ConditionOutcome checkMissingCustomBean(ConditionContext context,
                                                           Class<?> beanType,
                                                           String aiConfigDefaultMethod) {
        ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();
        if (beanFactory == null) {
            return ConditionOutcome.match("No beanFactory available");
        }
        String[] names = beanFactory.getBeanNamesForType(beanType, true, false);
        for (String name : names) {
            if (!beanFactory.containsBeanDefinition(name)) {
                return ConditionOutcome.noMatch("Found singleton bean '" + name + "' of type " + beanType.getSimpleName());
            }
            BeanDefinition bd = beanFactory.getBeanDefinition(name);
            String factoryBean = bd.getFactoryBeanName();
            String factoryMethod = bd.getFactoryMethodName();
            BeanDefinition factoryBd = factoryBean != null && beanFactory.containsBeanDefinition(factoryBean)
                    ? beanFactory.getBeanDefinition(factoryBean)
                    : null;
            boolean isAiConfigDefault = factoryBd != null
                    && AiConfigAutoConfiguration.class.getName().equals(factoryBd.getBeanClassName())
                    && aiConfigDefaultMethod.equals(factoryMethod);
            if (!isAiConfigDefault) {
                return ConditionOutcome.noMatch("Found custom bean '" + name + "' of type " + beanType.getSimpleName());
            }
        }
        return ConditionOutcome.match("No custom " + beanType.getSimpleName() + " bean found");
    }

    private static final class ConfiguredRagService extends DefaultRagService {

        private final String defaultDataset;
        private final String defaultEmbeddingModel;
        private final Integer defaultTopK;
        private final Integer defaultFinalTopK;
        private final Float defaultMinScore;
        private final Float defaultMinRerankScore;
        private final Float defaultConfidenceThreshold;
        private final boolean defaultParentExpansion;

        private ConfiguredRagService(Retriever retriever,
                                     Reranker reranker,
                                     RagContextAssembler contextAssembler,
                                     RagQueryPlanner queryPlanner,
                                     TextRedactor textRedactor,
                                     RagProperties properties) {
            super(retriever, reranker, contextAssembler, queryPlanner, textRedactor);
            this.defaultDataset = trimToNull(properties.getDefaultDataset());
            this.defaultEmbeddingModel = trimToNull(properties.getEmbeddingModel());
            RagProperties.Retrieval retrieval = properties.getRetrieval();
            this.defaultTopK = retrieval != null && retrieval.getTopK() > 0
                    ? Integer.valueOf(retrieval.getTopK())
                    : null;
            this.defaultFinalTopK = retrieval != null && retrieval.getFinalTopK() > 0
                    ? Integer.valueOf(retrieval.getFinalTopK())
                    : null;
            this.defaultMinScore = retrieval == null ? null : retrieval.getMinScore();
            this.defaultMinRerankScore = retrieval == null ? null : retrieval.getMinRerankScore();
            this.defaultConfidenceThreshold = retrieval == null ? null : retrieval.getConfidenceThreshold();
            this.defaultParentExpansion = retrieval == null || retrieval.isParentExpansionEnabled();
        }

        @Override
        public RagResult search(RagQuery query) throws Exception {
            if (query == null) {
                return super.search(null);
            }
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
            return super.search(builder.build());
        }
    }

    static IEmbeddingService requireEmbeddingService(RagProperties properties,
                                                     ObjectProvider<IEmbeddingService> embeddingServiceProvider,
                                                     ObjectProvider<AiService> aiServiceProvider,
                                                     ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
        IEmbeddingService resolved = tryResolveEmbeddingService(
                properties, embeddingServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
        if (resolved == null) {
            throw new IllegalStateException(
                    "IEmbeddingService or AiService bean is required for ai.rag auto-configuration");
        }
        return resolved;
    }

    static IEmbeddingService tryResolveEmbeddingService(RagProperties properties,
                                                        ObjectProvider<IEmbeddingService> embeddingServiceProvider,
                                                        ObjectProvider<AiService> aiServiceProvider,
                                                        ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
        IEmbeddingService explicit = embeddingServiceProvider.getIfAvailable();
        if (explicit != null) {
            return explicit;
        }
        String provider = firstNonBlank(properties.getEmbeddingProvider(), "openai");
        AiServiceRegistry registry = aiServiceRegistryProvider.getIfAvailable();
        if (registry != null) {
            AiServiceRegistration registration = registry.find(provider);
            if (registration != null) {
                return registration.getAiService().getEmbeddingService(registration.getPlatformType());
            }
        }
        AiService aiService = aiServiceProvider.getIfAvailable();
        if (aiService != null) {
            return aiService.getEmbeddingService(PlatformType.fromPlatform(provider));
        }
        return null;
    }

    static IChatService resolveChatService(RagProperties properties,
                                           ObjectProvider<IChatService> chatServiceProvider,
                                           ObjectProvider<AiService> aiServiceProvider,
                                           ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
        IChatService explicit = chatServiceProvider.getIfAvailable();
        if (explicit != null) {
            return explicit;
        }
        String provider = firstNonBlank(properties.getChatProvider(), "openai");
        return resolveChatServiceByProvider(provider, aiServiceProvider, aiServiceRegistryProvider);
    }

    static IChatService resolveVisionChatService(RagProperties properties,
                                                 ObjectProvider<IChatService> chatServiceProvider,
                                                 ObjectProvider<AiService> aiServiceProvider,
                                                 ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
        RagProperties.Multimodal multimodal = properties.getMultimodal();
        String visionProvider = multimodal == null ? null : trimToNull(multimodal.getVisionProvider());
        if (visionProvider != null) {
            IChatService byProvider = resolveChatServiceByProvider(
                    visionProvider, aiServiceProvider, aiServiceRegistryProvider);
            if (byProvider != null) {
                return byProvider;
            }
        }
        return resolveChatService(properties, chatServiceProvider, aiServiceProvider, aiServiceRegistryProvider);
    }

    private static IChatService resolveChatServiceByProvider(String provider,
                                                             ObjectProvider<AiService> aiServiceProvider,
                                                             ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
        AiServiceRegistry registry = aiServiceRegistryProvider.getIfAvailable();
        if (registry != null) {
            AiServiceRegistration registration = registry.find(provider);
            if (registration != null) {
                return registration.getAiService().getChatService(registration.getPlatformType());
            }
        }
        AiService aiService = aiServiceProvider.getIfAvailable();
        if (aiService != null) {
            return aiService.getChatService(PlatformType.fromPlatform(provider));
        }
        return null;
    }

    private static IRerankService resolveRerankService(RagProperties properties,
                                                       ObjectProvider<IRerankService> rerankServiceProvider,
                                                       ObjectProvider<AiService> aiServiceProvider,
                                                       ObjectProvider<AiServiceRegistry> aiServiceRegistryProvider) {
        IRerankService explicit = rerankServiceProvider.getIfAvailable();
        if (explicit != null) {
            return explicit;
        }
        RagProperties.Rerank rerank = properties.getRerank();
        String provider = rerank == null ? null : trimToNull(rerank.getProvider());
        if (provider == null) {
            return null;
        }
        String normalized = provider.toLowerCase(Locale.ROOT);
        AiService aiService = aiServiceProvider.getIfAvailable();
        if ("standard".equals(normalized)) {
            String apiHost = trimToNull(rerank.getApiHost());
            String rerankUrl = trimToNull(rerank.getRerankUrl());
            if (aiService != null && apiHost != null && rerankUrl != null) {
                return aiService.getStandardRerankService(apiHost, trimToNull(rerank.getApiKey()), rerankUrl);
            }
            return null;
        }
        AiServiceRegistry registry = aiServiceRegistryProvider.getIfAvailable();
        if (registry != null) {
            AiServiceRegistration registration = registry.find(provider);
            if (registration != null) {
                return registration.getAiService().getRerankService(registration.getPlatformType());
            }
        }
        if (aiService != null) {
            return aiService.getRerankService(PlatformType.fromPlatform(normalized));
        }
        return null;
    }

    private static FusionStrategy resolveFusionStrategy(String strategy) {
        String normalized = strategy == null ? "rrf" : strategy.trim().toLowerCase(Locale.ROOT);
        if ("rsf".equals(normalized)) {
            return new RsfFusionStrategy();
        }
        if ("dbsf".equals(normalized)) {
            return new DbsfFusionStrategy();
        }
        return new RrfFusionStrategy();
    }

    private static EntityAwareRetrievalRouter.Mode resolveEntityMode(String mode) {
        String normalized = mode == null ? "boost" : mode.trim().toLowerCase(Locale.ROOT);
        if ("strict".equals(normalized) || "strict_filter".equals(normalized)) {
            return EntityAwareRetrievalRouter.Mode.STRICT_FILTER;
        }
        return EntityAwareRetrievalRouter.Mode.BOOST_AND_PENALIZE;
    }

    private static String firstNonBlank(String first, String fallback) {
        String trimmed = trimToNull(first);
        return trimmed != null ? trimmed : fallback;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
