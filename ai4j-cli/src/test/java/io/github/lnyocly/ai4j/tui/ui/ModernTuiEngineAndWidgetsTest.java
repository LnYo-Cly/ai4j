package io.github.lnyocly.ai4j.tui.ui;

import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptionsParser;
import io.github.lnyocly.ai4j.cli.factory.DefaultCodingCliTuiFactory;
import io.github.lnyocly.ai4j.cli.runtime.CodingCliTuiSupport;
import io.github.lnyocly.ai4j.coding.CodingSessionSnapshot;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.tui.AnsiTuiRuntime;
import io.github.lnyocly.ai4j.tui.TerminalIO;
import io.github.lnyocly.ai4j.tui.TuiAssistantPhase;
import io.github.lnyocly.ai4j.tui.TuiAssistantToolView;
import io.github.lnyocly.ai4j.tui.TuiAssistantViewModel;
import io.github.lnyocly.ai4j.tui.TuiConfig;
import io.github.lnyocly.ai4j.tui.TuiConfigManager;
import io.github.lnyocly.ai4j.tui.TuiInteractionState;
import io.github.lnyocly.ai4j.tui.TuiPaletteItem;
import io.github.lnyocly.ai4j.tui.TuiRenderContext;
import io.github.lnyocly.ai4j.tui.TuiRenderer;
import io.github.lnyocly.ai4j.tui.TuiScreenModel;
import io.github.lnyocly.ai4j.tui.TuiSessionView;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.widgets.CollapsibleToolCard;
import io.github.lnyocly.ai4j.tui.ui.widgets.ModalOverlayFrame;
import io.github.lnyocly.ai4j.tui.ui.widgets.MultiLineComposer;
import io.github.lnyocly.ai4j.tui.ui.widgets.RichMarkdownView;
import io.github.lnyocly.ai4j.tui.ui.widgets.StatusFooterBar;
import org.junit.Assert;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

public class ModernTuiEngineAndWidgetsTest {

    private static final Pattern ANSI_PATTERN = Pattern.compile("\u001b\\[[0-9;]*[A-Za-z]");

    @Test
    public void test_ansi_styled_text_handles_cjk_wide_characters_and_ansi_clipping() {
        String styled = AnsiStyledText.boldFg("你好World测试文本", "#38BDF8", true);
        Assert.assertTrue(styled.contains("\u001b["));
        Assert.assertEquals(17, AnsiStyledText.visibleWidth(styled));

        String clipped = AnsiStyledText.clipColumns(styled, 7, true);
        Assert.assertTrue(AnsiStyledText.visibleWidth(clipped) <= 7);
        Assert.assertFalse(clipped.endsWith("\u001b"));
        Assert.assertFalse(clipped.endsWith("\u001b["));

        String padded = AnsiStyledText.padRight(AnsiStyledText.fg("中文", "#E2E8F0", true), 8, "#0B1020", true);
        Assert.assertEquals(8, AnsiStyledText.visibleWidth(padded));

        List<String> wrapped = AnsiStyledText.wrap("你好世界abcde中文输出", 6);
        for (String line : wrapped) {
            Assert.assertTrue("Line exceeded max column width: " + line, AnsiStyledText.visibleWidth(line) <= 6);
        }
    }

    @Test
    public void test_layout_components_preserve_width_invariants_across_widths() {
        int[] widths = new int[]{40, 80, 120};
        for (int width : widths) {
            TuiComponent child = innerWidth -> Arrays.asList(
                    AnsiStyledText.fg("Header 你好世界 — summary line for testing wrapping at various column budgets", "#E2E8F0", true),
                    "Second row plain"
            );
            List<String> boxLines = BoxFrame.builder(child)
                    .borderStyle(BoxFrame.BorderStyle.ROUNDED)
                    .title("BoxTitle")
                    .footerHint("[Esc] Close")
                    .borderHex("#38BDF8")
                    .surfaceBgHex("#11172A")
                    .ansi(true)
                    .build()
                    .renderLines(width);
            Assert.assertTrue(boxLines.size() >= 4);
            Assert.assertTrue(stripAnsi(boxLines.get(0)).contains("╭"));
            Assert.assertTrue(stripAnsi(boxLines.get(boxLines.size() - 1)).contains("╰"));
            for (String line : boxLines) {
                Assert.assertTrue("Box line overflow at width " + width + ": " + AnsiStyledText.visibleWidth(line),
                        AnsiStyledText.visibleWidth(line) <= width);
            }

            List<String> rowLines = new HStack("Left 你好", "RightStatus", "#0B1020", true).renderLines(width);
            Assert.assertEquals(1, rowLines.size());
            Assert.assertEquals(width, AnsiStyledText.visibleWidth(rowLines.get(0)));
        }
    }

