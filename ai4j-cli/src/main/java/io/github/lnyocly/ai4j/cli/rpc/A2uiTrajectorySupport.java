package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiMarkdownFormatter;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.model.BlockType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * First-class A2UI v1.0 persistence, trajectory ledger recording, exact-position session replay,
 * and clean Markdown export helper for {@link TuiBridgeService} and {@link TrajectoryLedger}.
 */
final class A2uiTrajectorySupport {

    static final String EVENT_KIND_A2UI_SURFACE = "a2ui_surface";
    static final String EVENT_KIND_A2UI_STATE = "a2ui_state";
    static final String ENTRY_KIND_A2UI = "a2ui";

    private static final Pattern A2UI_BLOCK_PATTERN =
            Pattern.compile("(?is)<a2ui\\b([^>]*)>.*?</a2ui>");
    private static final Pattern A2UI_UNCLOSED_TAIL_PATTERN =
            Pattern.compile("(?is)<a2ui\\b[^>]*>.*$");
    private static final Pattern ATTR_PATTERN =
            Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*[\"']([^\"']*)[\"']");

    static final class RestoredSurface {
        final String surfaceId;
        final String turnId;
        final String callId;
        final A2uiSurfaceSnapshot snapshot;
        final A2uiEnvelope envelope;
        final long timestampMs;

        RestoredSurface(String surfaceId,
                        String turnId,
                        String callId,
                        A2uiSurfaceSnapshot snapshot,
                        A2uiEnvelope envelope,
                        long timestampMs) {
            this.surfaceId = surfaceId;
            this.turnId = turnId;
            this.callId = callId;
            this.snapshot = snapshot;
            this.envelope = envelope;
            this.timestampMs = timestampMs;
        }

        Map<String, Object> toSegmentMap() {
            Map<String, Object> seg = new LinkedHashMap<String, Object>();
            seg.put("type", "a2ui");
            seg.put("surfaceId", surfaceId);
            if (!isBlank(snapshot.getTitle())) {
                seg.put("title", snapshot.getTitle());
            }
            seg.put("state", snapshot.getState().getWireValue());
            seg.put("blocking", Boolean.valueOf(snapshot.isBlocking()));
            if (!isBlank(turnId)) {
                seg.put("turnId", turnId);
            }
            if (!isBlank(callId)) {
                seg.put("callId", callId);
            }
            seg.put("envelope", A2uiJson.toMap(envelope));
            seg.put("markdown", A2uiMarkdownFormatter.toMarkdown(snapshot));
            return seg;
        }
    }

    private A2uiTrajectorySupport() {
    }

