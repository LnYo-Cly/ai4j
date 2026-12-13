package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionSnapshot;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dedicated route handler and zero-leakage search sanitizer for versioned knowledge
 * endpoints in {@code ai4j-cli}:
 * <ul>
 *   <li>{@code GET /knowledge/datasets/{id}/documents/{docId}/versions}</li>
 *   <li>{@code GET /knowledge/datasets/{id}/documents/{docId}/versions/{version}}</li>
 * </ul>
 */
public final class KnowledgeVersionedHttpRoutes {

    private KnowledgeVersionedHttpRoutes() {
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeHttpRoutes.HttpResponder responder) throws Exception {
        if (path == null || !path.startsWith("/knowledge/datasets/")) {
            return false;
        }
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (!"GET".equals(m)) {
            return false;
        }
        String suffix = path.substring("/knowledge/datasets/".length());
        String[] parts = suffix.split("/");
        if (parts.length < 4 || !"documents".equals(parts[1]) || !"versions".equals(parts[3])) {
            return false;
        }
        String datasetId = urlDecode(parts[0]);
        String docId = urlDecode(parts[2]);

        try {
            KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
            if (rec == null) {
                responder.writeError(404, "Not Found", "Knowledge dataset not found: " + datasetId);
                return true;
            }
            if (parts.length == 4) {
                Map<String, Object> versions = knowledgeService.getVersionService().listDocumentVersions(rec, docId);
                if (versions == null) {
                    responder.writeError(404, "Not Found", "Document versions not found: " + docId);
                } else {
                    responder.writeJson(200, "OK", versions);
                }
                return true;
            }
            if (parts.length == 5) {
                int version;
                try {
                    version = Integer.parseInt(parts[4].trim());
                } catch (NumberFormatException ex) {
                    responder.writeError(400, "Bad Request", "Invalid document version: " + parts[4]);
                    return true;
                }
                String passageId = query == null ? null : query.get("passageId");
                Map<String, Object> snap = knowledgeService.getVersionService()
                        .getDocumentVersion(rec, docId, version, passageId);
                if (snap == null) {
                    responder.writeError(404, "Not Found", "Document version not found: " + docId + " v" + version);
                } else {
                    responder.writeJson(200, "OK", snap);
                }
                return true;
            }
            return false;
        } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
            responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
            return true;
        }
    }

    /**
     * Filters {@code hits} against live document-level RBAC and strictly rebuilds ALL derived
     * response surfaces ({@code citations}, {@code context}, {@code mediaRefs}, {@code trace},
     * {@code perDatasetTraces}) from authorized hits so ZERO revoked titles, snippets, or chunk
     * text survive anywhere in the serialized JSON response.
     */
    static void sanitizeSearchResponse(KnowledgeDatasetModels.SearchResponse resp,
                                       KnowledgeDocumentVersionService versionService) {
        if (resp == null || versionService == null) {
            return;
        }
        int originalHitCount = resp.hits == null ? 0 : resp.hits.size();
        List<KnowledgeDatasetModels.SearchHitView> allowedHits = new ArrayList<KnowledgeDatasetModels.SearchHitView>(originalHitCount);
        if (resp.hits != null) {
            for (KnowledgeDatasetModels.SearchHitView hit : resp.hits) {
                if (hit != null && versionService.isAllowed("read_document", hit.datasetId, hit.documentId)) {
                    DocumentVersionSnapshot snap = versionService.getLatestSnapshot(hit.scope, hit.datasetId, hit.documentId);
                    if (snap != null && snap.getVersion() > 0) {
                        hit.documentVersion = Integer.valueOf(snap.getVersion());
                        hit.indexStatus = snap.getIndexStatus().getWireValue();
                    }
                    allowedHits.add(hit);
                }
            }
        }
        boolean anyFiltered = allowedHits.size() < originalHitCount;

        // Rebuild citations, mediaRefs, and context strictly from authorized allowedHits
        List<RagCitation> rebuiltCitations = new ArrayList<RagCitation>(allowedHits.size());
        List<RagMediaRef> rebuiltMediaRefs = new ArrayList<RagMediaRef>();
        StringBuilder rebuiltContext = new StringBuilder();
        for (int i = 0; i < allowedHits.size(); i++) {
            KnowledgeDatasetModels.SearchHitView hit = allowedHits.get(i);
            hit.citationId = "S" + (i + 1);
            rebuiltCitations.add(KnowledgeExecutionEngine.toCitation(hit));
            if (hit.mediaRefs != null && !hit.mediaRefs.isEmpty()) {
                rebuiltMediaRefs.addAll(hit.mediaRefs);
            }
            if (rebuiltContext.length() > 0) {
                rebuiltContext.append("\n\n");
            }
            rebuiltContext.append('[').append(hit.citationId).append("] ")
                    .append(firstNonBlank(hit.sourceName, hit.documentId, hit.datasetName));
            if (hit.pageNumber != null) {
                rebuiltContext.append(" / p.").append(hit.pageNumber);
            }
            if (!isBlank(hit.sectionTitle)) {
                rebuiltContext.append(" / ").append(hit.sectionTitle);
            }
            rebuiltContext.append('\n').append(isBlank(hit.displayContent) ? (hit.content == null ? "" : hit.content) : hit.displayContent);
        }
        resp.hits = allowedHits;
        resp.citations = rebuiltCitations;
        resp.mediaRefs = rebuiltMediaRefs;
        resp.context = rebuiltContext.toString();
        if (allowedHits.isEmpty()) {
            resp.confidenceStatus = RagConfidenceStatus.LOW_CONFIDENCE;
            if (anyFiltered) {
                resp.candidateEntities = new ArrayList<String>();
            }
        }

        // Sanitize perDatasetTraces and aggregate trace strictly to authorized RagHits
        List<RagHit> aggregatedRetrieved = new ArrayList<RagHit>();
        List<RagHit> aggregatedReranked = new ArrayList<RagHit>();
        if (resp.perDatasetTraces != null && !resp.perDatasetTraces.isEmpty()) {
            Map<String, RagTrace> sanitizedPerDs = new LinkedHashMap<String, RagTrace>(resp.perDatasetTraces.size());
            for (Map.Entry<String, RagTrace> entry : resp.perDatasetTraces.entrySet()) {
                String dsId = entry.getKey();
                RagTrace sanitized = sanitizeTrace(entry.getValue(), dsId, versionService, anyFiltered);
                if (sanitized != null) {
                    sanitizedPerDs.put(dsId, sanitized);
                    if (sanitized.getRetrievedHits() != null) {
                        aggregatedRetrieved.addAll(sanitized.getRetrievedHits());
                    }
                    if (sanitized.getRerankedHits() != null) {
                        aggregatedReranked.addAll(sanitized.getRerankedHits());
                    }
                }
            }
            resp.perDatasetTraces = sanitizedPerDs;
        }
        if (resp.trace != null) {
            if (!resp.perDatasetTraces.isEmpty()) {
                resp.trace = rebuildTraceWithHits(resp.trace, aggregatedRetrieved, aggregatedReranked, anyFiltered);
            } else {
                String fallbackDs = resp.searchedDatasetIds != null && resp.searchedDatasetIds.size() == 1
                        ? resp.searchedDatasetIds.get(0) : null;
                resp.trace = sanitizeTrace(resp.trace, fallbackDs, versionService, anyFiltered);
            }
        }
    }

    private static RagTrace sanitizeTrace(RagTrace trace,
                                          String datasetId,
                                          KnowledgeDocumentVersionService versionService,
                                          boolean anyFiltered) {
        if (trace == null) {
            return null;
        }
        List<RagHit> safeRetrieved = filterRagHits(trace.getRetrievedHits(), datasetId, versionService);
        List<RagHit> safeReranked = filterRagHits(trace.getRerankedHits(), datasetId, versionService);
        boolean traceFiltered = anyFiltered
                || (trace.getRetrievedHits() != null && safeRetrieved.size() < trace.getRetrievedHits().size())
                || (trace.getRerankedHits() != null && safeReranked.size() < trace.getRerankedHits().size());
        return rebuildTraceWithHits(trace, safeRetrieved, safeReranked, traceFiltered);
    }

    private static RagTrace rebuildTraceWithHits(RagTrace source,
                                                 List<RagHit> safeRetrieved,
                                                 List<RagHit> safeReranked,
                                                 boolean redacted) {
        return RagTrace.builder()
                .queryPlan(source.getQueryPlan())
                .retrievedHits(safeRetrieved)
                .rerankedHits(safeReranked)
                .planningDurationMs(source.getPlanningDurationMs())
                .retrieveDurationMs(source.getRetrieveDurationMs())
                .rerankDurationMs(source.getRerankDurationMs())
                .assembleDurationMs(source.getAssembleDurationMs())
                .expandDurationMs(source.getExpandDurationMs())
                .totalDurationMs(source.getTotalDurationMs())
                .degradedSources(source.getDegradedSources() == null ? Collections.<String>emptyList() : source.getDegradedSources())
                .warnings(source.getWarnings() == null ? Collections.<String>emptyList() : source.getWarnings())
                .detectedEntities(redacted ? Collections.<String>emptyList()
                        : (source.getDetectedEntities() == null ? Collections.<String>emptyList() : source.getDetectedEntities()))
                .hops(redacted ? Collections.emptyList()
                        : (source.getHops() == null ? Collections.emptyList() : source.getHops()))
                .generationUsage(source.getGenerationUsage())
                .judgeEvaluation(redacted ? null : source.getJudgeEvaluation())
                .build();
    }

    private static List<RagHit> filterRagHits(List<RagHit> hits,
                                              String defaultDatasetId,
                                              KnowledgeDocumentVersionService versionService) {
        if (hits == null || hits.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagHit> out = new ArrayList<RagHit>(hits.size());
        for (RagHit hit : hits) {
            if (hit == null) {
                continue;
            }
            String docId = hit.getDocumentId();
            if (isBlank(docId) && hit.getMetadata() != null) {
                Object metaDoc = hit.getMetadata().get("documentId");
                if (metaDoc == null) {
                    metaDoc = hit.getMetadata().get("document_id");
                }
                if (metaDoc != null) {
                    docId = String.valueOf(metaDoc);
                }
            }
            String dsId = defaultDatasetId;
            if (isBlank(dsId) && hit.getMetadata() != null) {
                Object metaDs = hit.getMetadata().get("dataset");
                if (metaDs == null) {
                    metaDs = hit.getMetadata().get("datasetId");
                }
                if (metaDs != null) {
                    dsId = String.valueOf(metaDs);
                }
            }
            if (!isBlank(docId) && versionService.isAllowed("read_document", dsId, docId)) {
                out.add(hit);
            }
        }
        return out;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return "";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String urlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }
}
