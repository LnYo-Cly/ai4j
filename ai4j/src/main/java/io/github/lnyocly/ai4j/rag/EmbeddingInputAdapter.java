package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strategy for encoding chunks or queries into an {@link Embedding} request, supporting both
 * mainstream text-only embedding models and native multimodal embedding models (Qwen3-VL / Jina-v4 / Doubao).
 */
public interface EmbeddingInputAdapter {

    boolean supportsMultimodal();

    Embedding buildChunkBatchRequest(String model, List<RagChunk> chunks);

    Embedding buildQueryRequest(String model, RagQuery query);

    static EmbeddingInputAdapter textOnly() {
        return new TextOnlyEmbeddingInputAdapter();
    }

    static EmbeddingInputAdapter multimodal() {
        return new MultimodalEmbeddingInputAdapter();
    }

    class TextOnlyEmbeddingInputAdapter implements EmbeddingInputAdapter {
        @Override
        public boolean supportsMultimodal() {
            return false;
        }

        @Override
        public Embedding buildChunkBatchRequest(String model, List<RagChunk> chunks) {
            List<String> texts = new ArrayList<String>(chunks.size());
            for (RagChunk chunk : chunks) {
                texts.add(chunk == null || chunk.getContent() == null ? "" : chunk.getContent());
            }
            return Embedding.builder().model(model).input(texts).build();
        }

        @Override
        public Embedding buildQueryRequest(String model, RagQuery query) {
            return Embedding.builder()
                    .model(model)
                    .input(query == null || query.getQuery() == null ? "" : query.getQuery())
                    .build();
        }
    }

    /**
     * Multimodal adapter emitting OpenAI/Jina/Qwen-VL-compatible structured items ({@code text} + {@code image})
     * when image references exist, gracefully falling back to plain text when no image is present.
     */
    class MultimodalEmbeddingInputAdapter implements EmbeddingInputAdapter {
        @Override
        public boolean supportsMultimodal() {
            return true;
        }

        @Override
        public Embedding buildChunkBatchRequest(String model, List<RagChunk> chunks) {
            boolean anyImage = false;
            List<Object> items = new ArrayList<Object>(chunks.size());
            for (RagChunk chunk : chunks) {
                String text = chunk == null || chunk.getContent() == null ? "" : chunk.getContent();
                String imageUrl = firstImageUrl(chunk == null ? null : chunk.getMediaRefs());
                if (imageUrl != null) {
                    anyImage = true;
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    if (!text.trim().isEmpty()) {
                        item.put("text", text);
                    }
                    item.put("image", imageUrl);
                    items.add(item);
                } else {
                    items.add(text);
                }
            }
            if (!anyImage) {
                return TextOnlyEmbeddingInputAdapter.class.cast(textOnly()).buildChunkBatchRequest(model, chunks);
            }
            return Embedding.builder().model(model).multimodalInput(items).build();
        }

        @Override
        public Embedding buildQueryRequest(String model, RagQuery query) {
            String text = query == null || query.getQuery() == null ? "" : query.getQuery();
            String imageUrl = firstImageUrl(query == null ? null : query.getQueryImages());
            if (imageUrl == null) {
                return Embedding.builder().model(model).input(text).build();
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            if (!text.trim().isEmpty()) {
                item.put("text", text);
            }
            item.put("image", imageUrl);
            List<Object> items = new ArrayList<Object>(1);
            items.add(item);
            return Embedding.builder().model(model).multimodalInput(items).build();
        }

        private String firstImageUrl(List<RagMediaRef> refs) {
            if (refs == null || refs.isEmpty()) {
                return null;
            }
            for (RagMediaRef ref : refs) {
                if (ref != null && ref.getUrl() != null && !ref.getUrl().trim().isEmpty()) {
                    return ref.getUrl().trim();
                }
            }
            return null;
        }
    }
}
