package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

public class ComposableChunkersTest {

    @Test
    public void markdownStructureChunkerShouldTrackHeadingsAndKeepCodeBlocksAndSmallTablesAtomic() {
        String markdown = "# Product Manual\n\n"
                + "## Installation\n\n"
                + "### Linux Setup\n\n"
                + "Run the following script:\n\n"
                + "```bash\n"
                + "# Not a markdown heading\n"
                + "echo \"install start\"\n"
                + "echo \"install done\"\n"
                + "```\n\n"
                + "## Specifications\n\n"
                + "| Parameter | Value |\n"
                + "| --- | --- |\n"
                + "| Power | 50W |\n"
                + "| Weight | 1.2kg |\n";

        RagDocument doc = RagDocument.builder().documentId("doc-md").build();
        MarkdownStructureChunker chunker = new MarkdownStructureChunker(180, 20);
        List<RagChunk> chunks = chunker.chunk(doc, markdown);

        Assert.assertTrue(chunks.size() >= 3);

        RagChunk codeChunk = null;
        RagChunk tableChunk = null;
        for (RagChunk chunk : chunks) {
            Assert.assertEquals(MarkdownStructureChunker.STRATEGY, chunk.getChunkStrategy());
            Assert.assertNotNull(chunk.getCharStart());
            Assert.assertNotNull(chunk.getCharEnd());
            Assert.assertTrue(chunk.getCharEnd().intValue() >= chunk.getCharStart().intValue());
            if (chunk.getContent().contains("```bash")) {
                codeChunk = chunk;
            }
            if (chunk.getContent().contains("| Power | 50W |")) {
                tableChunk = chunk;
            }
        }

        Assert.assertNotNull(codeChunk);
        Assert.assertEquals("Linux Setup", codeChunk.getSectionTitle());
        Assert.assertEquals(Arrays.asList("Product Manual", "Installation", "Linux Setup"), codeChunk.getSectionPath());
        Assert.assertTrue(codeChunk.getContent().contains("# Not a markdown heading"));
        Assert.assertTrue(codeChunk.getContent().contains("echo \"install done\""));
        Assert.assertEquals(ChunkRole.STANDALONE, codeChunk.getChunkRole());

        Assert.assertNotNull(tableChunk);
        Assert.assertEquals("Specifications", tableChunk.getSectionTitle());
        Assert.assertEquals(Arrays.asList("Product Manual", "Specifications"), tableChunk.getSectionPath());
        Assert.assertEquals(ChunkRole.TABLE, tableChunk.getChunkRole());
        Assert.assertTrue(tableChunk.getContent().contains("| Parameter | Value |"));
        Assert.assertTrue(tableChunk.getContent().contains("| Weight | 1.2kg |"));
    }

    @Test
    public void markdownStructureChunkerShouldSplitOversizedSectionWithOverlap() {
        StringBuilder sb = new StringBuilder("# Long Section\n\n");
        for (int i = 1; i <= 15; i++) {
            sb.append("Sentence number ").append(i).append(" describes enterprise RAG chunking behavior. ");
        }
        MarkdownStructureChunker chunker = new MarkdownStructureChunker(140, 30);
        List<RagChunk> chunks = chunker.chunk(RagDocument.builder().documentId("doc-long").build(), sb.toString());

        Assert.assertTrue(chunks.size() >= 3);
        for (RagChunk chunk : chunks) {
            Assert.assertEquals("Long Section", chunk.getSectionTitle());
            Assert.assertEquals(Collections.singletonList("Long Section"), chunk.getSectionPath());
            Assert.assertEquals(MarkdownStructureChunker.STRATEGY, chunk.getChunkStrategy());
        }
    }

