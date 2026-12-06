package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressParser;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.DefaultCodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.FileCodingSessionStore;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class A2uiTrajectoryReplayTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void shouldPersistReplayRestorePolicyAndExportCleanMarkdownAcrossRestart() throws Exception {
        Path ws = tmp.getRoot().toPath();
        Files.write(ws.resolve("README.md"), "# demo".getBytes(StandardCharsets.UTF_8));
        Path sessionsDir = ws.resolve(".ai4j").resolve("sessions");
        CodingSessionManager manager = new DefaultCodingSessionManager(
                new FileCodingSessionStore(sessionsDir),
                new FileSessionEventStore(sessionsDir));
        String sessionId = "sess-a2ui-replay";

        A2uiExpressParser parser = new A2uiExpressParser(A2uiCatalogRegistry.withStudioDefaults());
        String gateExpress = ""
                + "root = Column(\n"
                + "  DataTable([\"Env\", \"Docs\", \"Gate\"], [[\"dev\", \"5\", \"PASS\"], [\"prod\", \"8\", \"PASS\"]], \"Local Gates\"),\n"
                + "  ProgressBar(\"Coverage\", 92, 100, \"success\", \"23/25\"),\n"
                + "  StatusBadge(\"PASS\", \"success\", \"lint + validate\")\n"
                + ")";
        A2uiEnvelope envT1 = parser.parse("gate_t1", A2uiVersion.BASIC_CATALOG_ID, gateExpress).getCreateSurfaceEnvelope();
        envT1.getCreateSurface().setTitle("Repo Gate Summary");
        A2uiSurfaceSnapshot snapT1 = new A2uiSurfaceSnapshot("gate_t1", A2uiVersion.BASIC_CATALOG_ID);
        snapT1.apply(envT1);

        A2uiEnvelope envBlocking = A2uiHostTools.tryCompileSurface(CliJson.parseObjectOrNull(
                "{\"surfaceId\":\"ask_t1\",\"question\":\"Select env\",\"fields\":[{\"name\":\"env\",\"label\":\"Env\",\"type\":\"select\",\"options\":[\"staging\",\"prod\"],\"defaultValue\":\"staging\"}]}"),
                "Select env");
        A2uiSurfaceSnapshot snapBlocking = new A2uiSurfaceSnapshot("ask_t1", A2uiVersion.BASIC_CATALOG_ID);
        snapBlocking.apply(envBlocking);
        snapBlocking.setBlocking(true);

        A2uiEnvelope envT2 = parser.parse("gate_t2", A2uiVersion.BASIC_CATALOG_ID,
                "root = Column(StatusBadge(\"READY\", \"info\", \"click to re-run\"), Button(\"Run Prod\", \"primary\", @call(runProd)))")
                .getCreateSurfaceEnvelope();
        envT2.getCreateSurface().setTitle("Next Action");
        A2uiSurfaceSnapshot snapT2 = new A2uiSurfaceSnapshot("gate_t2", A2uiVersion.BASIC_CATALOG_ID);
        snapT2.apply(envT2);

        // Turn 1: user -> inline A2UI mid-prose -> blocking form left active on crash -> assistant text
        manager.appendEvent(sessionId, simpleEvent(sessionId, "turn-1", SessionEventType.USER_MESSAGE,
                "Scan repo status", Collections.<String, Object>singletonMap("input", "Scan repo status")));
        A2uiTrajectorySupport.persistSurface(manager, sessionId, "run-1", "turn-1", snapT1, envT1, null);
        manager.appendEvent(sessionId, simpleEvent(sessionId, "turn-1", SessionEventType.ASSISTANT_MESSAGE,
                "Before scan", assistantPayload(
                        "Before scan.\n<a2ui surface=\"gate_t1\" title=\"Repo Gate Summary\">\n"
                                + gateExpress + "\n</a2ui>\nAfter scan.")));
        A2uiTrajectorySupport.persistSurface(manager, sessionId, "run-1", "turn-1", snapBlocking, envBlocking, "call-ask-1");

        // Turn 2 (latest): user -> active non-blocking surface (simulate truncated raw <a2ui> in ASSISTANT_MESSAGE)
        manager.appendEvent(sessionId, simpleEvent(sessionId, "turn-2", SessionEventType.USER_MESSAGE,
                "Show next action", Collections.<String, Object>singletonMap("input", "Show next action")));
        A2uiTrajectorySupport.persistSurface(manager, sessionId, "run-1", "turn-2", snapT2, envT2, null);
        manager.appendEvent(sessionId, simpleEvent(sessionId, "turn-2", SessionEventType.ASSISTANT_MESSAGE,
                "Pick next step", assistantPayload("Pick next step:\n<a2ui surface=\"gate_t2\">root = Column(StatusBadg")));

        // Simulate daemon restart: load persisted events from disk into fresh ledger + fresh TuiA2uiBridge
        List<SessionEvent> reloadedEvents = manager.listEvents(sessionId, Integer.valueOf(200), null);
        TrajectoryLedger replayedLedger = new TrajectoryLedger();
        replayedLedger.replaySessionEvents(reloadedEvents);

        List<Map<String, Object>> ledgerEntries = replayedLedger.snapshotEntries();
        int a2uiLedgerCount = 0;
        String gateMarkdown = null;
        for (Map<String, Object> entry : ledgerEntries) {
            if (A2uiTrajectorySupport.ENTRY_KIND_A2UI.equals(entry.get("kind"))) {
                a2uiLedgerCount++;
                if ("gate_t1".equals(entry.get("surfaceId"))) {
                    gateMarkdown = A2uiTrajectorySupport.formatLedgerEntryToMarkdown(entry);
                }
            }
        }
        Assert.assertEquals("All 3 persisted A2UI surfaces must replay into TrajectoryLedger", 3, a2uiLedgerCount);
        Assert.assertNotNull(gateMarkdown);
        Assert.assertTrue("Exported Markdown must format DataTable as GFM table", gateMarkdown.contains("| Env | Docs | Gate |"));
        Assert.assertTrue(gateMarkdown.contains("| prod | 8 | PASS |"));
        Assert.assertTrue(gateMarkdown.contains("**Coverage**: 92% — 23/25"));
        Assert.assertTrue(gateMarkdown.contains("`PASS` — lint + validate"));

        // Smart restore policy into a brand-new TuiA2uiBridge (simulating daemon restart / Desktop<->TUI handoff)
        List<A2uiTrajectorySupport.RestoredSurface> restored = A2uiTrajectorySupport.restoreSurfacesFromEvents(reloadedEvents);
        Assert.assertEquals(3, restored.size());

        TuiA2uiBridge freshBridge = new TuiA2uiBridge(ws, null);
        freshBridge.restorePersistedSurfaces(restored);

        // Older non-blocking surface -> ARCHIVED (read-only, 409 on action)
        Assert.assertEquals(A2uiSurfaceLifecycleState.ARCHIVED, freshBridge.getDispatcher().getSurface("gate_t1").getState());
        A2uiDaemonHandler.Response archivedAct = A2uiDaemonHandler.handle("POST", "/a2ui/action",
                CliJson.parseObjectOrNull("{\"surfaceId\":\"gate_t1\",\"name\":\"refresh\"}"), freshBridge);
        Assert.assertEquals(409, archivedAct.status);

        // Unanswered blocking form from before restart -> EXPIRED (409 on action)
        Assert.assertEquals(A2uiSurfaceLifecycleState.EXPIRED, freshBridge.getDispatcher().getSurface("ask_t1").getState());
        A2uiDaemonHandler.Response expiredAct = A2uiDaemonHandler.handle("POST", "/a2ui/action",
                CliJson.parseObjectOrNull("{\"surfaceId\":\"ask_t1\",\"name\":\"submitForm\"}"), freshBridge);
        Assert.assertEquals(409, expiredAct.status);

        // Latest turn's non-blocking surface -> remains ACTIVE and accepts actions + Studio RPC
        Assert.assertEquals(A2uiSurfaceLifecycleState.ACTIVE, freshBridge.getDispatcher().getSurface("gate_t2").getState());
        A2uiDaemonHandler.Response liveAct = A2uiDaemonHandler.handle("POST", "/a2ui/action",
                CliJson.parseObjectOrNull("{\"surfaceId\":\"gate_t2\",\"name\":\"runProd\"}"), freshBridge);
        Assert.assertEquals(200, liveAct.status);
        A2uiDaemonHandler.Response liveRpc = A2uiDaemonHandler.handle("POST", "/a2ui/rpc",
                CliJson.parseObjectOrNull("{\"callId\":\"r1\",\"surfaceId\":\"gate_t2\",\"name\":\"studio.validatePath\",\"args\":{\"path\":\"README.md\"}}"),
                freshBridge);
        Assert.assertEquals(200, liveRpc.status);

        // Exact-position turn decoration strips raw <a2ui> DSL and preserves [text_before, a2ui, text_after] segments
        List<Map<String, Object>> rawTurns = buildRawAssistantTurns(reloadedEvents);
        List<Map<String, Object>> decorated = A2uiTrajectorySupport.decorateReplayedTurns(rawTurns, reloadedEvents);
        Map<String, Object> turn1Assistant = findAssistantTurn(decorated, "a-turn-1");
        Assert.assertNotNull(turn1Assistant);
        String t1Text = String.valueOf(turn1Assistant.get("text"));
        Assert.assertFalse("Raw <a2ui> DSL must never leak into replayed turn text", t1Text.contains("<a2ui"));
        Assert.assertTrue(t1Text.contains("Before scan."));
        Assert.assertTrue(t1Text.contains("After scan."));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> t1Segments = (List<Map<String, Object>>) turn1Assistant.get("segments");
        Assert.assertNotNull(t1Segments);
        Assert.assertEquals(4, t1Segments.size());
        Assert.assertEquals("text", t1Segments.get(0).get("type"));
        Assert.assertEquals("Before scan.", t1Segments.get(0).get("text"));
        Assert.assertEquals("a2ui", t1Segments.get(1).get("type"));
        Assert.assertEquals("gate_t1", t1Segments.get(1).get("surfaceId"));
        Assert.assertEquals("archived", t1Segments.get(1).get("state"));
        Assert.assertEquals("text", t1Segments.get(2).get("type"));
        Assert.assertEquals("After scan.", t1Segments.get(2).get("text"));
        Assert.assertEquals("a2ui", t1Segments.get(3).get("type"));
        Assert.assertEquals("ask_t1", t1Segments.get(3).get("surfaceId"));
        Assert.assertEquals("expired", t1Segments.get(3).get("state"));

        // Truncated raw <a2ui> tag on Turn 2 is also cleanly stripped and replaced with persisted active surface
        Map<String, Object> turn2Assistant = findAssistantTurn(decorated, "a-turn-2");
        Assert.assertNotNull(turn2Assistant);
        Assert.assertFalse(String.valueOf(turn2Assistant.get("text")).contains("<a2ui"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> t2Segments = (List<Map<String, Object>>) turn2Assistant.get("segments");
        Assert.assertEquals(2, t2Segments.size());
        Assert.assertEquals("text", t2Segments.get(0).get("type"));
        Assert.assertEquals("a2ui", t2Segments.get(1).get("type"));
        Assert.assertEquals("gate_t2", t2Segments.get(1).get("surfaceId"));
        Assert.assertEquals("active", t2Segments.get(1).get("state"));

        // Export decorated turn to Markdown keeps exact chronological prose + GFM table
        StringBuilder exported = new StringBuilder();
        A2uiTrajectorySupport.appendAssistantTurnToMarkdown(exported, turn1Assistant);
        String md = exported.toString();
        int idxBefore = md.indexOf("Before scan.");
        int idxTable = md.indexOf("| Env | Docs | Gate |");
        int idxAfter = md.indexOf("After scan.");
        Assert.assertTrue("Exported Markdown must keep exact [before, table, after] order",
                idxBefore >= 0 && idxTable > idxBefore && idxAfter > idxTable);
    }

    private static SessionEvent simpleEvent(String sessionId, String turnId, SessionEventType type,
                                            String summary, Map<String, Object> payload) {
        return SessionEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .sessionId(sessionId)
                .turnId(turnId)
                .type(type)
                .timestamp(System.currentTimeMillis())
                .summary(summary)
                .payload(payload)
                .build();
    }

    private static Map<String, Object> assistantPayload(String output) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("kind", "assistant");
        m.put("output", output);
        return m;
    }

    private static List<Map<String, Object>> buildRawAssistantTurns(List<SessionEvent> events) {
        List<Map<String, Object>> turns = new ArrayList<Map<String, Object>>();
        Map<String, Map<String, Object>> byTurn = new LinkedHashMap<String, Map<String, Object>>();
        for (SessionEvent ev : events) {
            if (ev.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                Map<String, Object> turn = byTurn.get(ev.getTurnId());
                if (turn == null) {
                    turn = new LinkedHashMap<String, Object>();
                    turn.put("id", "a-" + ev.getTurnId());
                    turn.put("role", "assistant");
                    turn.put("text", "");
                    byTurn.put(ev.getTurnId(), turn);
                    turns.add(turn);
                }
                String out = String.valueOf(ev.getPayload().get("output"));
                String prev = String.valueOf(turn.get("text"));
                turn.put("text", prev.isEmpty() ? out : prev + "\n" + out);
            }
        }
        return turns;
    }

    private static Map<String, Object> findAssistantTurn(List<Map<String, Object>> turns, String id) {
        for (Map<String, Object> t : turns) {
            if (id.equals(t.get("id"))) {
                return t;
            }
        }
        return null;
    }
}
