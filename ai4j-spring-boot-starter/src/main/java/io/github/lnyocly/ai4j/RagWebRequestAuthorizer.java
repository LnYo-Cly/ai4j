package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

/**
 * Optional server-side authorizer bean for {@link RagRestController}. When present
 * (or falling back to {@link RagFilterExpressionResolver}), {@link #resolveFilter()} is
 * automatically AND-intersected with every incoming {@code /search}, {@code /ask}, and
 * {@code /ask/agui} request so clients cannot bypass or spoof ACL filters.
 *
 * <p>Implementations may also override {@link #canAccessAsset(String, MediaAsset)} to
 * enforce tenant/role authorization on {@code GET /assets/{assetId}} downloads.</p>
 */
@FunctionalInterface
public interface RagWebRequestAuthorizer {

    /**
     * Resolves the mandatory server-side {@link FilterExpression} for the current HTTP request,
     * or {@code null} when no additional restriction applies.
     */
    FilterExpression resolveFilter();

    /**
     * Checks whether the current HTTP caller is authorized to download the requested media asset.
     * Defaults to {@code true} for backward compatibility when only retrieval ACL filtering is needed.
     */
    default boolean canAccessAsset(String assetId, MediaAsset asset) {
        return true;
    }

    /**
     * Checks whether the current HTTP caller is authorized to execute a write, delete, annotation,
     * or distillation governance operation ({@code "ingest"}, {@code "delete_document"},
     * {@code "feedback"}, {@code "annotation"}, {@code "distill"}, {@code "distill_approve"},
     * {@code "distill_reject"}). Defaults to {@code true} for backward compatibility.
     */
    default boolean canMutate(String operation, String dataset, String resourceId) {
        return true;
    }

    /**
     * Checks whether the current HTTP caller is authorized to execute a read operation
     * ({@code "search"}, {@code "ask"}, {@code "list_documents"}, {@code "read_document"},
     * {@code "read_document_version"}, {@code "distill_preview"}). Defaults to {@code true}
     * for backward compatibility.
     */
    default boolean canRead(String operation, String dataset, String resourceId) {
        return true;
    }
}
