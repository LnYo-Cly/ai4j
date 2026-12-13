package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistillDesensitizer;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Jackson-serializable DTOs for Session-Level Knowledge Distillation ({@code preview} with
 * duplicate / authoritative {@code OFFICIAL_DOC} conflict detection, and human-approved
 * {@code commit} to Inline Notes with provenance metadata).
 */
public final class KnowledgeDistillModels {

    private KnowledgeDistillModels() {
    }

    public enum ConflictStatus {
        NONE,
        DUPLICATE,
        CONFLICT;

        @JsonCreator
        public static ConflictStatus fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return NONE;
            }
            return ConflictStatus.valueOf(raw.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ConversationTurn {
        public String role;
        public String content;
        public String text;
        public String timestamp;

        public ConversationTurn() {
        }

        public ConversationTurn(String role, String content) {
            this.role = role;
            this.content = content;
        }

        public String effectiveText() {
            if (content != null && !content.trim().isEmpty()) {
                return content.trim();
            }
            return text == null ? "" : text.trim();
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DistillPreviewRequest {
        public String sessionId;
        public String datasetId;
        public Integer lastNTurns;
        public Integer maxCandidates;
        public List<ConversationTurn> turns;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DistillCandidateView {
        public String candidateId;
        public String title;
        public String question;
        public String canonicalAnswer;
        public List<String> applicabilityEntities = new ArrayList<String>();
        public String layer = "EXPERIENCE";
        public Double confidence;
        public String sourceSessionId;
        public String version = "1.0";
        public ConflictStatus conflictStatus = ConflictStatus.NONE;
        public double conflictScore;
        public String matchedDocumentId;
        public String matchedDocumentTitle;
        public String matchedKnowledgeLayer;
        public String matchedSnippet;
        public String conflictReason;
        public Boolean selected = Boolean.TRUE;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DistillPreviewResponse {
        public String sessionId;
        public String datasetId;
        public String datasetName;
        public int analyzedTurnCount;
        public boolean usedLlm;
        public String modelUsed;
        public List<DistillCandidateView> candidates = new ArrayList<DistillCandidateView>();
        public List<KnowledgeDistillDesensitizer.RedactedItem> redactedItems =
                new ArrayList<KnowledgeDistillDesensitizer.RedactedItem>();
        public boolean autoActivateDecision = false;
        public String effectType = KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY;
        public long generatedAt;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DistillCommitRequest {
        public String datasetId;
        public String sourceSessionId;
        public String approvedBy;
        public String targetScope;
        public String sourceScope;
        public Boolean confirmed;
        public boolean mergeToWiki;
        public List<DistillCandidateView> candidates = new ArrayList<DistillCandidateView>();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CommittedDocument {
        public String documentId;
        public String candidateId;
        public String title;
        public String layer;
        public String version;
        public String sourceSessionId;
        public long distilledAt;
        public int chunkCount;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DistillCommitResponse {
        public String datasetId;
        public String targetScope;
        public boolean autoActivateDecision = false;
        public boolean decisionCreated = false;
        public String effectType = KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY;
        public int committedCount;
        public int skippedCount;
        public boolean wikiMerged;
        public Integer wikiRevision;
        public List<String> touchedWikiSlugs;
        public List<String> preservedHumanPages;
        public List<CommittedDocument> documents = new ArrayList<CommittedDocument>();
    }
}