    /** Persists a compiled A2UI surface snapshot into the session's durable event log. */
    static void persistSurface(CodingSessionManager manager,
                               String sessionId,
                               String runId,
                               String turnId,
                               A2uiSurfaceSnapshot snapshot,
                               A2uiEnvelope envelope,
                               String callId) {
        if (manager == null || isBlank(sessionId) || snapshot == null || envelope == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("kind", EVENT_KIND_A2UI_SURFACE);
        payload.put("surfaceId", snapshot.getSurfaceId());
        if (!isBlank(snapshot.getTitle())) {
            payload.put("title", snapshot.getTitle());
        }
        payload.put("catalogId", snapshot.getCatalogId());
        payload.put("state", snapshot.getState().getWireValue());
        payload.put("blocking", Boolean.valueOf(snapshot.isBlocking()));
        if (!isBlank(callId)) {
            payload.put("callId", callId.trim());
        }
        payload.put("envelope", A2uiJson.toMap(envelope));
        if (!snapshot.getDataModel().isEmpty()) {
            payload.put("dataModel", snapshot.getDataModel());
        }
        payload.put("markdown", A2uiMarkdownFormatter.toMarkdown(snapshot));
        try {
            manager.appendEvent(sessionId, SessionEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .sessionId(sessionId)
                    .runId(isBlank(runId) ? null : runId.trim())
                    .turnId(isBlank(turnId) ? null : turnId.trim())
                    .type(SessionEventType.TASK_UPDATED)
                    .timestamp(System.currentTimeMillis())
                    .summary(snapshot.toCompactSummary())
                    .payload(payload)
                    .build());
        } catch (Exception ignored) {
        }
    }

    /** Persists an A2UI surface lifecycle transition (submitted / archived / expired) and optional dataModel. */
    static void persistSurfaceState(CodingSessionManager manager,
                                    String sessionId,
                                    String runId,
                                    String turnId,
                                    String surfaceId,
                                    A2uiSurfaceLifecycleState state,
                                    String reason,
                                    Map<String, Object> dataModel) {
        if (manager == null || isBlank(sessionId) || isBlank(surfaceId) || state == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("kind", EVENT_KIND_A2UI_STATE);
        payload.put("surfaceId", surfaceId.trim());
        payload.put("state", state.getWireValue());
        if (!isBlank(reason)) {
            payload.put("reason", reason.trim());
        }
        if (dataModel != null && !dataModel.isEmpty()) {
            payload.put("dataModel", new LinkedHashMap<String, Object>(dataModel));
        }
        try {
            manager.appendEvent(sessionId, SessionEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .sessionId(sessionId)
                    .runId(isBlank(runId) ? null : runId.trim())
                    .turnId(isBlank(turnId) ? null : turnId.trim())
                    .type(SessionEventType.TASK_UPDATED)
                    .timestamp(System.currentTimeMillis())
                    .summary("[A2UI surface=" + surfaceId.trim() + " state=" + state.getWireValue() + "]")
                    .payload(payload)
                    .build());
        } catch (Exception ignored) {
        }
    }

    /** Builds a first-class {@code kind="a2ui"} entry for {@link TrajectoryLedger}. */
    static Map<String, Object> buildLedgerEntry(int seq,
                                                int turnNumber,
                                                int stepNumber,
                                                String turnId,
                                                A2uiSurfaceSnapshot snapshot,
                                                A2uiEnvelope envelope,
                                                String callId,
                                                long timestampMs) {
        String surfaceId = snapshot.getSurfaceId();
        String markdown = A2uiMarkdownFormatter.toMarkdown(snapshot);
        String summary = snapshot.toCompactSummary();
        Map<String, Object> tb = new LinkedHashMap<String, Object>();
        tb.put("type", BlockType.TEXT.name());
        tb.put("text", markdown);

        Map<String, Object> envMap = A2uiJson.toMap(envelope != null ? envelope : snapshot.toCreateSurfaceEnvelope());
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("surfaceId", surfaceId);
        raw.put("title", snapshot.getTitle());
        raw.put("state", snapshot.getState().getWireValue());
        raw.put("blocking", Boolean.valueOf(snapshot.isBlocking()));
        if (!isBlank(callId)) {
            raw.put("callId", callId.trim());
        }
        raw.put("envelope", envMap);
        if (!snapshot.getDataModel().isEmpty()) {
            raw.put("dataModel", new LinkedHashMap<String, Object>(snapshot.getDataModel()));
        }
        raw.put("markdown", markdown);

        Map<String, Object> entry = new LinkedHashMap<String, Object>();
        entry.put("id", "tr-" + seq);
        entry.put("seq", Integer.valueOf(seq));
        entry.put("kind", ENTRY_KIND_A2UI);
        entry.put("role", "A2UI");
        entry.put("source", "a2ui:" + (surfaceId == null ? "surface" : surfaceId));
        entry.put("turnNumber", Integer.valueOf(Math.max(1, turnNumber)));
        entry.put("stepNumber", Integer.valueOf(Math.max(1, stepNumber)));
        if (!isBlank(turnId)) {
            entry.put("turnId", turnId.trim());
        }
        entry.put("status", snapshot.getState().getWireValue());
        entry.put("durationMs", Long.valueOf(0L));
        entry.put("timestampMs", Long.valueOf(timestampMs > 0L ? timestampMs : System.currentTimeMillis()));
        entry.put("summary", summary);
        entry.put("preview", markdown);
        entry.put("blocks", Collections.singletonList(tb));
        entry.put("surfaceId", surfaceId);
        if (!isBlank(snapshot.getTitle())) {
            entry.put("title", snapshot.getTitle());
        }
        entry.put("state", snapshot.getState().getWireValue());
        entry.put("blocking", Boolean.valueOf(snapshot.isBlocking()));
        if (!isBlank(callId)) {
            entry.put("callId", callId.trim());
        }
        entry.put("envelope", envMap);
        if (!snapshot.getDataModel().isEmpty()) {
            entry.put("dataModel", new LinkedHashMap<String, Object>(snapshot.getDataModel()));
        }
        entry.put("markdown", markdown);
        entry.put("rawContent", raw);
        return entry;
    }

    /** Updates an existing {@code kind="a2ui"} ledger entry in-place when its lifecycle state or dataModel changes. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> updateLedgerEntryState(List<Map<String, Object>> entries,
                                                      String surfaceId,
                                                      A2uiSurfaceLifecycleState state,
                                                      String reason,
                                                      Map<String, Object> dataModel) {
        if (entries == null || isBlank(surfaceId) || state == null) {
            return null;
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            Map<String, Object> entry = entries.get(i);
            if (entry != null && ENTRY_KIND_A2UI.equals(entry.get("kind"))
                    && surfaceId.equals(entry.get("surfaceId"))) {
                entry.put("state", state.getWireValue());
                entry.put("status", state.getWireValue());
                if (!isBlank(reason)) {
                    entry.put("reason", reason.trim());
                }
                A2uiSurfaceSnapshot snap = snapshotFromEnvelopeObject(entry.get("envelope"), surfaceId, state, dataModel);
                if (snap != null) {
                    if (dataModel != null && !dataModel.isEmpty()) {
                        snap.setDataModel(dataModel);
                        entry.put("dataModel", new LinkedHashMap<String, Object>(dataModel));
                    }
                    String markdown = A2uiMarkdownFormatter.toMarkdown(snap);
                    Map<String, Object> envMap = A2uiJson.toMap(snap.toCreateSurfaceEnvelope());
                    entry.put("envelope", envMap);
                    entry.put("summary", snap.toCompactSummary());
                    entry.put("preview", markdown);
                    entry.put("markdown", markdown);
                    Map<String, Object> tb = new LinkedHashMap<String, Object>();
                    tb.put("type", BlockType.TEXT.name());
                    tb.put("text", markdown);
                    entry.put("blocks", Collections.singletonList(tb));
                    if (entry.get("rawContent") instanceof Map) {
                        Map<String, Object> raw = (Map<String, Object>) entry.get("rawContent");
                        raw.put("state", state.getWireValue());
                        raw.put("envelope", envMap);
                        raw.put("markdown", markdown);
                        if (dataModel != null && !dataModel.isEmpty()) {
                            raw.put("dataModel", new LinkedHashMap<String, Object>(dataModel));
                        }
                    }
                }
                return entry;
            }
        }
        return null;
    }

    /** Replays persisted {@code a2ui_surface} / {@code a2ui_state} session events into {@link TrajectoryLedger}. */
    @SuppressWarnings("unchecked")
    static void replaySessionEventIntoLedger(TrajectoryLedger ledger, SessionEvent ev) {
        if (ledger == null || ev == null || ev.getType() != SessionEventType.TASK_UPDATED || ev.getPayload() == null) {
            return;
        }
        Map<String, Object> payload = ev.getPayload();
        String kind = asString(payload.get("kind")).trim();
        if (EVENT_KIND_A2UI_SURFACE.equals(kind)) {
            String surfaceId = asString(payload.get("surfaceId")).trim();
            A2uiSurfaceLifecycleState state = parseState(asString(payload.get("state")));
            Map<String, Object> dataModel = payload.get("dataModel") instanceof Map
                    ? (Map<String, Object>) payload.get("dataModel") : null;
            A2uiSurfaceSnapshot snap = snapshotFromEnvelopeObject(payload.get("envelope"), surfaceId, state, dataModel);
            if (snap == null) {
                return;
            }
            if (Boolean.TRUE.equals(payload.get("blocking"))) {
                snap.setBlocking(true);
            }
            String title = asString(payload.get("title")).trim();
            if (!title.isEmpty()) {
                snap.setTitle(title);
            }
            String callId = asString(payload.get("callId")).trim();
            ledger.recordA2uiSurface(
                    ledger.currentTurnNumber(),
                    ledger.currentStepNumber() + 1,
                    ev.getTurnId(),
                    snap,
                    snap.toCreateSurfaceEnvelope(),
                    callId.isEmpty() ? null : callId,
                    ev.getTimestamp());
        } else if (EVENT_KIND_A2UI_STATE.equals(kind)) {
            String surfaceId = asString(payload.get("surfaceId")).trim();
            A2uiSurfaceLifecycleState state = parseState(asString(payload.get("state")));
            String reason = asString(payload.get("reason")).trim();
            Map<String, Object> dataModel = payload.get("dataModel") instanceof Map
                    ? (Map<String, Object>) payload.get("dataModel") : null;
            ledger.updateA2uiSurfaceState(surfaceId, state, reason, dataModel);
        }
    }

    /**
     * Reconstructs ordered persisted A2UI surfaces from a session's event log using smart restore policy:
     * <ul>
     *   <li>Pending blocking surfaces still {@code active} expire cleanly (blocked threads do not survive restarts).</li>
     *   <li>Non-blocking surfaces from older turns downgrade to {@code archived} (collapsed read-only).</li>
     *   <li>The latest turn's non-blocking {@code active} surface remains {@code active} and actionable.</li>
     * </ul>
     */
    @SuppressWarnings("unchecked")
    static List<RestoredSurface> restoreSurfacesFromEvents(List<SessionEvent> events) {
        if (events == null || events.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, RestoredSurface> byId = new LinkedHashMap<String, RestoredSurface>();
        String latestTurnId = null;
        for (SessionEvent ev : events) {
            if (ev == null || ev.getType() == null) {
                continue;
            }
            if (!isBlank(ev.getTurnId()) && (ev.getType() == SessionEventType.USER_MESSAGE
                    || ev.getType() == SessionEventType.ASSISTANT_MESSAGE
                    || ev.getType() == SessionEventType.TASK_UPDATED)) {
                latestTurnId = ev.getTurnId().trim();
            }
            if (ev.getType() != SessionEventType.TASK_UPDATED || ev.getPayload() == null) {
                continue;
            }
            Map<String, Object> payload = ev.getPayload();
            String kind = asString(payload.get("kind")).trim();
            if (EVENT_KIND_A2UI_SURFACE.equals(kind)) {
                String surfaceId = asString(payload.get("surfaceId")).trim();
                A2uiSurfaceLifecycleState state = parseState(asString(payload.get("state")));
                Map<String, Object> dm = payload.get("dataModel") instanceof Map
                        ? (Map<String, Object>) payload.get("dataModel") : null;
                A2uiSurfaceSnapshot snap = snapshotFromEnvelopeObject(payload.get("envelope"), surfaceId, state, dm);
                if (snap == null) {
                    continue;
                }
                if (Boolean.TRUE.equals(payload.get("blocking"))) {
                    snap.setBlocking(true);
                }
                String title = asString(payload.get("title")).trim();
                if (!title.isEmpty()) {
                    snap.setTitle(title);
                }
                String turnId = isBlank(ev.getTurnId()) ? null : ev.getTurnId().trim();
                String callId = asString(payload.get("callId")).trim();
                byId.put(snap.getSurfaceId(), new RestoredSurface(
                        snap.getSurfaceId(), turnId, callId.isEmpty() ? null : callId,
                        snap, snap.toCreateSurfaceEnvelope(), ev.getTimestamp()));
            } else if (EVENT_KIND_A2UI_STATE.equals(kind)) {
                String surfaceId = asString(payload.get("surfaceId")).trim();
                RestoredSurface existing = byId.get(surfaceId);
                if (existing == null) {
                    continue;
                }
                A2uiSurfaceLifecycleState state = parseState(asString(payload.get("state")));
                existing.snapshot.setState(state);
                if (payload.get("dataModel") instanceof Map) {
                    existing.snapshot.setDataModel((Map<String, Object>) payload.get("dataModel"));
                }
                byId.put(surfaceId, new RestoredSurface(
                        existing.surfaceId, existing.turnId, existing.callId,
                        existing.snapshot, existing.snapshot.toCreateSurfaceEnvelope(), existing.timestampMs));
            }
        }
        if (byId.isEmpty()) {
            return Collections.emptyList();
        }
        List<RestoredSurface> out = new ArrayList<RestoredSurface>(byId.size());
        for (RestoredSurface item : byId.values()) {
            A2uiSurfaceSnapshot snap = item.snapshot;
            if (snap.getState() == A2uiSurfaceLifecycleState.ACTIVE) {
                if (snap.isBlocking()) {
                    snap.setState(A2uiSurfaceLifecycleState.EXPIRED);
                } else if (latestTurnId != null && item.turnId != null && !latestTurnId.equals(item.turnId)) {
                    snap.setState(A2uiSurfaceLifecycleState.ARCHIVED);
                }
            }
            out.add(new RestoredSurface(
                    item.surfaceId, item.turnId, item.callId,
                    snap, snap.toCreateSurfaceEnvelope(), item.timestampMs));
        }
        return out;
    }

    /**
     * Attaches exact-position chronological {@code segments} and {@code a2uiSurfaces} onto replayed
     * assistant turns while stripping raw {@code <a2ui>...</a2ui>} Express DSL blocks from {@code text}.
     */
    static List<Map<String, Object>> decorateReplayedTurns(List<Map<String, Object>> turns,
                                                           List<SessionEvent> events) {
        if (turns == null || turns.isEmpty() || events == null || events.isEmpty()) {
            return turns;
        }
        List<RestoredSurface> restored = restoreSurfacesFromEvents(events);
        if (restored.isEmpty()) {
            return turns;
        }
        Map<String, RestoredSurface> restoredById = new LinkedHashMap<String, RestoredSurface>();
        Map<String, List<RestoredSurface>> restoredByTurn = new LinkedHashMap<String, List<RestoredSurface>>();
        for (RestoredSurface r : restored) {
            restoredById.put(r.surfaceId, r);
            if (!isBlank(r.turnId)) {
                List<RestoredSurface> list = restoredByTurn.get(r.turnId);
                if (list == null) {
                    list = new ArrayList<RestoredSurface>();
                    restoredByTurn.put(r.turnId, list);
                }
                list.add(r);
            }
        }
        // Group raw chronological event sequence per turnId for multi-step ordering
        Map<String, List<SessionEvent>> eventsByTurn = new LinkedHashMap<String, List<SessionEvent>>();
        for (SessionEvent ev : events) {
            if (ev == null || isBlank(ev.getTurnId())) {
                continue;
            }
            String tid = ev.getTurnId().trim();
            if (!restoredByTurn.containsKey(tid)) {
                continue;
            }
            List<SessionEvent> list = eventsByTurn.get(tid);
            if (list == null) {
                list = new ArrayList<SessionEvent>();
                eventsByTurn.put(tid, list);
            }
            list.add(ev);
        }

        for (Map<String, Object> turn : turns) {
            if (turn == null || !"assistant".equals(turn.get("role"))) {
                continue;
            }
            String id = asString(turn.get("id"));
            String turnId = id.startsWith("a-") ? id.substring(2) : id;
            List<RestoredSurface> turnSurfaces = restoredByTurn.get(turnId);
            if (turnSurfaces == null || turnSurfaces.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> segments = buildTurnSegments(
                    eventsByTurn.get(turnId), turnSurfaces, restoredById, asString(turn.get("text")));
            StringBuilder cleanProse = new StringBuilder();
            List<Map<String, Object>> surfaceMaps = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> seg : segments) {
                if ("text".equals(seg.get("type"))) {
                    String t = asString(seg.get("text")).trim();
                    if (!t.isEmpty()) {
                        if (cleanProse.length() > 0) {
                            cleanProse.append("\n\n");
                        }
                        cleanProse.append(t);
                    }
                } else if ("a2ui".equals(seg.get("type"))) {
                    surfaceMaps.add(seg);
                }
            }
            turn.put("text", cleanProse.toString());
            turn.put("segments", segments);
            turn.put("a2uiSurfaces", surfaceMaps);
        }
        return turns;
    }

    /** Formats a {@code kind="a2ui"} trajectory entry into clean Markdown for session export. */
    static String formatLedgerEntryToMarkdown(Map<String, Object> entry) {
        if (entry == null) {
            return "";
        }
        String preformatted = asString(entry.get("markdown")).trim();
        if (!preformatted.isEmpty()) {
            return preformatted;
        }
        A2uiSurfaceSnapshot snap = snapshotFromEnvelopeObject(
                entry.get("envelope"),
                asString(entry.get("surfaceId")),
                parseState(asString(entry.get("state"))),
                null);
        if (snap != null) {
            return A2uiMarkdownFormatter.toMarkdown(snap);
        }
        return asString(entry.get("preview")).trim();
    }

    /** Appends an assistant turn's text and persisted A2UI surfaces in chronological order to a Markdown export. */
    @SuppressWarnings("unchecked")
    static void appendAssistantTurnToMarkdown(StringBuilder md, Map<String, Object> turn) {
        if (md == null || turn == null) {
            return;
        }
        if (turn.get("segments") instanceof List) {
            List<Map<String, Object>> segments = (List<Map<String, Object>>) turn.get("segments");
            boolean wroteHeader = false;
            for (Map<String, Object> seg : segments) {
                if (seg == null) {
                    continue;
                }
                String type = asString(seg.get("type"));
                if ("text".equals(type)) {
                    String text = asString(seg.get("text")).trim();
                    if (!text.isEmpty()) {
                        if (!wroteHeader) {
                            md.append("## Assistant\n\n");
                            wroteHeader = true;
                        }
                        md.append(text).append("\n\n");
                    }
                } else if ("a2ui".equals(type)) {
                    String a2uiMd = asString(seg.get("markdown")).trim();
                    if (a2uiMd.isEmpty()) {
                        a2uiMd = formatLedgerEntryToMarkdown(seg);
                    }
                    if (!a2uiMd.isEmpty()) {
                        if (!wroteHeader) {
                            md.append("## Assistant\n\n");
                            wroteHeader = true;
                        }
                        md.append(a2uiMd).append("\n\n");
                    }
                }
            }
            if (wroteHeader) {
                return;
            }
        }
        String text = asString(turn.get("text")).trim();
        if (!text.isEmpty()) {
            md.append("## Assistant\n\n").append(text).append("\n\n");
        }
    }

    private static List<Map<String, Object>> buildTurnSegments(List<SessionEvent> turnEvents,
                                                               List<RestoredSurface> turnSurfaces,
                                                               Map<String, RestoredSurface> restoredById,
                                                               String fallbackText) {
        List<Map<String, Object>> segments = new ArrayList<Map<String, Object>>();
        Set<String> emittedSurfaceIds = new HashSet<String>();
        Set<String> inlineMatchedIds = collectInlineTagSurfaceIds(turnEvents, turnSurfaces);

        if (turnEvents != null && !turnEvents.isEmpty()) {
            int nextUnmatchedIdx = 0;
            for (SessionEvent ev : turnEvents) {
                if (ev == null || ev.getType() == null) {
                    continue;
                }
                Map<String, Object> payload = ev.getPayload();
                if (ev.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                    String kind = payload == null ? null : asString(payload.get("kind")).trim();
                    if ("reasoning".equalsIgnoreCase(kind) || "thinking".equalsIgnoreCase(kind)) {
                        continue;
                    }
                    String text = payload != null && payload.get("output") != null
                            ? String.valueOf(payload.get("output")) : asString(ev.getSummary());
                    nextUnmatchedIdx = splitAssistantTextIntoSegments(
                            text, turnSurfaces, restoredById, emittedSurfaceIds, nextUnmatchedIdx, segments);
                } else if (ev.getType() == SessionEventType.TASK_UPDATED && payload != null
                        && EVENT_KIND_A2UI_SURFACE.equals(asString(payload.get("kind")).trim())) {
                    String sid = asString(payload.get("surfaceId")).trim();
                    if (!inlineMatchedIds.contains(sid) && !emittedSurfaceIds.contains(sid)) {
                        RestoredSurface rs = restoredById.get(sid);
                        if (rs != null) {
                            segments.add(rs.toSegmentMap());
                            emittedSurfaceIds.add(sid);
                        }
                    }
                }
            }
        } else {
            splitAssistantTextIntoSegments(fallbackText, turnSurfaces, restoredById, emittedSurfaceIds, 0, segments);
        }

        for (RestoredSurface rs : turnSurfaces) {
            if (!emittedSurfaceIds.contains(rs.surfaceId)) {
                segments.add(rs.toSegmentMap());
                emittedSurfaceIds.add(rs.surfaceId);
            }
        }
        return segments;
    }

    private static Set<String> collectInlineTagSurfaceIds(List<SessionEvent> turnEvents,
                                                          List<RestoredSurface> turnSurfaces) {
        Set<String> matched = new HashSet<String>();
        if (turnEvents == null) {
            return matched;
        }
        int seqIdx = 0;
        for (SessionEvent ev : turnEvents) {
            if (ev == null || ev.getType() != SessionEventType.ASSISTANT_MESSAGE) {
                continue;
            }
            Map<String, Object> payload = ev.getPayload();
            String kind = payload == null ? null : asString(payload.get("kind")).trim();
            if ("reasoning".equalsIgnoreCase(kind) || "thinking".equalsIgnoreCase(kind)) {
                continue;
            }
            String text = payload != null && payload.get("output") != null
                    ? String.valueOf(payload.get("output")) : asString(ev.getSummary());
            Matcher m = A2UI_BLOCK_PATTERN.matcher(text);
            while (m.find()) {
                String explicitId = extractSurfaceIdAttr(m.group(1));
                if (explicitId != null) {
                    matched.add(explicitId);
                } else if (seqIdx < turnSurfaces.size()) {
                    matched.add(turnSurfaces.get(seqIdx++).surfaceId);
                }
            }
            String remaining = m.replaceAll("");
            Matcher tail = A2UI_UNCLOSED_TAIL_PATTERN.matcher(remaining);
            if (tail.find()) {
                String explicitId = extractSurfaceIdAttr(tail.group(0));
                if (explicitId != null) {
                    matched.add(explicitId);
                } else if (seqIdx < turnSurfaces.size()) {
                    matched.add(turnSurfaces.get(seqIdx++).surfaceId);
                }
            }
        }
        return matched;
    }

    private static int splitAssistantTextIntoSegments(String rawText,
                                                      List<RestoredSurface> turnSurfaces,
                                                      Map<String, RestoredSurface> restoredById,
                                                      Set<String> emittedSurfaceIds,
                                                      int nextUnmatchedIdx,
                                                      List<Map<String, Object>> out) {
        if (isBlank(rawText)) {
            return nextUnmatchedIdx;
        }
        Matcher m = A2UI_BLOCK_PATTERN.matcher(rawText);
        int cursor = 0;
        while (m.find()) {
            appendTextSegment(out, rawText.substring(cursor, m.start()));
            String explicitId = extractSurfaceIdAttr(m.group(1));
            RestoredSurface target = explicitId != null ? restoredById.get(explicitId) : null;
            if (target == null) {
                while (nextUnmatchedIdx < turnSurfaces.size()
                        && emittedSurfaceIds.contains(turnSurfaces.get(nextUnmatchedIdx).surfaceId)) {
                    nextUnmatchedIdx++;
                }
                if (nextUnmatchedIdx < turnSurfaces.size()) {
                    target = turnSurfaces.get(nextUnmatchedIdx++);
                }
            }
            if (target != null && emittedSurfaceIds.add(target.surfaceId)) {
                out.add(target.toSegmentMap());
            }
            cursor = m.end();
        }
        String tail = rawText.substring(cursor);
        Matcher unclosed = A2UI_UNCLOSED_TAIL_PATTERN.matcher(tail);
        if (unclosed.find()) {
            appendTextSegment(out, tail.substring(0, unclosed.start()));
            String explicitId = extractSurfaceIdAttr(unclosed.group(0));
            RestoredSurface target = explicitId != null ? restoredById.get(explicitId) : null;
            if (target == null) {
                while (nextUnmatchedIdx < turnSurfaces.size()
                        && emittedSurfaceIds.contains(turnSurfaces.get(nextUnmatchedIdx).surfaceId)) {
                    nextUnmatchedIdx++;
                }
                if (nextUnmatchedIdx < turnSurfaces.size()) {
                    target = turnSurfaces.get(nextUnmatchedIdx++);
                }
            }
            if (target != null && emittedSurfaceIds.add(target.surfaceId)) {
                out.add(target.toSegmentMap());
            }
        } else {
            appendTextSegment(out, tail);
        }
        return nextUnmatchedIdx;
    }

    private static void appendTextSegment(List<Map<String, Object>> out, String text) {
        if (isBlank(text)) {
            return;
        }
        String cleaned = text.trim();
        if (!out.isEmpty() && "text".equals(out.get(out.size() - 1).get("type"))) {
            Map<String, Object> prev = out.get(out.size() - 1);
            prev.put("text", asString(prev.get("text")) + "\n\n" + cleaned);
            return;
        }
        Map<String, Object> seg = new LinkedHashMap<String, Object>();
        seg.put("type", "text");
        seg.put("text", cleaned);
        out.add(seg);
    }

    private static String extractSurfaceIdAttr(String attrText) {
        if (isBlank(attrText)) {
            return null;
        }
        Matcher m = ATTR_PATTERN.matcher(attrText);
        while (m.find()) {
            String key = m.group(1).toLowerCase(Locale.ROOT);
            String val = m.group(2).trim();
            if (("surface".equals(key) || "id".equals(key) || "surfaceid".equals(key)) && !val.isEmpty()) {
                return val;
            }
        }
        return null;
    }

    private static A2uiSurfaceSnapshot snapshotFromEnvelopeObject(Object rawEnvelope,
                                                                  String fallbackSurfaceId,
                                                                  A2uiSurfaceLifecycleState state,
                                                                  Map<String, Object> overrideDataModel) {
        if (rawEnvelope == null) {
            return null;
        }
        try {
            A2uiEnvelope env = A2uiJson.fromTree(A2uiJson.toTree(rawEnvelope));
            String sid = !isBlank(env.resolvedSurfaceId()) ? env.resolvedSurfaceId() : fallbackSurfaceId;
            if (isBlank(sid)) {
                return null;
            }
            String catalogId = env.getCreateSurface() == null ? null : env.getCreateSurface().getCatalogId();
            A2uiSurfaceSnapshot snap = new A2uiSurfaceSnapshot(sid, catalogId);
            snap.apply(env);
            if (overrideDataModel != null && !overrideDataModel.isEmpty()) {
                snap.setDataModel(overrideDataModel);
            }
            if (state != null) {
                snap.setState(state);
            }
            return snap;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static A2uiSurfaceLifecycleState parseState(String wire) {
        if (isBlank(wire)) {
            return A2uiSurfaceLifecycleState.ACTIVE;
        }
        String norm = wire.trim().toLowerCase(Locale.ROOT);
        for (A2uiSurfaceLifecycleState st : A2uiSurfaceLifecycleState.values()) {
            if (st.getWireValue().equals(norm)) {
                return st;
            }
        }
        return A2uiSurfaceLifecycleState.ACTIVE;
    }

    private static String asString(Object val) {
        return val == null ? "" : String.valueOf(val);
    }

    private static boolean isBlank(String val) {
        return val == null || val.trim().isEmpty();
    }
}
