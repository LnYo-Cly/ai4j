package io.github.lnyocly.ai4j.tui.ui.widgets;

import io.github.lnyocly.ai4j.tui.TuiAssistantToolView;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.AnsiStyledText;
import io.github.lnyocly.ai4j.tui.ui.BoxFrame;
import io.github.lnyocly.ai4j.tui.ui.TuiComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Compact collapsible tool execution card displaying status badges and bounded live/error previews.
 */
public class CollapsibleToolCard implements TuiComponent {

    private static final String[] BRAILLE_SPINNER = new String[]{
            "\u280b", "\u2819", "\u2839", "\u2838", "\u283c", "\u2834", "\u2826", "\u2827", "\u2807", "\u280f"
    };

    private final TuiAssistantToolView tool;
    private final TuiTheme theme;
    private final boolean ansi;
    private final int animationTick;
    private final int maxPreviewLines;

    public CollapsibleToolCard(TuiAssistantToolView tool,
                               TuiTheme theme,
                               boolean ansi,
                               int animationTick,
                               int maxPreviewLines) {
        this.tool = tool;
        this.theme = theme == null ? new TuiTheme() : theme;
        this.ansi = ansi;
        this.animationTick = animationTick;
        this.maxPreviewLines = Math.max(0, maxPreviewLines);
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        int safeWidth = maxWidth <= 0 ? 80 : Math.max(20, maxWidth);
        if (tool == null) {
            return new ArrayList<String>();
        }
        String status = tool.getStatus() == null ? "pending" : tool.getStatus().toLowerCase(Locale.ROOT);
        boolean isPending = "pending".equals(status) || "running".equals(status);
        boolean isError = "error".equals(status) || "failed".equals(status) || "rejected".equals(status);

        String glyph;
        String accentHex;
        if (isPending) {
            glyph = BRAILLE_SPINNER[Math.floorMod(animationTick, BRAILLE_SPINNER.length)];
            accentHex = theme.getAccent();
        } else if (isError) {
            glyph = "\u2717";
            accentHex = theme.getDanger();
        } else {
            glyph = "\u2713";
            accentHex = theme.getSuccess();
        }

        String toolName = tool.getToolName() == null || tool.getToolName().trim().isEmpty() ? "tool" : tool.getToolName().trim();
        String titleText = tool.getTitle() != null && !tool.getTitle().trim().isEmpty() ? tool.getTitle().trim() : "";

        StringBuilder header = new StringBuilder();
        header.append(AnsiStyledText.boldFg(glyph + " " + toolName, accentHex, ansi));
        if (!titleText.isEmpty() && !titleText.equalsIgnoreCase(toolName)) {
            header.append(AnsiStyledText.fg(" \u00b7 ", theme.getMuted(), ansi));
            header.append(AnsiStyledText.fg(titleText, theme.getText(), ansi));
        }
        if (tool.getDetail() != null && !tool.getDetail().trim().isEmpty() && isError) {
            header.append(AnsiStyledText.fg(" \u2014 " + tool.getDetail().trim(), theme.getDanger(), ansi));
        }

        List<String> preview = filterPreview(tool.getPreviewLines());
        boolean expanded = (isPending || isError) && !preview.isEmpty() && maxPreviewLines > 0;
        if (!expanded) {
            return AnsiStyledText.wrap(header.toString(), safeWidth);
        }

        final List<String> cardBody = new ArrayList<String>();
        cardBody.add(AnsiStyledText.clipColumns(header.toString(), Math.max(8, safeWidth - 4), true));
        int count = Math.min(maxPreviewLines, preview.size());
        for (int i = 0; i < count; i++) {
            String line = preview.get(i);
            cardBody.add(AnsiStyledText.fg(line, isError ? theme.getDanger() : theme.getMuted(), ansi));
        }
        if (preview.size() > count) {
            cardBody.add(AnsiStyledText.fg("\u2026 +" + (preview.size() - count) + " lines", theme.getMuted(), ansi));
        }

        return BoxFrame.builder(inner -> cardBody)
                .borderStyle(BoxFrame.BorderStyle.LEFT_ACCENT)
                .borderHex(accentHex)
                .surfaceBgHex(theme.getSurfaceElevated())
                .horizontalPadding(1)
                .ansi(ansi)
                .build()
                .renderLines(safeWidth);
    }

    private static List<String> filterPreview(List<String> lines) {
        List<String> filtered = new ArrayList<String>();
        if (lines == null) {
            return filtered;
        }
        for (String line : lines) {
            if (line != null && !line.trim().isEmpty()) {
                filtered.add(line.replace("\r", ""));
            }
        }
        return filtered;
    }
}