    @Test
    public void test_rich_markdown_view_renders_headings_quotes_code_diff_and_thinking() {
        String md = "# Architecture Plan\n"
                + "> Key decision: keep single JAR\n\n"
                + "```diff\n"
                + "--- a/File.java\n"
                + "+++ b/File.java\n"
                + "+public void hello() {}\n"
                + "-public void old() {}\n"
                + "```\n";
        TuiTheme theme = new TuiTheme();
        List<String> lines = new RichMarkdownView(md, theme, true, false).renderLines(80);
        String joined = joinLines(lines);
        String plain = stripAnsi(joined);
        Assert.assertTrue(plain.contains("Architecture Plan"));
        Assert.assertTrue(plain.contains("Key decision: keep single JAR"));
        Assert.assertTrue(plain.contains("+public void hello() {}"));
        Assert.assertTrue(plain.contains("-public void old() {}"));
        Assert.assertTrue("Expected truecolor RGB diff highlight", joined.contains("\u001b["));

        List<String> thinking = new RichMarkdownView("Inspecting files...", theme, true, true).renderLines(80);
        Assert.assertTrue(stripAnsi(joinLines(thinking)).contains("Thinking"));
    }

    @Test
    public void test_collapsible_tool_card_spinner_and_error_preview() {
        TuiTheme theme = new TuiTheme();
        TuiAssistantToolView running = TuiAssistantToolView.builder()
                .callId("c1")
                .toolName("bash")
                .status("running")
                .title("mvn test")
                .previewLines(Arrays.asList("Running CodeCommandTest", "Line 2", "Line 3", "Line 4"))
                .build();
        List<String> frame0 = new CollapsibleToolCard(running, theme, false, 0, 2).renderLines(80);
        List<String> frame1 = new CollapsibleToolCard(running, theme, false, 1, 2).renderLines(80);
        Assert.assertNotEquals(frame0.get(0), frame1.get(0));
        Assert.assertTrue(joinLines(frame0).contains("+2 lines"));

        TuiAssistantToolView ok = TuiAssistantToolView.builder()
                .callId("c2")
                .toolName("read_file")
                .status("completed")
                .title("pom.xml")
                .previewLines(Arrays.asList("<project>", "</project>"))
                .build();
        List<String> collapsed = new CollapsibleToolCard(ok, theme, false, 0, 3).renderLines(80);
        Assert.assertEquals(1, collapsed.size());
        Assert.assertFalse(joinLines(collapsed).contains("<project>"));

        TuiAssistantToolView err = TuiAssistantToolView.builder()
                .callId("c3")
                .toolName("apply_patch")
                .status("failed")
                .detail("Unsupported patch line")
                .previewLines(Collections.singletonList("line 42: invalid hunk"))
                .build();
        List<String> errLines = new CollapsibleToolCard(err, theme, false, 0, 3).renderLines(80);
        Assert.assertTrue(joinLines(errLines).contains("Unsupported patch line"));
        Assert.assertTrue(joinLines(errLines).contains("invalid hunk"));
    }

