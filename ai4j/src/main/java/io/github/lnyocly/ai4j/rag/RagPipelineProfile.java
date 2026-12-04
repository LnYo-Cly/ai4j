package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.ingestion.Chunker;
import io.github.lnyocly.ai4j.rag.ingestion.DelimiterQaChunker;
import io.github.lnyocly.ai4j.rag.ingestion.MarkdownStructureChunker;
import io.github.lnyocly.ai4j.rag.ingestion.ParentChildChunker;
import io.github.lnyocly.ai4j.rag.ingestion.RecursiveTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.RoutingChunker;
import io.github.lnyocly.ai4j.rag.ingestion.SentenceTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TableAwareChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TabularSchemaChunker;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Locale;
import java.util.Objects;

/**
 * Versioned, Jackson-serializable RAG pipeline profile separating ingestion-time settings
 * (which require reindexing when modified) from retrieval-time settings (which take effect
 * immediately without reindexing).
 *
 * <p>Ships with four curated presets ({@link Preset#AUTO_ROUTING}, {@link Preset#TECH_DOC},
 * {@link Preset#TABULAR_DATA}, {@link Preset#MULTIMODAL_DOC}) for both pure SDK users and
 * AI4J Studio knowledge bases.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class RagPipelineProfile {

    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final int DEFAULT_CHUNK_SIZE = 1000;
    public static final int DEFAULT_CHUNK_OVERLAP = 150;

    @Builder.Default
    private int schemaVersion = CURRENT_SCHEMA_VERSION;

    // -------------------------------------------------------------------------
    // Ingestion-side configuration (changes require reindex)
    // -------------------------------------------------------------------------

    private Preset preset;

    private ChunkerStrategy chunker;

    private Integer chunkSize;

    private Integer chunkOverlap;

    private String embeddingModel;

    private Integer embeddingDimensions;

    private Boolean enableVisionDescription;

    private Boolean enableRedactor;

    // -------------------------------------------------------------------------
    // Retrieval-side configuration (hot-reloadable, never requires reindex)
    // -------------------------------------------------------------------------

    private RetrievalMode retrievalMode;

    private Integer topK;

    private Integer searchTopK;

    private Double hybridVectorWeight;

    private Boolean enableQueryPlanner;

    private Boolean enableReranker;

    private String rerankerModel;

    private Float confidenceThreshold;

    private Boolean autoAbstain;

    // -------------------------------------------------------------------------
    // Built-in presets
    // -------------------------------------------------------------------------

    /**
     * General-purpose default preset: automatically routes Markdown documents, large tables,
     * and regular prose to the matching chunking strategy.
     */
    public static RagPipelineProfile autoRouting() {
        return RagPipelineProfile.builder()
                .schemaVersion(CURRENT_SCHEMA_VERSION)
                .preset(Preset.AUTO_ROUTING)
                .chunker(ChunkerStrategy.AUTO_ROUTING)
                .chunkSize(Integer.valueOf(1000))
                .chunkOverlap(Integer.valueOf(150))
                .enableVisionDescription(Boolean.FALSE)
                .enableRedactor(Boolean.FALSE)
                .retrievalMode(RetrievalMode.HYBRID)
                .topK(Integer.valueOf(5))
                .searchTopK(Integer.valueOf(20))
                .hybridVectorWeight(Double.valueOf(0.6d))
                .enableQueryPlanner(Boolean.FALSE)
                .enableReranker(Boolean.FALSE)
                .confidenceThreshold(Float.valueOf(0.25f))
                .autoAbstain(Boolean.FALSE)
                .build();
    }

    /**
     * Technical documentation &amp; manual preset: Markdown parent-child chunking with strong
     * lexical/model-number recall, query planning, reranking, and low-confidence abstention.
     */
    public static RagPipelineProfile techDoc() {
        return RagPipelineProfile.builder()
                .schemaVersion(CURRENT_SCHEMA_VERSION)
                .preset(Preset.TECH_DOC)
                .chunker(ChunkerStrategy.PARENT_CHILD)
                .chunkSize(Integer.valueOf(800))
                .chunkOverlap(Integer.valueOf(120))
                .enableVisionDescription(Boolean.FALSE)
                .enableRedactor(Boolean.FALSE)
                .retrievalMode(RetrievalMode.HYBRID)
                .topK(Integer.valueOf(6))
                .searchTopK(Integer.valueOf(24))
                .hybridVectorWeight(Double.valueOf(0.55d))
                .enableQueryPlanner(Boolean.TRUE)
                .enableReranker(Boolean.TRUE)
                .confidenceThreshold(Float.valueOf(0.30f))
                .autoAbstain(Boolean.TRUE)
                .build();
    }

    /**
     * Tabular &amp; report preset: preserves small tables intact and emits schema summaries
     * for large CSV/TSV/Markdown tables with lexical-tilted hybrid weights.
     */
    public static RagPipelineProfile tabularData() {
        return RagPipelineProfile.builder()
                .schemaVersion(CURRENT_SCHEMA_VERSION)
                .preset(Preset.TABULAR_DATA)
                .chunker(ChunkerStrategy.TABULAR_SCHEMA)
                .chunkSize(Integer.valueOf(1200))
                .chunkOverlap(Integer.valueOf(0))
                .enableVisionDescription(Boolean.FALSE)
                .enableRedactor(Boolean.FALSE)
                .retrievalMode(RetrievalMode.HYBRID)
                .topK(Integer.valueOf(5))
                .searchTopK(Integer.valueOf(20))
                .hybridVectorWeight(Double.valueOf(0.45d))
                .enableQueryPlanner(Boolean.FALSE)
                .enableReranker(Boolean.FALSE)
                .confidenceThreshold(Float.valueOf(0.25f))
                .autoAbstain(Boolean.FALSE)
                .build();
    }

    /**
     * Multimodal document preset: Markdown structure chunking with vision description enabled
     * for embedded images and charts, paired with query planning and reranking.
     */
    public static RagPipelineProfile multimodalDoc() {
        return RagPipelineProfile.builder()
                .schemaVersion(CURRENT_SCHEMA_VERSION)
                .preset(Preset.MULTIMODAL_DOC)
                .chunker(ChunkerStrategy.MARKDOWN_STRUCTURE)
                .chunkSize(Integer.valueOf(900))
                .chunkOverlap(Integer.valueOf(150))
                .enableVisionDescription(Boolean.TRUE)
                .enableRedactor(Boolean.FALSE)
                .retrievalMode(RetrievalMode.HYBRID)
                .topK(Integer.valueOf(6))
                .searchTopK(Integer.valueOf(24))
                .hybridVectorWeight(Double.valueOf(0.65d))
                .enableQueryPlanner(Boolean.TRUE)
                .enableReranker(Boolean.TRUE)
                .confidenceThreshold(Float.valueOf(0.30f))
                .autoAbstain(Boolean.TRUE)
                .build();
    }

    /**
     * Returns the curated profile for {@code preset}, defaulting to {@link #autoRouting()}.
     */
    public static RagPipelineProfile forPreset(Preset preset) {
        if (preset == null) {
            return autoRouting();
        }
        switch (preset) {
            case TECH_DOC:
                return techDoc();
            case TABULAR_DATA:
                return tabularData();
            case MULTIMODAL_DOC:
                return multimodalDoc();
            case AUTO_ROUTING:
            default:
                return autoRouting();
        }
    }

    /**
     * Determines whether transitioning from this profile to {@code other} requires rebuilding
     * the persisted index. Returns {@code true} ONLY when ingestion-side or embedding settings
     * differ; pure retrieval-side tuning always returns {@code false}.
     */
    public boolean requiresReindex(RagPipelineProfile other) {
        if (other == null) {
            return true;
        }
        if (this == other) {
            return false;
        }
        if (!Objects.equals(this.preset, other.preset)) {
            return true;
        }
        if (!Objects.equals(this.chunker, other.chunker)) {
            return true;
        }
        if (!Objects.equals(this.chunkSize, other.chunkSize)) {
            return true;
        }
        if (!Objects.equals(this.chunkOverlap, other.chunkOverlap)) {
            return true;
        }
        if (!Objects.equals(normalizeBlank(this.embeddingModel), normalizeBlank(other.embeddingModel))) {
            return true;
        }
        if (!Objects.equals(this.embeddingDimensions, other.embeddingDimensions)) {
            return true;
        }
        if (boolOrFalse(this.enableVisionDescription) != boolOrFalse(other.enableVisionDescription)) {
            return true;
        }
        return boolOrFalse(this.enableRedactor) != boolOrFalse(other.enableRedactor);
    }

    /**
     * Resolves the effective retrieval mode at runtime: degrades to {@link RetrievalMode#LEXICAL_ONLY}
     * automatically when no {@code embeddingModel} is configured.
     */
    public RetrievalMode effectiveRetrievalMode() {
        if (normalizeBlank(embeddingModel) == null) {
            return RetrievalMode.LEXICAL_ONLY;
        }
        return retrievalMode == null ? RetrievalMode.HYBRID : retrievalMode;
    }

    /**
     * Instantiates a configured {@link Chunker} matching this profile's ingestion settings.
     */
    public Chunker buildChunker() {
        int size = chunkSize == null || chunkSize.intValue() <= 0 ? DEFAULT_CHUNK_SIZE : chunkSize.intValue();
        int overlap = chunkOverlap == null || chunkOverlap.intValue() < 0
                ? Math.min(DEFAULT_CHUNK_OVERLAP, Math.max(0, size - 1))
                : Math.min(chunkOverlap.intValue(), Math.max(0, size - 1));
        ChunkerStrategy strategy = chunker == null ? ChunkerStrategy.AUTO_ROUTING : chunker;
        switch (strategy) {
            case RECURSIVE:
                return new RecursiveTextChunker(size, overlap);
            case SENTENCE:
                return new SentenceTextChunker(size, overlap);
            case MARKDOWN_STRUCTURE:
                return new MarkdownStructureChunker(size, overlap);
            case PARENT_CHILD:
                int parentSize = Math.max(size * 2, 1600);
                int parentOverlap = Math.min(overlap, parentSize - 1);
                return new ParentChildChunker(
                        new MarkdownStructureChunker(parentSize, parentOverlap),
                        new RecursiveTextChunker(size, overlap)
                );
            case TABLE_AWARE:
                return new TableAwareChunker(size, new RecursiveTextChunker(size, overlap));
            case TABULAR_SCHEMA:
                return new TabularSchemaChunker(
                        TabularSchemaChunker.DEFAULT_ROW_THRESHOLD,
                        TabularSchemaChunker.DEFAULT_SAMPLE_ROW_COUNT,
                        new TableAwareChunker(size, new RecursiveTextChunker(size, overlap))
                );
            case DELIMITER_QA:
                return new DelimiterQaChunker();
            case AUTO_ROUTING:
            default:
                Chunker fallback = new TableAwareChunker(size, new RecursiveTextChunker(size, overlap));
                return new RoutingChunker(fallback)
                        .addRule(RoutingChunker.byLargeTable(), new TabularSchemaChunker(
                                TabularSchemaChunker.DEFAULT_ROW_THRESHOLD,
                                TabularSchemaChunker.DEFAULT_SAMPLE_ROW_COUNT,
                                fallback))
                        .addRule(RoutingChunker.byMarkdownHeadings(1), new MarkdownStructureChunker(size, overlap));
        }
    }

    public String toJson() {
        return JsonCodec.toJson(this);
    }

    public static RagPipelineProfile fromJson(String json) {
        return JsonCodec.fromJson(json, RagPipelineProfile.class);
    }

    private static String normalizeBlank(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean boolOrFalse(Boolean value) {
        return Boolean.TRUE.equals(value);
    }

    public enum Preset {
        AUTO_ROUTING("智能路由（通用默认）", "自动识别 Markdown、大表格与普通文档并匹配切分策略"),
        TECH_DOC("技术文档 / 手册", "Markdown 父子切片 + 词法型号精确召回 + 重排与低置信度拒答"),
        TABULAR_DATA("表格 / 报表数据", "小表整块保留、大表生成 Schema 摘要并提升词法权重"),
        MULTIMODAL_DOC("图文多模态文档", "结构化切片 + 开启视觉图像描述 + 混合检索与重排");

        private final String displayName;
        private final String description;

        Preset(String displayName, String description) {
            this.displayName = displayName;
            this.description = description;
        }

        public String getDisplayName() {
            return displayName;
        }

        public String getDescription() {
            return description;
        }

        @JsonCreator
        public static Preset fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return null;
            }
            String normalized = raw.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            return Preset.valueOf(normalized);
        }
    }

    public enum ChunkerStrategy {
        AUTO_ROUTING,
        RECURSIVE,
        SENTENCE,
        MARKDOWN_STRUCTURE,
        PARENT_CHILD,
        TABLE_AWARE,
        TABULAR_SCHEMA,
        DELIMITER_QA;

        @JsonCreator
        public static ChunkerStrategy fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return null;
            }
            String normalized = raw.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            return ChunkerStrategy.valueOf(normalized);
        }
    }

    public enum RetrievalMode {
        LEXICAL_ONLY,
        DENSE_ONLY,
        HYBRID;

        @JsonCreator
        public static RetrievalMode fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return null;
            }
            String normalized = raw.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            return RetrievalMode.valueOf(normalized);
        }
    }
}