    @Test
    public void tableAwareChunkerShouldKeepSmallTableWholeAndRepeatHeaderForLargeTables() throws Exception {
        StringBuilder largeTable = new StringBuilder();
        largeTable.append("Intro paragraph before the pricing table.\n\n");
        largeTable.append("| Model | Tier | Price |\n");
        largeTable.append("| --- | --- | --- |\n");
        for (int i = 1; i <= 8; i++) {
            largeTable.append("| XR-").append(i).append("000 | Enterprise | $").append(i * 100).append(" |\n");
        }
        largeTable.append("\nClosing notes after the table.");

        TableAwareChunker chunker = new TableAwareChunker(180, 3, new RecursiveTextChunker(500, 0));
        List<RagChunk> chunks = chunker.chunk(RagDocument.builder().documentId("doc-tbl").build(), largeTable.toString());

        List<RagChunk> tableChunks = new ArrayList<RagChunk>();
        List<RagChunk> proseChunks = new ArrayList<RagChunk>();
        for (RagChunk chunk : chunks) {
            if (chunk.getChunkRole() == ChunkRole.TABLE) {
                tableChunks.add(chunk);
            } else {
                proseChunks.add(chunk);
            }
        }

        Assert.assertEquals(2, proseChunks.size());
        Assert.assertTrue(proseChunks.get(0).getContent().contains("Intro paragraph"));
        Assert.assertTrue(proseChunks.get(1).getContent().contains("Closing notes"));

        Assert.assertEquals(3, tableChunks.size());
        for (RagChunk tc : tableChunks) {
            Assert.assertEquals(TableAwareChunker.STRATEGY, tc.getChunkStrategy());
            Assert.assertTrue("Split table chunk must begin with header",
                    tc.getContent().startsWith("| Model | Tier | Price |\n| --- | --- | --- |\n"));
        }
        Assert.assertTrue(tableChunks.get(0).getContent().contains("XR-1000"));
        Assert.assertTrue(tableChunks.get(2).getContent().contains("XR-8000"));

        // Small table stays intact as a single TABLE chunk
        String small = "| A | B |\n| --- | --- |\n| 1 | 2 |\n| 3 | 4 |";
        List<RagChunk> smallChunks = new TableAwareChunker(500, 20, new RecursiveTextChunker(500, 0))
                .chunk(RagDocument.builder().documentId("doc-small").build(), small);
        Assert.assertEquals(1, smallChunks.size());
        Assert.assertEquals(ChunkRole.TABLE, smallChunks.get(0).getChunkRole());
    }

    @Test
    public void delimiterQaChunkerShouldSplitQaHeadingsAndCustomDelimiters() {
        String faq = "Q1: 如何申请年假？\nA1: 登录 OA 系统提交年假单，提前三天审批。\n\n"
                + "Q2: 差旅报销标准是多少？\nA2: 一线城市住宿上限 600 元/晚。\n\n"
                + "问3：电脑故障如何报修？\n答3：在 IT 工单平台登记资产编号。";

        DelimiterQaChunker qaChunker = DelimiterQaChunker.byQaHeadings();
        List<RagChunk> qaChunks = qaChunker.chunk(RagDocument.builder().documentId("doc-faq").build(), faq);

        Assert.assertEquals(3, qaChunks.size());
        for (RagChunk chunk : qaChunks) {
            Assert.assertEquals(ChunkRole.QA, chunk.getChunkRole());
            Assert.assertEquals(DelimiterQaChunker.STRATEGY, chunk.getChunkStrategy());
            Assert.assertNotNull(chunk.getSectionTitle());
        }
        Assert.assertTrue(qaChunks.get(0).getContent().contains("Q1: 如何申请年假？"));
        Assert.assertTrue(qaChunks.get(0).getContent().contains("提前三天审批"));
        Assert.assertTrue(qaChunks.get(2).getContent().contains("问3：电脑故障如何报修？"));

        String policy = "Clause 1: Data retention is 3 years.\n===\nClause 2: Encryption at rest is required.";
        List<RagChunk> policyChunks = DelimiterQaChunker.byDelimiter("(?m)^===+$")
                .chunk(RagDocument.builder().documentId("doc-policy").build(), policy);
        Assert.assertEquals(2, policyChunks.size());
        Assert.assertEquals(ChunkRole.QA, policyChunks.get(0).getChunkRole());
        Assert.assertEquals("Clause 1: Data retention is 3 years.", policyChunks.get(0).getContent());
        Assert.assertEquals("Clause 2: Encryption at rest is required.", policyChunks.get(1).getContent());
    }