    @Test
    public void test_multiline_composer_paste_collapse_and_modals() {
        TuiTheme theme = new TuiTheme();
        TuiInteractionState state = new TuiInteractionState();
        List<String> emptyLines = new MultiLineComposer(state, theme, false).renderLines(80);
        Assert.assertTrue(joinLines(emptyLines).contains("Ask AI4J"));

        StringBuilder multiline = new StringBuilder();
        for (int i = 1; i <= 8; i++) {
            if (i > 1) {
                multiline.append('\n');
            }
            multiline.append("line-").append(i);
        }
        state.appendInput(multiline.toString());
        List<String> collapsedLines = new MultiLineComposer(state, theme, false).renderLines(80);
        Assert.assertTrue(joinLines(collapsedLines).contains("Pasted 8 lines"));

        List<TuiPaletteItem> paletteItems = Arrays.asList(
                new TuiPaletteItem("theme", "command", "/theme", "Switch theme", "/theme "),
                new TuiPaletteItem("team", "command", "/team", "Open team board", "/team")
        );
        state.openSlashPalette(paletteItems, "/");
        List<String> paletteLines = ModalOverlayFrame.commandPalette(state, theme, true).renderLines(80);
        String palettePlain = stripAnsi(joinLines(paletteLines));
        Assert.assertTrue(palettePlain.contains("Command Palette"));
        Assert.assertTrue(palettePlain.contains("/theme"));

        state.closePalette();
        state.showApproval("safe", "bash", "curl http://example.com\u001b[31m && rm -rf /tmp/x");
        List<String> approvalLines = ModalOverlayFrame.approvalModal(state, theme, false).renderLines(80);
        String approvalPlain = joinLines(approvalLines);
        Assert.assertTrue(approvalPlain.contains("Approve Command"));
        Assert.assertTrue(approvalPlain.contains("rm -rf /tmp/x"));
        Assert.assertFalse(approvalPlain.contains("\u001b[31m"));
    }

    @Test
    public void test_differential_tui_runtime_sync_markers_and_line_diff() {
        FakeTerminal terminal = new FakeTerminal(80, 24, true, false);
        AtomicInteger step = new AtomicInteger(0);
        TuiRenderer countingRenderer = new TuiRenderer() {
            @Override
            public int getMaxEvents() {
                return 20;
            }

            @Override
            public String getThemeName() {
                return "obsidian";
            }

            @Override
            public void updateTheme(TuiConfig config, TuiTheme theme) {
            }

            @Override
            public String render(TuiScreenModel screenModel) {
                return "line1\nline2-v" + step.get() + "\nline3";
            }
        };

        DifferentialTuiRuntime runtime = new DifferentialTuiRuntime(terminal, countingRenderer, true);
        runtime.enter();
        Assert.assertEquals(1, terminal.enterAlternateCount);
        Assert.assertEquals(1, terminal.hideCursorCount);

        TuiScreenModel model = TuiScreenModel.builder().build();
        runtime.render(model);
        String firstDraw = terminal.takeBuffer();
        Assert.assertTrue(firstDraw.contains(DifferentialTuiRuntime.SYNC_START));
        Assert.assertTrue(firstDraw.contains(DifferentialTuiRuntime.SYNC_END));
        Assert.assertTrue(firstDraw.contains("line2-v0"));

        // Identical frame should produce zero terminal writes
        runtime.render(model);
        Assert.assertEquals("", terminal.takeBuffer());

        // Changing only row 2 should patch row 2 only via CUP + EL
        step.set(1);
        runtime.render(model);
        String patch = terminal.takeBuffer();
        Assert.assertTrue(patch.contains(DifferentialTuiRuntime.SYNC_START));
        Assert.assertTrue(patch.contains("\u001b[2;1H\u001b[2Kline2-v1"));
        Assert.assertFalse(patch.contains("line1"));
        Assert.assertFalse(patch.contains("line3"));

        // Terminal resize triggers clean full redraw
        terminal.columns = 100;
        runtime.render(model);
        String resized = terminal.takeBuffer();
        Assert.assertTrue(resized.contains("line1"));
        Assert.assertTrue(resized.contains("line3"));

        runtime.exit();
        Assert.assertEquals(1, terminal.showCursorCount);
        Assert.assertEquals(1, terminal.exitAlternateCount);
    }

