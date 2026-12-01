package io.github.lnyocly.ai4j.tui.ui;

import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.tui.TuiAssistantPhase;
import io.github.lnyocly.ai4j.tui.TuiAssistantToolView;
import io.github.lnyocly.ai4j.tui.TuiAssistantViewModel;
import io.github.lnyocly.ai4j.tui.TuiConfig;
import io.github.lnyocly.ai4j.tui.TuiInteractionState;
import io.github.lnyocly.ai4j.tui.TuiRenderContext;
import io.github.lnyocly.ai4j.tui.TuiRenderer;
import io.github.lnyocly.ai4j.tui.TuiScreenModel;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.widgets.CollapsibleToolCard;
import io.github.lnyocly.ai4j.tui.ui.widgets.ModalOverlayFrame;
import io.github.lnyocly.ai4j.tui.ui.widgets.MultiLineComposer;
import io.github.lnyocly.ai4j.tui.ui.widgets.RichMarkdownView;
import io.github.lnyocly.ai4j.tui.ui.widgets.StatusFooterBar;
import io.github.lnyocly.ai4j.tui.ui.widgets.TuiBrandMark;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Modern declarative {@link TuiRenderer} composing surface-tiered cards, collapsible tool blocks,
 * markdown/diff highlights, modal overlays, multi-line composer, and status footer bar.
 */
public class ModernTuiSessionRenderer implements TuiRenderer {

    private static final int DEFAULT_WIDTH = 100;
    private static final int DEFAULT_HEIGHT = 30;

    private TuiConfig config;
    private TuiTheme theme;
    private final boolean ansi;

    public ModernTuiSessionRenderer(TuiConfig config, TuiTheme theme, boolean ansi) {
        this.config = config == null ? new TuiConfig() : config;
        this.theme = theme == null ? new TuiTheme() : theme;
        this.ansi = ansi;
    }

    @Override
    public int getMaxEvents() {
        return config == null || config.getMaxEvents() <= 0 ? 12 : config.getMaxEvents();
    }

    @Override
    public String getThemeName() {
        return theme == null || theme.getName() == null ? "obsidian" : theme.getName();
    }

    @Override
    public void updateTheme(TuiConfig config, TuiTheme theme) {
        if (config != null) {
            this.config = config;
        }
        if (theme != null) {
            this.theme = theme;
        }
    }

    @Override
    public String render(TuiScreenModel screenModel) {
        TuiScreenModel model = screenModel == null ? TuiScreenModel.builder().build() : screenModel;
        if (model.getConfig() != null || model.getTheme() != null) {
            updateTheme(model.getConfig(), model.getTheme());
        }
        TuiRenderContext ctx = model.getRenderContext();
        int width = ctx != null && ctx.getTerminalColumns() > 0 ? ctx.getTerminalColumns() : DEFAULT_WIDTH;
        int height = ctx != null && ctx.getTerminalRows() > 0 ? ctx.getTerminalRows() : DEFAULT_HEIGHT;
        TuiInteractionState state = model.getInteractionState();

        List<String> bottomLines = buildBottomChrome(model, state, width);
        TuiComponent modal = resolveOverlayModal(model, state);
        List<String> overlayLines = modal == null ? Collections.<String>emptyList() : modal.renderLines(width);

        int reservedHeight = bottomLines.size() + overlayLines.size() + (overlayLines.isEmpty() ? 1 : 2);
        int feedBudget = Math.max(4, height - reservedHeight);

        List<String> rawFeed = buildFeedLines(model, width);
        List<String> slicedFeed = sliceFeed(rawFeed, feedBudget, state == null ? 0 : state.getTranscriptScrollOffset());

        List<String> frame = new ArrayList<String>(height);
        frame.addAll(slicedFeed);
        if (!overlayLines.isEmpty()) {
            frame.add("");
            frame.addAll(overlayLines);
        }
        if (!frame.isEmpty()) {
            frame.add("");
        }
        frame.addAll(bottomLines);

        return String.join("\n", frame);
    }

    private List<String> buildBottomChrome(TuiScreenModel model, TuiInteractionState state, int width) {
        VStack bottom = new VStack(0);
        bottom.add(new MultiLineComposer(state, theme, ansi));
        if (config == null || config.isShowFooter()) {
            bottom.add(new StatusFooterBar(model, theme, ansi));
        }
        return bottom.renderLines(width);
    }

