package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.document.docling.DoclingConfig;
import io.github.lnyocly.ai4j.document.mineru.MinerUExtractResult;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class EnterpriseIngestionPipelineTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void inMemoryDocumentChunkStoreShouldQueryByIdPageSectionAndDelete() {
        InMemoryDocumentChunkStore store = new InMemoryDocumentChunkStore();
        RagChunk c2 = RagChunk.builder()
                .chunkId("doc1#p2")
                .documentId("doc1")
                .chunkRole(ChunkRole.PARENT)
                .chunkIndex(Integer.valueOf(2))
                .pageNumber(Integer.valueOf(3))
                .pageEnd(Integer.valueOf(4))
                .sectionTitle("Pricing")
                .sectionPath(Arrays.asList("Commercial", "Pricing"))
                .content("Pricing details")
                .build();
        RagChunk c1 = RagChunk.builder()
                .chunkId("doc1#p1")
                .documentId("doc1")
                .chunkRole(ChunkRole.PARENT)
                .chunkIndex(Integer.valueOf(1))
                .pageNumber(Integer.valueOf(1))
                .sectionTitle("Overview")
                .content("Overview details")
                .build();

        store.save("kb", Arrays.asList(c2, c1));

        Assert.assertEquals("Overview details", store.getById("kb", "doc1#p1").getContent());
        Assert.assertEquals(2, store.getByIds("kb", Arrays.asList("doc1#p2", "missing", "doc1#p1")).size());
        Assert.assertEquals("doc1#p2", store.getByIds("kb", Arrays.asList("doc1#p2", "doc1#p1")).get(0).getChunkId());

        List<RagChunk> ordered = store.listByDocument("kb", "doc1");
        Assert.assertEquals(2, ordered.size());
        Assert.assertEquals("doc1#p1", ordered.get(0).getChunkId());
        Assert.assertEquals("doc1#p2", ordered.get(1).getChunkId());

        Assert.assertEquals(1, store.listByDocumentAndPage("kb", "doc1", 4).size());
        Assert.assertEquals("doc1#p2", store.listByDocumentAndPage("kb", "doc1", 4).get(0).getChunkId());

        Assert.assertEquals(1, store.listByDocumentAndSection("kb", "doc1", "Commercial").size());
        Assert.assertEquals(1, store.listByDocumentAndSection("kb", "doc1", "pricing").size());

        Assert.assertTrue(store.deleteByDocument("kb", "doc1"));
        Assert.assertTrue(store.listByDocument("kb", "doc1").isEmpty());
        Assert.assertFalse(store.deleteByDocument("kb", "doc1"));
    }

    @Test
    public void vectorStoreDocumentChunkStoreShouldWorkWithInMemoryAndMinimalCapabilityStores() throws Exception {
        InMemoryVectorStore backingStore = new InMemoryVectorStore();
        VectorStoreDocumentChunkStore chunkStore = new VectorStoreDocumentChunkStore(backingStore);

        RagBoundingBox box = RagBoundingBox.fromNormalized1000(2, 100, 200, 500, 600);
        RagMediaRef ref = RagMediaRef.builder()
                .assetId("img-1")
                .url("/api/rag/assets/img-1")
                .pageNumber(Integer.valueOf(2))
                .build();
        RagChunk parent = RagChunk.builder()
                .chunkId("doc-v#parent-0")
                .documentId("doc-v")
                .chunkRole(ChunkRole.PARENT)
                .chunkIndex(Integer.valueOf(0))
                .pageNumber(Integer.valueOf(2))
                .sectionTitle("Architecture")
                .sectionPath(Arrays.asList("Design", "Architecture"))
                .bboxes(Collections.singletonList(box))
                .mediaRefs(Collections.singletonList(ref))
                .content("Full parent architecture context")
                .displayContent("Full parent architecture context")
                .build();

        RagChunk roleless = RagChunk.builder()
                .chunkId("doc-v#chunk-1")
                .documentId("doc-v")
                .chunkIndex(Integer.valueOf(1))
                .content("Regular chunk without explicit role")
                .build();

        chunkStore.save("enterprise", Arrays.asList(parent, roleless));

        RagChunk loaded = chunkStore.getById("enterprise", "doc-v#parent-0");
        Assert.assertNotNull(loaded);
        Assert.assertEquals(ChunkRole.PARENT, loaded.getChunkRole());
        RagChunk loadedRoleless = chunkStore.getById("enterprise", "doc-v#chunk-1");
        Assert.assertNotNull(loadedRoleless);
        Assert.assertNull("Null chunkRole must be preserved and never silently coerced to PARENT",
                loadedRoleless.getChunkRole());
        Assert.assertEquals("Full parent architecture context", loaded.getContent());
        Assert.assertEquals(Integer.valueOf(2), loaded.getPageNumber());
        Assert.assertEquals(1, loaded.getBboxes().size());
        Assert.assertEquals(1, loaded.getMediaRefs().size());
        Assert.assertEquals(1, chunkStore.listByDocumentAndPage("enterprise", "doc-v", 2).size());
        Assert.assertEquals(1, chunkStore.listByDocumentAndSection("enterprise", "doc-v", "Architecture").size());
        Assert.assertTrue(chunkStore.deleteByDocument("enterprise", "doc-v"));
        Assert.assertNull(chunkStore.getById("enterprise", "doc-v#parent-0"));

        // Minimal capability VectorStore (no metadataFilter, no metadataLookup, no deleteByFilter)
        MinimalVectorStore minimalStore = new MinimalVectorStore();
        VectorStoreDocumentChunkStore fallbackChunkStore = new VectorStoreDocumentChunkStore(minimalStore);
        fallbackChunkStore.save("enterprise", Collections.singletonList(parent));
        Assert.assertNotNull(fallbackChunkStore.getById("enterprise", "doc-v#parent-0"));
        Assert.assertEquals(1, fallbackChunkStore.getByIds("enterprise", Collections.singletonList("doc-v#parent-0")).size());
        Assert.assertEquals(1, fallbackChunkStore.listByDocument("enterprise", "doc-v").size());
        Assert.assertTrue(fallbackChunkStore.deleteByDocument("enterprise", "doc-v"));
        Assert.assertTrue(fallbackChunkStore.listByDocument("enterprise", "doc-v").isEmpty());
    }

    @Test
    public void mediaAssetStoresShouldPersistLoadDeleteAndNeverExposeLocalPaths() throws Exception {
        byte[] pngBytes = new byte[]{1, 2, 3, 4, 5};
        MediaAsset asset = MediaAsset.builder()
                .assetId("fig-01")
                .documentId("doc-media")
                .fileName("diagram.png")
                .mimeType("image/png")
                .bytes(pngBytes)
                .originalRef("images/diagram.png")
                .caption("System Diagram")
                .pageNumber(Integer.valueOf(3))
                .bbox(RagBoundingBox.fromNormalized1000(3, 50, 100, 950, 700))
                .build();

        // 1. InMemoryMediaAssetStore
        InMemoryMediaAssetStore memStore = new InMemoryMediaAssetStore();
        RagMediaRef memRef = memStore.save(asset);
        Assert.assertEquals("/api/rag/assets/fig-01", memRef.getUrl());
        Assert.assertArrayEquals(pngBytes, memStore.load("fig-01").getBytes());
        Assert.assertEquals(1, memStore.listByDocument("doc-media").size());
        Assert.assertTrue(memStore.deleteByDocument("doc-media"));
        Assert.assertNull(memStore.load("fig-01"));

        // 2. LocalFileMediaAssetStore
        Path rootDir = temporaryFolder.newFolder("rag-assets").toPath();
        LocalFileMediaAssetStore fileStore = new LocalFileMediaAssetStore(rootDir, "https://cdn.example.com/rag-assets");
        RagMediaRef fileRef = fileStore.save(asset);

        Assert.assertEquals("https://cdn.example.com/rag-assets/fig-01", fileRef.getUrl());
        Assert.assertFalse("URL must never expose raw filesystem path",
                fileRef.getUrl().contains(rootDir.toAbsolutePath().toString()));
        Assert.assertTrue(Files.exists(rootDir.resolve("fig-01.bin")));
        Assert.assertTrue(Files.exists(rootDir.resolve("fig-01.meta.json")));

        MediaAsset reloaded = fileStore.load("fig-01");
        Assert.assertNotNull(reloaded);
        Assert.assertArrayEquals(pngBytes, reloaded.getBytes());
        Assert.assertEquals("System Diagram", reloaded.getCaption());
        Assert.assertEquals(Integer.valueOf(3), reloaded.getPageNumber());
        Assert.assertEquals(1, fileStore.listByDocument("doc-media").size());

        Assert.assertTrue(fileStore.deleteByDocument("doc-media"));
        Assert.assertFalse(Files.exists(rootDir.resolve("fig-01.bin")));
        Assert.assertFalse(Files.exists(rootDir.resolve("fig-01.meta.json")));
        Assert.assertNull(fileStore.load("fig-01"));
    }

    @Test
    public void minerULoaderToLoadedDocumentShouldParseContentListAndAttachMatchedAssets() {
        String contentList = "["
                + "{\"type\":\"text\",\"text_level\":1,\"text\":\"Overview\",\"page_idx\":0,\"bbox\":[100,50,500,120]},"
                + "{\"type\":\"image\",\"img_path\":\"images/chart1.png\",\"img_caption\":[\"Revenue Growth\"],\"page_idx\":1,\"bbox\":[150,200,850,600]}"
                + "]";
        String markdown = "# Overview\n\nRevenue grew strongly.\n\n![](images/chart1.png)\n";
        Map<String, byte[]> images = new LinkedHashMap<String, byte[]>();
        images.put("images/chart1.png", new byte[]{10, 20, 30});

        MinerUExtractResult extractResult = MinerUExtractResult.builder()
                .markdown(markdown)
                .contentListJson(contentList)
                .images(images)
                .build();

        LoadedDocument loaded = MinerUDocumentLoader.toLoadedDocument(
                IngestionSource.builder().name("report.pdf").build(),
                extractResult
        );

        Assert.assertEquals(2, loaded.getLayoutBlocks().size());
        LoadedLayoutBlock titleBlock = loaded.getLayoutBlocks().get(0);
        Assert.assertEquals("title", titleBlock.getType());
        Assert.assertEquals(Integer.valueOf(1), titleBlock.getPageNumber());
        Assert.assertEquals(0.1d, titleBlock.getBbox().getX1().doubleValue(), 1e-6);
        Assert.assertEquals(0.12d, titleBlock.getBbox().getY2().doubleValue(), 1e-6);

        LoadedLayoutBlock imgBlock = loaded.getLayoutBlocks().get(1);
        Assert.assertEquals("image", imgBlock.getType());
        Assert.assertEquals(Integer.valueOf(2), imgBlock.getPageNumber());
        Assert.assertEquals("images/chart1.png", imgBlock.getImageRef());
        Assert.assertEquals("Revenue Growth", imgBlock.getCaption());

        Assert.assertEquals(1, loaded.getAssets().size());
        MediaAsset asset = loaded.getAssets().get(0);
        Assert.assertEquals("chart1.png", asset.getFileName());
        Assert.assertEquals("image/png", asset.getMimeType());
        Assert.assertEquals(Integer.valueOf(2), asset.getPageNumber());
        Assert.assertEquals("Revenue Growth", asset.getCaption());
        Assert.assertNotNull(asset.getBbox());
        Assert.assertEquals(0.85d, asset.getBbox().getX2().doubleValue(), 1e-6);
    }

    @Test
    public void selfHostedMinerULoaderShouldSupportJsonAndZipResponses() throws Exception {
        File samplePdf = temporaryFolder.newFile("manual.pdf");
        Files.write(samplePdf.toPath(), "%PDF-1.4 sample".getBytes(StandardCharsets.UTF_8));

        try (MockWebServer server = new MockWebServer()) {
            server.start();
            String base64Img = Base64.getEncoder().encodeToString(new byte[]{7, 8, 9});
            String jsonBody = "{"
                    + "\"results\": {"
                    + "  \"manual\": {"
                    + "    \"md_content\": \"# Self-Hosted\\n\\n![](images/figA.png)\","
                    + "    \"content_list\": ["
                    + "      {\"type\":\"image\",\"img_path\":\"images/figA.png\",\"img_caption\":[\"Wiring\"],\"page_idx\":0,\"bbox\":[100,100,900,500]}"
                    + "    ],"
                    + "    \"images\": {\"images/figA.png\": \"data:image/png;base64," + base64Img + "\"}"
                    + "  }"
                    + "}}";
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(jsonBody));

            SelfHostedMinerUDocumentLoader loader = SelfHostedMinerUDocumentLoader.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("self-key")
                    .backend("vlm-sglang-engine")
                    .build();

            Assert.assertTrue(loader.supports(IngestionSource.file(samplePdf)));
            LoadedDocument docFromJson = loader.load(IngestionSource.file(samplePdf));
            RecordedRequest req1 = server.takeRequest();
            Assert.assertEquals("/file_parse", req1.getPath());
            Assert.assertEquals("Bearer self-key", req1.getHeader("Authorization"));
            Assert.assertTrue(docFromJson.getContent().contains("# Self-Hosted"));
            Assert.assertEquals(1, docFromJson.getLayoutBlocks().size());
            Assert.assertEquals(1, docFromJson.getAssets().size());
            Assert.assertEquals("Wiring", docFromJson.getAssets().get(0).getCaption());
            Assert.assertArrayEquals(new byte[]{7, 8, 9}, docFromJson.getAssets().get(0).getBytes());

            // ZIP response mode
            byte[] zipBytes = buildMinerUZip(
                    "# From Zip\n\n![](images/z1.jpg)",
                    "[{\"type\":\"image\",\"img_path\":\"images/z1.jpg\",\"page_idx\":2,\"bbox\":[0,0,1000,1000]}]",
                    "images/z1.jpg",
                    new byte[]{4, 5, 6}
            );
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/zip")
                    .setBody(new Buffer().write(zipBytes)));

            LoadedDocument docFromZip = loader.load(IngestionSource.file(samplePdf));
            Assert.assertTrue(docFromZip.getContent().contains("# From Zip"));
            Assert.assertEquals(1, docFromZip.getAssets().size());
            Assert.assertEquals(Integer.valueOf(3), docFromZip.getAssets().get(0).getPageNumber());
            Assert.assertEquals("image/jpeg", docFromZip.getAssets().get(0).getMimeType());
        }
    }

    @Test
    public void doclingDocumentLoaderShouldParseMarkdownNormalizedBboxesAndBase64Pictures() throws Exception {
        File samplePdf = temporaryFolder.newFile("spec.pdf");
        Files.write(samplePdf.toPath(), "%PDF-1.4 spec".getBytes(StandardCharsets.UTF_8));

        String base64Png = Base64.getEncoder().encodeToString(new byte[]{11, 22, 33});
        String doclingJson = "{"
                + "\"status\": \"success\","
                + "\"document\": {"
                + "  \"filename\": \"spec.pdf\","
                + "  \"md_content\": \"# Docling Title\\n\\nBody text paragraph.\\n\\n<!-- image -->\","
                + "  \"json_content\": {"
                + "    \"pages\": {\"1\": {\"page_no\": 1, \"size\": {\"width\": 600.0, \"height\": 800.0}}},"
                + "    \"texts\": ["
                + "      {\"self_ref\": \"#/texts/0\", \"label\": \"section_header\", \"text\": \"Docling Title\", \"prov\": [{\"page_no\": 1, \"bbox\": {\"l\": 60.0, \"t\": 760.0, \"r\": 540.0, \"b\": 720.0, \"coord_origin\": \"BOTTOMLEFT\"}}]},"
                + "      {\"self_ref\": \"#/texts/1\", \"label\": \"caption\", \"text\": \"Figure 1: Topology\", \"prov\": [{\"page_no\": 1, \"bbox\": {\"l\": 60.0, \"t\": 400.0, \"r\": 300.0, \"b\": 380.0, \"coord_origin\": \"BOTTOMLEFT\"}}]}"
                + "    ],"
                + "    \"pictures\": ["
                + "      {\"self_ref\": \"#/pictures/0\", \"captions\": [{\"$ref\": \"#/texts/1\"}], \"prov\": [{\"page_no\": 1, \"bbox\": {\"l\": 120.0, \"t\": 600.0, \"r\": 480.0, \"b\": 400.0, \"coord_origin\": \"BOTTOMLEFT\"}}], \"image\": {\"mimetype\": \"image/png\", \"uri\": \"data:image/png;base64," + base64Png + "\"}}"
                + "    ]"
                + "  }"
                + "}}";

        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(200).setBody(doclingJson));
            server.enqueue(new MockResponse().setResponseCode(200).setBody(doclingJson));

            DoclingConfig config = DoclingConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("docling-secret")
                    .build();
            DoclingDocumentLoader loader = new DoclingDocumentLoader(config);

            // File mode -> /v1/convert/file
            LoadedDocument fromFile = loader.load(IngestionSource.file(samplePdf));
            RecordedRequest fileReq = server.takeRequest();
            Assert.assertEquals("/v1/convert/file", fileReq.getPath());
            Assert.assertEquals("docling-secret", fileReq.getHeader("X-Api-Key"));

            Assert.assertTrue(fromFile.getContent().contains("# Docling Title"));
            Assert.assertEquals(3, fromFile.getLayoutBlocks().size());
            LoadedLayoutBlock header = fromFile.getLayoutBlocks().get(0);
            Assert.assertEquals("title", header.getType());
            Assert.assertEquals(Integer.valueOf(1), header.getPageNumber());
            // l=60/600=0.1, r=540/600=0.9, BOTTOMLEFT t=760 -> y1=1-760/800=0.05, b=720 -> y2=1-720/800=0.10
            Assert.assertEquals(0.1d, header.getBbox().getX1().doubleValue(), 1e-6);
            Assert.assertEquals(0.9d, header.getBbox().getX2().doubleValue(), 1e-6);
            Assert.assertEquals(0.05d, header.getBbox().getY1().doubleValue(), 1e-6);
            Assert.assertEquals(0.10d, header.getBbox().getY2().doubleValue(), 1e-6);

            Assert.assertEquals(1, fromFile.getAssets().size());
            MediaAsset pic = fromFile.getAssets().get(0);
            Assert.assertEquals("Figure 1: Topology", pic.getCaption());
            Assert.assertArrayEquals(new byte[]{11, 22, 33}, pic.getBytes());
            Assert.assertEquals(0.25d, pic.getBbox().getY1().doubleValue(), 1e-6);
            Assert.assertEquals(0.50d, pic.getBbox().getY2().doubleValue(), 1e-6);

            // URL mode -> /v1/convert/source
            LoadedDocument fromUrl = loader.load(IngestionSource.builder().uri("https://example.com/spec.pdf").build());
            RecordedRequest urlReq = server.takeRequest();
            Assert.assertEquals("/v1/convert/source", urlReq.getPath());
            Assert.assertTrue(urlReq.getBody().readUtf8().contains("https://example.com/spec.pdf"));
            Assert.assertEquals(1, fromUrl.getAssets().size());
        }
    }

    @Test
    public void visionProcessorShouldDescribeConcurrentlyRetryAndGracefullyDegradePerImage() throws Exception {
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();
        final AtomicInteger goodAttempts = new AtomicInteger(0);
        final AtomicInteger badAttempts = new AtomicInteger(0);

        IChatService fakeVlm = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) throws Exception {
                return chatCompletion(chatCompletion);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) throws Exception {
                String promptText = chatCompletion.getMessages().get(0).getContent().getMultiModals().get(0).getText();
                if (promptText.contains("Faulty Diagram")) {
                    badAttempts.incrementAndGet();
                    throw new IOException("VLM service timeout");
                }
                // Succeed on retry #2
                if (goodAttempts.incrementAndGet() == 1) {
                    throw new IOException("Transient 503");
                }
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant("节点A -> 节点B，吞吐量 $1000 QPS"));
                ChatCompletionResponse response = new ChatCompletionResponse();
                response.setChoices(Collections.singletonList(choice));
                return response;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }
        };

        MediaAsset goodAsset = MediaAsset.builder()
                .assetId("img-ok")
                .documentId("doc-vlm")
                .fileName("flow.png")
                .mimeType("image/png")
                .bytes(new byte[]{1, 2, 3})
                .originalRef("images/flow.png")
                .caption("Healthy Flow")
                .pageNumber(Integer.valueOf(1))
                .build();
        MediaAsset badAsset = MediaAsset.builder()
                .assetId("img-fail")
                .documentId("doc-vlm")
                .fileName("bad.png")
                .mimeType("image/png")
                .bytes(new byte[]{4, 5, 6})
                .originalRef("images/bad.png")
                .caption("Faulty Diagram")
                .pageNumber(Integer.valueOf(2))
                .build();

        LoadedDocument input = LoadedDocument.builder()
                .content("# Arch\n\n![Flow](images/flow.png)\n\n![Bad](images/bad.png)\n")
                .assets(Arrays.asList(goodAsset, badAsset))
                .build();

        VisionDescriptionDocumentProcessor processor = VisionDescriptionDocumentProcessor.builder()
                .chatService(fakeVlm)
                .model("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .maxConcurrency(2)
                .maxRetryAttempts(2)
                .retryBackoffMs(5L)
                .build();

        LoadedDocument processed = processor.process(IngestionSource.builder().name("arch.pdf").build(), input);

        Assert.assertEquals(2, goodAttempts.get());
        Assert.assertEquals(2, badAttempts.get());
        // Original image links preserved AND description injected for good image
        Assert.assertTrue(processed.getContent().contains("![Flow](images/flow.png)"));
        Assert.assertTrue(processed.getContent().contains("节点A -> 节点B，吞吐量 $1000 QPS"));
        Assert.assertTrue(processed.getContent().contains("![Bad](images/bad.png)"));

        // Both original images persisted in MediaAssetStore even though one failed VLM
        Assert.assertNotNull(mediaStore.load("img-ok"));
        Assert.assertNotNull(mediaStore.load("img-fail"));
        Assert.assertEquals(2, mediaStore.listByDocument("doc-vlm").size());

        @SuppressWarnings("unchecked")
        List<RagMediaRef> refs = (List<RagMediaRef>) processed.getMetadata().get(RagMetadataKeys.MEDIA_REFS);
        Assert.assertEquals(2, refs.size());
        Assert.assertEquals("/api/rag/assets/img-ok", refs.get(0).getUrl());
        Assert.assertEquals("/api/rag/assets/img-fail", refs.get(1).getUrl());
        Assert.assertNotNull(refs.get(0).getVisualDescription());
        Assert.assertNull(refs.get(1).getVisualDescription());

        @SuppressWarnings("unchecked")
        List<String> warnings = (List<String>) processed.getMetadata().get(VisionDescriptionDocumentProcessor.WARNINGS_METADATA_KEY);
        Assert.assertNotNull(warnings);
        Assert.assertEquals(1, warnings.size());
        Assert.assertTrue(warnings.get(0).contains("img-fail"));
    }

    @Test
    public void pipelineShouldSupportPreviewRedactionParentChildLayoutAnchorsReindexDeleteAndRollback() throws Exception {
        InMemoryVectorStore vectorStore = new InMemoryVectorStore();
        InMemoryLexicalStore lexicalStore = new InMemoryLexicalStore();
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();
        RecordingEmbeddingService embeddingService = new RecordingEmbeddingService();
        embeddingService.failFirstCall.set(true);

        final String markdown = "# XR-3000 Guide\n\n"
                + "## Support\n\n"
                + "Contact ops@example.com with token sk-1234567890abcdef123456 for XR-3000 diagnostics.\n\n"
                + "![](images/wiring.png)\n";
        final RagBoundingBox textBbox = RagBoundingBox.fromNormalized1000(1, 50, 100, 900, 300);
        final RagBoundingBox imgBbox = RagBoundingBox.fromNormalized1000(1, 100, 350, 900, 750);

        DocumentLoader multimodalLoader = new DocumentLoader() {
            @Override
            public boolean supports(IngestionSource source) {
                return source != null && "multimodal".equals(source.getName());
            }

            @Override
            public LoadedDocument load(IngestionSource source) {
                int imgPos = markdown.indexOf("![](images/wiring.png)");
                return LoadedDocument.builder()
                        .content(markdown)
                        .sourceName("xr3000.pdf")
                        .mimeType("application/pdf")
                        .layoutBlocks(Arrays.asList(
                                LoadedLayoutBlock.builder()
                                        .type("text")
                                        .text("Contact ops@example.com with token")
                                        .pageNumber(Integer.valueOf(1))
                                        .bbox(textBbox)
                                        .charStart(Integer.valueOf(markdown.indexOf("Contact")))
                                        .charEnd(Integer.valueOf(imgPos))
                                        .build(),
                                LoadedLayoutBlock.builder()
                                        .type("image")
                                        .imageRef("images/wiring.png")
                                        .caption("Wiring Diagram")
                                        .pageNumber(Integer.valueOf(1))
                                        .bbox(imgBbox)
                                        .charStart(Integer.valueOf(imgPos))
                                        .charEnd(Integer.valueOf(imgPos + "![](images/wiring.png)".length()))
                                        .build()
                        ))
                        .assets(Collections.singletonList(MediaAsset.builder()
                                .assetId("wiring-01")
                                .fileName("wiring.png")
                                .mimeType("image/png")
                                .bytes(new byte[]{9, 8, 7})
                                .originalRef("images/wiring.png")
                                .caption("Wiring Diagram")
                                .pageNumber(Integer.valueOf(1))
                                .bbox(imgBbox)
                                .build()))
                        .build();
            }
        };

        Chunker parentChild = new ContextualPrefixChunker(
                new ParentChildChunker(
                        new MarkdownStructureChunker(500, 0),
                        new RecursiveTextChunker(120, 0)
                )
        );

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(embeddingService)
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .mediaAssetStore(mediaStore)
                .textRedactor(TextRedactor.standardPii())
                .defaultEmbeddingModel("text-embedding-3-small")
                .addDocumentLoader(multimodalLoader)
                .addDocumentLoader(new TextDocumentLoader())
                .defaultChunker(parentChild)
                .build();

        RagDocument docSpec = RagDocument.builder()
                .documentId("doc-xr-1")
                .title("XR-3000 Manual")
                .entityLabel("XR-3000 Pro")
                .entityKeys(Collections.singletonList("XR-3000 Pro"))
                .allowedRoles(Collections.singletonList("support"))
                .build();

        // 1. previewChunks: zero embeddings, zero store writes
        List<RagChunk> preview = pipeline.previewChunks(IngestionRequest.builder()
                .dataset("kb_ent")
                .document(docSpec)
                .source(IngestionSource.builder().name("multimodal").build())
                .build());
        Assert.assertTrue(preview.size() >= 2);
        Assert.assertEquals(0, embeddingService.embeddedTexts.size());
        Assert.assertNull(mediaStore.load("wiring-01"));
        Assert.assertTrue(chunkStore.listByDocument("kb_ent", "doc-xr-1").isEmpty());

        // 2. Full ingest with progress listener, retry, redaction, layout anchors, and parent/child separation
        final List<IngestionProgressEvent.Stage> stages = new CopyOnWriteArrayList<IngestionProgressEvent.Stage>();
        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_ent")
                .document(docSpec)
                .source(IngestionSource.builder().name("multimodal").build())
                .maxRetryAttempts(Integer.valueOf(3))
                .retryBackoffMs(Long.valueOf(5L))
                .progressListener(new IngestionProgressListener() {
                    @Override
                    public void onProgress(IngestionProgressEvent event) {
                        stages.add(event.getStage());
                    }
                })
                .build());

        Assert.assertTrue(stages.contains(IngestionProgressEvent.Stage.LOADING));
        Assert.assertTrue(stages.contains(IngestionProgressEvent.Stage.EXTRACTING_MEDIA));
        Assert.assertTrue(stages.contains(IngestionProgressEvent.Stage.CHUNKING));
        Assert.assertTrue(stages.contains(IngestionProgressEvent.Stage.EMBEDDING));
        Assert.assertTrue(stages.contains(IngestionProgressEvent.Stage.INDEXING));
        Assert.assertEquals(IngestionProgressEvent.Stage.COMPLETED, stages.get(stages.size() - 1));

        // Parents saved ONLY to DocumentChunkStore, NOT embedded/indexed in VectorStore or LexicalIndexStore
        Assert.assertTrue(result.getParentChunkCount() >= 1);
        Assert.assertEquals(result.getChunks().size() - result.getParentChunkCount(), result.getUpsertedCount());
        Assert.assertEquals(result.getUpsertedCount(), lexicalStore.chunksById.size());
        Assert.assertEquals(result.getChunks().size(), chunkStore.listByDocument("kb_ent", "doc-xr-1").size());
        Assert.assertNotNull(mediaStore.load("wiring-01"));
        Assert.assertEquals(1, result.getTrace().getMediaAssetCount());

        // PII redacted before reaching embedding service
        boolean sawRedacted = false;
        for (String embedded : embeddingService.embeddedTexts) {
            Assert.assertFalse("Email must be redacted before embedding", embedded.contains("ops@example.com"));
            Assert.assertFalse("API key must be redacted before embedding", embedded.contains("sk-1234567890abcdef123456"));
            if (embedded.contains("[REDACTED_EMAIL]") && embedded.contains("[REDACTED_KEY]")) {
                sawRedacted = true;
            }
        }
        Assert.assertTrue("Expected PII placeholders in embedded inputs", sawRedacted);

        // Layout anchors & media refs attached onto chunks
        boolean sawBbox = false;
        boolean sawMediaRef = false;
        for (RagChunk chunk : result.getChunks()) {
            if (chunk.getBboxes() != null && !chunk.getBboxes().isEmpty()) {
                sawBbox = true;
            }
            if (chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()) {
                sawMediaRef = true;
                Assert.assertEquals("/api/rag/assets/wiring-01", chunk.getMediaRefs().get(0).getUrl());
            }
        }
        Assert.assertTrue("Expected bounding boxes mapped onto chunks", sawBbox);
        Assert.assertTrue("Expected mediaRefs mapped onto chunks", sawMediaRef);

        // 3. Reindex with shorter content -> zero orphan chunks across all stores
        IngestionResult reindexed = pipeline.reindex(IngestionRequest.builder()
                .dataset("kb_ent")
                .document(RagDocument.builder().documentId("doc-xr-1").title("XR-3000 Short").build())
                .source(IngestionSource.text("Single short replacement paragraph."))
                .chunker(new RecursiveTextChunker(500, 0))
                .build());
        Assert.assertTrue(reindexed.getDeletedCount() > 0);
        Assert.assertEquals(1, reindexed.getUpsertedCount());
        Assert.assertEquals(1, lexicalStore.chunksById.size());
        Assert.assertEquals(1, chunkStore.listByDocument("kb_ent", "doc-xr-1").size());
        List<VectorSearchResult> vectorAfterReindex = vectorStore.search(VectorSearchRequest.builder()
                .dataset("kb_ent")
                .vector(Arrays.asList(1.0f, 1.0f))
                .topK(Integer.valueOf(20))
                .build());
        Assert.assertEquals(1, vectorAfterReindex.size());
        Assert.assertEquals("Single short replacement paragraph.", vectorAfterReindex.get(0).getContent());

        // 4. deleteDocument removes across all 4 stores
        Assert.assertTrue(pipeline.deleteDocument("kb_ent", "doc-xr-1"));
        Assert.assertTrue(lexicalStore.chunksById.isEmpty());
        Assert.assertTrue(chunkStore.listByDocument("kb_ent", "doc-xr-1").isEmpty());
        Assert.assertNull(mediaStore.load("wiring-01"));
        Assert.assertTrue(vectorStore.search(VectorSearchRequest.builder()
                .dataset("kb_ent")
                .vector(Arrays.asList(1.0f, 1.0f))
                .topK(Integer.valueOf(20))
                .build()).isEmpty());

        // 5. Partial dual-write failure rollback (LexicalIndexStore fails after VectorStore succeeds)
        lexicalStore.failUpsert.set(true);
        final List<IngestionProgressEvent.Stage> failedStages = new ArrayList<IngestionProgressEvent.Stage>();
        try {
            pipeline.ingest(IngestionRequest.builder()
                    .dataset("kb_ent")
                    .document(RagDocument.builder().documentId("doc-rollback").build())
                    .source(IngestionSource.text("Rollback verification text."))
                    .chunker(new RecursiveTextChunker(500, 0))
                    .progressListener(new IngestionProgressListener() {
                        @Override
                        public void onProgress(IngestionProgressEvent event) {
                            failedStages.add(event.getStage());
                        }
                    })
                    .build());
            Assert.fail("Expected lexical store failure to propagate");
        } catch (IOException expected) {
            Assert.assertEquals("Lexical index down", expected.getMessage());
        }
        Assert.assertTrue(failedStages.contains(IngestionProgressEvent.Stage.FAILED));
        // VectorStore records written before the lexical failure MUST be rolled back
        List<VectorSearchResult> remainingAfterRollback = vectorStore.search(VectorSearchRequest.builder()
                .dataset("kb_ent")
                .vector(Arrays.asList(1.0f, 1.0f))
                .topK(Integer.valueOf(10))
                .build());
        Assert.assertTrue("VectorStore records should be rolled back on lexical failure", remainingAfterRollback.isEmpty());
    }

    @Test
    public void pipelineShouldEmitDescribingImagesProgressAndSurfaceVisionWarningsInResultAndTrace() throws Exception {
        InMemoryVectorStore vectorStore = new InMemoryVectorStore();
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();
        RecordingEmbeddingService embeddingService = new RecordingEmbeddingService();

        IChatService failingVlm = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) throws Exception {
                throw new IOException("VLM unavailable");
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) throws Exception {
                throw new IOException("VLM unavailable");
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }
        };

        DocumentLoader loader = new DocumentLoader() {
            @Override
            public boolean supports(IngestionSource source) {
                return true;
            }

            @Override
            public LoadedDocument load(IngestionSource source) {
                return LoadedDocument.builder()
                        .content("# Visual Report\n\n![](images/chart.png)\n\nKey takeaway paragraph.")
                        .sourceName("visual.pdf")
                        .assets(Collections.singletonList(MediaAsset.builder()
                                .assetId("chart-01")
                                .fileName("chart.png")
                                .mimeType("image/png")
                                .bytes(new byte[]{1, 2, 3})
                                .originalRef("images/chart.png")
                                .caption("Quarterly Chart")
                                .pageNumber(Integer.valueOf(1))
                                .build()))
                        .build();
            }
        };

        VisionDescriptionDocumentProcessor visionProcessor = VisionDescriptionDocumentProcessor.builder()
                .chatService(failingVlm)
                .model("qwen-vl-max")
                .maxRetryAttempts(1)
                .retryBackoffMs(0L)
                .build();

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(embeddingService)
                .vectorStore(vectorStore)
                .mediaAssetStore(mediaStore)
                .defaultEmbeddingModel("text-embedding-3-small")
                .addDocumentLoader(loader)
                .addDocumentProcessor(visionProcessor)
                .defaultChunker(new RecursiveTextChunker(500, 0))
                .build();

        final List<IngestionProgressEvent.Stage> stages = new ArrayList<IngestionProgressEvent.Stage>();
        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_vision")
                .document(RagDocument.builder().documentId("doc-vis").build())
                .source(IngestionSource.builder().name("visual.pdf").build())
                .progressListener(new IngestionProgressListener() {
                    @Override
                    public void onProgress(IngestionProgressEvent event) {
                        stages.add(event.getStage());
                    }
                })
                .build());

        Assert.assertTrue(stages.contains(IngestionProgressEvent.Stage.DESCRIBING_IMAGES));
        Assert.assertEquals(IngestionProgressEvent.Stage.COMPLETED, stages.get(stages.size() - 1));
        Assert.assertEquals(1, result.getUpsertedCount());
        Assert.assertEquals(1, result.getWarnings().size());
        Assert.assertEquals(1, result.getTrace().getWarnings().size());
        Assert.assertTrue(result.getWarnings().get(0).contains("chart-01"));
        Assert.assertTrue(result.getTrace().getVisionDurationMs() >= 0L);
        Assert.assertEquals(1, result.getTrace().getMediaAssetCount());
        // Pipeline persisted the asset even though visionProcessor had no mediaAssetStore configured
        Assert.assertNotNull(mediaStore.load("chart-01"));
        Assert.assertEquals("/api/rag/assets/chart-01", result.getChunks().get(0).getMediaRefs().get(0).getUrl());
    }

    @Test
    public void pipelineShouldScopeMediaDeletionByDatasetAndPreserveExistingDataOnFailedReplace() throws Exception {
        InMemoryMediaAssetStore memStore = new InMemoryMediaAssetStore();
        Path tempDir = Files.createTempDirectory("ai4j-media-ds-");
        LocalFileMediaAssetStore fileStore = new LocalFileMediaAssetStore(tempDir);

        // 1. Dataset-scoped media deletion must never touch another dataset sharing the same documentId
        for (MediaAssetStore store : Arrays.<MediaAssetStore>asList(memStore, fileStore)) {
            store.save(MediaAsset.builder()
                    .assetId("asset-ds-a")
                    .dataset("ds-a")
                    .documentId("shared-doc")
                    .mimeType("image/png")
                    .bytes(new byte[]{1, 2})
                    .build());
            store.save(MediaAsset.builder()
                    .assetId("asset-ds-b")
                    .dataset("ds-b")
                    .documentId("shared-doc")
                    .mimeType("image/png")
                    .bytes(new byte[]{3, 4})
                    .build());
            Assert.assertTrue(store.deleteByDocument("ds-a", "shared-doc"));
            Assert.assertNull("ds-a asset should be deleted", store.load("asset-ds-a"));
            Assert.assertNotNull("ds-b asset with same documentId must remain untouched", store.load("asset-ds-b"));
        }

        // 2. End-to-end IngestionPipeline.deleteDocument scopes media asset deletion by dataset
        final AtomicBoolean failVectorUpsert = new AtomicBoolean(false);
        final InMemoryVectorStore delegateVectorStore = new InMemoryVectorStore();
        VectorStore toggleableVectorStore = new VectorStore() {
            @Override
            public int upsert(VectorUpsertRequest request) throws Exception {
                if (failVectorUpsert.get()) {
                    throw new IOException("Vector store outage during upsert");
                }
                return delegateVectorStore.upsert(request);
            }

            @Override
            public List<VectorSearchResult> search(VectorSearchRequest request) throws Exception {
                return delegateVectorStore.search(request);
            }

            @Override
            public boolean delete(VectorDeleteRequest request) throws Exception {
                return delegateVectorStore.delete(request);
            }

            @Override
            public boolean exists(VectorExistsRequest request) throws Exception {
                return delegateVectorStore.exists(request);
            }

            @Override
            public VectorStoreCapabilities capabilities() {
                return delegateVectorStore.capabilities();
            }
        };

        InMemoryLexicalStore lexicalStore = new InMemoryLexicalStore();
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        InMemoryMediaAssetStore pipelineMediaStore = new InMemoryMediaAssetStore();
        RecordingEmbeddingService embeddingService = new RecordingEmbeddingService();

        DocumentLoader assetLoader = new DocumentLoader() {
            @Override
            public boolean supports(IngestionSource source) {
                return source != null && source.getName() != null && source.getName().startsWith("with-asset:");
            }

            @Override
            public LoadedDocument load(IngestionSource source) {
                String assetId = source.getName().substring("with-asset:".length());
                return LoadedDocument.builder()
                        .content("Document body referencing " + assetId)
                        .assets(Collections.singletonList(MediaAsset.builder()
                                .assetId(assetId)
                                .mimeType("image/png")
                                .bytes(new byte[]{7, 8, 9})
                                .originalRef("images/" + assetId + ".png")
                                .build()))
                        .build();
            }
        };

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(embeddingService)
                .vectorStore(toggleableVectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .mediaAssetStore(pipelineMediaStore)
                .defaultEmbeddingModel("embed-v1")
                .addDocumentLoader(assetLoader)
                .addDocumentLoader(new TextDocumentLoader())
                .defaultChunker(new RecursiveTextChunker(500, 0))
                .build();

        pipeline.ingest(IngestionRequest.builder()
                .dataset("tenant-a")
                .document(RagDocument.builder().documentId("doc-shared").build())
                .source(IngestionSource.builder().name("with-asset:img-a-v1").build())
                .build());
        pipeline.ingest(IngestionRequest.builder()
                .dataset("tenant-b")
                .document(RagDocument.builder().documentId("doc-shared").build())
                .source(IngestionSource.builder().name("with-asset:img-b-v1").build())
                .build());

        // 3. Failed replaceExisting=true MUST preserve old index records and old media assets, and clean up newly persisted media
        failVectorUpsert.set(true);
        try {
            pipeline.reindex(IngestionRequest.builder()
                    .dataset("tenant-a")
                    .document(RagDocument.builder().documentId("doc-shared").build())
                    .source(IngestionSource.builder().name("with-asset:img-a-v2-failed").build())
                    .build());
            Assert.fail("Expected vectorStore.upsert outage to propagate");
        } catch (IOException expected) {
            Assert.assertEquals("Vector store outage during upsert", expected.getMessage());
        } finally {
            failVectorUpsert.set(false);
        }

        // Old records in vector, lexical, chunk, and media stores MUST still be intact!
        Assert.assertEquals(1, delegateVectorStore.search(VectorSearchRequest.builder()
                .dataset("tenant-a").vector(Arrays.asList(1.0f, 1.0f)).topK(10).build()).size());
        Assert.assertEquals(1, chunkStore.listByDocument("tenant-a", "doc-shared").size());
        Assert.assertTrue(chunkStore.listByDocument("tenant-a", "doc-shared").get(0).getContent().contains("img-a-v1"));
        Assert.assertNotNull("Original media asset must survive failed reindex", pipelineMediaStore.load("img-a-v1"));
        Assert.assertNull("Newly persisted media asset from failed reindex must be rolled back",
                pipelineMediaStore.load("img-a-v2-failed"));

        // 4. Successful replaceExisting=true replaces content and cleans up stale old media asset
        pipeline.reindex(IngestionRequest.builder()
                .dataset("tenant-a")
                .document(RagDocument.builder().documentId("doc-shared").build())
                .source(IngestionSource.builder().name("with-asset:img-a-v2").build())
                .build());
        Assert.assertNull("Stale media asset should be removed after successful reindex", pipelineMediaStore.load("img-a-v1"));
        Assert.assertNotNull(pipelineMediaStore.load("img-a-v2"));
        Assert.assertNotNull("tenant-b asset must be unaffected by tenant-a reindex", pipelineMediaStore.load("img-b-v1"));

        // 5. deleteDocument on tenant-a must not delete tenant-b's media asset with same documentId
        Assert.assertTrue(pipeline.deleteDocument("tenant-a", "doc-shared"));
        Assert.assertNull(pipelineMediaStore.load("img-a-v2"));
        Assert.assertNotNull("tenant-b media asset must survive tenant-a deleteDocument", pipelineMediaStore.load("img-b-v1"));
    }

    @Test
    public void vectorStoreDocumentChunkStoreShouldRespectFixedDimensionStores() throws Exception {
        final InMemoryVectorStore delegate = new InMemoryVectorStore();
        final int requiredDim = 4;
        VectorStore fixedDimStore = new VectorStore() {
            @Override
            public int upsert(VectorUpsertRequest request) throws Exception {
                for (VectorRecord record : request.getRecords()) {
                    if (record.getVector() == null || record.getVector().size() != requiredDim) {
                        throw new IllegalArgumentException("Expected dimension " + requiredDim
                                + " but got " + (record.getVector() == null ? 0 : record.getVector().size()));
                    }
                }
                return delegate.upsert(request);
            }

            @Override
            public List<VectorSearchResult> search(VectorSearchRequest request) throws Exception {
                if (request.getVector() == null || request.getVector().size() != requiredDim) {
                    throw new IllegalArgumentException("Expected query dimension " + requiredDim);
                }
                return delegate.search(request);
            }

            @Override
            public boolean delete(VectorDeleteRequest request) throws Exception {
                return delegate.delete(request);
            }

            @Override
            public Integer vectorDimension(String dataset) {
                return Integer.valueOf(requiredDim);
            }

            @Override
            public VectorStoreCapabilities capabilities() {
                return delegate.capabilities();
            }
        };

        // 1. Auto-detect via VectorStore.vectorDimension()
        VectorStoreDocumentChunkStore autoStore = new VectorStoreDocumentChunkStore(fixedDimStore);
        Assert.assertEquals(requiredDim, autoStore.resolveSentinelDimension("kb"));
        autoStore.save("kb", Collections.singletonList(RagChunk.builder()
                .chunkId("c-1").documentId("d-1").content("fixed dim content").build()));
        RagChunk loaded = autoStore.getById("kb", "c-1");
        Assert.assertNotNull(loaded);
        Assert.assertEquals("fixed dim content", loaded.getContent());
        Assert.assertNull(loaded.getChunkRole());

        // 2. Explicit sentinel dimension constructor
        VectorStoreDocumentChunkStore explicitStore = new VectorStoreDocumentChunkStore(fixedDimStore, 4);
        Assert.assertEquals(4, explicitStore.resolveSentinelDimension("kb2"));

        // 3. Dimension observed from first ingested vector when VectorStore does not report vectorDimension()
        final InMemoryVectorStore delegate2 = new InMemoryVectorStore();
        VectorStore opaqueFixedStore = new VectorStore() {
            @Override
            public int upsert(VectorUpsertRequest request) throws Exception {
                for (VectorRecord record : request.getRecords()) {
                    if (record.getVector() == null || record.getVector().size() != 2) {
                        throw new IllegalArgumentException("Fixed dim 2 required");
                    }
                }
                return delegate2.upsert(request);
            }

            @Override
            public List<VectorSearchResult> search(VectorSearchRequest request) throws Exception {
                if (request.getVector() == null || request.getVector().size() != 2) {
                    throw new IllegalArgumentException("Fixed dim 2 required");
                }
                return delegate2.search(request);
            }

            @Override
            public boolean delete(VectorDeleteRequest request) throws Exception {
                return delegate2.delete(request);
            }

            @Override
            public VectorStoreCapabilities capabilities() {
                return delegate2.capabilities();
            }
        };
        VectorStoreDocumentChunkStore observedStore = new VectorStoreDocumentChunkStore(opaqueFixedStore);
        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(new RecordingEmbeddingService())
                .vectorStore(opaqueFixedStore)
                .documentChunkStore(observedStore)
                .defaultEmbeddingModel("embed-2d")
                .build();
        pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_obs")
                .document(RagDocument.builder().documentId("doc-obs").build())
                .source(IngestionSource.text("hello fixed dim"))
                .build());
        Assert.assertEquals(2, observedStore.resolveSentinelDimension("kb_obs"));
        Assert.assertEquals(1, observedStore.listByDocument("kb_obs", "doc-obs").size());
    }

    @Test
    public void pipelineReplaceRollbackShouldRestoreV1VectorsWithoutLeavingDirtyV2() throws Exception {
        InMemoryVectorStore vectorStore = new InMemoryVectorStore();
        InMemoryLexicalStore lexicalStore = new InMemoryLexicalStore();
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        IEmbeddingService versionedEmbed = new IEmbeddingService() {
            @Override
            public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
                return embedding(embeddingReq);
            }

            @Override
            @SuppressWarnings("unchecked")
            public EmbeddingResponse embedding(Embedding embeddingReq) {
                List<String> texts = (List<String>) embeddingReq.getInput();
                List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(texts.size());
                for (int i = 0; i < texts.size(); i++) {
                    boolean isV2 = texts.get(i).contains("V2");
                    data.add(EmbeddingObject.builder()
                            .index(Integer.valueOf(i))
                            .object("embedding")
                            .embedding(isV2 ? Arrays.asList(0.0f, 1.0f) : Arrays.asList(1.0f, 0.0f))
                            .build());
                }
                return EmbeddingResponse.builder().object("list").model(embeddingReq.getModel()).data(data).build();
            }
        };

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(versionedEmbed)
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .defaultEmbeddingModel("embed-v1")
                .defaultChunker(new RecursiveTextChunker(500, 0))
                .build();

        pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_rb")
                .document(RagDocument.builder().documentId("doc-rb").build())
                .source(IngestionSource.text("V1 original authoritative text"))
                .build());

        // Trigger lexical failure during replaceExisting=true when v2 reuses the exact same chunkId (doc-rb#chunk-0)
        lexicalStore.failUpsert.set(true);
        try {
            pipeline.reindex(IngestionRequest.builder()
                    .dataset("kb_rb")
                    .document(RagDocument.builder().documentId("doc-rb").build())
                    .source(IngestionSource.text("V2 dirty replacement text"))
                    .build());
            Assert.fail("Expected lexical failure during reindex");
        } catch (IOException expected) {
            Assert.assertEquals("Lexical index down", expected.getMessage());
        } finally {
            lexicalStore.failUpsert.set(false);
        }

        List<VectorSearchResult> hits = vectorStore.search(VectorSearchRequest.builder()
                .dataset("kb_rb")
                .vector(Arrays.asList(1.0f, 0.0f))
                .topK(Integer.valueOf(10))
                .includeVector(Boolean.TRUE)
                .build());
        Assert.assertEquals(1, hits.size());
        Assert.assertEquals("doc-rb#chunk-0", hits.get(0).getId());
        Assert.assertEquals("V1 original authoritative text", hits.get(0).getContent());
        Assert.assertEquals(Arrays.asList(1.0f, 0.0f), hits.get(0).getVector());
    }

    @Test
    public void pipelinePostCommitAssetCleanupFailureShouldNotDeleteNewlyCommittedAssets() throws Exception {
        InMemoryVectorStore vectorStore = new InMemoryVectorStore();
        final InMemoryMediaAssetStore delegateMedia = new InMemoryMediaAssetStore();
        final AtomicBoolean failDeleteStale = new AtomicBoolean(false);
        MediaAssetStore flakyDeleteMediaStore = new MediaAssetStore() {
            @Override
            public RagMediaRef save(MediaAsset asset) {
                return delegateMedia.save(asset);
            }

            @Override
            public MediaAsset load(String assetId) {
                return delegateMedia.load(assetId);
            }

            @Override
            public List<RagMediaRef> listByDocument(String documentId) {
                return delegateMedia.listByDocument(documentId);
            }

            @Override
            public List<RagMediaRef> listByDocument(String dataset, String documentId) {
                return delegateMedia.listByDocument(dataset, documentId);
            }

            @Override
            public boolean deleteByDocument(String documentId) {
                return delegateMedia.deleteByDocument(documentId);
            }

            @Override
            public boolean deleteByDocument(String dataset, String documentId) {
                return delegateMedia.deleteByDocument(dataset, documentId);
            }

            @Override
            public boolean deleteByIds(List<String> assetIds) throws Exception {
                if (failDeleteStale.get() && assetIds != null && assetIds.contains("old-img")) {
                    throw new IOException("Transient media delete error");
                }
                return delegateMedia.deleteByIds(assetIds);
            }

            @Override
            public String resolveUrl(String assetId) {
                return delegateMedia.resolveUrl(assetId);
            }
        };

        DocumentLoader assetLoader = new DocumentLoader() {
            @Override
            public boolean supports(IngestionSource source) {
                return source != null && source.getName() != null && source.getName().startsWith("asset:");
            }

            @Override
            public LoadedDocument load(IngestionSource source) {
                String id = source.getName().substring("asset:".length());
                return LoadedDocument.builder()
                        .content("Body referencing " + id)
                        .assets(Collections.singletonList(MediaAsset.builder()
                                .assetId(id).mimeType("image/png").bytes(new byte[]{1, 2}).originalRef(id + ".png").build()))
                        .build();
            }
        };

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(new RecordingEmbeddingService())
                .vectorStore(vectorStore)
                .mediaAssetStore(flakyDeleteMediaStore)
                .defaultEmbeddingModel("embed-v1")
                .addDocumentLoader(assetLoader)
                .build();

        pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_media")
                .document(RagDocument.builder().documentId("doc-m").build())
                .source(IngestionSource.builder().name("asset:old-img").build())
                .build());

        failDeleteStale.set(true);
        IngestionResult result = pipeline.reindex(IngestionRequest.builder()
                .dataset("kb_media")
                .document(RagDocument.builder().documentId("doc-m").build())
                .source(IngestionSource.builder().name("asset:new-img").build())
                .build());

        Assert.assertEquals(1, result.getUpsertedCount());
        Assert.assertNotNull("Newly committed asset must NEVER be deleted if stale cleanup fails",
                delegateMedia.load("new-img"));
        Assert.assertFalse("Stale cleanup failure should be surfaced as a warning", result.getWarnings().isEmpty());
    }

    @Test
    public void pipelineReplaceExistingWithZeroChunksShouldStillDeleteOldDocument() throws Exception {
        InMemoryVectorStore vectorStore = new InMemoryVectorStore();
        InMemoryLexicalStore lexicalStore = new InMemoryLexicalStore();
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(new RecordingEmbeddingService())
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .mediaAssetStore(mediaStore)
                .defaultEmbeddingModel("embed-v1")
                .build();

        pipeline.ingest(IngestionRequest.builder()
                .dataset("kb_empty")
                .document(RagDocument.builder().documentId("doc-empty").build())
                .source(IngestionSource.text("Initial indexed content."))
                .build());
        mediaStore.save(MediaAsset.builder()
                .assetId("img-old").dataset("kb_empty").documentId("doc-empty").bytes(new byte[]{9}).build());

        IngestionResult replaced = pipeline.reindex(IngestionRequest.builder()
                .dataset("kb_empty")
                .document(RagDocument.builder().documentId("doc-empty").build())
                .source(IngestionSource.text("Non-empty content that yields 0 chunks"))
                .chunker(new Chunker() {
                    @Override
                    public List<RagChunk> chunk(RagDocument document, String content) {
                        return Collections.emptyList();
                    }
                })
                .build());

        Assert.assertEquals(0, replaced.getUpsertedCount());
        Assert.assertTrue("Old chunks should be reported as deleted", replaced.getDeletedCount() > 0);
        Assert.assertTrue(vectorStore.search(VectorSearchRequest.builder()
                .dataset("kb_empty").vector(Arrays.asList(1f, 1f)).topK(10).build()).isEmpty());
        Assert.assertTrue(lexicalStore.chunksById.isEmpty());
        Assert.assertTrue(chunkStore.listByDocument("kb_empty", "doc-empty").isEmpty());
        Assert.assertNull(mediaStore.load("img-old"));
    }

    @Test
    public void previewChunksShouldSkipVlmAndMediaStoreWritesAndBuilderAddShouldKeepDefaults() throws Exception {
        final AtomicInteger vlmCalls = new AtomicInteger(0);
        IChatService trackingVlm = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                vlmCalls.incrementAndGet();
                return null;
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                vlmCalls.incrementAndGet();
                return null;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }
        };

        Path mediaDir = temporaryFolder.newFolder("preview-media-zero").toPath();
        LocalFileMediaAssetStore mediaStore = new LocalFileMediaAssetStore(mediaDir);
        VisionDescriptionDocumentProcessor visionProcessor = VisionDescriptionDocumentProcessor.builder()
                .chatService(trackingVlm)
                .model("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .build();

        DocumentLoader customLoader = new DocumentLoader() {
            @Override
            public boolean supports(IngestionSource source) {
                return source != null && "preview-visual.pdf".equals(source.getName());
            }

            @Override
            public LoadedDocument load(IngestionSource source) {
                return LoadedDocument.builder()
                        .content("Line 1\r\n\r\n\r\nLine 2\n![](fig1.png)")
                        .sourceName("preview-visual.pdf")
                        .assets(Collections.singletonList(MediaAsset.builder()
                                .assetId("preview-img-1").bytes(new byte[]{1, 2, 3}).originalRef("fig1.png").build()))
                        .build();
            }
        };

        IngestionPipeline pipeline = IngestionPipeline.builder()
                .embeddingService(new RecordingEmbeddingService())
                .vectorStore(new InMemoryVectorStore())
                .mediaAssetStore(mediaStore)
                .defaultEmbeddingModel("embed-v1")
                .addDocumentLoader(customLoader)
                .addDocumentProcessor(visionProcessor)
                .addMetadataEnricher(new MetadataEnricher() {
                    @Override
                    public void enrich(RagDocument document, RagChunk chunk, Map<String, Object> metadata) {
                        metadata.put("customEnriched", Boolean.TRUE);
                    }
                })
                .build();

        // 1. previewChunks MUST skip VLM and write nothing to mediaAssetStore
        List<RagChunk> preview = pipeline.previewChunks(IngestionRequest.builder()
                .dataset("kb_preview")
                .document(RagDocument.builder().documentId("doc-prev").tenant("acme").build())
                .source(IngestionSource.builder().name("preview-visual.pdf").build())
                .build());
        Assert.assertEquals(1, preview.size());
        Assert.assertEquals("previewChunks must never invoke VLM", 0, vlmCalls.get());
        Assert.assertNull("previewChunks must never write to mediaAssetStore", mediaStore.load("preview-img-1"));
        Assert.assertEquals("Media dir must remain empty", 0, mediaDir.toFile().list().length);

        // 2. Builder .addDocumentProcessor / .addMetadataEnricher / .addDocumentLoader MUST retain defaults
        Assert.assertFalse("Default WhitespaceNormalizingDocumentProcessor must still run",
                preview.get(0).getContent().contains("\r\n"));
        Assert.assertEquals("DefaultMetadataEnricher must still populate tenant",
                "acme", preview.get(0).getMetadata().get(RagMetadataKeys.TENANT));
        Assert.assertEquals("Custom enricher must also run",
                Boolean.TRUE, preview.get(0).getMetadata().get("customEnriched"));

        // Plain inline text must still work via retained default TextDocumentLoader!
        List<RagChunk> plainPreview = pipeline.previewChunks(IngestionRequest.builder()
                .dataset("kb_preview")
                .source(IngestionSource.text("Plain inline text handled by default TextDocumentLoader"))
                .build());
        Assert.assertEquals(1, plainPreview.size());
    }

    private static byte[] buildMinerUZip(String markdown, String contentList, String imgName, byte[] imgBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("full.md"));
            zos.write(markdown.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("sample_content_list.json"));
            zos.write(contentList.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry(imgName));
            zos.write(imgBytes);
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static final class RecordingEmbeddingService implements IEmbeddingService {
        private final List<String> embeddedTexts = new ArrayList<String>();
        private final AtomicBoolean failFirstCall = new AtomicBoolean(false);

        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) throws Exception {
            return embedding(embeddingReq);
        }

        @Override
        @SuppressWarnings("unchecked")
        public EmbeddingResponse embedding(Embedding embeddingReq) throws Exception {
            if (failFirstCall.compareAndSet(true, false)) {
                throw new IOException("Transient embedding rate limit");
            }
            Object input = embeddingReq.getInput();
            List<String> texts = input instanceof List
                    ? (List<String>) input
                    : Collections.singletonList(String.valueOf(input));
            embeddedTexts.addAll(texts);
            List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                data.add(EmbeddingObject.builder()
                        .index(Integer.valueOf(i))
                        .object("embedding")
                        .embedding(Arrays.asList(1.0f, 1.0f))
                        .build());
            }
            return EmbeddingResponse.builder()
                    .object("list")
                    .model(embeddingReq.getModel())
                    .data(data)
                    .build();
        }
    }

    private static final class InMemoryLexicalStore implements LexicalIndexStore {
        private final Map<String, RagChunk> chunksById = new LinkedHashMap<String, RagChunk>();
        private final AtomicBoolean failUpsert = new AtomicBoolean(false);

        @Override
        public int upsert(String dataset, List<RagChunk> chunks) throws Exception {
            if (failUpsert.get()) {
                throw new IOException("Lexical index down");
            }
            int count = 0;
            for (RagChunk chunk : chunks) {
                chunksById.put(chunk.getChunkId(), chunk);
                count++;
            }
            return count;
        }

        @Override
        public boolean deleteByDocument(String dataset, String documentId) {
            List<String> toRemove = new ArrayList<String>();
            for (Map.Entry<String, RagChunk> entry : chunksById.entrySet()) {
                if (documentId.equals(entry.getValue().getDocumentId())) {
                    toRemove.add(entry.getKey());
                }
            }
            for (String id : toRemove) {
                chunksById.remove(id);
            }
            return !toRemove.isEmpty();
        }

        @Override
        public boolean deleteByIds(String dataset, List<String> chunkIds) {
            boolean removed = false;
            for (String id : chunkIds) {
                if (chunksById.remove(id) != null) {
                    removed = true;
                }
            }
            return removed;
        }

        @Override
        public boolean deleteDataset(String dataset) {
            boolean had = !chunksById.isEmpty();
            chunksById.clear();
            return had;
        }

        @Override
        public List<RagHit> search(RagQuery query) {
            return Collections.emptyList();
        }
    }

    /**
     * Minimal VectorStore declaring NO metadataFilter, NO metadataLookup, and NO deleteByFilter,
     * used to verify VectorStoreDocumentChunkStore's graceful fallback paths.
     */
    private static final class MinimalVectorStore implements VectorStore {
        private final Map<String, VectorRecord> records = new LinkedHashMap<String, VectorRecord>();

        @Override
        public int upsert(VectorUpsertRequest request) {
            int count = 0;
            for (VectorRecord r : request.getRecords()) {
                records.put(r.getId(), r);
                count++;
            }
            return count;
        }

        @Override
        public List<VectorSearchResult> search(VectorSearchRequest request) {
            List<VectorSearchResult> out = new ArrayList<VectorSearchResult>();
            for (VectorRecord r : records.values()) {
                out.add(VectorSearchResult.builder()
                        .id(r.getId())
                        .score(Float.valueOf(1.0f))
                        .content(r.getContent())
                        .metadata(r.getMetadata())
                        .build());
            }
            return out;
        }

        @Override
        public boolean delete(VectorDeleteRequest request) {
            if (request.getIds() == null) {
                return false;
            }
            Set<String> ids = new LinkedHashSet<String>(request.getIds());
            boolean removed = false;
            for (String id : ids) {
                if (records.remove(id) != null) {
                    removed = true;
                }
            }
            return removed;
        }

        @Override
        public VectorStoreCapabilities capabilities() {
            return VectorStoreCapabilities.builder()
                    .dataset(true)
                    .metadataFilter(false)
                    .metadataLookup(false)
                    .deleteByFilter(false)
                    .returnStoredVector(false)
                    .build();
        }
    }
}
