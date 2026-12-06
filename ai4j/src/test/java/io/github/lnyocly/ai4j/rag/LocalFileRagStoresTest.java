package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.ingestion.ChunkOffsetLocator;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.MarkdownStructureChunker;
import io.github.lnyocly.ai4j.rag.ingestion.ParentChildChunker;
import io.github.lnyocly.ai4j.rag.ingestion.RecursiveTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TableAwareChunker;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class LocalFileRagStoresTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void localFileVectorStoreShouldPersistAcrossRestartAndEnforceStrictDimensionChecks() throws Exception {
        Path root = temporaryFolder.newFolder("vec-store").toPath();
        LocalFileVectorStore store = new LocalFileVectorStore(root);

        int upserted = store.upsert(VectorUpsertRequest.builder()
                .dataset("kb-main")
                .records(Arrays.asList(
                        VectorRecord.builder()
                                .id("v1")
                                .vector(Arrays.asList(1.0f, 0.0f, 0.0f))
                                .content("中文向量内容 alpha")
                                .metadata(mapOf("tenant", "acme", "version", 2, "snowflake", 1800000000000000001L))
                                .build(),
                        VectorRecord.builder()
                                .id("v2")
                                .vector(Arrays.asList(0.0f, 1.0f, 0.0f))
                                .content("beta content")
                                .metadata(mapOf("tenant", "acme", "version", 1))
                                .build()
                ))
                .build());
        Assert.assertEquals(2, upserted);
        Assert.assertEquals(Integer.valueOf(3), store.getDimension("kb-main"));

        // Dataset isolation: different dataset can use a different dimension cleanly
        store.upsert(VectorUpsertRequest.builder()
                .dataset("kb-other")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("o1")
                        .vector(Arrays.asList(1.0f, 0.0f))
                        .content("isolated dataset")
                        .metadata(mapOf("tenant", "other"))
                        .build()))
                .build());
        Assert.assertEquals(Integer.valueOf(2), store.getDimension("kb-other"));

        // Negative control #1: inserting mismatched dimension into non-empty dataset must fail-fast
        // and leave existing data intact (even if mixed in a batch with valid records).
        try {
            store.upsert(VectorUpsertRequest.builder()
                    .dataset("kb-main")
                    .records(Arrays.asList(
                            VectorRecord.builder().id("v3-valid").vector(Arrays.asList(0.0f, 0.0f, 1.0f)).content("ok").build(),
                            VectorRecord.builder().id("v4-bad").vector(Arrays.asList(1.0f, 0.0f, 0.0f, 0.0f)).content("bad").build()
                    ))
                    .build());
            Assert.fail("Expected IllegalArgumentException on dimension conflict");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("dimension mismatch"));
        }
        Assert.assertEquals("Failed batch must not partially mutate dataset", 2, store.size("kb-main"));
        Assert.assertEquals(Integer.valueOf(3), store.getDimension("kb-main"));

        // Simulate JVM restart by instantiating a brand new store over the same directory
        LocalFileVectorStore reopened = new LocalFileVectorStore(root);
        Assert.assertEquals(2, reopened.size("kb-main"));
        Assert.assertEquals(Integer.valueOf(3), reopened.getDimension("kb-main"));
        Assert.assertEquals(Arrays.asList("kb-main", "kb-other"), reopened.listDatasets());

        List<VectorSearchResult> hits = reopened.search(VectorSearchRequest.builder()
                .dataset("kb-main")
                .vector(Arrays.asList(0.95f, 0.05f, 0.0f))
                .topK(1)
                .includeMetadata(Boolean.TRUE)
                .includeVector(Boolean.TRUE)
                .build());
        Assert.assertEquals(1, hits.size());
        Assert.assertEquals("v1", hits.get(0).getId());
        Assert.assertEquals("中文向量内容 alpha", hits.get(0).getContent());
        Assert.assertEquals(Arrays.asList(1.0f, 0.0f, 0.0f), hits.get(0).getVector());
        Assert.assertEquals(Long.valueOf(1800000000000000001L), hits.get(0).getMetadata().get("snowflake"));

        Assert.assertTrue(reopened.exists(VectorExistsRequest.builder()
                .dataset("kb-main")
                .filter(mapOf("snowflake", 1800000000000000001L))
                .build()));

        // Clearing dataset resets dimension so a new dimension can be established
        Assert.assertTrue(reopened.delete(VectorDeleteRequest.builder().dataset("kb-main").deleteAll(true).build()));
        Assert.assertNull(reopened.getDimension("kb-main"));
        reopened.upsert(VectorUpsertRequest.builder()
                .dataset("kb-main")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("v-new-4d")
                        .vector(Arrays.asList(1.0f, 0.0f, 0.0f, 0.0f))
                        .content("new 4d")
                        .build()))
                .build());
        Assert.assertEquals(Integer.valueOf(4), reopened.getDimension("kb-main"));
    }

    @Test
    public void localFileVectorStoreShouldEnforceComplexFilterExpressionsAndFailClosedNullDelete() throws Exception {
        Path root = temporaryFolder.newFolder("vec-filter").toPath();
        LocalFileVectorStore store = new LocalFileVectorStore(root);

        store.upsert(VectorUpsertRequest.builder()
                .dataset("acl-kb")
                .records(Arrays.asList(
                        VectorRecord.builder().id("d-keep-active").vector(Arrays.asList(1f, 0f)).content("active")
                                .metadata(mapOf("tenant", "acme", "expiresAt", 200L, "docStatus", "ACTIVE", "allowedRoles", Arrays.asList("eng")))
                                .build(),
                        VectorRecord.builder().id("d-delete-expired").vector(Arrays.asList(1f, 0f)).content("expired")
                                .metadata(mapOf("tenant", "acme", "expiresAt", 50L, "docStatus", "DRAFT", "allowedRoles", Arrays.asList("eng")))
                                .build(),
                        VectorRecord.builder().id("d-keep-pinned").vector(Arrays.asList(1f, 0f)).content("pinned")
                                .metadata(mapOf("tenant", "acme", "expiresAt", 50L, "docStatus", "PINNED", "allowedRoles", Arrays.asList("admin")))
                                .build(),
                        VectorRecord.builder().id("d-other-tenant").vector(Arrays.asList(1f, 0f)).content("other")
                                .metadata(mapOf("tenant", "beta", "expiresAt", 50L, "docStatus", "DRAFT", "allowedRoles", Arrays.asList("eng")))
                                .build(),
                        VectorRecord.builder().id("d-untagged").vector(Arrays.asList(1f, 0f)).content("untagged")
                                .metadata(Collections.<String, Object>emptyMap())
                                .build()
                ))
                .build());

        // Negative control #2a: EQ(field, null) must fail-closed on search (never match untagged or tagged records)
        List<VectorSearchResult> nullHits = store.search(VectorSearchRequest.builder()
                .dataset("acl-kb")
                .vector(Arrays.asList(1f, 0f))
                .filterExpression(FilterExpression.eq("tenant", null))
                .topK(10)
                .build());
        Assert.assertTrue("EQ(tenant, null) must fail-closed", nullHits.isEmpty());

        // Negative control #2b: EQ(field, null) must fail-closed on delete (0 records deleted)
        Assert.assertFalse(store.delete(VectorDeleteRequest.builder()
                .dataset("acl-kb")
                .filterExpression(FilterExpression.eq("tenant", null))
                .build()));
        Assert.assertEquals(5, store.size("acl-kb"));

        // Complex search: AND + OR + NE + LT
        FilterExpression complexSearch = FilterExpression.and(
                FilterExpression.or(FilterExpression.eq("tenant", "acme"), FilterExpression.eq("tenant", "beta")),
                FilterExpression.lt("expiresAt", 100L),
                FilterExpression.ne("docStatus", "PINNED")
        );
        List<VectorSearchResult> searchHits = store.search(VectorSearchRequest.builder()
                .dataset("acl-kb")
                .vector(Arrays.asList(1f, 0f))
                .filterExpression(complexSearch)
                .topK(10)
                .build());
        Assert.assertEquals(2, searchHits.size());

        // Complex delete: AND + LT + NE must delete ONLY d-delete-expired
        FilterExpression preciseDelete = FilterExpression.and(
                FilterExpression.eq("tenant", "acme"),
                FilterExpression.lt("expiresAt", 100L),
                FilterExpression.ne("docStatus", "PINNED")
        );
        Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                .dataset("acl-kb")
                .filterExpression(preciseDelete)
                .build()));

        LocalFileVectorStore reopened = new LocalFileVectorStore(root);
        Assert.assertEquals(4, reopened.size("acl-kb"));
        Assert.assertFalse(reopened.exists(VectorExistsRequest.builder()
                .dataset("acl-kb")
                .ids(Collections.singletonList("d-delete-expired"))
                .build()));
        Assert.assertTrue(reopened.exists(VectorExistsRequest.builder()
                .dataset("acl-kb")
                .ids(Collections.singletonList("d-keep-pinned"))
                .build()));
        Assert.assertTrue(reopened.exists(VectorExistsRequest.builder()
                .dataset("acl-kb")
                .ids(Collections.singletonList("d-other-tenant"))
                .build()));
    }

    @Test
    public void localFileLexicalIndexStoreShouldSupportStandaloneCjkAndEnglishBm25PersistenceAndFilters() throws Exception {
        Path root = temporaryFolder.newFolder("lex-store").toPath();
        LocalFileLexicalIndexStore store = new LocalFileLexicalIndexStore(root);

        int count = store.upsert("docs-kb", Arrays.asList(
                RagChunk.builder()
                        .chunkId("c-zh")
                        .documentId("doc-zh")
                        .content("零依赖本地持久化知识库支持离线 BM25 词法检索与原子影子切换。")
                        .metadata(mapOf("tenant", "acme", "version", 2, "docStatus", "ACTIVE"))
                        .build(),
                RagChunk.builder()
                        .chunkId("c-en")
                        .documentId("doc-en")
                        .content("Model XR-3000-Pro supports Hybrid Retrieval with zero external dependencies.")
                        .metadata(mapOf("tenant", "acme", "version", 1, "docStatus", "DRAFT"))
                        .build(),
                RagChunk.builder()
                        .chunkId("c-other")
                        .documentId("doc-other")
                        .content("Model XR-3000-Pro beta tenant document.")
                        .metadata(mapOf("tenant", "beta", "version", 3, "docStatus", "ACTIVE"))
                        .build()
        ));
        Assert.assertEquals(3, count);

        // Simulate restart and use standalone Bm25Retriever without any Embedding model
        LocalFileLexicalIndexStore reopened = new LocalFileLexicalIndexStore(root);
        Bm25Retriever bm25 = Bm25Retriever.fromStore(reopened);

        List<RagHit> zhHits = bm25.retrieve(RagQuery.builder()
                .dataset("docs-kb")
                .query("本地持久化 词法检索")
                .topK(2)
                .build());
        Assert.assertFalse(zhHits.isEmpty());
        Assert.assertEquals("c-zh", zhHits.get(0).getId());
        Assert.assertEquals("bm25", zhHits.get(0).getRetrieverSource());

        List<RagHit> enHits = bm25.retrieve(RagQuery.builder()
                .dataset("docs-kb")
                .query("xr-3000-pro hybrid retrieval")
                .filterExpression(FilterExpression.and(
                        FilterExpression.eq("tenant", "acme"),
                        FilterExpression.ne("docStatus", "REVOKED")))
                .topK(5)
                .build());
        Assert.assertEquals(1, enHits.size());
        Assert.assertEquals("c-en", enHits.get(0).getId());

        // Fail-closed EQ(field, null)
        List<RagHit> nullHits = bm25.retrieve(RagQuery.builder()
                .dataset("docs-kb")
                .query("XR-3000-Pro")
                .filterExpression(FilterExpression.eq("tenant", null))
                .topK(5)
                .build());
        Assert.assertTrue(nullHits.isEmpty());
        Assert.assertFalse(reopened.deleteByFilter("docs-kb", FilterExpression.eq("tenant", null), null));

        // Precise filter delete
        Assert.assertTrue(reopened.deleteByFilter(
                "docs-kb",
                FilterExpression.and(FilterExpression.eq("tenant", "acme"), FilterExpression.lt("version", 2)),
                null));
        Assert.assertEquals(2, new LocalFileLexicalIndexStore(root).size("docs-kb"));
    }

    @Test
    public void localFileDocumentChunkStoreAndOffsetLocatorShouldAlignExactSourceOffsetsAcrossChunkers() throws Exception {
        Path vecDir = temporaryFolder.newFolder("pipe-vec").toPath();
        Path lexDir = temporaryFolder.newFolder("pipe-lex").toPath();
        Path chunkDir = temporaryFolder.newFolder("pipe-chunk").toPath();

        LocalFileVectorStore vectorStore = new LocalFileVectorStore(vecDir);
        LocalFileLexicalIndexStore lexicalStore = new LocalFileLexicalIndexStore(lexDir);
        LocalFileDocumentChunkStore chunkStore = new LocalFileDocumentChunkStore(chunkDir);

        IEmbeddingService fakeEmbedding = new FakeDeterministicEmbeddingService(4);

        // 1. ParentChild(MarkdownStructure + Recursive) through full IngestionPipeline
        String markdown = "# Architecture Guide\n\n"
                + "## Storage Layer\n\n"
                + "The local file vector store writes compact binary vectors with atomic move replacement. "
                + "It rejects dimension conflicts immediately.\n\n"
                + "## Pricing Table\n\n"
                + "| Tier | Limit | Price |\n"
                + "| --- | --- | --- |\n"
                + "| Free | 100 | $0 |\n"
                + "| Pro | 10000 | $29 |\n"
                + "| Enterprise | Unlimited | $199 |\n";

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(fakeEmbedding)
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .defaultEmbeddingModel("fake-embed-v1")
                .defaultChunker(new ParentChildChunker(
                        new MarkdownStructureChunker(400, 40),
                        new RecursiveTextChunker(110, 20)))
                .build();

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("studio-kb")
                .document(RagDocument.builder()
                        .documentId("doc-arch")
                        .title("Architecture Guide")
                        .sourceName("arch.md")
                        .build())
                .source(IngestionSource.text(markdown))
                .build());

        Assert.assertTrue(result.getParentChunkCount() >= 2);
        Assert.assertTrue(result.getUpsertedCount() >= 2);

        // Reopen chunk store across restart
        LocalFileDocumentChunkStore reopenedChunkStore = new LocalFileDocumentChunkStore(chunkDir);
        List<LocalFileDocumentChunkStore.DocumentSummary> docs = reopenedChunkStore.listDocuments("studio-kb");
        Assert.assertEquals(1, docs.size());
        Assert.assertEquals("doc-arch", docs.get(0).getDocumentId());
        Assert.assertEquals("Architecture Guide", docs.get(0).getTitle());

        LocalFileDocumentChunkStore.StoredDocument stored = reopenedChunkStore.getDocument("studio-kb", "doc-arch");
        Assert.assertNotNull(stored);
        String sourceText = stored.getNormalizedContent();
        Assert.assertNotNull(sourceText);

        Map<String, RagChunk> parentsById = new LinkedHashMap<String, RagChunk>();
        for (RagChunk chunk : stored.getChunks()) {
            Assert.assertNotNull("charStart must be set", chunk.getCharStart());
            Assert.assertNotNull("charEnd must be set", chunk.getCharEnd());
            Assert.assertEquals(chunk.getCharStart(), chunk.getMetadata().get(RagMetadataKeys.START_OFFSET));
            Assert.assertEquals(chunk.getCharEnd(), chunk.getMetadata().get(RagMetadataKeys.END_OFFSET));
            int s = chunk.getCharStart().intValue();
            int e = chunk.getCharEnd().intValue();
            Assert.assertTrue("Valid offset range [" + s + "," + e + "]", s >= 0 && e > s && e <= sourceText.length());
            if (chunk.getChunkRole() == ChunkRole.PARENT) {
                parentsById.put(chunk.getChunkId(), chunk);
            }
        }
        for (RagChunk chunk : stored.getChunks()) {
            if (chunk.getChunkRole() == ChunkRole.CHILD) {
                RagChunk parent = parentsById.get(chunk.getParentChunkId());
                Assert.assertNotNull(parent);
                Assert.assertTrue("Child start >= parent start",
                        chunk.getCharStart().intValue() >= parent.getCharStart().intValue());
                Assert.assertTrue("Child end <= parent end",
                        chunk.getCharEnd().intValue() <= parent.getCharEnd().intValue());
                String slice = sourceText.substring(chunk.getCharStart().intValue(), chunk.getCharEnd().intValue());
                Assert.assertEquals(chunk.getContent(), slice);
            }
        }

        // 2. TableAwareChunker split table + RecursiveTextChunker standalone offset alignment
        StringBuilder tableDoc = new StringBuilder("Intro paragraph before table.\n\n| ColA | ColB |\n| --- | --- |\n");
        for (int i = 1; i <= 6; i++) {
            tableDoc.append("| Row").append(i).append(" | Val").append(i).append(" |\n");
        }
        String tableText = tableDoc.toString();
        List<RagChunk> tableChunks = new TableAwareChunker(90, 2, new RecursiveTextChunker(200, 0))
                .chunk(RagDocument.builder().documentId("doc-table").build(), tableText);
        ChunkOffsetLocator.locateAll(tableChunks, tableText);
        Assert.assertTrue(tableChunks.size() >= 3);
        for (RagChunk tc : tableChunks) {
            Assert.assertNotNull(tc.getMetadata().get(RagMetadataKeys.START_OFFSET));
            Assert.assertNotNull(tc.getMetadata().get(RagMetadataKeys.END_OFFSET));
            int s = tc.getCharStart().intValue();
            int e = tc.getCharEnd().intValue();
            Assert.assertTrue(s >= 0 && e > s && e <= tableText.length());
            if (tc.getChunkRole() == ChunkRole.TABLE) {
                String slice = tableText.substring(s, e);
                Assert.assertTrue("Table slice must contain pipe rows", slice.contains("|"));
            }
        }

        // 3. Direct getById / getByIds / listByDocumentAndSection / deleteByDocument
        RagChunk firstChunk = stored.getChunks().get(0);
        Assert.assertEquals(firstChunk.getContent(), reopenedChunkStore.getById("studio-kb", firstChunk.getChunkId()).getContent());
        Assert.assertEquals(1, reopenedChunkStore.getByIds("studio-kb", Arrays.asList(firstChunk.getChunkId(), "missing")).size());
        Assert.assertFalse(reopenedChunkStore.listByDocumentAndSection("studio-kb", "doc-arch", "Storage Layer").isEmpty());
        Assert.assertTrue(reopenedChunkStore.deleteByDocument("studio-kb", "doc-arch"));
        Assert.assertTrue(reopenedChunkStore.listDocuments("studio-kb").isEmpty());
    }

    @Test
    public void allStoresShouldRejectPathTraversalIdentifiers() throws Exception {
        Path root = temporaryFolder.newFolder("traversal-guard").toPath();
        LocalFileVectorStore vec = new LocalFileVectorStore(root.resolve("vec"));
        LocalFileLexicalIndexStore lex = new LocalFileLexicalIndexStore(root.resolve("lex"));
        LocalFileDocumentChunkStore chunks = new LocalFileDocumentChunkStore(root.resolve("chunks"));

        List<String> maliciousDataset = Arrays.asList("../escape", "..\\escape", "a/b", "a\\b", "..", ".");
        for (String bad : maliciousDataset) {
            assertThrowsIllegalArg("vector dataset " + bad, new ThrowingRunnable() {
                @Override
                public void run() throws Exception {
                    vec.upsert(VectorUpsertRequest.builder()
                            .dataset(bad)
                            .records(Collections.singletonList(VectorRecord.builder()
                                    .id("id1").vector(Arrays.asList(1f, 0f)).content("x").build()))
                            .build());
                }
            });
            assertThrowsIllegalArg("lexical dataset " + bad, new ThrowingRunnable() {
                @Override
                public void run() throws Exception {
                    lex.upsert(bad, Collections.singletonList(RagChunk.builder()
                            .chunkId("c1").documentId("doc1").content("hello").build()));
                }
            });
            assertThrowsIllegalArg("chunk dataset " + bad, new ThrowingRunnable() {
                @Override
                public void run() throws Exception {
                    chunks.listDocuments(bad);
                }
            });
        }

        List<String> maliciousDocIds = Arrays.asList(
                "../escape", "..\\escape", "a\\b", "/leading/doc.md", "trailing/",
                "a//b", "a/./b", "a/../b", "C:/Windows/System32", "doc\0nul", "..", ".");
        for (String bad : maliciousDocIds) {
            assertThrowsIllegalArg("lexical documentId " + bad, new ThrowingRunnable() {
                @Override
                public void run() throws Exception {
                    lex.deleteByDocument("safe-ds", bad);
                }
            });
            assertThrowsIllegalArg("chunk documentId " + bad, new ThrowingRunnable() {
                @Override
                public void run() throws Exception {
                    chunks.getDocument("safe-ds", bad);
                }
            });
        }

        // Hierarchical relative documentIds with '/' are safely accepted across lexical and chunk stores
        String hierarchicalDocId = "docs/guide/intro.md";
        Assert.assertEquals(1, lex.upsert("safe-ds", Collections.singletonList(RagChunk.builder()
                .chunkId("hier-1").documentId(hierarchicalDocId).content("Hierarchical guide intro").build())));
        Assert.assertEquals(1, lex.search(RagQuery.builder().dataset("safe-ds").query("Hierarchical").build()).size());
        Assert.assertTrue(lex.deleteByDocument("safe-ds", hierarchicalDocId));

        chunks.save("safe-ds", Collections.singletonList(RagChunk.builder()
                .chunkId("hier-p1").documentId(hierarchicalDocId).content("Hierarchical parent content").build()));
        Assert.assertEquals(1, chunks.listByDocument("safe-ds", hierarchicalDocId).size());
        Assert.assertTrue(chunks.deleteByDocument("safe-ds", hierarchicalDocId));

        Assert.assertFalse("Escape file must never exist", Files.exists(root.resolve("escape")));
    }

    @Test
    public void shadowAtomicSwapShouldPreserveLiveDataOnFailureAndCommitCleanlyOnSuccess() throws Exception {
        Path vecRoot = temporaryFolder.newFolder("shadow-vec").toPath();
        Path lexRoot = temporaryFolder.newFolder("shadow-lex").toPath();
        Path chunkRoot = temporaryFolder.newFolder("shadow-chunk").toPath();

        LocalFileVectorStore vec = new LocalFileVectorStore(vecRoot);
        LocalFileLexicalIndexStore lex = new LocalFileLexicalIndexStore(lexRoot);
        LocalFileDocumentChunkStore chunks = new LocalFileDocumentChunkStore(chunkRoot);

        // Seed v1 live data
        vec.upsert(VectorUpsertRequest.builder()
                .dataset("kb")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("v1").vector(Arrays.asList(1f, 0f, 0f)).content("v1-live").build()))
                .build());
        lex.upsert("kb", Collections.singletonList(RagChunk.builder()
                .chunkId("l1").documentId("doc-v1").content("v1 original lexical record").build()));
        chunks.saveDocument("kb",
                RagDocument.builder().documentId("doc-v1").title("V1").build(),
                "v1 normalized text",
                Collections.singletonList(RagChunk.builder()
                        .chunkId("l1").documentId("doc-v1").content("v1 normalized text").chunkIndex(0).build()));

        // Negative control #4a: shadow build throws mid-way -> live v1 stays 100% intact
        try {
            vec.rebuildDatasetAtomically("kb", new LocalFileVectorStore.ShadowDatasetWriter() {
                @Override
                public void populate(LocalFileVectorStore shadowStore, String dataset) throws Exception {
                    shadowStore.upsert(VectorUpsertRequest.builder()
                            .dataset(dataset)
                            .records(Collections.singletonList(VectorRecord.builder()
                                    .id("v2-partial").vector(Arrays.asList(1f, 0f, 0f, 0f)).content("partial").build()))
                            .build());
                    throw new IllegalStateException("Simulated embedding failure mid-reindex");
                }
            });
            Assert.fail("Expected simulated failure");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("Simulated"));
        }
        Assert.assertEquals(Integer.valueOf(3), new LocalFileVectorStore(vecRoot).getDimension("kb"));
        Assert.assertEquals(1, new LocalFileVectorStore(vecRoot).size("kb"));
        Assert.assertTrue(new LocalFileVectorStore(vecRoot).exists(VectorExistsRequest.builder()
                .dataset("kb").ids(Collections.singletonList("v1")).build()));

        try {
            lex.rebuildDatasetAtomically("kb", new LocalFileLexicalIndexStore.ShadowDatasetWriter() {
                @Override
                public void populate(LocalFileLexicalIndexStore shadowStore, String dataset) throws Exception {
                    shadowStore.upsert(dataset, Collections.singletonList(RagChunk.builder()
                            .chunkId("l2-partial").documentId("doc-v2").content("partial").build()));
                    throw new IllegalStateException("Simulated lexical failure");
                }
            });
            Assert.fail("Expected simulated failure");
        } catch (IllegalStateException expected) {
            // expected
        }
        Assert.assertEquals("l1", new LocalFileLexicalIndexStore(lexRoot)
                .search(RagQuery.builder().dataset("kb").query("original lexical").build()).get(0).getId());

        try {
            chunks.rebuildDatasetAtomically("kb", new LocalFileDocumentChunkStore.ShadowDatasetWriter() {
                @Override
                public void populate(LocalFileDocumentChunkStore shadowStore, String dataset) throws Exception {
                    shadowStore.saveDocument(dataset,
                            RagDocument.builder().documentId("doc-v2").title("V2").build(),
                            "partial v2",
                            Collections.singletonList(RagChunk.builder()
                                    .chunkId("c2").documentId("doc-v2").content("partial v2").chunkIndex(0).build()));
                    throw new IllegalStateException("Simulated chunk failure");
                }
            });
            Assert.fail("Expected simulated failure");
        } catch (IllegalStateException expected) {
            // expected
        }
        Assert.assertNotNull(new LocalFileDocumentChunkStore(chunkRoot).getDocument("kb", "doc-v1"));
        Assert.assertNull(new LocalFileDocumentChunkStore(chunkRoot).getDocument("kb", "doc-v2"));

        // Negative control #4b: corrupted shadow directory rejected without corrupting live vector store
        Path corruptedShadow = temporaryFolder.newFolder("corrupted-shadow").toPath();
        Path badBin = corruptedShadow.resolve("datasets").resolve(
                io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport.toDatasetKey("kb")).resolve("vectors.bin");
        Files.createDirectories(badBin.getParent());
        Files.write(badBin, "NOT_A_VALID_VECTOR_FILE".getBytes(StandardCharsets.UTF_8));
        try {
            vec.replaceDatasetFrom("kb", corruptedShadow);
            Assert.fail("Expected IOException for corrupted shadow file");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("Invalid vector store"));
        }
        Assert.assertEquals(Integer.valueOf(3), vec.getDimension("kb"));

        // Positive atomic swap: switch live vector store from 3D -> 4D cleanly, lexical & chunks v1 -> v2
        vec.rebuildDatasetAtomically("kb", new LocalFileVectorStore.ShadowDatasetWriter() {
            @Override
            public void populate(LocalFileVectorStore shadowStore, String dataset) throws Exception {
                shadowStore.upsert(VectorUpsertRequest.builder()
                        .dataset(dataset)
                        .records(Collections.singletonList(VectorRecord.builder()
                                .id("v2").vector(Arrays.asList(0f, 1f, 0f, 0f)).content("v2-live-4d").build()))
                        .build());
            }
        });
        lex.rebuildDatasetAtomically("kb", new LocalFileLexicalIndexStore.ShadowDatasetWriter() {
            @Override
            public void populate(LocalFileLexicalIndexStore shadowStore, String dataset) throws Exception {
                shadowStore.upsert(dataset, Collections.singletonList(RagChunk.builder()
                        .chunkId("l2").documentId("doc-v2").content("v2 fresh rebuilt lexical index").build()));
            }
        });
        chunks.rebuildDatasetAtomically("kb", new LocalFileDocumentChunkStore.ShadowDatasetWriter() {
            @Override
            public void populate(LocalFileDocumentChunkStore shadowStore, String dataset) throws Exception {
                shadowStore.saveDocument(dataset,
                        RagDocument.builder().documentId("doc-v2").title("V2 Rebuilt").build(),
                        "v2 fresh normalized text",
                        Collections.singletonList(RagChunk.builder()
                                .chunkId("l2").documentId("doc-v2").content("v2 fresh normalized text").chunkIndex(0).build()));
            }
        });

        LocalFileVectorStore reopenedVec = new LocalFileVectorStore(vecRoot);
        Assert.assertEquals(Integer.valueOf(4), reopenedVec.getDimension("kb"));
        Assert.assertEquals(1, reopenedVec.size("kb"));
        Assert.assertTrue(reopenedVec.exists(VectorExistsRequest.builder()
                .dataset("kb").ids(Collections.singletonList("v2")).build()));
        Assert.assertFalse(reopenedVec.exists(VectorExistsRequest.builder()
                .dataset("kb").ids(Collections.singletonList("v1")).build()));

        LocalFileLexicalIndexStore reopenedLex = new LocalFileLexicalIndexStore(lexRoot);
        Assert.assertEquals(1, reopenedLex.size("kb"));
        Assert.assertEquals("l2", reopenedLex.search(RagQuery.builder().dataset("kb").query("rebuilt lexical").build()).get(0).getId());

        LocalFileDocumentChunkStore reopenedChunks = new LocalFileDocumentChunkStore(chunkRoot);
        Assert.assertNull(reopenedChunks.getDocument("kb", "doc-v1"));
        Assert.assertEquals("V2 Rebuilt", reopenedChunks.getDocument("kb", "doc-v2").getTitle());
    }

    @Test
    public void concurrentReadsAndWritesShouldRemainConsistent() throws Exception {
        Path root = temporaryFolder.newFolder("concurrent-vec").toPath();
        final LocalFileVectorStore store = new LocalFileVectorStore(root);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Void>> futures = new ArrayList<Future<Void>>();
            for (int t = 0; t < 4; t++) {
                final int worker = t;
                futures.add(pool.submit(new Callable<Void>() {
                    @Override
                    public Void call() throws Exception {
                        for (int i = 0; i < 10; i++) {
                            store.upsert(VectorUpsertRequest.builder()
                                    .dataset("concurrent-ds")
                                    .records(Collections.singletonList(VectorRecord.builder()
                                            .id("w" + worker + "-" + i)
                                            .vector(Arrays.asList((float) (worker + 1), (float) (i + 1), 1.0f))
                                            .content("worker " + worker + " item " + i)
                                            .build()))
                                    .build());
                            store.search(VectorSearchRequest.builder()
                                    .dataset("concurrent-ds")
                                    .vector(Arrays.asList(1.0f, 1.0f, 1.0f))
                                    .topK(3)
                                    .build());
                        }
                        return null;
                    }
                }));
            }
            for (Future<Void> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        Assert.assertEquals(40, new LocalFileVectorStore(root).size("concurrent-ds"));
    }

    @Test
    public void localFileStoresShouldFailClosedOnNullValueAndBlankKeyFilterMaps() throws Exception {
        Path vecRoot = temporaryFolder.newFolder("f01-vec").toPath();
        Path lexRoot = temporaryFolder.newFolder("f01-lex").toPath();
        LocalFileVectorStore vec = new LocalFileVectorStore(vecRoot);
        LocalFileLexicalIndexStore lex = new LocalFileLexicalIndexStore(lexRoot);

        vec.upsert(VectorUpsertRequest.builder()
                .dataset("kb-f01")
                .records(Arrays.asList(
                        VectorRecord.builder().id("v1").vector(Arrays.asList(1f, 0f)).content("acme one")
                                .metadata(mapOf("tenant", "acme", "documentId", "doc-1")).build(),
                        VectorRecord.builder().id("v2").vector(Arrays.asList(1f, 0f)).content("acme two")
                                .metadata(mapOf("tenant", "acme", "documentId", "doc-2")).build(),
                        VectorRecord.builder().id("v3").vector(Arrays.asList(1f, 0f)).content("beta one")
                                .metadata(mapOf("tenant", "beta", "documentId", "doc-3")).build()
                ))
                .build());

        lex.upsert("kb-f01", Arrays.asList(
                RagChunk.builder().chunkId("l1").documentId("doc-1").content("shared keyword alpha")
                        .metadata(mapOf("tenant", "acme", "documentId", "doc-1")).build(),
                RagChunk.builder().chunkId("l2").documentId("doc-2").content("shared keyword beta")
                        .metadata(mapOf("tenant", "acme", "documentId", "doc-2")).build(),
                RagChunk.builder().chunkId("l3").documentId("doc-3").content("shared keyword gamma")
                        .metadata(mapOf("tenant", "beta", "documentId", "doc-3")).build()
        ));

        Map<String, Object> nullOnlyMap = Collections.<String, Object>singletonMap("tenant", null);
        Map<String, Object> blankKeyMap = Collections.<String, Object>singletonMap("   ", "acme");
        Map<String, Object> nullKeyMap = Collections.<String, Object>singletonMap(null, "acme");
        Map<String, Object> mixedNullMap = new LinkedHashMap<String, Object>();
        mixedNullMap.put("tenant", "acme");
        mixedNullMap.put("documentId", null);
        Map<String, Object> mixedBlankKeyMap = new LinkedHashMap<String, Object>();
        mixedBlankKeyMap.put("tenant", "acme");
        mixedBlankKeyMap.put("  ", "ignored");

        List<Map<String, Object>> unsafeMaps = Arrays.asList(
                nullOnlyMap, blankKeyMap, nullKeyMap, mixedNullMap, mixedBlankKeyMap);

        for (Map<String, Object> unsafe : unsafeMaps) {
            Assert.assertFalse("Vector delete must fail-closed for filter map " + unsafe,
                    vec.delete(VectorDeleteRequest.builder().dataset("kb-f01").filter(unsafe).build()));
            Assert.assertEquals(3, vec.size("kb-f01"));
            Assert.assertFalse("Vector exists must fail-closed for filter map " + unsafe,
                    vec.exists(VectorExistsRequest.builder().dataset("kb-f01").filter(unsafe).build()));
            Assert.assertTrue("Vector search must fail-closed for filter map " + unsafe,
                    vec.search(VectorSearchRequest.builder()
                            .dataset("kb-f01").vector(Arrays.asList(1f, 0f)).filter(unsafe).topK(10).build()).isEmpty());

            Assert.assertFalse("Lexical deleteByFilter must fail-closed for filter map " + unsafe,
                    lex.deleteByFilter("kb-f01", null, unsafe));
            Assert.assertEquals(3, lex.size("kb-f01"));
            Assert.assertTrue("Lexical search must fail-closed for filter map " + unsafe,
                    lex.search(RagQuery.builder()
                            .dataset("kb-f01").query("shared keyword").filter(unsafe).topK(10).build()).isEmpty());
        }

        // Combined FilterExpression + null-valued / blank-key exactFilters map must also fail-closed
        FilterExpression acmeExpr = FilterExpression.eq("tenant", "acme");
        Assert.assertFalse(vec.delete(VectorDeleteRequest.builder()
                .dataset("kb-f01").filterExpression(acmeExpr).filter(Collections.<String, Object>singletonMap("documentId", null)).build()));
        Assert.assertEquals(3, vec.size("kb-f01"));
        Assert.assertTrue(vec.search(VectorSearchRequest.builder()
                .dataset("kb-f01").vector(Arrays.asList(1f, 0f)).filterExpression(acmeExpr).filter(blankKeyMap).topK(10).build()).isEmpty());

        Assert.assertFalse(lex.deleteByFilter("kb-f01", acmeExpr, Collections.<String, Object>singletonMap("documentId", null)));
        Assert.assertEquals(3, lex.size("kb-f01"));
        Assert.assertTrue(lex.search(RagQuery.builder()
                .dataset("kb-f01").query("shared keyword").filterExpression(acmeExpr).filter(blankKeyMap).topK(10).build()).isEmpty());

        // Delete with explicit IDs + null-valued filter map deletes ONLY the explicit ID, never broadening
        Assert.assertTrue(vec.delete(VectorDeleteRequest.builder()
                .dataset("kb-f01").ids(Collections.singletonList("v1")).filter(nullOnlyMap).build()));
        Assert.assertEquals(2, new LocalFileVectorStore(vecRoot).size("kb-f01"));
        Assert.assertFalse(new LocalFileVectorStore(vecRoot).exists(VectorExistsRequest.builder()
                .dataset("kb-f01").ids(Collections.singletonList("v1")).build()));
        Assert.assertTrue(new LocalFileVectorStore(vecRoot).exists(VectorExistsRequest.builder()
                .dataset("kb-f01").ids(Collections.singletonList("v2")).build()));
    }

    @Test
    public void localFileDocumentChunkStoreShouldPreserveChunksOnDedupReingestAndClearStaleFieldsOnFullReplace() throws Exception {
        Path vecDir = temporaryFolder.newFolder("f02-vec").toPath();
        Path lexDir = temporaryFolder.newFolder("f02-lex").toPath();
        Path chunkDir = temporaryFolder.newFolder("f02-chunk").toPath();

        LocalFileVectorStore vectorStore = new LocalFileVectorStore(vecDir);
        LocalFileLexicalIndexStore lexicalStore = new LocalFileLexicalIndexStore(lexDir);
        LocalFileDocumentChunkStore chunkStore = new LocalFileDocumentChunkStore(chunkDir);
        IEmbeddingService fakeEmbedding = new FakeDeterministicEmbeddingService(4);

        // (a1) Flat chunker idempotent re-ingest with skipExistingContentHash=true & replaceExisting=false
        IngestionPipeline flatPipeline = IngestionPipeline.builder()
                .embeddingService(fakeEmbedding)
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .defaultEmbeddingModel("fake-embed-v1")
                .defaultChunker(new RecursiveTextChunker(80, 0))
                .build();

        String flatText = "Paragraph one explains local file persistence and atomic writes.\n\n"
                + "Paragraph two describes content hash deduplication during incremental sync.";
        RagDocument v1Doc = RagDocument.builder()
                .documentId("doc-flat")
                .title("V1 Title")
                .sourceName("v1.md")
                .sourcePath("/old/v1.md")
                .sourceUri("file:///old/v1.md")
                .metadata(mapOf("author", "alice", "legacyTag", "v1-only"))
                .build();

        IngestionResult firstFlat = flatPipeline.ingest(IngestionRequest.builder()
                .dataset("kb-f02")
                .document(v1Doc)
                .source(IngestionSource.text(flatText))
                .skipExistingContentHash(Boolean.TRUE)
                .replaceExisting(Boolean.FALSE)
                .build());
        Assert.assertTrue(firstFlat.getUpsertedCount() >= 2);
        int expectedFlatChunks = chunkStore.listByDocument("kb-f02", "doc-flat").size();
        Assert.assertEquals(firstFlat.getUpsertedCount(), expectedFlatChunks);

        // Re-ingest identical document: all chunks skipped by contentHash, toSave is empty -> stored chunks MUST remain intact
        IngestionResult secondFlat = flatPipeline.ingest(IngestionRequest.builder()
                .dataset("kb-f02")
                .document(v1Doc)
                .source(IngestionSource.text(flatText))
                .skipExistingContentHash(Boolean.TRUE)
                .replaceExisting(Boolean.FALSE)
                .build());
        Assert.assertEquals(0, secondFlat.getUpsertedCount());
        Assert.assertEquals(expectedFlatChunks, secondFlat.getSkippedCount());

        LocalFileDocumentChunkStore reopenedAfterFlat = new LocalFileDocumentChunkStore(chunkDir);
        LocalFileDocumentChunkStore.StoredDocument flatStored = reopenedAfterFlat.getDocument("kb-f02", "doc-flat");
        Assert.assertNotNull(flatStored);
        Assert.assertEquals("Dedup re-ingest must preserve all stored chunks",
                expectedFlatChunks, flatStored.getChunks().size());
        Assert.assertNotNull(reopenedAfterFlat.getById("kb-f02", flatStored.getChunks().get(0).getChunkId()));

        // (a2) ParentChild chunker idempotent re-ingest: toSave has only parents while children are skipped -> children MUST survive
        IngestionPipeline parentChildPipeline = IngestionPipeline.builder()
                .embeddingService(fakeEmbedding)
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .defaultEmbeddingModel("fake-embed-v1")
                .defaultChunker(new ParentChildChunker(
                        new MarkdownStructureChunker(300, 0),
                        new RecursiveTextChunker(80, 0)))
                .build();

        String pcText = "# Section One\n\nFirst child paragraph about vector persistence and locking.\n\n"
                + "Second child paragraph about lexical BM25 fallback without embeddings.";
        RagDocument pcDoc = RagDocument.builder().documentId("doc-pc").title("PC Doc").sourceName("pc.md").build();
        IngestionResult firstPc = parentChildPipeline.ingest(IngestionRequest.builder()
                .dataset("kb-f02")
                .document(pcDoc)
                .source(IngestionSource.text(pcText))
                .skipExistingContentHash(Boolean.TRUE)
                .replaceExisting(Boolean.FALSE)
                .build());
        int initialPcCount = chunkStore.listByDocument("kb-f02", "doc-pc").size();
        Assert.assertTrue(firstPc.getParentChunkCount() >= 1);
        Assert.assertTrue(initialPcCount > firstPc.getParentChunkCount());

        IngestionResult secondPc = parentChildPipeline.ingest(IngestionRequest.builder()
                .dataset("kb-f02")
                .document(pcDoc)
                .source(IngestionSource.text(pcText))
                .skipExistingContentHash(Boolean.TRUE)
                .replaceExisting(Boolean.FALSE)
                .build());
        Assert.assertEquals(0, secondPc.getUpsertedCount());
        Assert.assertEquals(firstPc.getUpsertedCount(), secondPc.getSkippedCount());
        List<RagChunk> afterPc = new LocalFileDocumentChunkStore(chunkDir).listByDocument("kb-f02", "doc-pc");
        Assert.assertEquals("ParentChild dedup re-ingest must preserve all parent and child chunks",
                initialPcCount, afterPc.size());

        // (b) Full replacement (replaceExisting=true) must clear removed optional fields & stale metadata
        RagDocument v2Doc = RagDocument.builder()
                .documentId("doc-flat")
                .metadata(mapOf("author", "bob"))
                .build();
        flatPipeline.ingest(IngestionRequest.builder()
                .dataset("kb-f02")
                .document(v2Doc)
                .source(IngestionSource.text("Brand new v2 replacement body."))
                .replaceExisting(Boolean.TRUE)
                .build());

        LocalFileDocumentChunkStore.StoredDocument replaced =
                new LocalFileDocumentChunkStore(chunkDir).getDocument("kb-f02", "doc-flat");
        Assert.assertNotNull(replaced);
        Assert.assertNull("Removed title must not leak from v1", replaced.getTitle());
        Assert.assertNull("Removed sourceName must not leak from v1", replaced.getSourceName());
        Assert.assertNull("Removed sourcePath must not leak from v1", replaced.getSourcePath());
        Assert.assertNull("Removed sourceUri must not leak from v1", replaced.getSourceUri());
        Assert.assertEquals("bob", replaced.getMetadata().get("author"));
        Assert.assertFalse("Removed metadata key must not leak from v1", replaced.getMetadata().containsKey("legacyTag"));
        Assert.assertEquals("Brand new v2 replacement body.", replaced.getNormalizedContent());
        Assert.assertEquals(1, replaced.getChunks().size());

        // Direct saveDocument replacement with null metadata must clear metadata cleanly
        chunkStore.saveDocument("kb-f02",
                RagDocument.builder().documentId("doc-flat").build(),
                "Minimal v3 text",
                Collections.singletonList(RagChunk.builder()
                        .chunkId("doc-flat#v3").documentId("doc-flat").content("Minimal v3 text").chunkIndex(0).build()));
        LocalFileDocumentChunkStore.StoredDocument v3 =
                new LocalFileDocumentChunkStore(chunkDir).getDocument("kb-f02", "doc-flat");
        Assert.assertNull(v3.getTitle());
        Assert.assertNull(v3.getSourceName());
        Assert.assertNull(v3.getSourcePath());
        Assert.assertNull(v3.getSourceUri());
        Assert.assertNull(v3.getMetadata());
        Assert.assertEquals(1, v3.getChunks().size());
        Assert.assertEquals("doc-flat#v3", v3.getChunks().get(0).getChunkId());
    }

    @Test
    public void localFileVectorStoreShouldWrapCorruptedMetadataJsonAsIoException() throws Exception {
        Path root = temporaryFolder.newFolder("n02-live").toPath();
        LocalFileVectorStore live = new LocalFileVectorStore(root);
        live.upsert(VectorUpsertRequest.builder()
                .dataset("kb-n02")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("v1").vector(Arrays.asList(1f, 0f)).content("live").build()))
                .build());

        Path badShadow = temporaryFolder.newFolder("n02-shadow").toPath();
        Path bin = badShadow.resolve("datasets")
                .resolve(io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport.toDatasetKey("kb-n02"))
                .resolve("vectors.bin");
        Files.createDirectories(bin.getParent());
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(bin))) {
            out.writeInt(0x41493456); // MAGIC "AI4V"
            out.writeInt(1); // FORMAT_VERSION
            byte[] ds = "kb-n02".getBytes(StandardCharsets.UTF_8);
            out.writeInt(ds.length);
            out.write(ds);
            out.writeInt(2); // dimension
            out.writeInt(1); // record count
            byte[] id = "bad-rec".getBytes(StandardCharsets.UTF_8);
            out.writeInt(id.length);
            out.write(id);
            out.writeFloat(1.0f);
            out.writeFloat(0.0f);
            out.writeInt(-1); // null content
            byte[] badJson = "{corrupted-json".getBytes(StandardCharsets.UTF_8);
            out.writeInt(badJson.length);
            out.write(badJson);
        }

        try {
            live.replaceDatasetFrom("kb-n02", badShadow);
            Assert.fail("Expected IOException for corrupted vector metadata JSON");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage().contains("Corrupted vector metadata JSON"));
        }
        Assert.assertEquals(1, live.size("kb-n02"));
        Assert.assertTrue(live.exists(VectorExistsRequest.builder()
                .dataset("kb-n02").ids(Collections.singletonList("v1")).build()));
    }

    @Test
    public void localFileMediaAssetStoreShouldPersistAtomicallyAndReplaceDatasetFromShadow() throws Exception {
        Path liveRoot = temporaryFolder.newFolder("media-live").toPath();
        Path shadowRoot = temporaryFolder.newFolder("media-shadow").toPath();
        io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore liveStore =
                new io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore(liveRoot);
        io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore shadowStore =
                new io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore(shadowRoot);

        // Seed live store with ds-a (old + shared id) and ds-other (must stay untouched)
        liveStore.save(io.github.lnyocly.ai4j.rag.ingestion.MediaAsset.builder()
                .assetId("a-stale").dataset("ds-a").documentId("doc-1").mimeType("image/png")
                .bytes("stale-bytes".getBytes(StandardCharsets.UTF_8)).build());
        liveStore.save(io.github.lnyocly.ai4j.rag.ingestion.MediaAsset.builder()
                .assetId("a-kept").dataset("ds-a").documentId("doc-1").mimeType("image/png")
                .bytes("v1-bytes".getBytes(StandardCharsets.UTF_8)).build());
        liveStore.save(io.github.lnyocly.ai4j.rag.ingestion.MediaAsset.builder()
                .assetId("other-1").dataset("ds-other").documentId("doc-1").mimeType("image/png")
                .bytes("other-bytes".getBytes(StandardCharsets.UTF_8)).build());

        // Populate shadow store under source dataset name "shadow-ds"
        shadowStore.save(io.github.lnyocly.ai4j.rag.ingestion.MediaAsset.builder()
                .assetId("a-kept").dataset("shadow-ds").documentId("doc-1").mimeType("image/png")
                .bytes("v2-bytes".getBytes(StandardCharsets.UTF_8)).build());
        shadowStore.save(io.github.lnyocly.ai4j.rag.ingestion.MediaAsset.builder()
                .assetId("a-new").dataset("shadow-ds").documentId("doc-2").mimeType("image/jpeg")
                .bytes("new-bytes".getBytes(StandardCharsets.UTF_8)).build());
        shadowStore.save(io.github.lnyocly.ai4j.rag.ingestion.MediaAsset.builder()
                .assetId("shadow-unrelated").dataset("ds-ignored").documentId("doc-9").mimeType("image/png")
                .bytes("ignored".getBytes(StandardCharsets.UTF_8)).build());

        liveStore.replaceDatasetFrom("ds-a", shadowStore, "shadow-ds");

        Assert.assertNull("Stale asset from ds-a must be removed", liveStore.load("a-stale"));
        Assert.assertNull("Unrelated dataset asset from shadow must not be copied", liveStore.load("shadow-unrelated"));
        io.github.lnyocly.ai4j.rag.ingestion.MediaAsset kept = liveStore.load("a-kept");
        Assert.assertNotNull(kept);
        Assert.assertEquals("ds-a", kept.getDataset());
        Assert.assertEquals("v2-bytes", new String(kept.getBytes(), StandardCharsets.UTF_8));
        io.github.lnyocly.ai4j.rag.ingestion.MediaAsset added = liveStore.load("a-new");
        Assert.assertNotNull(added);
        Assert.assertEquals("ds-a", added.getDataset());
        Assert.assertEquals("new-bytes", new String(added.getBytes(), StandardCharsets.UTF_8));
        Assert.assertNotNull("Other dataset asset must remain untouched", liveStore.load("other-1"));

        // Replacing from a non-existent shadow dir (e.g. text-only shadow rebuild with 0 images) must prune ds-a cleanly
        Path emptyShadowRoot = temporaryFolder.getRoot().toPath().resolve("non-existent-media-shadow");
        io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore emptyShadow =
                new io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore(emptyShadowRoot);
        liveStore.replaceDatasetFrom("ds-a", emptyShadow, "ds-a");
        Assert.assertNull(liveStore.load("a-kept"));
        Assert.assertNull(liveStore.load("a-new"));
        Assert.assertNotNull("Other dataset must still remain untouched", liveStore.load("other-1"));
    }

    private static void assertThrowsIllegalArg(String label, ThrowingRunnable action) throws Exception {
        try {
            action.run();
            Assert.fail("Expected IllegalArgumentException for " + label);
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static final class FakeDeterministicEmbeddingService implements IEmbeddingService {
        private final int dimensions;

        private FakeDeterministicEmbeddingService(int dimensions) {
            this.dimensions = dimensions;
        }

        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
            return embedding(embeddingReq);
        }

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            Object input = embeddingReq.getInput();
            List<String> texts = new ArrayList<String>();
            if (input instanceof List) {
                for (Object item : (List<?>) input) {
                    texts.add(String.valueOf(item));
                }
            } else if (input != null) {
                texts.add(String.valueOf(input));
            }
            List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                List<Float> vec = new ArrayList<Float>(dimensions);
                int hash = texts.get(i).hashCode();
                for (int d = 0; d < dimensions; d++) {
                    vec.add(Float.valueOf(((hash >> (d * 4)) & 0xF) + 1.0f));
                }
                EmbeddingObject obj = new EmbeddingObject();
                obj.setIndex(Integer.valueOf(i));
                obj.setEmbedding(vec);
                data.add(obj);
            }
            EmbeddingResponse resp = new EmbeddingResponse();
            resp.setData(data);
            return resp;
        }
    }
}