    @Test
    public void tabularSchemaChunkerShouldEmitSchemaSummaryForLargeCsvAndFallbackForSmallTable() throws Exception {
        StringBuilder csv = new StringBuilder("sku,product,region,revenue\n");
        for (int i = 1; i <= 60; i++) {
            csv.append("SKU-").append(i).append(",Widget ").append(i).append(",APAC,").append(i * 1000).append('\n');
        }
        RagDocument doc = RagDocument.builder()
                .documentId("doc-csv")
                .sourceName("q4_sales.csv")
                .title("Q4 Sales Report")
                .build();

        TabularSchemaChunker chunker = new TabularSchemaChunker(50, 3);
        List<RagChunk> chunks = chunker.chunk(doc, csv.toString());

        Assert.assertEquals(1, chunks.size());
        RagChunk schema = chunks.get(0);
        Assert.assertEquals(ChunkRole.SCHEMA, schema.getChunkRole());
        Assert.assertEquals(TabularSchemaChunker.STRATEGY, schema.getChunkStrategy());
        Assert.assertTrue(schema.getContent().contains("Q4 Sales Report"));
        Assert.assertTrue(schema.getContent().contains("Total Rows: 60"));
        Assert.assertTrue(schema.getContent().contains("sku, product, region, revenue"));
        Assert.assertTrue(schema.getContent().contains("SKU-1"));
        Assert.assertTrue(schema.getContent().contains("SKU-3"));
        Assert.assertFalse(schema.getContent().contains("SKU-4"));
        Assert.assertEquals(Integer.valueOf(60), schema.getMetadata().get("tabularRowCount"));

        // Small table below threshold delegates to TableAwareChunker
        String smallMd = "| sku | revenue |\n| --- | --- |\n| SKU-1 | 100 |\n| SKU-2 | 200 |";
        List<RagChunk> fallbackChunks = chunker.chunk(doc, smallMd);
        Assert.assertEquals(1, fallbackChunks.size());
        Assert.assertEquals(ChunkRole.TABLE, fallbackChunks.get(0).getChunkRole());
    }