    private List<String> buildFeedLines(TuiScreenModel model, int width) {
        List<String> lines = new ArrayList<String>();
        List<SessionEvent> events = model.getCachedEvents();
        Set<String> completedToolKeys = buildCompletedToolKeys(events);
        Set<String> persistedToolKeys = buildPersistedToolKeys(events);
        String lastAssistantText = null;
        String lastReasoningText = null;
        if (events != null) {
            for (SessionEvent event : events) {
                if (event == null || event.getType() == null) {
                    continue;
                }
                if (event.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                    String content = firstNonBlank(stringPayload(event.getPayload(), "output"), event.getSummary(), "");
                    if (!content.isEmpty()) {
                        if ("reasoning".equalsIgnoreCase(stringPayload(event.getPayload(), "kind"))) {
                            lastReasoningText = content;
                        } else {
                            lastAssistantText = content;
                        }
                    }
                }
                appendSessionEvent(lines, event, completedToolKeys, width);
            }
        }
        TuiAssistantViewModel live = model.getAssistantViewModel();
        if (live != null) {
            appendLiveAssistant(lines, live, persistedToolKeys, lastAssistantText, lastReasoningText, width);
        }
        if (lines.isEmpty() && model.getAssistantOutput() != null && !model.getAssistantOutput().trim().isEmpty()) {
            lines.addAll(buildHeroWelcome(model.getAssistantOutput(), width, model.getRenderContext()));
        } else if (lines.isEmpty()) {
            lines.addAll(buildHeroWelcome("Ask AI4J to inspect, edit, or test this workspace.", width, model.getRenderContext()));
        }
        return lines;
    }

    private void appendSessionEvent(List<String> out,
                                    SessionEvent event,
                                    Set<String> completedToolKeys,
                                    int width) {
        if (event == null || event.getType() == null) {
            return;
        }
        Map<String, Object> payload = event.getPayload();
        SessionEventType type = event.getType();
        if (type == SessionEventType.USER_MESSAGE) {
            final String input = firstNonBlank(stringPayload(payload, "input"), event.getSummary(), "");
            if (input.isEmpty()) {
                return;
            }
            TuiComponent userCard = innerWidth -> {
                List<String> body = new ArrayList<String>();
                body.add(AnsiStyledText.boldFg("\u276f You", theme.getBrand(), ansi));
                for (String w : AnsiStyledText.wrap(AnsiStyledText.fg(input, theme.getText(), ansi), innerWidth)) {
                    body.add(w);
                }
                return body;
            };
            out.addAll(BoxFrame.builder(userCard)
                    .borderStyle(BoxFrame.BorderStyle.LEFT_ACCENT)
                    .borderHex(theme.getBrand())
                    .surfaceBgHex(theme.getSurfaceElevated())
                    .horizontalPadding(1)
                    .ansi(ansi)
                    .build()
                    .renderLines(width));
            out.add("");
            return;
        }
        if (type == SessionEventType.ASSISTANT_MESSAGE) {
            String content = firstNonBlank(stringPayload(payload, "output"), event.getSummary(), "");
            if (!content.isEmpty()) {
                boolean reasoning = "reasoning".equalsIgnoreCase(stringPayload(payload, "kind"));
                out.addAll(new RichMarkdownView(content, theme, ansi, reasoning).renderLines(width));
                out.add("");
            }
            return;
        }
        if (type == SessionEventType.TOOL_CALL || type == SessionEventType.TOOL_RESULT) {
            String identity = buildToolIdentity(payload, event.getSummary());
            if (type == SessionEventType.TOOL_CALL && identity != null && completedToolKeys.contains(identity)) {
                return;
            }
            String toolName = firstNonBlank(stringPayload(payload, "tool"), "tool");
            String status = resolveEventToolStatus(type, payload);
            String title = firstNonBlank(stringPayload(payload, "title"), event.getSummary());
            String detail = stringPayload(payload, "detail");
            List<String> preview = stringListPayload(payload, "previewLines");
            TuiAssistantToolView view = TuiAssistantToolView.builder()
                    .callId(stringPayload(payload, "callId"))
                    .toolName(toolName)
                    .status(status)
                    .title(title)
                    .detail(detail)
                    .previewLines(preview)
                    .build();
            out.addAll(new CollapsibleToolCard(view, theme, ansi, 0, 3).renderLines(width));
            return;
        }
        if (type == SessionEventType.ERROR) {
            out.add(AnsiStyledText.boldFg("\u2717 " + firstNonBlank(event.getSummary(), "Error"), theme.getDanger(), ansi));
        }
    }

