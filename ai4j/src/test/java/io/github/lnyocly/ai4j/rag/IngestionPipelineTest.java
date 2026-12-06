package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.DocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.MetadataEnricher;
import io.github.lnyocly.ai4j.rag.ingestion.OcrNoiseCleaningDocumentProcessor;
import io.github.lnyocly.ai4j.rag.ingestion.OcrTextExtractingDocumentProcessor;
import io.github.lnyocly.ai4j.rag.ingestion.OcrTextExtractor;
import io.github.lnyocly.ai4j.rag.ingestion.RecursiveTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TextDocumentLoader;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class IngestionPipelineTest {

    @Test
    public void shouldIngestInlineTextWithMetadataAndEmbeddings() throws Exception {
        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(new FakeEmbeddingService(), vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_docs")
                .embeddingModel("text-embedding-3-small")
                .document(RagDocument.builder()
                        .sourceName("员工手册")
                        .sourcePath("/docs/handbook.md")
                        .tenant("acme")
                        .biz("hr")
                        .version("2026.03")
                        .build())
                .source(IngestionSource.builder()
                        .content("第一章 假期政策。\n第二章 报销政策。")
                        .metadata(mapOf("department", "people-ops"))
                        .build())
                .chunker(new RecursiveTextChunker(8, 2))
                .batchSize(2)
                .metadataEnrichers(Collections.<MetadataEnricher>singletonList(
                        new MetadataEnricher() {
                            @Override
                            public void enrich(RagDocument document, RagChunk chunk, Map<String, Object> metadata) {
                                metadata.put("customTag", "ingested");
                            }
                        }
                ))
                .build());

        Assert.assertNotNull(vectorStore.lastUpsertRequest);
        Assert.assertEquals("kb_docs", vectorStore.lastUpsertRequest.getDataset());
        Assert.assertEquals(result.getChunks().size(), vectorStore.lastUpsertRequest.getRecords().size());
        Assert.assertTrue(result.getChunks().size() >= 2);
        Assert.assertEquals(result.getChunks().size(), result.getUpsertedCount());

        VectorRecord first = vectorStore.lastUpsertRequest.getRecords().get(0);
        Assert.assertEquals(first.getId(), result.getChunks().get(0).getChunkId());
        Assert.assertEquals("ingested", first.getMetadata().get("customTag"));
        Assert.assertEquals("people-ops", first.getMetadata().get("department"));
        Assert.assertEquals("acme", first.getMetadata().get(RagMetadataKeys.TENANT));
        Assert.assertEquals("hr", first.getMetadata().get(RagMetadataKeys.BIZ));
        Assert.assertEquals("2026.03", first.getMetadata().get(RagMetadataKeys.VERSION));
        Assert.assertEquals("员工手册", first.getMetadata().get(RagMetadataKeys.SOURCE_NAME));
        Assert.assertEquals("/docs/handbook.md", first.getMetadata().get(RagMetadataKeys.SOURCE_PATH));
        Assert.assertEquals(first.getContent(), first.getMetadata().get(RagMetadataKeys.CONTENT));
        Assert.assertEquals(sha256Hex(first.getContent()), first.getMetadata().get(RagMetadataKeys.CONTENT_HASH));
        Assert.assertEquals(first.getMetadata(), result.getChunks().get(0).getMetadata());
        Assert.assertEquals(Arrays.asList(1.0f, (float) first.getContent().length()), first.getVector());
    }

    @Test
    public void shouldSkipExistingContentHashBeforeEmbedding() throws Exception {
        String existing = "already indexed";
        String fresh = "brand new";
        ContentHashSkippingVectorStore vectorStore = new ContentHashSkippingVectorStore(
                Collections.singletonList(sha256Hex(existing)));
        CountingEmbeddingService embeddingService = new CountingEmbeddingService();
        IngestionPipeline pipeline = new IngestionPipeline(embeddingService, vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_incremental")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.text(existing + "\n" + fresh))
                .chunker(new FixedChunker(existing, fresh))
                .skipExistingContentHash(Boolean.TRUE)
                .build());

        Assert.assertEquals(2, result.getChunks().size());
        Assert.assertEquals(1, result.getSkippedCount());
        Assert.assertEquals(1, result.getRecords().size());
        Assert.assertEquals(fresh, result.getRecords().get(0).getContent());
        Assert.assertEquals(1, result.getUpsertedCount());
        Assert.assertEquals(1, embeddingService.embeddedInputs.size());
        Assert.assertEquals(fresh, embeddingService.embeddedInputs.get(0));
        Assert.assertEquals(2, vectorStore.existsRequests.size());
        Assert.assertEquals(sha256Hex(existing), result.getChunks().get(0).getMetadata().get(RagMetadataKeys.CONTENT_HASH));
        Assert.assertEquals(sha256Hex(fresh), result.getChunks().get(1).getMetadata().get(RagMetadataKeys.CONTENT_HASH));
    }

    @Test
    public void shouldFailOpenWhenContentHashLookupFails() throws Exception {
        FailingLookupVectorStore vectorStore = new FailingLookupVectorStore();
        CountingEmbeddingService embeddingService = new CountingEmbeddingService();
        IngestionPipeline pipeline = new IngestionPipeline(embeddingService, vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_incremental")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.text("doc"))
                .skipExistingContentHash(Boolean.TRUE)
                .build());

        Assert.assertEquals(0, result.getSkippedCount());
        Assert.assertEquals(1, result.getRecords().size());
        Assert.assertEquals(1, result.getUpsertedCount());
        Assert.assertEquals(1, embeddingService.embeddedInputs.size());
    }

    @Test
    public void shouldNotLookupWhenMetadataLookupIsUnsupported() throws Exception {
        UnsupportedLookupVectorStore vectorStore = new UnsupportedLookupVectorStore();
        CountingEmbeddingService embeddingService = new CountingEmbeddingService();
        IngestionPipeline pipeline = new IngestionPipeline(embeddingService, vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_incremental")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.text("doc"))
                .skipExistingContentHash(Boolean.TRUE)
                .build());

        Assert.assertEquals(0, result.getSkippedCount());
        Assert.assertEquals(1, result.getRecords().size());
        Assert.assertEquals(1, result.getUpsertedCount());
        Assert.assertEquals(0, vectorStore.existsCalls);
        Assert.assertEquals(1, embeddingService.embeddedInputs.size());
    }

    @Test
    public void shouldNotUpsertWhenAllChunksAreSkipped() throws Exception {
        String existing = "already indexed";
        ContentHashSkippingVectorStore vectorStore = new ContentHashSkippingVectorStore(
                Collections.singletonList(sha256Hex(existing)));
        CountingEmbeddingService embeddingService = new CountingEmbeddingService();
        IngestionPipeline pipeline = new IngestionPipeline(embeddingService, vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_incremental")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.text(existing))
                .chunker(new FixedChunker(existing))
                .skipExistingContentHash(Boolean.TRUE)
                .build());

        Assert.assertEquals(1, result.getChunks().size());
        Assert.assertEquals(1, result.getSkippedCount());
        Assert.assertEquals(0, result.getRecords().size());
        Assert.assertEquals(0, result.getUpsertedCount());
        Assert.assertNull(((CapturingVectorStore) vectorStore).lastUpsertRequest);
        Assert.assertTrue(embeddingService.embeddedInputs.isEmpty());
    }

    @Test
    public void shouldUsePipelineDefaultEmbeddingModelWhenRequestOmitsIt() throws Exception {
        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(
                new FakeEmbeddingService(), vectorStore,
                Collections.<DocumentLoader>singletonList(new TextDocumentLoader()),
                null, null, null, "default-embed-model");

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_default_model")
                .source(IngestionSource.text("some content"))
                .upsert(Boolean.FALSE)
                .build());

        Assert.assertEquals("default-embed-model", result.getEmbeddingModel());
        Assert.assertFalse(result.getRecords().isEmpty());
    }

    @Test
    public void shouldPreferRequestEmbeddingModelOverPipelineDefault() throws Exception {
        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(
                new FakeEmbeddingService(), vectorStore,
                Collections.<DocumentLoader>singletonList(new TextDocumentLoader()),
                null, null, null, "default-embed-model");

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_default_model")
                .embeddingModel("explicit-model")
                .source(IngestionSource.text("some content"))
                .upsert(Boolean.FALSE)
                .build());

        Assert.assertEquals("explicit-model", result.getEmbeddingModel());
    }

    @Test
    public void shouldStillRequireEmbeddingModelWithoutPipelineDefault() {
        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(new FakeEmbeddingService(), vectorStore);
        try {
            pipeline.ingest(IngestionRequest.builder()
                    .dataset("kb_default_model")
                    .source(IngestionSource.text("some content"))
                    .build());
            Assert.fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            Assert.assertEquals("embeddingModel is required", expected.getMessage());
        } catch (Exception e) {
            Assert.fail("expected IllegalArgumentException, got " + e);
        }
    }

    @Test
    public void shouldLoadLocalFileThroughTikaLoader() throws Exception {
        org.junit.Assume.assumeTrue("ai4j-document-tika not on test classpath (moved to separate module)",
                io.github.lnyocly.ai4j.document.DocumentParsers.isAvailable());
        File tempFile = File.createTempFile("ai4j-ingestion-", ".txt");
        FileWriter writer = new FileWriter(tempFile);
        try {
            writer.write("alpha beta gamma");
        } finally {
            writer.close();
        }

        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(new FakeEmbeddingService(), vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_files")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.file(tempFile))
                .upsert(Boolean.FALSE)
                .build());

        Assert.assertNotNull(result.getDocument());
        Assert.assertEquals(tempFile.getName(), result.getDocument().getSourceName());
        Assert.assertEquals(tempFile.getAbsolutePath(), result.getDocument().getSourcePath());
        Assert.assertEquals(tempFile.toURI().toString(), result.getDocument().getSourceUri());
        Assert.assertEquals(0, result.getUpsertedCount());
        Assert.assertNull(((CapturingVectorStore) vectorStore).lastUpsertRequest);
        Assert.assertFalse(result.getRecords().isEmpty());
        Assert.assertEquals("text/plain", String.valueOf(result.getRecords().get(0).getMetadata().get("mimeType")));

        tempFile.delete();
    }

    @Test
    public void shouldLoadPlainTextFilesWithoutTikaDependency() throws Exception {
        File mdFile = File.createTempFile("ai4j-plain-", ".md");
        File txtFile = File.createTempFile("ai4j-plain-", ".txt");
        File pdfFile = File.createTempFile("ai4j-rich-", ".pdf");
        try {
            java.nio.file.Files.write(mdFile.toPath(),
                    ("\uFEFF# Knowledge Guide\nUTF-8 中文内容").getBytes(StandardCharsets.UTF_8));
            java.nio.file.Files.write(txtFile.toPath(),
                    ("plain text body").getBytes(StandardCharsets.UTF_8));

            TextDocumentLoader loader = new TextDocumentLoader();
            Assert.assertTrue(loader.supports(IngestionSource.file(mdFile)));
            Assert.assertTrue(loader.supports(IngestionSource.file(txtFile)));
            Assert.assertFalse("Binary PDF must not be claimed by TextDocumentLoader",
                    loader.supports(IngestionSource.file(pdfFile)));

            LoadedDocument loadedMd = loader.load(IngestionSource.file(mdFile));
            Assert.assertEquals("# Knowledge Guide\nUTF-8 中文内容", loadedMd.getContent());
            Assert.assertEquals("text/markdown", loadedMd.getMimeType());
            Assert.assertEquals("text/markdown", loadedMd.getMetadata().get("mimeType"));
            Assert.assertEquals(mdFile.getName(), loadedMd.getSourceName());

            // End-to-end default IngestionPipeline must ingest .md/.txt directly via TextDocumentLoader even without Tika
            CapturingVectorStore vectorStore = new CapturingVectorStore();
            IngestionPipeline pipeline = new IngestionPipeline(new FakeEmbeddingService(), vectorStore);
            IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                    .dataset("kb_no_tika")
                    .embeddingModel("text-embedding-3-small")
                    .source(IngestionSource.file(mdFile))
                    .upsert(Boolean.FALSE)
                    .build());
            Assert.assertFalse(result.getChunks().isEmpty());
            Assert.assertTrue(result.getChunks().get(0).getContent().contains("UTF-8 中文内容"));
        } finally {
            mdFile.delete();
            txtFile.delete();
            pdfFile.delete();
        }
    }

    @Test
    public void shouldSupportOcrFallbackProcessor() throws Exception {
        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(
                new FakeEmbeddingService(),
                vectorStore,
                Collections.<DocumentLoader>singletonList(new BlankDocumentLoader()),
                new RecursiveTextChunker(1000, 0),
                Collections.singletonList(new OcrTextExtractingDocumentProcessor(new OcrTextExtractor() {
                    @Override
                    public boolean supports(IngestionSource source, LoadedDocument document) {
                        return true;
                    }

                    @Override
                    public String extractText(IngestionSource source, LoadedDocument document) {
                        return "scanned contract text";
                    }
                })),
                Collections.<MetadataEnricher>singletonList(new MetadataEnricher() {
                    @Override
                    public void enrich(RagDocument document, RagChunk chunk, Map<String, Object> metadata) {
                        metadata.put("testCase", "ocr");
                    }
                })
        );

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_scan")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.builder()
                        .name("scan.pdf")
                        .build())
                .upsert(Boolean.FALSE)
                .build());

        Assert.assertEquals(1, result.getChunks().size());
        Assert.assertEquals("scanned contract text", result.getChunks().get(0).getContent());
        Assert.assertEquals(Boolean.TRUE, result.getRecords().get(0).getMetadata().get("ocrApplied"));
        Assert.assertEquals("ocr", result.getRecords().get(0).getMetadata().get("testCase"));
    }

    @Test
    public void shouldCleanOcrNoiseBeforeChunking() throws Exception {
        CapturingVectorStore vectorStore = new CapturingVectorStore();
        IngestionPipeline pipeline = new IngestionPipeline(new FakeEmbeddingService(), vectorStore);

        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_clean")
                .embeddingModel("text-embedding-3-small")
                .source(IngestionSource.builder()
                        .content("docu-\nment\n\n\nH e l l o")
                        .build())
                .documentProcessors(Collections.singletonList(new OcrNoiseCleaningDocumentProcessor()))
                .chunker(new RecursiveTextChunker(1000, 0))
                .upsert(Boolean.FALSE)
                .build());

        Assert.assertEquals(1, result.getChunks().size());
        Assert.assertEquals("document\n\nHello", result.getChunks().get(0).getContent());
        Assert.assertEquals(Boolean.TRUE, result.getRecords().get(0).getMetadata().get("whitespaceNormalized"));
        Assert.assertEquals(Boolean.TRUE, result.getRecords().get(0).getMetadata().get("ocrNoiseCleaned"));
    }

    private static class FakeEmbeddingService implements IEmbeddingService {

        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
            return embedding(embeddingReq);
        }

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            List<String> inputs = extractInputs(embeddingReq.getInput());
            List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(inputs.size());
            for (int i = 0; i < inputs.size(); i++) {
                data.add(EmbeddingObject.builder()
                        .index(i)
                        .object("embedding")
                        .embedding(Arrays.asList((float) (i + 1), (float) inputs.get(i).length()))
                        .build());
            }
            return EmbeddingResponse.builder()
                    .object("list")
                    .model(embeddingReq.getModel())
                    .data(data)
                    .build();
        }

        @SuppressWarnings("unchecked")
        protected List<String> extractInputs(Object input) {
            if (input == null) {
                return Collections.emptyList();
            }
            if (input instanceof List) {
                return (List<String>) input;
            }
            return Collections.singletonList(String.valueOf(input));
        }
    }

    private static class CountingEmbeddingService extends FakeEmbeddingService {
        private final List<String> embeddedInputs = new ArrayList<String>();

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            embeddedInputs.addAll(extractInputs(embeddingReq.getInput()));
            return super.embedding(embeddingReq);
        }
    }

    private static class CapturingVectorStore implements VectorStore {
        private VectorUpsertRequest lastUpsertRequest;

        @Override
        public int upsert(VectorUpsertRequest request) {
            this.lastUpsertRequest = request;
            return request == null || request.getRecords() == null ? 0 : request.getRecords().size();
        }

        @Override
        public List<VectorSearchResult> search(VectorSearchRequest request) {
            return Collections.emptyList();
        }

        @Override
        public boolean delete(VectorDeleteRequest request) {
            return false;
        }

        @Override
        public VectorStoreCapabilities capabilities() {
            return VectorStoreCapabilities.builder()
                    .dataset(true)
                    .metadataFilter(true)
                    .deleteByFilter(true)
                    .returnStoredVector(true)
                    .build();
        }
    }

    private static class ContentHashSkippingVectorStore extends CapturingVectorStore {
        private final List<String> existingHashes;
        private final List<VectorExistsRequest> existsRequests = new ArrayList<VectorExistsRequest>();

        private ContentHashSkippingVectorStore(List<String> existingHashes) {
            this.existingHashes = existingHashes;
        }

        @Override
        public boolean exists(VectorExistsRequest request) {
            existsRequests.add(request);
            Object hash = request == null || request.getFilter() == null
                    ? null
                    : request.getFilter().get(RagMetadataKeys.CONTENT_HASH);
            return hash != null && existingHashes.contains(String.valueOf(hash));
        }

        @Override
        public VectorStoreCapabilities capabilities() {
            return VectorStoreCapabilities.builder()
                    .dataset(true)
                    .metadataFilter(true)
                    .metadataLookup(true)
                    .deleteByFilter(true)
                    .returnStoredVector(true)
                    .build();
        }
    }

    private static class FailingLookupVectorStore extends ContentHashSkippingVectorStore {

        private FailingLookupVectorStore() {
            super(Collections.<String>emptyList());
        }

        @Override
        public boolean exists(VectorExistsRequest request) {
            throw new IllegalStateException("lookup down");
        }
    }

    private static class UnsupportedLookupVectorStore extends CapturingVectorStore {
        private int existsCalls = 0;

        @Override
        public boolean exists(VectorExistsRequest request) {
            existsCalls++;
            return true;
        }

        @Override
        public VectorStoreCapabilities capabilities() {
            return VectorStoreCapabilities.builder()
                    .dataset(true)
                    .metadataFilter(true)
                    .metadataLookup(false)
                    .deleteByFilter(true)
                    .returnStoredVector(true)
                    .build();
        }
    }

    private static class FixedChunker implements io.github.lnyocly.ai4j.rag.ingestion.Chunker {
        private final List<String> contents;

        private FixedChunker(String... contents) {
            this.contents = Arrays.asList(contents);
        }

        @Override
        public List<RagChunk> chunk(RagDocument document, String content) {
            List<RagChunk> chunks = new ArrayList<RagChunk>();
            for (int i = 0; i < contents.size(); i++) {
                chunks.add(RagChunk.builder()
                        .content(contents.get(i))
                        .chunkIndex(i)
                        .build());
            }
            return chunks;
        }
    }

    private static class BlankDocumentLoader implements DocumentLoader {

        @Override
        public boolean supports(IngestionSource source) {
            return true;
        }

        @Override
        public LoadedDocument load(IngestionSource source) {
            return LoadedDocument.builder()
                    .content("")
                    .sourceName(source == null ? null : source.getName())
                    .sourcePath(source == null ? null : source.getPath())
                    .sourceUri(source == null ? null : source.getUri())
                    .metadata(source == null ? Collections.<String, Object>emptyMap() : source.getMetadata())
                    .build();
        }
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static String sha256Hex(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            String hex = Integer.toHexString(b & 0xff);
            if (hex.length() == 1) {
                builder.append('0');
            }
            builder.append(hex);
        }
        return builder.toString();
    }
}