    @Test
    public void parentChildAndContextualPrefixChunkerShouldComposeCleanly() throws Exception {
        final RagBoundingBox bbox = RagBoundingBox.fromNormalized1000(2, 100, 120, 900, 480);
        final RagMediaRef mediaRef = RagMediaRef.builder()
                .assetId("asset-fig1")
                .url("/api/rag/assets/asset-fig1")
                .caption("Architecture")
                .pageNumber(Integer.valueOf(2))
                .build();

        // Synthetic parent chunker carrying rich structural metadata
        Chunker parentChunker = new Chunker() {
            @Override
            public List<RagChunk> chunk(RagDocument document, String content) {
                return Collections.singletonList(RagChunk.builder()
                        .documentId(document.getDocumentId())
                        .content(content)
                        .sectionTitle("Thermal Specs")
                        .sectionPath(Arrays.asList("XR-3000 Manual", "Hardware", "Thermal Specs"))
                        .pageNumber(Integer.valueOf(2))
                        .pageEnd(Integer.valueOf(3))
                        .charStart(Integer.valueOf(0))
                        .charEnd(Integer.valueOf(content.length()))
                        .bboxes(Collections.singletonList(bbox))
                        .mediaRefs(Collections.singletonList(mediaRef))
                        .entityKeys(Collections.singletonList("XR-3000 Pro"))
                        .build());
            }
        };

        String body = "First detail about XR-3000 Pro cooling fan RPM and thermal throttling thresholds. "
                + "Second detail about peak power draw under sustained workloads in high-ambient rooms.";

        RagDocument doc = RagDocument.builder()
                .documentId("doc-xr")
                .title("XR-3000 Datasheet")
                .entityLabel("XR-3000 Pro")
                .build();

        Chunker composed = new ContextualPrefixChunker(
                new ParentChildChunker(parentChunker, new SentenceTextChunker(90, 0))
        );
        List<RagChunk> chunks = composed.chunk(doc, body);

        List<RagChunk> parents = new ArrayList<RagChunk>();
        List<RagChunk> children = new ArrayList<RagChunk>();
        Set<String> ids = new LinkedHashSet<String>();
        for (RagChunk chunk : chunks) {
            Assert.assertTrue("Chunk IDs must be unique", ids.add(chunk.getChunkId()));
            if (chunk.getChunkRole() == ChunkRole.PARENT) {
                parents.add(chunk);
            } else if (chunk.getChunkRole() == ChunkRole.CHILD) {
                children.add(chunk);
            }
        }

        Assert.assertEquals(1, parents.size());
        Assert.assertEquals(2, children.size());

        String expectedPrefix = "[文档: XR-3000 Datasheet | 型号: XR-3000 Pro | 章节: XR-3000 Manual > Hardware > Thermal Specs]";
        RagChunk parent = parents.get(0);
        for (RagChunk child : children) {
            Assert.assertEquals(parent.getChunkId(), child.getParentChunkId());
            Assert.assertEquals("Thermal Specs", child.getSectionTitle());
            Assert.assertEquals(Arrays.asList("XR-3000 Manual", "Hardware", "Thermal Specs"), child.getSectionPath());
            Assert.assertEquals(Integer.valueOf(2), child.getPageNumber());
            Assert.assertEquals(Integer.valueOf(3), child.getPageEnd());
            Assert.assertEquals(1, child.getBboxes().size());
            Assert.assertEquals(1, child.getMediaRefs().size());
            Assert.assertEquals(Collections.singletonList("XR-3000 Pro"), child.getEntityKeys());

            // Contextual prefix added to content, clean text preserved in displayContent
            Assert.assertTrue(child.getContent().startsWith(expectedPrefix + "\n"));
            Assert.assertNotNull(child.getDisplayContent());
            Assert.assertFalse(child.getDisplayContent().startsWith(expectedPrefix));
        }
    }

    @Test
    public void routingChunkerShouldDispatchByMetadataMimeTypeLargeTableMarkdownAndFallback() throws Exception {
        RoutingChunker router = new RoutingChunker(new RecursiveTextChunker(500, 0))
                .addRule(RoutingChunker.byMetadataEquals("docType", "faq"), DelimiterQaChunker.byQaHeadings())
                .addRule(RoutingChunker.byMimeType("text/csv").and(RoutingChunker.byLargeTable(5)),
                        new TabularSchemaChunker(5, 2))
                .addRule(RoutingChunker.byMarkdownHeadings(), new MarkdownStructureChunker(500, 50));

        // 1. Metadata match -> FAQ
        Map<String, Object> faqMeta = new LinkedHashMap<String, Object>();
        faqMeta.put("docType", "faq");
        RagDocument faqDoc = RagDocument.builder().documentId("d1").metadata(faqMeta).build();
        List<RagChunk> faqChunks = router.chunk(faqDoc, "Q: Hello?\nA: World.\nQ: Two?\nA: Yes.");
        Assert.assertEquals(2, faqChunks.size());
        Assert.assertEquals(ChunkRole.QA, faqChunks.get(0).getChunkRole());

        // 2. MimeType + large table -> TabularSchema
        Map<String, Object> csvMeta = new LinkedHashMap<String, Object>();
        csvMeta.put("mimeType", "text/csv");
        RagDocument csvDoc = RagDocument.builder().documentId("d2").sourceName("metrics.csv").metadata(csvMeta).build();
        StringBuilder csv = new StringBuilder("k,v\n");
        for (int i = 1; i <= 8; i++) {
            csv.append("k").append(i).append(',').append(i).append('\n');
        }
        List<RagChunk> csvChunks = router.chunk(csvDoc, csv.toString());
        Assert.assertEquals(1, csvChunks.size());
        Assert.assertEquals(ChunkRole.SCHEMA, csvChunks.get(0).getChunkRole());

        // 3. Markdown headings -> MarkdownStructureChunker
        RagDocument mdDoc = RagDocument.builder().documentId("d3").build();
        List<RagChunk> mdChunks = router.chunk(mdDoc, "# Overview\n\nDetails here.");
        Assert.assertEquals(1, mdChunks.size());
        Assert.assertEquals(MarkdownStructureChunker.STRATEGY, mdChunks.get(0).getChunkStrategy());

        // 4. Plain prose -> default RecursiveTextChunker
        RagDocument plainDoc = RagDocument.builder().documentId("d4").build();
        List<RagChunk> plainChunks = router.chunk(plainDoc, "Just plain prose without headings or tables.");
        Assert.assertEquals(1, plainChunks.size());
        Assert.assertNull(plainChunks.get(0).getChunkStrategy());
    }

