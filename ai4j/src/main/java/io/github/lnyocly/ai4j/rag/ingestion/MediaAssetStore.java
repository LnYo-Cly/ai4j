package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagMediaRef;

import java.util.List;

/**
 * Pluggable persistence and URL-resolution SPI for original images and PDF/document attachments.
 * Ensures original figures are always preserved and exposed via safe preview URLs rather than raw disk paths.
 */
public interface MediaAssetStore {

    RagMediaRef save(MediaAsset asset) throws Exception;

    MediaAsset load(String assetId) throws Exception;

    List<RagMediaRef> listByDocument(String documentId) throws Exception;

    boolean deleteByDocument(String documentId) throws Exception;

    String resolveUrl(String assetId);
}
