package io.github.lnyocly.ai4j.mcp.rag;

import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.util.Base64;
import java.util.List;

/**
 * Package-private fail-closed ACL authorizer for {@code inspect_image} media assets in MCP.
 */
final class RagMcpAssetAuthorizer {

    private RagMcpAssetAuthorizer() {
    }

    static boolean isAuthorized(MediaAsset asset,
                                String dataset,
                                DocumentChunkStore documentChunkStore,
                                FilterExpression effectiveFilter) throws Exception {
        if (effectiveFilter == null) {
            return true;
        }
        if (asset == null || documentChunkStore == null || isBlank(dataset) || isBlank(asset.getDocumentId())) {
            return false;
        }
        String trimmedDataset = dataset.trim();
        if (!isBlank(asset.getDataset()) && !trimmedDataset.equals(asset.getDataset().trim())) {
            return false;
        }
        List<RagChunk> chunks = documentChunkStore.listByDocument(trimmedDataset, asset.getDocumentId().trim());
        if (chunks == null || chunks.isEmpty()) {
            return false;
        }
        String targetAssetId = isBlank(asset.getAssetId()) ? null : asset.getAssetId().trim();
        boolean sawExplicitMediaRef = false;
        boolean matchedExplicitMediaRef = false;
        boolean matchedAnyChunk = false;
        for (RagChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            boolean referencesAsset = targetAssetId != null && chunkReferencesAsset(chunk, targetAssetId);
            if (referencesAsset) {
                sawExplicitMediaRef = true;
            }
            if (FilterEvaluator.matches(chunk.getMetadata(), effectiveFilter)) {
                matchedAnyChunk = true;
                if (referencesAsset) {
                    matchedExplicitMediaRef = true;
                }
            }
        }
        return sawExplicitMediaRef ? matchedExplicitMediaRef : matchedAnyChunk;
    }

    static String resolveImageInput(MediaAsset asset, String resolvedUrl) {
        byte[] bytes = asset.getBytes();
        if (bytes != null && bytes.length > 0) {
            String mime = isBlank(asset.getMimeType()) ? "image/png" : asset.getMimeType().trim();
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        }
        String originalRef = asset.getOriginalRef();
        if (!isBlank(originalRef)) {
            String trimmed = originalRef.trim();
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("data:")) {
                return trimmed;
            }
        }
        return isBlank(resolvedUrl) ? null : resolvedUrl.trim();
    }

    private static boolean chunkReferencesAsset(RagChunk chunk, String assetId) {
        if (chunk.getMediaRefs() == null || chunk.getMediaRefs().isEmpty()) {
            return false;
        }
        for (RagMediaRef ref : chunk.getMediaRefs()) {
            if (ref != null && !isBlank(ref.getAssetId()) && assetId.equals(ref.getAssetId().trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