    @Test
    public void semanticTextChunkerShouldBatchSentenceEmbeddingsToRespectProviderLimits() throws Exception {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 35; i++) {
            text.append("Topic A sentence ").append(i).append(". ");
        }
        for (int i = 0; i < 35; i++) {
            text.append("Topic B sentence ").append(i).append(". ");
        }

        final AtomicInteger callCount = new AtomicInteger(0);
        final AtomicInteger maxBatchObserved = new AtomicInteger(0);
        IEmbeddingService batchCheckingService = new IEmbeddingService() {
            @Override
            public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
                return embedding(embeddingReq);
            }

            @Override
            @SuppressWarnings("unchecked")
            public EmbeddingResponse embedding(Embedding embeddingReq) {
                callCount.incrementAndGet();
                List<String> batch = (List<String>) embeddingReq.getInput();
                if (batch.size() > 10) {
                    throw new IllegalArgumentException("Batch size exceeded provider limit of 10: " + batch.size());
                }
                int prev = maxBatchObserved.get();
                if (batch.size() > prev) {
                    maxBatchObserved.set(batch.size());
                }
                List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(batch.size());
                for (int i = 0; i < batch.size(); i++) {
                    String sentence = batch.get(i);
                    List<Float> vec = sentence.contains("Topic A")
                            ? Arrays.asList(1.0f, 0.0f)
                            : Arrays.asList(0.0f, 1.0f);
                    EmbeddingObject obj = new EmbeddingObject();
                    obj.setIndex(Integer.valueOf(i));
                    obj.setEmbedding(vec);
                    data.add(obj);
                }
                EmbeddingResponse resp = new EmbeddingResponse();
                resp.setData(data);
                return resp;
            }
        };

        SemanticTextChunker chunker = new SemanticTextChunker(batchCheckingService, "embed-model", 4000, 0.95, 10);
        List<RagChunk> chunks = chunker.chunk(RagDocument.builder().documentId("doc-sem").build(), text.toString());

        Assert.assertEquals(7, callCount.get());
        Assert.assertEquals(10, maxBatchObserved.get());
        Assert.assertEquals(2, chunks.size());
        Assert.assertTrue(chunks.get(0).getContent().contains("Topic A"));
        Assert.assertFalse(chunks.get(0).getContent().contains("Topic B"));
        Assert.assertTrue(chunks.get(1).getContent().contains("Topic B"));
        Assert.assertEquals(SemanticTextChunker.STRATEGY, chunks.get(0).getChunkStrategy());
    }

    @Test
    public void mixedMarkdownDocumentWithLargeTableMustPreserveAllProseHeadingsAndOtherTables() throws Exception {
        StringBuilder mixed = new StringBuilder();
        mixed.append("# Annual Operations Report\n\n");
        mixed.append("Executive summary prose before the large table explaining Q4 growth drivers.\n\n");
        mixed.append("## Full SKU Ledger\n\n");
        mixed.append("| sku | region | revenue |\n");
        mixed.append("| --- | --- | --- |\n");
        for (int i = 1; i <= 55; i++) {
            mixed.append("| SKU-").append(i).append(" | APAC | ").append(i * 100).append(" |\n");
        }
        mixed.append("\n## Regional Highlights\n\n");
        mixed.append("| region | status |\n| --- | --- |\n| APAC | Strong |\n| EMEA | Stable |\n\n");
        mixed.append("Closing governance notes that must never be dropped during chunking.\n");

        RagDocument doc = RagDocument.builder()
                .documentId("doc-mixed-md")
                .sourceName("ops-report.md")
                .title("Annual Operations Report")
                .build();

        // 1. RoutingChunker.byLargeTable() must NOT hijack a mixed prose+table document
        Assert.assertFalse("Mixed Markdown doc must not be classified as pure large table",
                TabularSchemaChunker.isLargeTable(mixed.toString(), 50));

        RoutingChunker router = new RoutingChunker(new RecursiveTextChunker(500, 0))
                .addRule(RoutingChunker.byLargeTable(), new TabularSchemaChunker())
                .addRule(RoutingChunker.byMarkdownHeadings(), new MarkdownStructureChunker(1000, 0));
        List<RagChunk> routed = router.chunk(doc, mixed.toString());
        StringBuilder routedAll = new StringBuilder();
        for (RagChunk c : routed) {
            routedAll.append(c.getContent()).append('\n');
        }
        Assert.assertTrue(routedAll.toString().contains("Executive summary prose before the large table"));
        Assert.assertTrue(routedAll.toString().contains("Regional Highlights"));
        Assert.assertTrue(routedAll.toString().contains("Closing governance notes"));

        // 2. Direct TabularSchemaChunker on mixed Markdown replaces ONLY the large table with SCHEMA and preserves all prose + small table
        TabularSchemaChunker direct = new TabularSchemaChunker(50, 3, new MarkdownStructureChunker(1000, 0));
        List<RagChunk> mixedChunks = direct.chunk(doc, mixed.toString());
        boolean sawSchema = false;
        boolean sawIntroProse = false;
        boolean sawSmallTable = false;
        boolean sawClosingProse = false;
        for (RagChunk c : mixedChunks) {
            if (c.getChunkRole() == ChunkRole.SCHEMA) {
                sawSchema = true;
                Assert.assertEquals(Integer.valueOf(55), c.getMetadata().get("tabularRowCount"));
            }
            if (c.getContent().contains("Executive summary prose before the large table")) {
                sawIntroProse = true;
            }
            if (c.getContent().contains("APAC") && c.getContent().contains("Strong")) {
                sawSmallTable = true;
            }
            if (c.getContent().contains("Closing governance notes")) {
                sawClosingProse = true;
            }
        }
        Assert.assertTrue("Expected SCHEMA chunk for >50-row table", sawSchema);
        Assert.assertTrue("Expected intro prose preserved", sawIntroProse);
        Assert.assertTrue("Expected secondary small table preserved", sawSmallTable);
        Assert.assertTrue("Expected closing prose preserved", sawClosingProse);

        // 3. Large table inside a fenced code block must be ignored
        StringBuilder fenced = new StringBuilder("```markdown\n| a | b |\n| --- | --- |\n");
        for (int i = 1; i <= 55; i++) {
            fenced.append("| ").append(i).append(" | val |\n");
        }
        fenced.append("```\n");
        Assert.assertFalse("Fenced code block pipe table must be ignored",
                TabularSchemaChunker.isLargeTable(fenced.toString(), 50));

        // 4. Pure standalone >50-row Markdown table still classifies as large table and emits 1 SCHEMA chunk
        StringBuilder pureTable = new StringBuilder("| sku | revenue |\n| --- | --- |\n");
        for (int i = 1; i <= 55; i++) {
            pureTable.append("| SKU-").append(i).append(" | ").append(i * 10).append(" |\n");
        }
        Assert.assertTrue(TabularSchemaChunker.isLargeTable(pureTable.toString(), 50));
        List<RagChunk> pureChunks = new TabularSchemaChunker(50, 3).chunk(doc, pureTable.toString());
        Assert.assertEquals(1, pureChunks.size());
        Assert.assertEquals(ChunkRole.SCHEMA, pureChunks.get(0).getChunkRole());
    }
}