    private void appendLiveAssistant(List<String> out,
                                     TuiAssistantViewModel live,
                                     Set<String> persistedToolKeys,
                                     String lastAssistantText,
                                     String lastReasoningText,
                                     int width) {
        boolean isComplete = live.getPhase() == TuiAssistantPhase.COMPLETE;
        String reasoning = live.getReasoningText();
        if (reasoning != null && !reasoning.trim().isEmpty()
                && !(isComplete && reasoning.equals(lastReasoningText))) {
            out.addAll(new RichMarkdownView(reasoning, theme, ansi, true).renderLines(width));
            out.add("");
        }
        if (live.getTools() != null && !live.getTools().isEmpty()) {
            boolean appendedTool = false;
            for (TuiAssistantToolView tool : live.getTools()) {
                if (tool == null) {
                    continue;
                }
                String identity = buildToolIdentity(tool);
                if (identity != null && persistedToolKeys.contains(identity)) {
                    continue;
                }
                out.addAll(new CollapsibleToolCard(tool, theme, ansi, live.getAnimationTick(), 4).renderLines(width));
                appendedTool = true;
            }
            if (appendedTool) {
                out.add("");
            }
        }
        String text = live.getText();
        if (text != null && !text.trim().isEmpty()
                && !(isComplete && text.equals(lastAssistantText))) {
            out.addAll(new RichMarkdownView(text, theme, ansi, false).renderLines(width));
        }
    }

