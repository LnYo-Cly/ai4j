package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.rerank.entity.RerankDocument;
import io.github.lnyocly.ai4j.rerank.entity.RerankRequest;
import io.github.lnyocly.ai4j.rerank.entity.RerankResponse;
import io.github.lnyocly.ai4j.rerank.entity.RerankResult;
import io.github.lnyocly.ai4j.service.IRerankService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ModelReranker implements Reranker {

    private final IRerankService rerankService;
    private final String model;
    private final Integer topN;
    private final String instruction;
    private final boolean returnDocuments;
    private final boolean appendRemainingHits;
    private final boolean multimodalEnabled;
    private final boolean structuredDocuments;

    public ModelReranker(IRerankService rerankService, String model) {
        this(rerankService, model, null, null, false, true, false, false);
    }

    public ModelReranker(IRerankService rerankService, String model, boolean multimodalEnabled) {
        this(rerankService, model, null, null, false, true, multimodalEnabled, false);
    }

    public ModelReranker(IRerankService rerankService,
                         String model,
                         Integer topN,
                         String instruction,
                         boolean returnDocuments,
                         boolean appendRemainingHits) {
        this(rerankService, model, topN, instruction, returnDocuments, appendRemainingHits, false, false);
    }

    public ModelReranker(IRerankService rerankService,
                         String model,
                         Integer topN,
                         String instruction,
                         boolean returnDocuments,
                         boolean appendRemainingHits,
                         boolean multimodalEnabled) {
        this(rerankService, model, topN, instruction, returnDocuments, appendRemainingHits, multimodalEnabled, false);
    }

    public ModelReranker(IRerankService rerankService,
                         String model,
                         Integer topN,
                         String instruction,
                         boolean returnDocuments,
                         boolean appendRemainingHits,
                         boolean multimodalEnabled,
                         boolean structuredDocuments) {
        if (rerankService == null) {
            throw new IllegalArgumentException("rerankService is required");
        }
        if (model == null || model.trim().isEmpty()) {
            throw new IllegalArgumentException("rerank model is required");
        }
        this.rerankService = rerankService;
        this.model = model.trim();
        this.topN = topN;
        this.instruction = instruction;
        this.returnDocuments = returnDocuments;
        this.appendRemainingHits = appendRemainingHits;
        this.multimodalEnabled = multimodalEnabled;
        this.structuredDocuments = structuredDocuments;
    }

    public boolean isMultimodalEnabled() {
        return multimodalEnabled;
    }

    public boolean isStructuredDocuments() {
        return structuredDocuments;
    }

    @Override
    public List<RagHit> rerank(String query, List<RagHit> hits) throws Exception {
        return doRerank(query, null, hits);
    }

    @Override
    public List<RagHit> rerank(RagQuery query, List<RagHit> hits) throws Exception {
        String text = query == null ? null : query.getQuery();
        List<RagMediaRef> queryImages = query == null ? null : query.getQueryImages();
        return doRerank(text, queryImages, hits);
    }

    private List<RagHit> doRerank(String queryText, List<RagMediaRef> queryImages, List<RagHit> hits) throws Exception {
        if (hits == null || hits.isEmpty()) {
            return Collections.emptyList();
        }
        boolean hasText = queryText != null && !queryText.trim().isEmpty();
        String queryImageUrl = multimodalEnabled ? firstImageUrl(queryImages) : null;
        if (!hasText && queryImageUrl == null) {
            return RagHitSupport.copyList(hits);
        }

        List<RagHit> sourceHits = RagHitSupport.copyList(hits);
        int rerankTopN = topN == null || topN <= 0 ? sourceHits.size() : Math.min(topN.intValue(), sourceHits.size());

        boolean hasDocImages = false;
        List<RerankDocument> documents = new ArrayList<RerankDocument>(sourceHits.size());
        for (RagHit hit : sourceHits) {
            if (hit == null) {
                continue;
            }
            String docImageUrl = multimodalEnabled ? firstImageUrl(hit.getMediaRefs()) : null;
            if (docImageUrl != null) {
                hasDocImages = true;
            }
            RerankDocument.RerankDocumentBuilder builder = RerankDocument.builder()
                    .text(hit.getContent())
                    .content(hit.getContent());
            if (structuredDocuments || docImageUrl != null) {
                builder.id(RagHitSupport.stableKey(hit))
                        .title(hit.getSectionTitle())
                        .metadata(hit.getMetadata());
            }
            if (docImageUrl != null) {
                builder.image(docImageUrl);
            }
            documents.add(builder.build());
        }

        Object requestQuery = buildRequestQuery(queryText, queryImageUrl);
        boolean usedMultimodal = queryImageUrl != null || hasDocImages;

        RerankResponse response;
        try {
            response = rerankService.rerank(RerankRequest.builder()
                    .model(model)
                    .query(requestQuery)
                    .documents(documents)
                    .topN(Integer.valueOf(rerankTopN))
                    .returnDocuments(Boolean.valueOf(returnDocuments))
                    .instruction(instruction)
                    .build());
        } catch (Exception ex) {
            if (usedMultimodal && hasText) {
                RetrievalDiagnostics diagnostics = RetrievalDiagnostics.current();
                if (diagnostics != null) {
                    diagnostics.addWarning("multimodal rerank failed, fell back to text-only rerank");
                }
                List<RerankDocument> textDocuments = buildTextOnlyDocuments(sourceHits);
                response = rerankService.rerank(RerankRequest.builder()
                        .model(model)
                        .query(queryText)
                        .documents(textDocuments)
                        .topN(Integer.valueOf(rerankTopN))
                        .returnDocuments(Boolean.valueOf(returnDocuments))
                        .instruction(instruction)
                        .build());
            } else {
                throw ex;
            }
        }

        List<RerankResult> results = response == null ? null : response.getResults();
        if (results == null || results.isEmpty()) {
            return sourceHits;
        }

        Map<Integer, RagHit> byIndex = new LinkedHashMap<Integer, RagHit>();
        for (int i = 0; i < sourceHits.size(); i++) {
            byIndex.put(Integer.valueOf(i), sourceHits.get(i));
        }

        List<RerankResult> orderedResults = new ArrayList<RerankResult>(results);
        Collections.sort(orderedResults, new Comparator<RerankResult>() {
            @Override
            public int compare(RerankResult left, RerankResult right) {
                float l = left == null || left.getRelevanceScore() == null ? Float.NEGATIVE_INFINITY : left.getRelevanceScore().floatValue();
                float r = right == null || right.getRelevanceScore() == null ? Float.NEGATIVE_INFINITY : right.getRelevanceScore().floatValue();
                return Float.compare(r, l);
            }
        });

        List<RagHit> reranked = new ArrayList<RagHit>();
        Set<Integer> consumed = new LinkedHashSet<Integer>();
        for (RerankResult result : orderedResults) {
            if (reranked.size() >= rerankTopN) {
                break;
            }
            if (result == null || result.getIndex() == null) {
                continue;
            }
            if (consumed.contains(result.getIndex())) {
                continue;
            }
            RagHit hit = byIndex.get(result.getIndex());
            if (hit == null) {
                continue;
            }
            RagHit copy = RagHitSupport.copy(hit);
            copy.setRerankScore(result.getRelevanceScore());
            if (returnDocuments && result.getDocument() != null && result.getDocument().getContent() != null) {
                copy.setContent(result.getDocument().getContent());
            }
            copy.setScore(result.getRelevanceScore());
            reranked.add(copy);
            consumed.add(result.getIndex());
        }

        if (appendRemainingHits) {
            for (int i = 0; i < sourceHits.size(); i++) {
                if (consumed.contains(Integer.valueOf(i))) {
                    continue;
                }
                reranked.add(RagHitSupport.copy(sourceHits.get(i)));
            }
        }

        return reranked;
    }

    private Object buildRequestQuery(String queryText, String queryImageUrl) {
        if (queryImageUrl == null) {
            return queryText;
        }
        Map<String, Object> multimodalQuery = new LinkedHashMap<String, Object>();
        if (queryText != null && !queryText.trim().isEmpty()) {
            multimodalQuery.put("text", queryText);
        }
        multimodalQuery.put("image", queryImageUrl);
        return multimodalQuery;
    }

    private List<RerankDocument> buildTextOnlyDocuments(List<RagHit> sourceHits) {
        List<RerankDocument> documents = new ArrayList<RerankDocument>(sourceHits.size());
        for (RagHit hit : sourceHits) {
            if (hit == null) {
                continue;
            }
            RerankDocument.RerankDocumentBuilder builder = RerankDocument.builder()
                    .text(hit.getContent())
                    .content(hit.getContent());
            if (structuredDocuments) {
                builder.id(RagHitSupport.stableKey(hit))
                        .title(hit.getSectionTitle())
                        .metadata(hit.getMetadata());
            }
            documents.add(builder.build());
        }
        return documents;
    }

    private String firstImageUrl(List<RagMediaRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return null;
        }
        for (RagMediaRef ref : refs) {
            if (ref == null || ref.getUrl() == null || ref.getUrl().trim().isEmpty()) {
                continue;
            }
            if (ref.getKind() == null || "image".equalsIgnoreCase(ref.getKind().trim())) {
                return ref.getUrl().trim();
            }
        }
        return null;
    }
}
