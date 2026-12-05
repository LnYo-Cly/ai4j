package io.github.lnyocly.ai4j.rag.wiki;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Pure Java 8 data models for the AI4J Knowledge Wiki compiler, manifest, graph navigator,
 * and Distill-to-Wiki patch workflow.
 */
public final class KnowledgeWikiModels {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    private KnowledgeWikiModels() {
    }

    public enum WikiStrategy {
        DIRECT_CONTEXT,
        WIKI_INDEX,
        HYBRID_OR_BM25
    }

    public enum CompilePhase {
        PLANNING,
        SYNTHESIZING,
        WRITING,
        DONE,
        CANCELLED,
        FAILED
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiSourceDoc {
        private String documentId;
        private String sourceName;
        private String sourcePath;
        private String title;
        private String content;
        private String contentSha256;
        @Builder.Default
        private List<String> aliases = Collections.emptyList();
        @Builder.Default
        private List<String> tags = Collections.emptyList();
        private Long updatedAt;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiSourceCitation {
        private String citationId;
        private String documentId;
        private String sourceName;
        private Integer startOffset;
        private Integer endOffset;
        private String excerpt;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiPage {
        private String slug;
        private String title;
        @Builder.Default
        private List<String> aliases = Collections.emptyList();
        @Builder.Default
        private List<String> tags = Collections.emptyList();
        private String summary;
        private String markdownBody;
        @Builder.Default
        private List<String> outboundLinks = Collections.emptyList();
        @Builder.Default
        private List<WikiSourceCitation> citations = Collections.emptyList();
        @Builder.Default
        private List<String> sourceDocIds = Collections.emptyList();
        @Builder.Default
        private List<String> conflicts = Collections.emptyList();
        private boolean humanEdited;
        private String contentSha256;
        private Long updatedAt;
        private Integer wikiRevision;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiPageMeta {
        private String slug;
        private String title;
        @Builder.Default
        private List<String> aliases = Collections.emptyList();
        @Builder.Default
        private List<String> tags = Collections.emptyList();
        private String summary;
        @Builder.Default
        private List<String> outboundLinks = Collections.emptyList();
        @Builder.Default
        private List<String> sourceDocIds = Collections.emptyList();
        private boolean humanEdited;
        private String contentSha256;
        private Long updatedAt;
        private int conflictCount;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiManifest {
        @Builder.Default
        private int schemaVersion = CURRENT_SCHEMA_VERSION;
        private String datasetId;
        private String datasetName;
        private int wikiRevision;
        private Long compiledAt;
        @Builder.Default
        private Map<String, String> sourceSha256ByDocId = Collections.emptyMap();
        @Builder.Default
        private List<WikiPageMeta> pages = Collections.emptyList();

        public WikiPageMeta findPage(String slug) {
            if (slug == null || pages == null) {
                return null;
            }
            String normalized = slug.trim();
            for (WikiPageMeta meta : pages) {
                if (meta != null && normalized.equals(meta.getSlug())) {
                    return meta;
                }
            }
            return null;
        }
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiCompileEstimate {
        private int totalDocs;
        private int docsToProcess;
        private int docsSkipped;
        private int estimatedLlmCalls;
        private long estimatedInputTokens;
        private long estimatedOutputTokens;
        private boolean incremental;
        private long totalSourceChars;
        private WikiStrategy recommendedStrategy;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiCompileRequest {
        private String datasetId;
        private String datasetName;
        @Builder.Default
        private List<WikiSourceDoc> sources = Collections.emptyList();
        @Builder.Default
        private boolean incremental = true;
        @Builder.Default
        private int maxPages = 40;
        @Builder.Default
        private int maxBatchChars = 12000;
        private String language;
        @Builder.Default
        private double temperature = 0.1d;
        @Builder.Default
        private int maxOutputTokens = 2400;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiCompileProgress {
        private CompilePhase phase;
        private int processedDocs;
        private int totalDocs;
        private int skippedDocs;
        private int compiledPages;
        private int preservedHumanPages;
        private String currentDocName;
        private String message;
        private int progressPercent;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiCompileResult {
        private WikiManifest manifest;
        @Builder.Default
        private Map<String, WikiPage> pages = Collections.emptyMap();
        private String indexMarkdown;
        private int processedDocCount;
        private int skippedDocCount;
        private int createdPageCount;
        private int updatedPageCount;
        private int preservedHumanPageCount;
        private boolean cancelled;
        @Builder.Default
        private List<String> warnings = Collections.emptyList();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WikiDistillPatchResult {
        private WikiManifest manifest;
        @Builder.Default
        private Map<String, WikiPage> pages = Collections.emptyMap();
        private String indexMarkdown;
        @Builder.Default
        private List<String> updatedPageSlugs = Collections.emptyList();
        @Builder.Default
        private List<String> createdPageSlugs = Collections.emptyList();
        @Builder.Default
        private List<String> appendedHumanPageSlugs = Collections.emptyList();
        private int mergedCandidateCount;
    }
}