    private static Set<String> buildCompletedToolKeys(List<SessionEvent> events) {
        if (events == null || events.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> keys = new HashSet<String>();
        for (SessionEvent event : events) {
            if (event != null && event.getType() == SessionEventType.TOOL_RESULT) {
                String id = buildToolIdentity(event.getPayload(), event.getSummary());
                if (id != null) {
                    keys.add(id);
                }
            }
        }
        return keys;
    }

    private static Set<String> buildPersistedToolKeys(List<SessionEvent> events) {
        if (events == null || events.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> keys = new HashSet<String>();
        for (SessionEvent event : events) {
            if (event != null && (event.getType() == SessionEventType.TOOL_CALL
                    || event.getType() == SessionEventType.TOOL_RESULT)) {
                String id = buildToolIdentity(event.getPayload(), event.getSummary());
                if (id != null) {
                    keys.add(id);
                }
            }
        }
        return keys;
    }

    private static String buildToolIdentity(Map<String, Object> payload, String summary) {
        String callId = stringPayload(payload, "callId");
        if (callId != null && !callId.trim().isEmpty()) {
            return callId.trim();
        }
        String tool = firstNonBlank(stringPayload(payload, "tool"), "tool");
        String title = firstNonBlank(stringPayload(payload, "title"), summary);
        return title.isEmpty() ? null : tool + "|" + title;
    }

    private static String buildToolIdentity(TuiAssistantToolView tool) {
        if (tool == null) {
            return null;
        }
        if (tool.getCallId() != null && !tool.getCallId().trim().isEmpty()) {
            return tool.getCallId().trim();
        }
        String toolName = firstNonBlank(tool.getToolName(), "tool");
        String title = firstNonBlank(tool.getTitle(), tool.getDetail());
        return title.isEmpty() ? null : toolName + "|" + title;
    }

    private static String resolveEventToolStatus(SessionEventType type, Map<String, Object> payload) {
        if (type == SessionEventType.TOOL_CALL) {
            return "running";
        }
        String error = stringPayload(payload, "error");
        if (error != null && !error.trim().isEmpty()) {
            return "failed";
        }
        String output = stringPayload(payload, "output");
        if (output != null && (output.startsWith("Tool failed") || output.startsWith("Argument error"))) {
            return "failed";
        }
        return "done";
    }

    private static List<String> stringListPayload(Map<String, Object> payload, String key) {
        if (payload == null || key == null) {
            return Collections.emptyList();
        }
        Object val = payload.get(key);
        if (!(val instanceof List<?>)) {
            return Collections.emptyList();
        }
        List<?> raw = (List<?>) val;
        List<String> out = new ArrayList<String>(raw.size());
        for (Object item : raw) {
            if (item != null) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    private List<String> buildHeroWelcome(final String subtitle, int width, TuiRenderContext ctx) {
        final String harnessBadge = ctx == null ? null : ctx.getHarnessBadge();
        final boolean harnessAttention = ctx != null && ctx.isHarnessAttention();
        TuiComponent card = innerWidth -> {
            int textWidth = innerWidth >= 56 ? Math.max(20, innerWidth - TuiBrandMark.WIDTH - 2) : innerWidth;
            List<String> info = new ArrayList<String>();
            info.add(AnsiStyledText.boldFg("AI4J Coding Workspace", theme.getBrand(), ansi));
            info.addAll(AnsiStyledText.wrap(AnsiStyledText.fg(subtitle, theme.getMuted(), ansi), textWidth));
            if (harnessBadge != null && !harnessBadge.trim().isEmpty()) {
                info.addAll(AnsiStyledText.wrap(
                        AnsiStyledText.fg("Status: " + harnessBadge + "  (run /harness for progress & approvals)",
                                harnessAttention ? theme.getWarning() : theme.getSuccess(), ansi),
                        textWidth));
            }
            info.add("");
            info.addAll(AnsiStyledText.wrap(
                    AnsiStyledText.fg("Tips: [/] Commands  [/harness] Progress & Review  [/team] Agent Board  [Ctrl+R] Replay",
                            theme.getAccent(), ansi),
                    textWidth));
            return TuiBrandMark.composeWithInfo(innerWidth, info, theme.getSurfaceElevated(), ansi);
        };
        return BoxFrame.builder(card)
                .borderStyle(BoxFrame.BorderStyle.ROUNDED)
                .title("Welcome")
                .borderHex(theme.getPanelBorder())
                .titleHex(theme.getBrand())
                .surfaceBgHex(theme.getSurfaceElevated())
                .horizontalPadding(1)
                .ansi(ansi)
                .build()
                .renderLines(width);
    }

    private TuiComponent resolveOverlayModal(TuiScreenModel model, TuiInteractionState state) {
        if (state == null) {
            return null;
        }
        if (state.getApprovalSnapshot() != null && state.getApprovalSnapshot().isPending()) {
            return ModalOverlayFrame.approvalModal(state, theme, ansi);
        }
        if (state.isPaletteOpen()) {
            return ModalOverlayFrame.commandPalette(state, theme, ansi);
        }
        if (state.isHarnessBoardOpen()) {
            String section = state.getHarnessBoardSection();
            String title = (section == null || "overview".equalsIgnoreCase(section))
                    ? "Harness Overview"
                    : ("Harness Overview · " + section);
            return ModalOverlayFrame.listModal(title, model.getCachedHarnessBoard(), "[↑/↓] Scroll  [←/→/Tab] View  [r] Refresh  [Esc] Close", theme, ansi);
        }
        if (state.isTeamBoardOpen()) {
            return ModalOverlayFrame.listModal("Team Board", model.getCachedTeamBoard(), "[↑/↓] Scroll  [Esc] Close", theme, ansi);
        }
        if (state.isReplayViewerOpen()) {
            return ModalOverlayFrame.listModal("Replay History", model.getCachedReplay(), "[↑/↓] Scroll  [Esc] Close", theme, ansi);
        }
        if (state.isProcessInspectorOpen()) {
            String logContent = model.getInspectedProcessLogs() == null ? null : model.getInspectedProcessLogs().getContent();
            List<String> rows = logContent == null || logContent.isEmpty()
                    ? Collections.<String>emptyList()
                    : Arrays.asList(logContent.split("\r?\n"));
            return ModalOverlayFrame.listModal("Process Inspector", rows, "[Enter] Send Stdin  [Esc] Close", theme, ansi);
        }
        return null;
    }

    private static List<String> sliceFeed(List<String> lines, int budget, int scrollOffset) {
        if (lines.size() <= budget) {
            return lines;
        }
        int safeOffset = Math.max(0, Math.min(scrollOffset, lines.size() - budget));
        int end = lines.size() - safeOffset;
        int start = Math.max(0, end - budget);
        return lines.subList(start, end);
    }

    private static String stringPayload(Map<String, Object> payload, String key) {
        if (payload == null || key == null) {
            return null;
        }
        Object val = payload.get(key);
        return val == null ? null : String.valueOf(val);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }
}
