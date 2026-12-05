package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class Bm25FieldAndObsidianParserTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void lexicalTextAnalyzerShouldSplitCamelCaseSnakeCaseCjkBigramsAndPreserveStopwordOnlyQueries() {
        LexicalTextAnalyzer analyzer = new LexicalTextAnalyzer();

        List<String> camel = analyzer.tokenize("RagPipelineProfile HTTPServerConfig user_profile_v2");
        Assert.assertTrue(camel.contains("ragpipelineprofile"));
        Assert.assertTrue(camel.contains("rag"));
        Assert.assertTrue(camel.contains("pipeline"));
        Assert.assertTrue(camel.contains("profile"));
        Assert.assertTrue(camel.contains("httpserverconfig"));
        Assert.assertTrue(camel.contains("http"));
        Assert.assertTrue(camel.contains("server"));
        Assert.assertTrue(camel.contains("config"));
        Assert.assertTrue(camel.contains("user_profile_v2"));
        Assert.assertTrue(camel.contains("user"));
        Assert.assertTrue(camel.contains("v2"));

        List<String> cjk = analyzer.tokenize("熔断降级");
        Assert.assertTrue(cjk.contains("熔"));
        Assert.assertTrue(cjk.contains("断"));
        Assert.assertTrue(cjk.contains("降"));
        Assert.assertTrue(cjk.contains("级"));
        Assert.assertTrue(cjk.contains("熔断"));
        Assert.assertTrue(cjk.contains("断降"));
        Assert.assertTrue(cjk.contains("降级"));

        List<String> mixed = analyzer.tokenize("The RagPipelineProfile 的 熔断降级");
        Assert.assertFalse(mixed.contains("the"));
        Assert.assertFalse(mixed.contains("的"));
        Assert.assertTrue(mixed.contains("rag"));
        Assert.assertTrue(mixed.contains("熔断"));

        // Negative control: stopword-only query must not become empty
        Assert.assertEquals(Collections.singletonList("the"), analyzer.tokenize("the"));
        Assert.assertEquals(Collections.singletonList("的"), analyzer.tokenize("的"));
    }

    @Test
    public void bm25FieldWeightingShouldRankTitleAndAliasMatchesAboveBodyOnlyMatchesAndSupportLegacyFiles() throws Exception {
        Path lexRoot = temporaryFolder.newFolder("bm25f-lex").toPath();
        LocalFileLexicalIndexStore store = new LocalFileLexicalIndexStore(lexRoot);

        RagChunk bodyOnly = RagChunk.builder()
                .chunkId("c-body")
                .documentId("doc-body")
                .content("This long operations note briefly mentions CircuitBreaker and 熔断降级 once in passing among many unrelated deployment notes and logs.")
                .metadata(mapOf("title", "General Operations Log"))
                .build();
        RagChunk aliasMatch = RagChunk.builder()
                .chunkId("c-alias")
                .documentId("doc-alias")
                .content("Service resilience guide covering retry budgets and timeout thresholds.")
                .metadata(mapOf(
                        "title", "Resilience Guide",
                        "aliases", Arrays.asList("CircuitBreaker", "熔断降级"),
                        "tags", Arrays.asList("stability", "gateway")
                ))
                .build();
        RagChunk titleMatch = RagChunk.builder()
                .chunkId("c-title")
                .documentId("doc-title")
                .sectionPath(Arrays.asList("Architecture", "CircuitBreaker"))
                .content("Protects downstream services when latency spikes or error rates exceed configured limits.")
                .metadata(mapOf("title", "CircuitBreaker 熔断降级"))
                .build();

        store.upsert("kb-v3", Arrays.asList(bodyOnly, aliasMatch, titleMatch));

        LocalFileLexicalIndexStore reopened = new LocalFileLexicalIndexStore(lexRoot);
        List<RagHit> hits = reopened.search(RagQuery.builder()
                .dataset("kb-v3")
                .query("circuit breaker 熔断降级")
                .topK(3)
                .build());
        Assert.assertEquals(3, hits.size());
        Assert.assertEquals("Title+section match must rank #1", "c-title", hits.get(0).getId());
        Assert.assertEquals("Alias match must rank above body-only match", "c-alias", hits.get(1).getId());
        Assert.assertEquals("c-body", hits.get(2).getId());
        Assert.assertTrue(hits.get(0).getScore() > hits.get(1).getScore());
        Assert.assertTrue(hits.get(1).getScore() > hits.get(2).getScore());

        // Same ranking guarantee in InMemoryLexicalIndexStore & direct Bm25Retriever
        InMemoryLexicalIndexStore memStore = new InMemoryLexicalIndexStore();
        memStore.upsert("kb-v3", Arrays.asList(bodyOnly, aliasMatch, titleMatch));
        List<RagHit> memHits = memStore.search(RagQuery.builder()
                .dataset("kb-v3")
                .query("circuit breaker 熔断降级")
                .topK(3)
                .build());
        Assert.assertEquals("c-title", memHits.get(0).getId());
        Assert.assertEquals("c-alias", memHits.get(1).getId());

        Bm25Retriever direct = Bm25Retriever.fromChunks(Arrays.asList(bodyOnly, aliasMatch, titleMatch));
        List<RagHit> directHits = direct.retrieve(RagQuery.builder()
                .query("circuit breaker 熔断降级")
                .topK(3)
                .build());
        Assert.assertEquals("c-title", directHits.get(0).getId());
        Assert.assertEquals("c-alias", directHits.get(1).getId());

        // Negative control: legacy flat v1 lexical.jsonl without title/aliases/sectionPath metadata still loads and searches cleanly
        Path legacyRoot = temporaryFolder.newFolder("legacy-v1-lex").toPath();
        String dsKey = LocalFileStoreSupport.toDatasetKey("legacy-ds");
        Path legacyFile = legacyRoot.resolve("datasets").resolve(dsKey).resolve("lexical.jsonl");
        Files.createDirectories(legacyFile.getParent());
        String legacyJsonl = "{\"type\":\"meta\",\"schemaVersion\":1,\"dataset\":\"legacy-ds\"}\n"
                + "{\"type\":\"chunk\",\"chunk\":{\"chunkId\":\"old-1\",\"documentId\":\"doc-old\",\"content\":\"Legacy RagPipelineProfile record without metadata fields\"}}\n";
        Files.write(legacyFile, legacyJsonl.getBytes(StandardCharsets.UTF_8));

        LocalFileLexicalIndexStore legacyStore = new LocalFileLexicalIndexStore(legacyRoot);
        List<RagHit> legacyHits = legacyStore.search(RagQuery.builder()
                .dataset("legacy-ds")
                .query("pipeline profile")
                .topK(5)
                .build());
        Assert.assertEquals(1, legacyHits.size());
        Assert.assertEquals("old-1", legacyHits.get(0).getId());
    }

    @Test
    public void obsidianMarkdownParserShouldParseFrontmatterHeadingsWikilinksAndIgnoreCodeBlocks() {
        String md = "---\n"
                + "title: \"Knowledge Wiki Architecture\"\n"
                + "tags:\n"
                + "  - #ai4j\n"
                + "  - knowledge-base\n"
                + "aliases: [KB V3, \"知识维基\"]\n"
                + "created: 2026-12-01\n"
                + "updated: 2026-12-05\n"
                + "owner: studio-core\n"
                + "---\n"
                + "# Overview\n\n"
                + "See [[BM25F Scoring]], [[Obsidian Vault|Vault Guide]], [[Wiki Compiler#Incremental Sync]], and ![[architecture-diagram.png]].\n"
                + "Inline code `[[inline-fake-link]]` must be ignored.\n\n"
                + "## Retrieval Routing\n\n"
                + "```markdown\n"
                + "# Fake Heading Inside Code\n"
                + "This [[fake-link]] and ![[fake-embed]] must never be extracted.\n"
                + "```\n\n"
                + "~~~text\n"
                + "## Another Fake Heading\n"
                + "[[tilde-fake-link]]\n"
                + "~~~\n\n"
                + "### Direct Context Threshold\n\n"
                + "Datasets <= 30K chars go to [[Direct Context#Limits|Direct Mode]].\n";

        ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(md);
        Assert.assertTrue(parsed.isHasFrontmatter());
        Assert.assertEquals("Knowledge Wiki Architecture", parsed.getTitle());
        Assert.assertEquals(Arrays.asList("ai4j", "knowledge-base"), parsed.getTags());
        Assert.assertEquals(Arrays.asList("KB V3", "知识维基"), parsed.getAliases());
        Assert.assertEquals("2026-12-01", parsed.getCreated());
        Assert.assertEquals("2026-12-05", parsed.getUpdated());
        Assert.assertEquals("studio-core", parsed.getProperties().get("owner"));
        Assert.assertFalse(parsed.getBodyWithoutFrontmatter().startsWith("---"));

        // H1-H3 headings (excluding fenced code headings)
        Assert.assertEquals(3, parsed.getHeadings().size());
        Assert.assertEquals(1, parsed.getHeadings().get(0).getLevel());
        Assert.assertEquals("Overview", parsed.getHeadings().get(0).getText());
        Assert.assertTrue(parsed.getBodyWithoutFrontmatter()
                .substring(parsed.getHeadings().get(0).getCharOffset()).startsWith("# Overview"));
        Assert.assertEquals(2, parsed.getHeadings().get(1).getLevel());
        Assert.assertEquals("Retrieval Routing", parsed.getHeadings().get(1).getText());
        Assert.assertEquals(3, parsed.getHeadings().get(2).getLevel());
        Assert.assertEquals("Direct Context Threshold", parsed.getHeadings().get(2).getText());

        // Wikilinks (excluding fenced code and inline code)
        Assert.assertEquals(5, parsed.getWikilinks().size());
        Assert.assertEquals("BM25F Scoring", parsed.getWikilinks().get(0).getTarget());
        Assert.assertFalse(parsed.getWikilinks().get(0).isEmbed());

        Assert.assertEquals("Obsidian Vault", parsed.getWikilinks().get(1).getTarget());
        Assert.assertEquals("Vault Guide", parsed.getWikilinks().get(1).getAlias());

        Assert.assertEquals("Wiki Compiler", parsed.getWikilinks().get(2).getTarget());
        Assert.assertEquals("Incremental Sync", parsed.getWikilinks().get(2).getHeading());

        Assert.assertEquals("architecture-diagram.png", parsed.getWikilinks().get(3).getTarget());
        Assert.assertTrue(parsed.getWikilinks().get(3).isEmbed());

        Assert.assertEquals("Direct Context", parsed.getWikilinks().get(4).getTarget());
        Assert.assertEquals("Limits", parsed.getWikilinks().get(4).getHeading());
        Assert.assertEquals("Direct Mode", parsed.getWikilinks().get(4).getAlias());

        for (ObsidianMarkdownParser.WikiLink link : parsed.getWikilinks()) {
            Assert.assertFalse("Fake code-block link leaked: " + link.getRaw(),
                    link.getTarget().contains("fake"));
        }

        // Zero-cost starter question suggestions (zh & en)
        List<String> zhQs = ObsidianMarkdownParser.suggestStarterQuestions(parsed, null, "zh");
        Assert.assertTrue(zhQs.size() >= 2 && zhQs.size() <= 3);
        Assert.assertTrue(zhQs.get(0).contains("Knowledge Wiki Architecture"));

        List<String> enQs = ObsidianMarkdownParser.suggestStarterQuestions(parsed, null, "en");
        Assert.assertTrue(enQs.size() >= 2 && enQs.size() <= 3);
        Assert.assertTrue(enQs.get(0).contains("Knowledge Wiki Architecture"));
    }

    @Test
    public void modelRagQueryPlannerShouldSupportLexicalExpansionSingleAndBatchModes() throws Exception {
        final List<ChatCompletion> requests = new ArrayList<ChatCompletion>();
        IChatService fakeChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                return chatCompletion(chatCompletion);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                requests.add(chatCompletion);
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant("{"
                        + "\"rewrite\":\"Circuit breaker fallback policy in microservice gateway\","
                        + "\"lexicalExpansions\":[\"熔断 降级 circuit breaker fallback\",\"Hystrix Resilience4j 限流 熔断策略\"]"
                        + "}"));
                ChatCompletionResponse response = new ChatCompletionResponse();
                response.setChoices(Collections.singletonList(choice));
                return response;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener eventSourceListener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener eventSourceListener) {
                throw new UnsupportedOperationException();
            }
        };

        // 1. Single strategy LEXICAL_EXPANSION
        ModelRagQueryPlanner single = new ModelRagQueryPlanner(
                fakeChat,
                "gpt-4o-mini",
                Collections.singletonList(RagQueryVariantType.LEXICAL_EXPANSION),
                5,
                true);
        RagQueryPlan singlePlan = single.plan(RagQuery.builder().query("网关熔断怎么配").build());
        Assert.assertFalse(singlePlan.isFallback());
        Assert.assertEquals(1, requests.size());
        Assert.assertEquals(3, singlePlan.getVariants().size());
        Assert.assertEquals(RagQueryVariantType.ORIGINAL, singlePlan.getVariants().get(0).getType());
        Assert.assertEquals(RagQueryVariantType.LEXICAL_EXPANSION, singlePlan.getVariants().get(1).getType());
        Assert.assertEquals(RagQueryVariantType.LEXICAL_EXPANSION, singlePlan.getVariants().get(2).getType());
        Assert.assertTrue(requests.get(0).getMessages().get(1).getContent().getText().contains("Lexical expansion strategy"));

        // 2. Single-call multi-strategy batch: REWRITE + LEXICAL_EXPANSION
        requests.clear();
        ModelRagQueryPlanner batch = new ModelRagQueryPlanner(
                fakeChat,
                "gpt-4o-mini",
                Arrays.asList(RagQueryVariantType.REWRITE, RagQueryVariantType.LEXICAL_EXPANSION),
                6,
                true,
                true);
        RagQueryPlan batchPlan = batch.plan(RagQuery.builder().query("网关熔断怎么配").build());
        Assert.assertEquals(1, requests.size());
        Assert.assertEquals(4, batchPlan.getVariants().size());
        Assert.assertEquals(RagQueryVariantType.REWRITE, batchPlan.getVariants().get(1).getType());
        Assert.assertEquals(RagQueryVariantType.LEXICAL_EXPANSION, batchPlan.getVariants().get(2).getType());
        Assert.assertEquals(RagQueryVariantType.LEXICAL_EXPANSION, batchPlan.getVariants().get(3).getType());
    }

    private static Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
