package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.rag.ingestion.Chunker;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class RagPipelineProfileTest {

    @Test
    public void presetsShouldExposeCuratedDefaultsAndBuildableChunkers() throws Exception {
        RagPipelineProfile auto = RagPipelineProfile.autoRouting();
        RagPipelineProfile tech = RagPipelineProfile.techDoc();
        RagPipelineProfile tabular = RagPipelineProfile.tabularData();
        RagPipelineProfile multimodal = RagPipelineProfile.multimodalDoc();

        Assert.assertEquals(RagPipelineProfile.CURRENT_SCHEMA_VERSION, auto.getSchemaVersion());
        Assert.assertEquals(RagPipelineProfile.Preset.AUTO_ROUTING, auto.getPreset());
        Assert.assertEquals(RagPipelineProfile.ChunkerStrategy.AUTO_ROUTING, auto.getChunker());

        Assert.assertEquals(RagPipelineProfile.Preset.TECH_DOC, tech.getPreset());
        Assert.assertEquals(RagPipelineProfile.ChunkerStrategy.PARENT_CHILD, tech.getChunker());
        Assert.assertEquals(Boolean.TRUE, tech.getEnableQueryPlanner());
        Assert.assertEquals(Boolean.TRUE, tech.getEnableReranker());
        Assert.assertEquals(Boolean.TRUE, tech.getAutoAbstain());

        Assert.assertEquals(RagPipelineProfile.Preset.TABULAR_DATA, tabular.getPreset());
        Assert.assertEquals(RagPipelineProfile.ChunkerStrategy.TABULAR_SCHEMA, tabular.getChunker());

        Assert.assertEquals(RagPipelineProfile.Preset.MULTIMODAL_DOC, multimodal.getPreset());
        Assert.assertEquals(Boolean.TRUE, multimodal.getEnableVisionDescription());

        Assert.assertEquals(tech, RagPipelineProfile.forPreset(RagPipelineProfile.Preset.TECH_DOC));
        Assert.assertEquals(auto, RagPipelineProfile.forPreset(null));

        for (RagPipelineProfile.Preset preset : RagPipelineProfile.Preset.values()) {
            Assert.assertNotNull(preset.getDisplayName());
            Assert.assertFalse(preset.getDisplayName().trim().isEmpty());
            Assert.assertNotNull(preset.getDescription());
            Chunker chunker = RagPipelineProfile.forPreset(preset).buildChunker();
            Assert.assertNotNull(chunker);
            List<RagChunk> chunks = chunker.chunk(
                    RagDocument.builder().documentId("d1").build(),
                    "# Title\n\nSection body for preset smoke verification.");
            Assert.assertFalse("Chunker for " + preset + " should produce chunks", chunks.isEmpty());
        }
    }

    @Test
    public void profileShouldRoundTripJsonAndTolerateUnknownFields() {
        RagPipelineProfile original = RagPipelineProfile.techDoc().toBuilder()
                .embeddingModel("text-embedding-3-small")
                .embeddingDimensions(Integer.valueOf(1536))
                .rerankerModel("bge-reranker-v2-m3")
                .enableRedactor(Boolean.TRUE)
                .retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                .hybridVectorWeight(Double.valueOf(0.7d))
                .build();

        String json = original.toJson();
        Assert.assertTrue(json.contains("\"schemaVersion\":1"));
        Assert.assertTrue(json.contains("\"preset\":\"TECH_DOC\""));
        Assert.assertTrue(json.contains("\"embeddingModel\":\"text-embedding-3-small\""));

        RagPipelineProfile restored = RagPipelineProfile.fromJson(json);
        Assert.assertEquals(original, restored);
        Assert.assertFalse(original.requiresReindex(restored));

        // Forward compatibility: unknown fields ignored, hyphenated enum strings accepted
        String forwardJson = "{"
                + "\"schemaVersion\":1,"
                + "\"preset\":\"tech-doc\","
                + "\"chunker\":\"markdown-structure\","
                + "\"retrievalMode\":\"lexical-only\","
                + "\"futureExperimentalFlag\":true"
                + "}";
        RagPipelineProfile parsed = RagPipelineProfile.fromJson(forwardJson);
        Assert.assertEquals(RagPipelineProfile.Preset.TECH_DOC, parsed.getPreset());
        Assert.assertEquals(RagPipelineProfile.ChunkerStrategy.MARKDOWN_STRUCTURE, parsed.getChunker());
        Assert.assertEquals(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY, parsed.getRetrievalMode());
    }

    @Test
    public void requiresReindexShouldTriggerOnlyOnIngestionOrEmbeddingChanges() {
        RagPipelineProfile base = RagPipelineProfile.autoRouting().toBuilder()
                .embeddingModel("text-embedding-3-small")
                .embeddingDimensions(Integer.valueOf(1536))
                .build();

        // Pure retrieval-side changes MUST NOT require reindex
        RagPipelineProfile retrievalTuned = base.toBuilder()
                .retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                .topK(Integer.valueOf(12))
                .searchTopK(Integer.valueOf(48))
                .hybridVectorWeight(Double.valueOf(0.85d))
                .enableQueryPlanner(Boolean.TRUE)
                .enableReranker(Boolean.TRUE)
                .rerankerModel("rerank-v2")
                .confidenceThreshold(Float.valueOf(0.45f))
                .autoAbstain(Boolean.TRUE)
                .build();
        Assert.assertFalse("Retrieval-only changes must not require reindex", base.requiresReindex(retrievalTuned));
        Assert.assertFalse("Symmetric check must hold", retrievalTuned.requiresReindex(base));

        // Normalized blank / false equivalence
        RagPipelineProfile normalizedNulls = RagPipelineProfile.autoRouting().toBuilder()
                .embeddingModel("   ")
                .enableVisionDescription(null)
                .enableRedactor(null)
                .build();
        Assert.assertFalse(RagPipelineProfile.autoRouting().requiresReindex(normalizedNulls));

        // Every ingestion-side / embedding change MUST require reindex
        Assert.assertTrue(base.requiresReindex(null));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().preset(RagPipelineProfile.Preset.TECH_DOC).build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().chunker(RagPipelineProfile.ChunkerStrategy.PARENT_CHILD).build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().chunkSize(Integer.valueOf(500)).build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().chunkOverlap(Integer.valueOf(50)).build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().embeddingModel("text-embedding-3-large").build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().embeddingDimensions(Integer.valueOf(3072)).build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().enableVisionDescription(Boolean.TRUE).build()));
        Assert.assertTrue(base.requiresReindex(base.toBuilder().enableRedactor(Boolean.TRUE).build()));
    }

    @Test
    public void effectiveRetrievalModeShouldDegradeToLexicalOnlyWithoutEmbeddingModel() {
        RagPipelineProfile noEmbed = RagPipelineProfile.autoRouting();
        Assert.assertEquals(RagPipelineProfile.RetrievalMode.HYBRID, noEmbed.getRetrievalMode());
        Assert.assertEquals(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY, noEmbed.effectiveRetrievalMode());

        RagPipelineProfile withEmbed = noEmbed.toBuilder().embeddingModel("text-embedding-3-small").build();
        Assert.assertEquals(RagPipelineProfile.RetrievalMode.HYBRID, withEmbed.effectiveRetrievalMode());

        RagPipelineProfile denseOnly = withEmbed.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.DENSE_ONLY).build();
        Assert.assertEquals(RagPipelineProfile.RetrievalMode.DENSE_ONLY, denseOnly.effectiveRetrievalMode());
    }
}