    @Test
    public void test_obsidian_theme_and_modern_session_renderer_and_factory_selection() throws Exception {
        Path workspace = Files.createTempDirectory("ai4j-obsidian-theme");
        TuiConfigManager manager = new TuiConfigManager(workspace);
        TuiConfig cfg = manager.load("obsidian");
        TuiTheme obsidian = manager.resolveTheme("obsidian");
        Assert.assertEquals("obsidian", cfg.getTheme());
        Assert.assertEquals("obsidian", obsidian.getName());
        Assert.assertEquals("#0d1117", obsidian.getSurfaceBase());
        Assert.assertEquals("#38bdf8", obsidian.getAccent());

        TuiInteractionState state = new TuiInteractionState();
        TuiScreenModel emptyModel = TuiScreenModel.builder()
                .config(cfg)
                .theme(obsidian)
                .renderContext(TuiRenderContext.builder()
                        .provider("openai")
                        .protocol("responses")
                        .model("gpt-5-mini")
                        .workspace(workspace.toString())
                        .approvalMode("safe")
                        .terminalColumns(96)
                        .terminalRows(28)
                        .build())
                .interactionState(state)
                .build();

        ModernTuiSessionRenderer renderer = new ModernTuiSessionRenderer(cfg, obsidian, true);
        String welcomeFrame = renderer.render(emptyModel);
        String welcomePlain = stripAnsi(welcomeFrame);
        Assert.assertTrue(welcomePlain.contains("AI4J"));
        Assert.assertTrue(welcomePlain.contains("gpt-5-mini"));
        Assert.assertTrue(welcomePlain.contains("obsidian"));

        TuiAssistantViewModel liveVm = TuiAssistantViewModel.builder()
                .phase(TuiAssistantPhase.GENERATING)
                .step(2)
                .reasoningText("Checking POM modules")
                .text("Updated `CodeCommand.java` with new renderer.")
                .tools(Collections.singletonList(TuiAssistantToolView.builder()
                        .callId("t1")
                        .toolName("bash")
                        .status("running")
                        .title("mvn test")
                        .previewLines(Collections.singletonList("Tests run: 12"))
                        .build()))
                .build();
        TuiScreenModel liveModel = TuiScreenModel.builder()
                .config(cfg)
                .theme(obsidian)
                .snapshot(CodingSessionSnapshot.builder().sessionId("sess-123").estimatedContextTokens(2400).memoryItemCount(3).build())
                .renderContext(emptyModel.getRenderContext())
                .interactionState(state)
                .cachedEvents(Collections.singletonList(SessionEvent.builder()
                        .type(SessionEventType.USER_MESSAGE)
                        .summary("Modernize the TUI")
                        .build()))
                .assistantViewModel(liveVm)
                .build();

        String liveFrame = renderer.render(liveModel);
        String livePlain = stripAnsi(liveFrame);
        Assert.assertTrue(livePlain.contains("Modernize the TUI"));
        Assert.assertTrue(livePlain.contains("CodeCommand.java"));
        Assert.assertTrue(livePlain.contains("mvn test"));
        Assert.assertTrue(joinLines(new StatusFooterBar(liveModel, obsidian, false).renderLines(96)).contains("gpt-5-mini"));

        DefaultCodingCliTuiFactory factory = new DefaultCodingCliTuiFactory();
        FakeTerminal nonAnsi = new FakeTerminal(80, 24, false, false);
        CodeCommandOptions opts = new CodeCommandOptionsParser().parse(
                Arrays.asList("--model", "gpt-5-mini", "--theme", "obsidian", "--workspace", workspace.toString()),
                Collections.<String, String>emptyMap(),
                new java.util.Properties(),
                workspace
        );
        String previousProp = System.getProperty("ai4j.tui.renderer");
        try {
            System.clearProperty("ai4j.tui.renderer");
            CodingCliTuiSupport defaultSupport = factory.create(opts, nonAnsi, manager);
            Assert.assertTrue(defaultSupport.getRenderer() instanceof ModernTuiSessionRenderer);
            Assert.assertTrue(defaultSupport.getRuntime() instanceof DifferentialTuiRuntime);

            System.setProperty("ai4j.tui.renderer", "legacy");
            CodingCliTuiSupport legacySupport = factory.create(opts, nonAnsi, manager);
            Assert.assertTrue(legacySupport.getRenderer() instanceof TuiSessionView);
            Assert.assertTrue(legacySupport.getRuntime() instanceof AnsiTuiRuntime);
        } finally {
            if (previousProp == null) {
                System.clearProperty("ai4j.tui.renderer");
            } else {
                System.setProperty("ai4j.tui.renderer", previousProp);
            }
        }
    }

