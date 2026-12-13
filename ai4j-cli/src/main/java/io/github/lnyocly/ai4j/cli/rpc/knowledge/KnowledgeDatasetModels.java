package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagScoreDetail;
import io.github.lnyocly.ai4j.rag.RagTrace;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Jackson-serializable data transfer and persistence models for the unified AI4J CLI
 * Knowledge Base runtime (Personal, Workspace, and Remote datasets).
 */
public final class KnowledgeDatasetModels {

    private KnowledgeDatasetModels() {
    }

    public enum DatasetScope {
        PERSONAL,
        WORKSPACE,
        REMOTE;

        @JsonCreator
        public static DatasetScope fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return PERSONAL;
            }
            return DatasetScope.valueOf(raw.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        }
    }

    public enum DatasetSourceType {
        UPLOAD,
        LINKED_FOLDER,
        INLINE_NOTE,
        REMOTE;

        @JsonCreator
        public static DatasetSourceType fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return UPLOAD;
            }
            return DatasetSourceType.valueOf(raw.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        }
    }

    public enum SessionRetrievalMode {
        TOOL_AUTO,
        PRE_RETRIEVE;

        @JsonCreator
        public static SessionRetrievalMode fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return TOOL_AUTO;
            }
            return SessionRetrievalMode.valueOf(raw.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class RemoteConfig {
        public String endpointUrl;
        public String remoteDataset;
        public String authEnvVar;
        public boolean readOnly = true;
        public Integer timeoutMs;

        public RemoteConfig copy() {
            RemoteConfig c = new RemoteConfig();
            c.endpointUrl = this.endpointUrl;
            c.remoteDataset = this.remoteDataset;
            c.authEnvVar = this.authEnvVar;
            c.readOnly = this.readOnly;
            c.timeoutMs = this.timeoutMs;
            return c;
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class FileFingerprint {
        public String relativePath;
        public String documentId;
        public long mtimeMs;
        public long sizeBytes;
        public String sha256;

        public FileFingerprint() {
        }

        public FileFingerprint(String relativePath, String documentId, long mtimeMs, long sizeBytes, String sha256) {
            this.relativePath = relativePath;
            this.documentId = documentId;
            this.mtimeMs = mtimeMs;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SourceRecord {
        public String documentId;
        public String title;
        public String sourceName;
        public String sourceKind; // "upload" | "note" | "linked_file"
        public String relativePath;
        public String storedSourceFile;
        public String mimeType;
        public List<String> tags;
        public long updatedAt;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DatasetRecord {
        public String id;
        public String name;
        public String description;
        public DatasetScope scope = DatasetScope.PERSONAL;
        public DatasetSourceType sourceType = DatasetSourceType.UPLOAD;
        public RagPipelineProfile profile = RagPipelineProfile.autoRouting();
        public RagPipelineProfile indexedProfile;
        public String linkedFolderPath;
        public String manifestRelativePath;
        public boolean persistToManifest;
        public boolean autoSync;
        public boolean readOnly;
        public boolean reindexRequired;
        public boolean obsidianVault;
        public String wikiMirrorDir;
        public boolean autoCompileWikiOnSync;
        public boolean autoMountWorkspace;
        public RemoteConfig remote;
        public long createdAt;
        public long updatedAt;
        public long lastSyncedAt;
        public Map<String, FileFingerprint> fileManifest = new LinkedHashMap<String, FileFingerprint>();
        public Map<String, SourceRecord> sources = new LinkedHashMap<String, SourceRecord>();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DatasetView {
        public String id;
        public String name;
        public String description;
        public DatasetScope scope;
        public DatasetSourceType sourceType;
        public RagPipelineProfile profile;
        public RagPipelineProfile indexedProfile;
        public String linkedFolderPath;
        public String manifestRelativePath;
        public boolean persistToManifest;
        public boolean autoSync;
        public boolean readOnly;
        public boolean reindexRequired;
        public boolean obsidianVault;
        public String wikiMirrorDir;
        public boolean autoCompileWikiOnSync;
        public boolean autoMountWorkspace;
        public long totalChars;
        public boolean hasWiki;
        public int wikiRevision;
        public int wikiPageCount;
        public String recommendedStrategy;
        public List<String> starterQuestions;
        public int dirtyCount;
        public int documentCount;
        public int chunkCount;
        public int vectorCount;
        public Integer vectorDimension;
        public String effectiveRetrievalMode;
        public boolean hasLocalCredential;
        public RemoteConfig remote;
        public long createdAt;
        public long updatedAt;
        public long lastSyncedAt;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SyncStatus {
        public String datasetId;
        public String linkedFolderPath;
        public boolean autoSync;
        public int dirtyCount;
        public int addedCount;
        public int modifiedCount;
        public int deletedCount;
        public int unchangedCount;
        public int skippedCount;
        public List<String> added = new ArrayList<String>();
        public List<String> modified = new ArrayList<String>();
        public List<String> deleted = new ArrayList<String>();
        public long checkedAt;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ProgressEvent {
        public String datasetId;
        public String operation; // "sync" | "reindex"
        public String stage;     // "preparing" | "scanning" | "indexing" | "reindexing" | "swapping" | "completed" | "failed" | "cancelled"
        public int current;
        public int total;
        public String currentItem;
        public String message;
        public long timestamp;

        public static ProgressEvent of(String datasetId, String operation, String stage,
                                       int current, int total, String currentItem, String message) {
            ProgressEvent ev = new ProgressEvent();
            ev.datasetId = datasetId;
            ev.operation = operation;
            ev.stage = stage;
            ev.current = current;
            ev.total = total;
            ev.currentItem = currentItem;
            ev.message = message;
            ev.timestamp = System.currentTimeMillis();
            return ev;
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SearchRequest {
        public String query;
        public List<String> datasetIds;
        public Integer topK;
        public Float minScore;
        public Float confidenceThreshold;
        public Boolean includeTrace;
        public RagPipelineProfile overrideProfile;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SearchHitView {
        public String citationId;
        public String datasetId;
        public String datasetName;
        public DatasetScope scope;
        public String chunkId;
        public String documentId;
        public Integer documentVersion;
        public String indexStatus;
        public String parentChunkId;
        public String sourceName;
        public String sourcePath;
        public String sectionTitle;
        public Integer pageNumber;
        public Integer pageEnd;
        public Integer chunkIndex;
        public Integer startOffset;
        public Integer endOffset;
        public Integer charStart;
        public Integer charEnd;
        public Float score;
        public Float retrievalScore;
        public Float fusionScore;
        public Float rerankScore;
        public String retrieverSource;
        public String content;
        public String displayContent;
        public List<RagMediaRef> mediaRefs;
        public List<RagScoreDetail> scoreDetails;
        public Map<String, Object> metadata;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SearchResponse {
        public String query;
        public List<String> searchedDatasetIds = new ArrayList<String>();
        public List<SearchHitView> hits = new ArrayList<SearchHitView>();
        public List<RagCitation> citations = new ArrayList<RagCitation>();
        public List<RagMediaRef> mediaRefs = new ArrayList<RagMediaRef>();
        public String context;
        public RagConfidenceStatus confidenceStatus = RagConfidenceStatus.SUFFICIENT;
        public List<String> candidateEntities = new ArrayList<String>();
        public boolean degradedToLexical;
        public RagTrace trace;
        public Map<String, RagTrace> perDatasetTraces = new LinkedHashMap<String, RagTrace>();
        public Map<String, String> datasetErrors = new LinkedHashMap<String, String>();
        public long elapsedMs;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SessionMountConfig {
        public String sessionId;
        public List<String> mountedDatasetIds = new ArrayList<String>();
        public SessionRetrievalMode retrievalMode = SessionRetrievalMode.TOOL_AUTO;
        public long updatedAt;

        public SessionMountConfig copy() {
            SessionMountConfig c = new SessionMountConfig();
            c.sessionId = this.sessionId;
            c.mountedDatasetIds = this.mountedDatasetIds == null
                    ? new ArrayList<String>()
                    : new ArrayList<String>(this.mountedDatasetIds);
            c.retrievalMode = this.retrievalMode == null ? SessionRetrievalMode.TOOL_AUTO : this.retrievalMode;
            c.updatedAt = this.updatedAt;
            return c;
        }
    }

    public static List<String> normalizeStringList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(raw.size());
        for (String item : raw) {
            if (item != null && !item.trim().isEmpty()) {
                String trimmed = item.trim();
                if (!out.contains(trimmed)) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }
}
