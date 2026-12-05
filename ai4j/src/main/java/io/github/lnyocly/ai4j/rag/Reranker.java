package io.github.lnyocly.ai4j.rag;

import java.util.List;

public interface Reranker {

    List<RagHit> rerank(String query, List<RagHit> hits) throws Exception;

    default List<RagHit> rerank(RagQuery query, List<RagHit> hits) throws Exception {
        return rerank(query == null ? null : query.getQuery(), hits);
    }
}