    @Test
    public void test_modern_session_renderer_deduplicates_completed_tools_and_assistant_output() {
        TuiConfig cfg = new TuiConfig();
        TuiTheme theme = new TuiTheme();
        ModernTuiSessionRenderer renderer = new ModernTuiSessionRenderer(cfg, theme, false);

        java.util.Map<String, Object> callPayload = new java.util.LinkedHashMap<String, Object>();
        callPayload.put("callId", "call-1");
        callPayload.put("tool", "read_file");
        callPayload.put("title", "read App.java");

        java.util.Map<String, Object> resultPayload = new java.util.LinkedHashMap<String, Object>();
        resultPayload.put("callId", "call-1");
        resultPayload.put("tool", "read_file");
        resultPayload.put("title", "read App.java");
        resultPayload.put("output", "public class App {}");

        java.util.Map<String, Object> assistantPayload = new java.util.LinkedHashMap<String, Object>();
        assistantPayload.put("kind", "assistant");
        assistantPayload.put("output", "The method adds two integers cleanly.");

        TuiScreenModel model = TuiScreenModel.builder()
                .config(cfg)
                .theme(theme)
                .renderContext(TuiRenderContext.builder().terminalColumns(100).terminalRows(28).model("qwen3.5:4b").build())
                .interactionState(new TuiInteractionState())
                .cachedEvents(Arrays.asList(
                        SessionEvent.builder().type(SessionEventType.TOOL_CALL).summary("raw-call-json").payload(callPayload).build(),
                        SessionEvent.builder().type(SessionEventType.TOOL_RESULT).summary("raw-result-json").payload(resultPayload).build(),
                        SessionEvent.builder().type(SessionEventType.ASSISTANT_MESSAGE).summary("The method adds two integers cleanly.").payload(assistantPayload).build()
                ))
                .assistantViewModel(TuiAssistantViewModel.builder()
                        .phase(TuiAssistantPhase.COMPLETE)
                        .text("The method adds two integers cleanly.")
                        .tools(Collections.singletonList(TuiAssistantToolView.builder()
                                .callId("call-1")
                                .toolName("read_file")
                                .status("done")
                                .title("read App.java")
                                .build()))
                        .build())
                .build();

        String rendered = renderer.render(model);
        Assert.assertEquals(1, countOccurrences(rendered, "read App.java"));
        Assert.assertEquals(1, countOccurrences(rendered, "The method adds two integers cleanly."));
        Assert.assertFalse(rendered.contains("raw-call-json"));
        Assert.assertFalse(rendered.contains("raw-result-json"));
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static String stripAnsi(String text) {
        return text == null ? "" : ANSI_PATTERN.matcher(text).replaceAll("");
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    private static final class FakeTerminal implements TerminalIO {

        private int columns;
        private final int rows;
        private final boolean ansi;
        private final boolean raw;
        private final StringBuilder out = new StringBuilder();
        private int enterAlternateCount;
        private int exitAlternateCount;
        private int hideCursorCount;
        private int showCursorCount;

        private FakeTerminal(int columns, int rows, boolean ansi, boolean raw) {
            this.columns = columns;
            this.rows = rows;
            this.ansi = ansi;
            this.raw = raw;
        }

        @Override
        public String readLine(String prompt) {
            return null;
        }

        @Override
        public void print(String message) {
            out.append(message);
        }

        @Override
        public void println(String message) {
            out.append(message).append('\n');
        }

        @Override
        public void errorln(String message) {
            out.append(message).append('\n');
        }

        @Override
        public boolean supportsAnsi() {
            return ansi;
        }

        @Override
        public boolean supportsRawInput() {
            return raw;
        }

        @Override
        public void enterAlternateScreen() {
            enterAlternateCount++;
        }

        @Override
        public void exitAlternateScreen() {
            exitAlternateCount++;
        }

        @Override
        public void hideCursor() {
            hideCursorCount++;
        }

        @Override
        public void showCursor() {
            showCursorCount++;
        }

        @Override
        public int getTerminalRows() {
            return rows;
        }

        @Override
        public int getTerminalColumns() {
            return columns;
        }

        private String takeBuffer() {
            String value = out.toString();
            out.setLength(0);
            return value;
        }
    }
}
