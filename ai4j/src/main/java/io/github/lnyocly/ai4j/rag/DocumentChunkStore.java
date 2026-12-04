package io.github.lnyocly.ai4j.rag;

import java.util.List;

/**
 * SPI for storing and looking up parent chunks and ordered document pages/sections.
 * Powers Parent-Child expansion ({@code ParentExpandingRetriever}) and agent deep-read
 * ({@code knowledge_read_more(documentId, sectionOrPage)}).
 */
public interface DocumentChunkStore {

    void save(String dataset, List<RagChunk> chunks) throws Exception;

    RagChunk getById(String dataset, String chunkId) throws Exception;

    List<RagChunk> getByIds(String dataset, List<String> chunkIds) throws Exception;

    List<RagChunk> listByDocument(String dataset, String documentId) throws Exception;

    List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) throws Exception;

    List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) throws Exception;

    boolean deleteByDocument(String dataset, String documentId) throws Exception;
}
