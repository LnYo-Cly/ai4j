package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import org.junit.After;
import org.junit.Before;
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
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TuiBridgeSessionDeliverablesAndFilesTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testSessionClearRemovesPreviousDeliverablesFromSnapshot() throws Exception {
        Path ws = tempFolder.newFolder("ws-deliverables-clear").toPath();
        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "openai",
                "chat",
                "mock-gpt",
                "test-local-key",
                "http://127.0.0.1:9999/",
                ApprovalMode.SAFE,
                false,
                false)) {

            Map<String, Object> htmlArtifact = new LinkedHashMap<String, Object>();
            htmlArtifact.put("id", "deliv-html");
            htmlArtifact.put("turnId", "turn-old-1");
            htmlArtifact.put("title", "河南天气介绍页");
            htmlArtifact.put("path", "河南天气介绍页.html");
            htmlArtifact.put("kind", "html");
            service.registerDeliverable(htmlArtifact);

            Map<String, Object> beforeClear = service.buildSessionSnapshot();
            List<?> beforeList = (List<?>) beforeClear.get("deliverables");
            assertNotNull(beforeList);
            assertEquals(1, beforeList.size());

            Map<String, Object> afterClear = service.handleRequest("session.clear", CliJson.newObject());
            List<?> afterList = (List<?>) afterClear.get("deliverables");
            assertNotNull(afterList);
            assertTrue("New session snapshot must not carry previous deliverables", afterList.isEmpty());
            assertEquals("Cleared session snapshot must emit empty sessionId instead of null", "", afterClear.get("sessionId"));
            String wireJson = CliJson.toJson(afterClear);
            assertTrue("CliJson NON_NULL serialization must preserve explicit empty sessionId", wireJson.contains("\"sessionId\":\"\""));

            Map<String, Object> refreshed = service.buildSessionSnapshot();
            List<?> refreshedList = (List<?>) refreshed.get("deliverables");
            assertNotNull(refreshedList);
            assertTrue("Subsequent snapshots must stay empty after session.clear", refreshedList.isEmpty());
            assertEquals("", refreshed.get("sessionId"));
        }
    }

    @Test
    public void testRestoreFromSessionEventsIsolatesAndRestoresDeliverablesPerSession() {
        List<Map<String, Object>> deliverables = new ArrayList<Map<String, Object>>();
        Map<String, Object> stale = new LinkedHashMap<String, Object>();
        stale.put("id", "stale-1");
        stale.put("sessionId", "sess-A");
        stale.put("turnId", "turn-a1");
        stale.put("title", "Old Artifact");
        stale.put("path", "old.docx");
        deliverables.add(stale);

        // Resuming an empty session clears previous deliverables
        SessionDeliverableSupport.restoreFromSessionEvents(
                deliverables,
                Collections.<SessionEvent>emptyList(),
                "sess-B"
        );
        assertTrue(deliverables.isEmpty());

        // Resuming a session with a present tool result restores only that session's deliverables
        Map<String, Object> presentedDeliverable = new LinkedHashMap<String, Object>();
        presentedDeliverable.put("id", "deliv-docx");
        presentedDeliverable.put("title", "河南省近期天气过程总结");
        presentedDeliverable.put("path", "河南天气过程总结.docx");
        presentedDeliverable.put("kind", "doc");
        Map<String, Object> toolJson = new LinkedHashMap<String, Object>();
        toolJson.put("presented", Boolean.TRUE);
        toolJson.put("deliverable", presentedDeliverable);

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("output", CliJson.toJson(toolJson));
        SessionEvent toolResult = SessionEvent.builder()
                .sessionId("sess-A")
                .turnId("turn-a2")
                .type(SessionEventType.TOOL_RESULT)
                .payload(payload)
                .build();

        SessionDeliverableSupport.restoreFromSessionEvents(
                deliverables,
                Collections.singletonList(toolResult),
                "sess-A"
        );
        assertEquals(1, deliverables.size());
        assertEquals("deliv-docx", deliverables.get(0).get("id"));
        assertEquals("sess-A", deliverables.get(0).get("sessionId"));
        assertEquals("turn-a2", deliverables.get(0).get("turnId"));

        // Rewind pruning removes deliverables from discarded turns
        Map<String, Object> keptEntry = new LinkedHashMap<String, Object>();
        keptEntry.put("turnId", "turn-a1");
        SessionDeliverableSupport.pruneForRemainingTurnIds(deliverables, Collections.singletonList(keptEntry));
        assertTrue(deliverables.isEmpty());
    }

    @Test
    public void testWorkspacePathSupportResolvesSandboxPathsAndBlocksTraversal() throws Exception {
        Path ws = tempFolder.newFolder("ws-sandbox-paths").toPath();
        Path doc = ws.resolve("河南天气过程总结.docx");
        Files.write(doc, "docx-placeholder".getBytes(StandardCharsets.UTF_8));

        Path outside = tempFolder.newFile("outside-secret.txt").toPath();
        Files.write(outside, "secret".getBytes(StandardCharsets.UTF_8));

        assertEquals(
                doc.toAbsolutePath().normalize(),
                WorkspacePathSupport.resolveRawWorkspaceFile(ws, Collections.<Path>emptyList(), "河南天气过程总结.docx")
        );
        assertEquals(
                doc.toAbsolutePath().normalize(),
                WorkspacePathSupport.resolveRawWorkspaceFile(ws, Collections.<Path>emptyList(), "sandbox:/河南天气过程总结.docx")
        );
        assertEquals(
                doc.toAbsolutePath().normalize(),
                WorkspacePathSupport.resolveRawWorkspaceFile(ws, Collections.<Path>emptyList(), "sandbox:/mnt/data/河南天气过程总结.docx")
        );
        assertEquals(
                doc.toAbsolutePath().normalize(),
                WorkspacePathSupport.resolveRawWorkspaceFile(ws, Collections.<Path>emptyList(), doc.toUri().toString())
        );
        // Percent-encoded UTF-8 Chinese path and literal '+' + '%20' filename support
        assertEquals(
                doc.toAbsolutePath().normalize(),
                WorkspacePathSupport.resolveRawWorkspaceFile(
                        ws,
                        Collections.<Path>emptyList(),
                        "sandbox:/mnt/data/%E6%B2%B3%E5%8D%97%E5%A4%A9%E6%B0%94%E8%BF%87%E7%A8%8B%E6%80%BB%E7%BB%93.docx"
                )
        );
        Path plusDoc = ws.resolve("C++ Report.pdf");
        Files.write(plusDoc, "pdf-placeholder".getBytes(StandardCharsets.UTF_8));
        assertEquals(
                plusDoc.toAbsolutePath().normalize(),
                WorkspacePathSupport.resolveRawWorkspaceFile(ws, Collections.<Path>emptyList(), "sandbox:/C++%20Report.pdf")
        );

        // Negative control: path traversal outside workspace (plain and percent-encoded) must be rejected
        assertNull(WorkspacePathSupport.resolveRawWorkspaceFile(
                ws,
                Collections.<Path>emptyList(),
                "sandbox:/../" + outside.getFileName().toString()
        ));
        assertNull(WorkspacePathSupport.resolveRawWorkspaceFile(
                ws,
                Collections.<Path>emptyList(),
                "sandbox:/mnt/data/%2e%2e%2f" + outside.getFileName().toString()
        ));
        assertNull(WorkspacePathSupport.resolveRawWorkspaceFile(
                ws,
                Collections.<Path>emptyList(),
                outside.toAbsolutePath().toString()
        ));

        // RFC 5987 Content-Disposition preserves UTF-8 Chinese filename with ASCII fallback
        String header = WorkspacePathSupport.buildAttachmentContentDisposition("河南天气过程总结.docx");
        assertTrue(header.startsWith("attachment; filename=\""));
        assertTrue(header.contains(".docx\""));
        assertTrue(header.contains("filename*=UTF-8''"));
        assertTrue(header.contains("%E6%B2%B3%E5%8D%97"));
        assertEquals(Arrays.asList("attachment", "filename*"), Arrays.asList(
                header.substring(0, "attachment".length()),
                header.contains("filename*=") ? "filename*" : ""
        ));
    }
}
