package io.github.lnyocly.ai4j;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistillDesensitizer;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionPassage;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionSnapshot;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionStore;
import io.github.lnyocly.ai4j.rag.version.InMemoryDocumentVersionStore;
import io.github.lnyocly.ai4j.rag.version.KnowledgeIndexStatus;
import io.github.lnyocly.ai4j.rag.version.VersionedCitation;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Sibling REST controller to {@link RagRestController} providing versioned document snapshots,
 * unified 5-state indexing visibility, live Center RBAC revocation with zero snippet leakage,
 * and preview-to-commit experience distillation with strict Non-Decision invariants ({@code T18}, {@code T19}).
 */
@RestController
@RequestMapping({"${ai.rag.web.knowledge-base-path:/knowledge}", "${ai.rag.web.base-path:/api/rag}/knowledge"})
public class RagVersionedKnowledgeController {

    private static final Set<String> VALID_TARGET_SCOPES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("PERSONAL", "PROJECT", "TEAM")));

    private final DocumentVersionStore versionStore;
    private final RagPipeline ragPipeline;
    private final KnowledgeDistiller knowledgeDistiller;
    private final RagWebRequestAuthorizer webRequestAuthorizer;
    private final RagHarnessRbacBridge rbacBridge;

    public RagVersionedKnowledgeController(DocumentVersionStore versionStore,
                                           RagPipeline ragPipeline,
                                           KnowledgeDistiller knowledgeDistiller,
                                           RagWebRequestAuthorizer webRequestAuthorizer,
                                           RagHarnessRbacBridge rbacBridge) {
        this.versionStore = versionStore != null ? versionStore : new InMemoryDocumentVersionStore();
        this.ragPipeline = ragPipeline;
        this.knowledgeDistiller = knowledgeDistiller != null ? knowledgeDistiller : new KnowledgeDistiller();
        this.webRequestAuthorizer = webRequestAuthorizer;
        this.rbacBridge = rbacBridge;
    }

    @ExceptionHandler(RagRestSecuritySupport.RagAccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied(RagRestSecuritySupport.RagAccessDeniedException ex) {
        return RagRestSecuritySupport.forbiddenResponse(ex);
    }

    @ExceptionHandler(ConfirmationRequiredException.class)
    public ResponseEntity<Map<String, Object>> handleConfirmationRequired(ConfirmationRequiredException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("code", RagRestSecuritySupport.CODE_CONFIRMATION_REQUIRED);
        body.put("error", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("code", "BAD_REQUEST");
        body.put("error", ex.getMessage() == null ? "Invalid request" : ex.getMessage());
        return ResponseEntity.badRequest().body(body);
    }

    @PostMapping("/datasets/{datasetId}/documents")
    public ResponseEntity<DocumentVersionSnapshot> createDocument(
            @PathVariable("datasetId") String datasetId,
            @RequestBody VersionedDocumentRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        String docId = trimToNull(request.getDocumentId()) != null
                ? request.getDocumentId().trim()
                : "doc-" + UUID.randomUUID().toString().substring(0, 8);
        return ResponseEntity.status(HttpStatus.CREATED).body(upsertVersionedDocument(datasetId, docId, request));
    }

    @PutMapping("/datasets/{datasetId}/documents/{docId}")
    public ResponseEntity<DocumentVersionSnapshot> updateDocument(
            @PathVariable("datasetId") String datasetId,
            @PathVariable("docId") String docId,
            @RequestBody VersionedDocumentRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        return ResponseEntity.ok(upsertVersionedDocument(datasetId, docId, request));
    }

    @GetMapping("/datasets/{datasetId}/documents")
    public ResponseEntity<Map<String, Object>> listDocuments(@PathVariable("datasetId") String datasetId) {
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, rbacBridge, "list_documents", datasetId, null);
        List<DocumentVersionSnapshot> stored = versionStore.listLatestDocuments(datasetId);
        List<Map<String, Object>> docs = new ArrayList<Map<String, Object>>(stored.size());
        for (DocumentVersionSnapshot snap : stored) {
            if (snap == null) {
                continue;
            }
            if (!RagRestSecuritySupport.isReadAuthorized(
                    webRequestAuthorizer, rbacBridge, "read_document", datasetId, snap.getDocumentId())) {
                DocumentVersionSnapshot masked = DocumentVersionSnapshot.redactedForAccessDenied(
                        datasetId, snap.getDocumentId(), snap.getVersion());
                docs.add(toDocumentSummary(masked, true));
            } else {
                docs.add(toDocumentSummary(snap, false));
            }
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("datasetId", datasetId);
        body.put("documents", docs);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/datasets/{datasetId}/documents/{docId}")
    public ResponseEntity<Map<String, Object>> getLatestDocument(
            @PathVariable("datasetId") String datasetId,
            @PathVariable("docId") String docId) {
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, rbacBridge, "read_document", datasetId, docId);
        DocumentVersionSnapshot latest = versionStore.getLatestVersion(datasetId, docId);
        if (latest == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(toVersionPayload(latest, latest.getVersion(), null));
    }

    @GetMapping("/datasets/{datasetId}/documents/{docId}/versions")
    public ResponseEntity<Map<String, Object>> listDocumentVersions(
            @PathVariable("datasetId") String datasetId,
            @PathVariable("docId") String docId) {
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, rbacBridge, "read_document_version", datasetId, docId);
        List<DocumentVersionSnapshot> versions = versionStore.listVersions(datasetId, docId);
        if (versions.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        int latestVersion = versions.get(versions.size() - 1).getVersion();
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("datasetId", datasetId);
        body.put("documentId", docId);
        body.put("latestVersion", Integer.valueOf(latestVersion));
        body.put("versions", versions);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/datasets/{datasetId}/documents/{docId}/versions/{version}")
    public ResponseEntity<Map<String, Object>> getDocumentVersion(
            @PathVariable("datasetId") String datasetId,
            @PathVariable("docId") String docId,
            @PathVariable("version") int version,
            @RequestParam(value = "passageId", required = false) String passageId) {
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, rbacBridge, "read_document_version", datasetId, docId);
        DocumentVersionSnapshot snapshot = versionStore.getVersion(datasetId, docId, version);
        if (snapshot == null) {
            return ResponseEntity.notFound().build();
        }
        DocumentVersionSnapshot latest = versionStore.getLatestVersion(datasetId, docId);
        int latestVer = latest == null ? snapshot.getVersion() : latest.getVersion();
        DocumentVersionPassage focused = trimToNull(passageId) == null ? null : snapshot.findPassage(passageId);
        return ResponseEntity.ok(toVersionPayload(snapshot, latestVer, focused));
    }

    @PostMapping("/datasets/{datasetId}/search")
    public ResponseEntity<Map<String, Object>> searchVersioned(
            @PathVariable("datasetId") String datasetId,
            @RequestBody VersionedSearchRequest request) {
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, rbacBridge, "search", datasetId, null);
        String query = request == null ? null : trimToNull(request.getQuery());
        if (query == null) {
            throw new IllegalArgumentException("query must not be blank");
        }
        String lowerQuery = query.toLowerCase(Locale.ROOT);
        int topK = request.getTopK() == null || request.getTopK().intValue() <= 0 ? 5 : request.getTopK().intValue();
        List<VersionedCitation> citations = new ArrayList<VersionedCitation>();

        for (DocumentVersionSnapshot doc : versionStore.listLatestDocuments(datasetId)) {
            if (doc == null || doc.getIndexStatus() != KnowledgeIndexStatus.READY) {
                continue;
            }
            if (!RagRestSecuritySupport.isReadAuthorized(
                    webRequestAuthorizer, rbacBridge, "read_document", datasetId, doc.getDocumentId())) {
                continue;
            }
            for (DocumentVersionPassage passage : doc.getPassages()) {
                if (passage == null || passage.getSnippet() == null) {
                    continue;
                }
                if (matchesQuery(passage.getSnippet(), passage.getHeading(), lowerQuery)) {
                    citations.add(VersionedCitation.builder()
                            .citationId("S" + (citations.size() + 1))
                            .datasetId(datasetId)
                            .documentId(doc.getDocumentId())
                            .documentVersion(Integer.valueOf(doc.getVersion()))
                            .passageId(passage.getPassageId())
                            .snippet(passage.getSnippet())
                            .startOffset(passage.getStartOffset())
                            .endOffset(passage.getEndOffset())
                            .heading(passage.getHeading())
                            .build());
                    if (citations.size() >= topK) {
                        break;
                    }
                }
            }
            if (citations.size() >= topK) {
                break;
            }
        }

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("datasetId", datasetId);
        body.put("query", query);
        body.put("citations", citations);
        return ResponseEntity.ok(body);
    }

    @PostMapping("/distill/preview")
    public ResponseEntity<Map<String, Object>> previewDistill(@RequestBody DistillPreviewPayload payload) throws Exception {
        if (payload == null) {
            throw new IllegalArgumentException("preview payload is required");
        }
        String datasetId = trimToNull(payload.getDatasetId());
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, rbacBridge, "distill_preview", datasetId, null);

        String question = trimToNull(payload.getQuestion());
        String answer = trimToNull(payload.getAnswer());
        if (question == null || answer == null) {
            throw new IllegalArgumentException("question and answer are required for distill preview");
        }

        KnowledgeDistillDesensitizer.DesensitizeResult qRes =
                KnowledgeDistillDesensitizer.desensitize("question", question);
        KnowledgeDistillDesensitizer.DesensitizeResult aRes =
                KnowledgeDistillDesensitizer.desensitize("canonicalAnswer", answer);

        List<KnowledgeDistillDesensitizer.RedactedItem> redacted = new ArrayList<KnowledgeDistillDesensitizer.RedactedItem>();
        redacted.addAll(qRes.getRedactedItems());
        redacted.addAll(aRes.getRedactedItems());

        KnowledgeCandidate candidate = knowledgeDistiller.distillFromConversation(
                trimToNull(payload.getSessionId()),
                qRes.getDesensitizedText(),
                aRes.getDesensitizedText(),
                payload.getEntities(),
                null,
                null);

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("datasetId", datasetId);
        body.put("sessionId", trimToNull(payload.getSessionId()));
        body.put("candidate", candidate);
        body.put("candidates", Collections.singletonList(candidate));
        body.put("redactedItems", redacted);
        body.put("autoActivateDecision", Boolean.FALSE);
        body.put("effectType", KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY);
        return ResponseEntity.ok(body);
    }

    @PostMapping("/distill/commit")
    public ResponseEntity<Map<String, Object>> commitDistill(@RequestBody DistillCommitPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("commit payload is required");
        }
        String datasetId = trimToNull(payload.getDatasetId());
        if (datasetId == null) {
            throw new IllegalArgumentException("datasetId is required");
        }
        RagRestSecuritySupport.authorizeWrite(webRequestAuthorizer, rbacBridge, "distill_commit", datasetId, null);

        if (!Boolean.TRUE.equals(payload.getConfirmed())) {
            throw new ConfirmationRequiredException(
                    "Explicit user confirmation (confirmed=true) is required before committing distilled knowledge.");
        }
        String targetScope = normalizeTargetScope(payload.getTargetScope());
        String sourceScope = trimToNull(payload.getSourceScope());
        if (Boolean.TRUE.equals(payload.getForbidGlobalMemory())
                && isProjectScope(sourceScope)
                && ("PERSONAL".equals(targetScope) || "GLOBAL".equalsIgnoreCase(targetScope))) {
            throw new RagRestSecuritySupport.RagAccessDeniedException(
                    "PROJECT_SCOPE_ISOLATION_DENIED",
                    "Project policy forbids promoting PROJECT experience into PERSONAL/GLOBAL scope");
        }

        String question = trimToNull(payload.getQuestion());
        String answer = trimToNull(payload.getAnswer());
        if (question == null || answer == null) {
            throw new IllegalArgumentException("question and answer are required to commit distilled knowledge");
        }
        String desensitizedQ = KnowledgeDistillDesensitizer.desensitize("question", question).getDesensitizedText();
        String desensitizedA = KnowledgeDistillDesensitizer.desensitize("canonicalAnswer", answer).getDesensitizedText();
        String docId = trimToNull(payload.getDocumentId()) != null
                ? payload.getDocumentId().trim()
                : "distill-" + UUID.randomUUID().toString().substring(0, 8);
        String content = "# " + desensitizedQ + "\n\n" + desensitizedA;

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("distilled", Boolean.TRUE);
        metadata.put("targetScope", targetScope);
        metadata.put("autoActivateDecision", Boolean.FALSE);
        metadata.put("effectType", KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY);
        if (trimToNull(payload.getSessionId()) != null) {
            metadata.put("sourceSessionId", payload.getSessionId().trim());
        }

        List<DocumentVersionPassage> passages = splitPassages(docId, content);
        DocumentVersionSnapshot stored = versionStore.recordVersion(
                datasetId, docId, desensitizedQ, docId + ".md", content, passages,
                KnowledgeIndexStatus.READY, null, metadata);

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("datasetId", datasetId);
        body.put("documentId", stored.getDocumentId());
        body.put("version", Integer.valueOf(stored.getVersion()));
        body.put("targetScope", targetScope);
        body.put("autoActivateDecision", Boolean.FALSE);
        body.put("decisionCreated", Boolean.FALSE);
        body.put("effectType", KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY);
        body.put("indexStatus", stored.getIndexStatus().getWireValue());
        return ResponseEntity.ok(body);
    }

    private DocumentVersionSnapshot upsertVersionedDocument(String datasetId,
                                                            String docId,
                                                            VersionedDocumentRequest request) {
        RagRestSecuritySupport.authorizeWrite(webRequestAuthorizer, rbacBridge, "ingest", datasetId, docId);
        KnowledgeIndexStatus requestedStatus = request.getIndexStatus() == null
                ? KnowledgeIndexStatus.READY
                : KnowledgeIndexStatus.fromValue(request.getIndexStatus());
        String content = request.getContent() == null ? "" : request.getContent();
        List<DocumentVersionPassage> passages = request.getPassages() != null && !request.getPassages().isEmpty()
                ? request.getPassages()
                : splitPassages(docId, content);

        if (requestedStatus == KnowledgeIndexStatus.PENDING
                || requestedStatus == KnowledgeIndexStatus.INDEXING
                || requestedStatus == KnowledgeIndexStatus.FAILED) {
            return versionStore.recordVersion(
                    datasetId, docId, request.getTitle(), request.getSourceName(), content, passages,
                    requestedStatus, request.getErrorMessage(), request.getMetadata());
        }

        if (ragPipeline != null && ragPipeline.getIngestionPipeline() != null && !content.trim().isEmpty()) {
            try {
                RagDocument ragDoc = RagDocument.builder()
                        .documentId(docId)
                        .title(trimToNull(request.getTitle()))
                        .sourceName(trimToNull(request.getSourceName()) == null ? docId + ".md" : request.getSourceName().trim())
                        .metadata(request.getMetadata())
                        .build();
                ragPipeline.ingest(IngestionRequest.builder()
                        .dataset(datasetId)
                        .document(ragDoc)
                        .source(IngestionSource.text(content))
                        .replaceExisting(Boolean.TRUE)
                        .build());
            } catch (Exception ex) {
                return versionStore.recordVersion(
                        datasetId, docId, request.getTitle(), request.getSourceName(), content, passages,
                        KnowledgeIndexStatus.FAILED, ex.getMessage(), request.getMetadata());
            }
        }
        return versionStore.recordVersion(
                datasetId, docId, request.getTitle(), request.getSourceName(), content, passages,
                KnowledgeIndexStatus.READY, null, request.getMetadata());
    }

    static List<DocumentVersionPassage> splitPassages(String docId, String content) {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<DocumentVersionPassage> passages = new ArrayList<DocumentVersionPassage>();
        String[] blocks = content.split("\\r?\\n\\r?\\n");
        String currentHeading = null;
        int cursor = 0;
        int idx = 0;
        for (String rawBlock : blocks) {
            if (rawBlock == null || rawBlock.trim().isEmpty()) {
                continue;
            }
            int start = content.indexOf(rawBlock, cursor);
            if (start < 0) {
                start = cursor;
            }
            int end = start + rawBlock.length();
            cursor = end;
            String trimmed = rawBlock.trim();
            if (trimmed.startsWith("#")) {
                currentHeading = trimmed.replaceFirst("^#+\\s*", "").trim();
            }
            passages.add(DocumentVersionPassage.builder()
                    .passageId(docId + "#p" + (idx + 1))
                    .chunkIndex(Integer.valueOf(idx))
                    .heading(currentHeading)
                    .snippet(trimmed)
                    .startOffset(Integer.valueOf(start))
                    .endOffset(Integer.valueOf(end))
                    .build());
            idx++;
        }
        return passages;
    }

    private static Map<String, Object> toDocumentSummary(DocumentVersionSnapshot snap, boolean masked) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", snap.getDatasetId());
        out.put("documentId", snap.getDocumentId());
        out.put("version", Integer.valueOf(snap.getVersion()));
        out.put("indexStatus", snap.getIndexStatus().getWireValue());
        if (!masked) {
            out.put("title", snap.getTitle());
            out.put("sourceName", snap.getSourceName());
            out.put("sha256", snap.getSha256());
            out.put("updatedAtEpochMs", Long.valueOf(snap.getUpdatedAtEpochMs()));
            out.put("passageCount", Integer.valueOf(snap.getPassages() == null ? 0 : snap.getPassages().size()));
            if (snap.getErrorMessage() != null) {
                out.put("errorMessage", snap.getErrorMessage());
            }
        }
        return out;
    }

    private static Map<String, Object> toVersionPayload(DocumentVersionSnapshot snapshot,
                                                        int latestVersion,
                                                        DocumentVersionPassage focusedPassage) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", snapshot.getDatasetId());
        out.put("documentId", snapshot.getDocumentId());
        out.put("version", Integer.valueOf(snapshot.getVersion()));
        out.put("latestVersion", Integer.valueOf(latestVersion));
        out.put("title", snapshot.getTitle());
        out.put("sourceName", snapshot.getSourceName());
        out.put("content", snapshot.getContent());
        out.put("passages", snapshot.getPassages());
        out.put("indexStatus", snapshot.getIndexStatus().getWireValue());
        out.put("errorMessage", snapshot.getErrorMessage());
        out.put("sha256", snapshot.getSha256());
        out.put("updatedAtEpochMs", Long.valueOf(snapshot.getUpdatedAtEpochMs()));
        out.put("metadata", snapshot.getMetadata());
        if (focusedPassage != null) {
            out.put("focusedPassage", focusedPassage);
        }
        return out;
    }

    private static boolean matchesQuery(String snippet, String heading, String lowerQuery) {
        String hay = ((heading == null ? "" : heading) + " " + snippet).toLowerCase(Locale.ROOT);
        if (hay.contains(lowerQuery)) {
            return true;
        }
        for (String term : lowerQuery.split("\\s+")) {
            if (term.length() >= 2 && hay.contains(term)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeTargetScope(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw new IllegalArgumentException("targetScope is required (PERSONAL, PROJECT, or TEAM)");
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if ("WORKSPACE".equals(upper)) {
            upper = "PROJECT";
        }
        if (!VALID_TARGET_SCOPES.contains(upper)) {
            throw new IllegalArgumentException("Unsupported targetScope: " + raw + " (expected PERSONAL, PROJECT, or TEAM)");
        }
        return upper;
    }

    private static boolean isProjectScope(String scope) {
        if (scope == null) {
            return false;
        }
        String upper = scope.trim().toUpperCase(Locale.ROOT);
        return "PROJECT".equals(upper) || "WORKSPACE".equals(upper);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static final class ConfirmationRequiredException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ConfirmationRequiredException(String message) {
            super(message);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class VersionedDocumentRequest {
        private String documentId;
        private String title;
        private String sourceName;
        private String content;
        private String indexStatus;
        private String errorMessage;
        private List<DocumentVersionPassage> passages;
        private Map<String, Object> metadata;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class VersionedSearchRequest {
        private String query;
        private Integer topK;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DistillPreviewPayload {
        private String datasetId;
        private String sessionId;
        private String question;
        private String answer;
        private List<String> entities;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DistillCommitPayload {
        private String datasetId;
        private String documentId;
        private String sessionId;
        private String question;
        private String answer;
        private String targetScope;
        private String sourceScope;
        private Boolean confirmed;
        private Boolean forbidGlobalMemory;
    }
}
