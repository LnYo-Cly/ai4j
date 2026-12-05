package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests the V3 7-tool strictly read-only MCP contract:
 * <ul>
 *   <li>{@code tools/list} returns strictly 7 read-only tools including {@code kb_grep}, {@code kb_get_index}, and {@code kb_get_wiki_page}</li>
 *   <li>{@code kb_list_datasets} includes V3 fields ({@code totalChars}, {@code hasWiki}, {@code wikiRevision}, {@code obsidianVault}, {@code recommendedStrategy})</li>
 *   <li>{@code kb_get_index} returns {@code INDEX.md} + {@code directContextDigest} for small corpora</li>
 *   <li>{@code kb_get_wiki_page} resolves slugs &amp; aliases and returns 1-hop {@code outboundLinks}/{@code backlinks}/{@code neighbors} &amp; Layer 1 citations</li>
 *   <li>Any unknown or mutating tool name strictly returns JSON-RPC {@code -32601}</li>
 * </ul>
 */
public class KnowledgeMcpV3Test {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testSixToolReadOnlyMcpWikiNavigationAndWriteRejection() throws Exception {
        Path kbHome = temp.newFolder("kb-mcp-v3").toPath();
        Path workspace = temp.newFolder("ws-mcp-v3").toPath();
        Path vault = temp.newFolder("vault-mcp-v3").toPath();
        Files.createDirectories(vault.resolve(".obsidian"));

        Files.write(vault.resolve("gateway.md"), (
                "---\n"
                        + "title: API Gateway\n"
                        + "aliases: [Edge Proxy]\n"
                        + "tags: [infra]\n"
                        + "---\n\n"
                        + "# API Gateway\n\n"
                        + "Routes requests to [[auth-service]] and enforces TLS 1.3.\n"
        ).getBytes(StandardCharsets.UTF_8));
        Files.write(vault.resolve("auth-service.md"), (
                "---\n"
                        + "title: Auth Service\n"
                        + "tags: [security]\n"
                        + "---\n\n"
                        + "# Auth Service\n\n"
                        + "Issues short-lived OAuth2 access tokens.\n"
        ).getBytes(StandardCharsets.UTF_8));

        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "vault-mcp";
            req.name = "Vault MCP";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.linkedFolderPath = vault.toString();
            kb.createDataset(req);
            kb.syncLinkedFolder("vault-mcp", null);

            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);
            binder.setMount("sess-mcp-v3", Collections.singletonList("vault-mcp"),
                    KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);

            // 1. initialize instructions mention all 7 tools
            ObjectNode initJson = callMcp(kb, binder, "sess-mcp-v3",
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}");
            String instructions = initJson.path("result").path("instructions").asText();
            assertTrue(instructions.contains("kb_grep"));
            assertTrue(instructions.contains("kb_get_index"));
            assertTrue(instructions.contains("kb_get_wiki_page"));

