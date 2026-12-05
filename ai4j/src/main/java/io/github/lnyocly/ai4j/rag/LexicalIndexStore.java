package io.github.lnyocly.ai4j.rag;

import java.util.List;

/**
 * SPI for persistent, multi-tenant lexical / full-text retrieval (BM25 / ES / PostgreSQL tsvector).
 * Enables production hybrid retrieval beyond single-JVM immutable in-memory lists.
 */
public interface LexicalIndexStore {

    int upsert(String dataset, List<RagChunk> chunks) throws Exception;

    boolean deleteByDocument(String dataset, String documentId) throws Exception;

    boolean deleteByIds(String dataset, List<String> chunkIds) throws Exception;

    boolean deleteDataset(String dataset) throws Exception;

    List<RagHit> search(RagQuery query) throws Exception;
}
