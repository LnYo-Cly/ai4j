package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistillDesensitizer;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionPassage;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionSnapshot;
import io.github.lnyocly.ai4j.rag.version.InMemoryDocumentVersionStore;
import io.github.lnyocly.ai4j.rag.version.KnowledgeIndexStatus;
import io.github.lnyocly.ai4j.rag.version.LocalFileDocumentVersionStore;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * W11 unit tests for 5-state indexing enum, immutable document version stores,
 * deterministic experience desensitization, and Non-Decision metadata invariants.
 */
public class W11KnowledgeVersioningAndDistillTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testFiveStateIndexStatusWireSerialization() {
        KnowledgeIndexStatus[] all = KnowledgeIndexStatus.values();
        assertEquals(5, all.length);
        assertEquals("\"pending\"", JsonCodec.toJson(KnowledgeIndexStatus.PENDING));
        assertEquals("\"indexing\"", JsonCodec.toJson(KnowledgeIndexStatus.INDEXING));
        assertEquals("\"ready\"", JsonCodec.toJson(KnowledgeIndexStatus.READY));
        assertEquals("\"failed\"", JsonCodec.toJson(KnowledgeIndexStatus.FAILED));
        assertEquals("\"access_denied\"", JsonCodec.toJson(KnowledgeIndexStatus.ACCESS_DENIED));
        assertEquals(KnowledgeIndexStatus.ACCESS_DENIED, JsonCodec.fromJson("\"access_denied\"", KnowledgeIndexStatus.class));
    }

    @Test
    public void testInMemoryAndLocalFileVersionStoreImmutabilityAndZeroLeakMask() throws Exception {
        InMemoryDocumentVersionStore mem = new InMemoryDocumentVersionStore();
        mem.updateIndexStatus("ds-1", "doc-sla", KnowledgeIndexStatus.PENDING, null);
        assertEquals(KnowledgeIndexStatus.PENDING, mem.getLatestVersion("ds-1", "doc-sla").getIndexStatus());

        DocumentVersionPassage p1 = DocumentVersionPassage.builder()
                .passageId("doc-sla#p1").chunkIndex(0).heading("Timeout Policy")
                .snippet("Cooldown is 30 seconds.").startOffset(0).endOffset(23).build();
        DocumentVersionSnapshot v1 = mem.recordVersion(
                "ds-1", "doc-sla", "SLA Policy", "sla.md", "Cooldown is 30 seconds.",
                Collections.singletonList(p1), KnowledgeIndexStatus.READY, null, null);
        assertEquals(1, v1.getVersion());
        assertNotNull(v1.getSha256());

        DocumentVersionPassage p2 = DocumentVersionPassage.builder()
                .passageId("doc-sla#p1").chunkIndex(0).heading("Timeout Policy")
                .snippet("Cooldown is 60 seconds.").startOffset(0).endOffset(23).build();
        DocumentVersionSnapshot v2 = mem.recordVersion(
                "ds-1", "doc-sla", "SLA Policy", "sla.md", "Cooldown is 60 seconds.",
                Collections.singletonList(p2), KnowledgeIndexStatus.READY, null, null);
        assertEquals(2, v2.getVersion());
        assertNotEquals(v1.getSha256(), v2.getSha256());

        // Historical v1 remains strictly immutable after v2 update
        DocumentVersionSnapshot fetchedV1 = mem.getVersion("ds-1", "doc-sla", 1);
        assertEquals("Cooldown is 30 seconds.", fetchedV1.getContent());
        assertEquals("Cooldown is 30 seconds.", fetchedV1.findPassage("doc-sla#p1").getSnippet());
        assertEquals("Cooldown is 60 seconds.", mem.getVersion("ds-1", "doc-sla", 2).getContent());
        assertEquals(2, mem.listVersions("ds-1", "doc-sla").size());

        // Zero-leakage access_denied stub
        DocumentVersionSnapshot denied = DocumentVersionSnapshot.redactedForAccessDenied("ds-1", "doc-sla", 2);
        assertEquals(KnowledgeIndexStatus.ACCESS_DENIED, denied.getIndexStatus());
        assertNull(denied.getTitle());
        assertNull(denied.getContent());
        assertTrue(denied.getPassages().isEmpty());

        // Local file persistence across store instances
        Path dir = temp.newFolder("versions").toPath();
        LocalFileDocumentVersionStore disk1 = new LocalFileDocumentVersionStore(dir);
        disk1.recordVersion("ds-1", "doc-sla", "SLA", "sla.md", "v1 body",
                Collections.singletonList(p1), KnowledgeIndexStatus.READY, null, null);
        disk1.recordVersion("ds-1", "doc-sla", "SLA", "sla.md", "v2 body",
                Collections.singletonList(p2), KnowledgeIndexStatus.READY, null, null);

        LocalFileDocumentVersionStore disk2 = new LocalFileDocumentVersionStore(dir);
        assertEquals("v1 body", disk2.getVersion("ds-1", "doc-sla", 1).getContent());
        assertEquals("v2 body", disk2.getVersion("ds-1", "doc-sla", 2).getContent());
        assertEquals(2, disk2.listVersions("ds-1", "doc-sla").size());
    }

    @Test
    public void testDistillDesensitizerAndNonDecisionMetadataInvariant() throws Exception {
        String raw = "Use token sk-proj1234567890abcdef and contact alice@corp.example at 10.24.1.8 or C:\\Users\\alice\\secret.env";
        KnowledgeDistillDesensitizer.DesensitizeResult res =
                KnowledgeDistillDesensitizer.desensitize("canonicalAnswer", raw);
        assertFalse(res.getDesensitizedText().contains("sk-proj1234567890abcdef"));
        assertFalse(res.getDesensitizedText().contains("alice@corp.example"));
        assertFalse(res.getDesensitizedText().contains("10.24.1.8"));
        assertFalse(res.getDesensitizedText().contains("C:\\Users\\alice\\secret.env"));
        assertTrue(res.getRedactedItems().size() >= 4);

        IEmbeddingService fakeEmbedding = new IEmbeddingService() {
            @Override
            public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
                return embedding(embeddingReq);
            }

            @Override
            public EmbeddingResponse embedding(Embedding embeddingReq) {
                List<EmbeddingObject> data = new ArrayList<EmbeddingObject>();
                Object input = embeddingReq.getInput();
                int count = input instanceof List ? ((List<?>) input).size() : 1;
                for (int i = 0; i < count; i++) {
                    EmbeddingObject obj = new EmbeddingObject();
                    obj.setIndex(i);
                    obj.setEmbedding(Arrays.asList(0.25f, 0.5f, 0.75f, 1.0f));
                    data.add(obj);
                }
                EmbeddingResponse resp = new EmbeddingResponse();
                resp.setData(data);
                return resp;
            }
        };

        LocalFileVectorStore vectorStore = new LocalFileVectorStore(temp.newFolder("vec-w11").toPath());
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        IngestionPipeline ingestionPipeline = IngestionPipeline.builder()
                .embeddingService(fakeEmbedding)
                .vectorStore(vectorStore)
                .documentChunkStore(chunkStore)
                .defaultEmbeddingModel("mock-embed")
                .build();
        RagPipeline pipeline = RagPipeline.builder()
                .ingestionPipeline(ingestionPipeline)
                .documentChunkStore(chunkStore)
                .defaultDataset("ds-1")
                .defaultEmbeddingModel("mock-embed")
                .build();

        KnowledgeDistiller distiller = new KnowledgeDistiller();
        KnowledgeCandidate cand = KnowledgeCandidate.builder()
                .candidateId("kc-w11-1")
                .status(KnowledgeCandidate.Status.APPROVED)
                .layer(KnowledgeLayer.EXPERIENCE)
                .question("How to configure retries?")
                .canonicalAnswer("Use exponential backoff with jitter.")
                .applicabilityEntities(Arrays.asList("RetryPolicy"))
                .build();

        IngestionResult result = distiller.approveAndIngest(cand, "luna", pipeline, "ds-1", "mock-embed");
        assertNotNull(result);
        assertEquals(Boolean.FALSE, result.getDocument().getMetadata().get("autoActivateDecision"));
        assertEquals(KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY,
                result.getDocument().getMetadata().get("effectType"));
    }
}