            // 2. tools/list returns strictly 7 read-only tools
            ObjectNode listJson = callMcp(kb, binder, "sess-mcp-v3",
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
            ArrayNode tools = (ArrayNode) listJson.path("result").path("tools");
            assertEquals(7, tools.size());
            List<String> names = new ArrayList<String>();
            for (int i = 0; i < tools.size(); i++) {
                names.add(tools.get(i).path("name").asText());
                assertTrue(tools.get(i).path("annotations").path("readOnlyHint").asBoolean(false));
                assertFalse(tools.get(i).path("annotations").path("destructiveHint").asBoolean(true));
            }
            assertEquals(Arrays.asList(
                    "kb_list_datasets", "kb_search", "kb_grep", "kb_get_document", "kb_get_chunk",
                    "kb_get_index", "kb_get_wiki_page"), names);

            // 3. kb_list_datasets includes V3 metadata fields
            ObjectNode dsJson = callMcp(kb, binder, "sess-mcp-v3",
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_list_datasets\",\"arguments\":{}}}");
            JsonNode dsRow = dsJson.path("result").path("structuredContent").path("datasets").get(0);
            assertEquals("vault-mcp", dsRow.path("id").asText());
            assertTrue(dsRow.path("totalChars").asLong() > 0L);
            assertTrue(dsRow.path("hasWiki").asBoolean(false));
            assertEquals(1, dsRow.path("wikiRevision").asInt());
            assertTrue(dsRow.path("obsidianVault").asBoolean(false));
            assertEquals("DIRECT_CONTEXT", dsRow.path("recommendedStrategy").asText());

            // 4. kb_get_index works even when datasetId is omitted (defaults to sole mounted dataset)
            ObjectNode idxJson = callMcp(kb, binder, "sess-mcp-v3",
                    "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_get_index\",\"arguments\":{}}}");
            assertFalse(idxJson.path("result").path("isError").asBoolean(true));
            JsonNode idxStructured = idxJson.path("result").path("structuredContent");
            assertEquals("vault-mcp", idxStructured.path("datasetId").asText());
            assertEquals(1, idxStructured.path("wikiRevision").asInt());
            assertTrue(idxStructured.path("indexMarkdown").asText().contains("API Gateway"));
            assertTrue(idxStructured.path("directContextDigest").asText().contains("TLS 1.3"));

            // 5. kb_get_wiki_page resolves by alias "Edge Proxy" and returns 1-hop neighbors + citations
            ObjectNode pageJson = callMcp(kb, binder, "sess-mcp-v3",
                    "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_get_wiki_page\","
                            + "\"arguments\":{\"datasetId\":\"vault-mcp\",\"slug\":\"Edge Proxy\",\"includeNeighbors\":true}}}");
            assertFalse(pageJson.path("result").path("isError").asBoolean(true));
            JsonNode pageStructured = pageJson.path("result").path("structuredContent");
            assertEquals("api-gateway", pageStructured.path("slug").asText());
            assertEquals("API Gateway", pageStructured.path("title").asText());
            assertTrue(pageStructured.path("outboundLinks").toString().contains("auth-service"));
            assertTrue(pageStructured.path("neighbors").isArray());
            assertTrue(pageStructured.path("neighbors").size() >= 1);
            assertTrue(pageStructured.path("citations").isArray());
            assertTrue(pageStructured.path("citations").size() >= 1);

            // Reverse direction: auth-service has api-gateway as a backlink!
            ObjectNode backJson = callMcp(kb, binder, "sess-mcp-v3",
                    "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_get_wiki_page\","
                            + "\"arguments\":{\"slug\":\"auth-service\",\"includeNeighbors\":true}}}");
            JsonNode backStructured = backJson.path("result").path("structuredContent");
            assertTrue(backStructured.path("backlinks").toString().contains("api-gateway"));

            // 6. Strict Read-Only Negative Controls: mutating/unknown tools MUST return -32601
            for (String mutating : Arrays.asList("kb_compile_wiki", "kb_update_wiki_page", "kb_delete_dataset", "kb_sync_mirror")) {
                ObjectNode rej = callMcp(kb, binder, "sess-mcp-v3",
                        "{\"jsonrpc\":\"2.0\",\"id\":99,\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + mutating + "\",\"arguments\":{\"datasetId\":\"vault-mcp\"}}}");
                assertEquals("Mutating/unknown tool '" + mutating + "' must return -32601",
                        -32601, rej.path("error").path("code").asInt());
            }
        }
    }

    private static ObjectNode callMcp(KnowledgeBaseService kb,
                                      KnowledgeSessionBinder binder,
                                      String sessionId,
                                      String jsonRpcBody) throws Exception {
        KnowledgeWikiServiceTest.RecordingResponder responder = new KnowledgeWikiServiceTest.RecordingResponder();
        KnowledgeMcpHandler.handleJsonRpc(
                CliJson.parseObjectOrNull(jsonRpcBody),
                Collections.singletonMap("sessionId", sessionId),
                Collections.<String, String>emptyMap(),
                kb,
                binder,
                responder);
        assertEquals(200, responder.status);
        return responder.jsonNode();
    }
}
