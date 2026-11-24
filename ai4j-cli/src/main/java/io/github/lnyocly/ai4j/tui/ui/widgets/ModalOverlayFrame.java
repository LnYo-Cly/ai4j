package io.github.lnyocly.ai4j.tui.ui.widgets;

import io.github.lnyocly.ai4j.cli.render.SafeApprovalText;
import io.github.lnyocly.ai4j.tui.TuiInteractionState;
import io.github.lnyocly.ai4j.tui.TuiPaletteItem;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.AnsiStyledText;
import io.github.lnyocly.ai4j.tui.ui.BoxFrame;
import io.github.lnyocly.ai4j.tui.ui.HStack;
import io.github.lnyocly.ai4j.tui.ui.TuiComponent;

import java.util.ArrayList;
import java.util.List;

/**
 * Rounded modal cards for the command palette, tool approval confirmation, and inspector viewers.
 */
public final class ModalOverlayFrame {

    private static final int MAX_PALETTE_ITEMS = 8;

    private ModalOverlayFrame() {
    }

    public static TuiComponent commandPalette(final TuiInteractionState state,
                                              final TuiTheme theme,
                                              final boolean ansi) {
        return maxWidth -> {
            final TuiTheme safeTheme = theme == null ? new TuiTheme() : theme;
            final List<TuiPaletteItem> items = state == null ? new ArrayList<TuiPaletteItem>() : state.getPaletteItems();
            final String query = state == null || state.getPaletteQuery() == null ? "" : state.getPaletteQuery();
            final int selected = state == null ? 0 : Math.max(0, Math.min(state.getPaletteSelectedIndex(), Math.max(0, items.size() - 1)));

            TuiComponent body = innerWidth -> {
                List<String> lines = new ArrayList<String>();
                String filterPrompt = AnsiStyledText.boldFg("\u2315 /" + query, safeTheme.getAccent(), ansi);
                lines.add(AnsiStyledText.clipColumns(filterPrompt, innerWidth, true));
                lines.add("");
                if (items.isEmpty()) {
                    lines.add(AnsiStyledText.fg("No matching commands", safeTheme.getMuted(), ansi));
                    return lines;
                }
                int windowStart = Math.max(0, Math.min(selected - (MAX_PALETTE_ITEMS / 2),
                        Math.max(0, items.size() - MAX_PALETTE_ITEMS)));
                int windowEnd = Math.min(items.size(), windowStart + MAX_PALETTE_ITEMS);
                for (int i = windowStart; i < windowEnd; i++) {
                    TuiPaletteItem item = items.get(i);
                    boolean isSel = i == selected;
                    String rowPrefix = isSel ? "\u276f " : "  ";
                    String labelText = item.getLabel() == null ? item.getCommand() : item.getLabel();
                    String detailText = item.getDetail() == null ? "" : item.getDetail();
                    String left = rowPrefix + labelText + (detailText.isEmpty() ? "" : "  " + detailText);
                    String right = item.getGroup() == null ? "" : item.getGroup();
                    if (isSel) {
                        String styledLeft = AnsiStyledText.style(left, safeTheme.getSelectionFg(), safeTheme.getSelectionBg(), true, false, ansi);
                        String styledRight = AnsiStyledText.style(right, safeTheme.getSelectionFg(), safeTheme.getSelectionBg(), false, true, ansi);
                        lines.addAll(new HStack(styledLeft, styledRight, safeTheme.getSelectionBg(), ansi).renderLines(innerWidth));
                    } else {
                        String styledLeft = AnsiStyledText.fg(rowPrefix + labelText, safeTheme.getText(), ansi)
                                + (detailText.isEmpty() ? "" : AnsiStyledText.fg("  " + detailText, safeTheme.getMuted(), ansi));
                        String styledRight = AnsiStyledText.fg(right, safeTheme.getMuted(), ansi);
                        lines.addAll(new HStack(styledLeft, styledRight, safeTheme.getSurfaceElevated(), ansi).renderLines(innerWidth));
                    }
                }
                return lines;
            };

            return BoxFrame.builder(body)
                    .borderStyle(BoxFrame.BorderStyle.ROUNDED)
                    .title("Command Palette")
                    .footerHint("[↑/↓] Move  [Tab] Fill  [Enter] Run  [Esc] Close")
                    .borderHex(safeTheme.getBorderFocused())
                    .titleHex(safeTheme.getBrand())
                    .surfaceBgHex(safeTheme.getSurfaceElevated())
                    .horizontalPadding(1)
                    .ansi(ansi)
                    .build()
                    .renderLines(maxWidth);
        };
    }

    public static TuiComponent approvalModal(final TuiInteractionState state,
                                             final TuiTheme theme,
                                             final boolean ansi) {
        return maxWidth -> {
            final TuiTheme safeTheme = theme == null ? new TuiTheme() : theme;
            final TuiInteractionState.ApprovalSnapshot snapshot = state == null ? null : state.getApprovalSnapshot();
            if (snapshot == null || !snapshot.isPending()) {
                return new ArrayList<String>();
            }
            TuiComponent body = innerWidth -> {
                List<String> lines = new ArrayList<String>();
                String toolBadge = AnsiStyledText.badge(
                        snapshot.getToolName() == null ? "tool" : snapshot.getToolName(),
                        safeTheme.getBadgeForeground(),
                        safeTheme.getWarning(),
                        ansi
                );
                lines.add(toolBadge + " " + AnsiStyledText.fg("Approval required (" + snapshot.getMode() + ")", safeTheme.getText(), ansi));
                lines.add("");
                String sanitized = SafeApprovalText.renderForApproval(snapshot.getSummary(), innerWidth);
                for (String wrapped : AnsiStyledText.wrap(AnsiStyledText.fg(sanitized, safeTheme.getAccent(), ansi), innerWidth)) {
                    lines.add(wrapped);
                }
                return lines;
            };

            return BoxFrame.builder(body)
                    .borderStyle(BoxFrame.BorderStyle.ROUNDED)
                    .title("Approve Command")
                    .footerHint("[Y] Approve  [N] Reject  [Esc] Cancel")
                    .borderHex(safeTheme.getWarning())
                    .titleHex(safeTheme.getWarning())
                    .surfaceBgHex(safeTheme.getSurfaceElevated())
                    .horizontalPadding(1)
                    .ansi(ansi)
                    .build()
                    .renderLines(maxWidth);
        };
    }

    public static TuiComponent listModal(final String title,
                                         final List<String> rows,
                                         final String footerHint,
                                         final TuiTheme theme,
                                         final boolean ansi) {
        return maxWidth -> {
            final TuiTheme safeTheme = theme == null ? new TuiTheme() : theme;
            TuiComponent body = innerWidth -> {
                List<String> lines = new ArrayList<String>();
                if (rows == null || rows.isEmpty()) {
                    lines.add(AnsiStyledText.fg("(empty)", safeTheme.getMuted(), ansi));
                    return lines;
                }
                for (String row : rows) {
                    if (row == null || row.trim().isEmpty()) {
                        lines.add("");
                    } else {
                        lines.addAll(AnsiStyledText.wrap(AnsiStyledText.fg(row, safeTheme.getText(), ansi), innerWidth));
                    }
                }
                return lines;
            };

            return BoxFrame.builder(body)
                    .borderStyle(BoxFrame.BorderStyle.ROUNDED)
                    .title(title)
                    .footerHint(footerHint == null ? "[↑/↓] Scroll  [Esc] Close" : footerHint)
                    .borderHex(safeTheme.getPanelBorder())
                    .titleHex(safeTheme.getAccent())
                    .surfaceBgHex(safeTheme.getSurfaceElevated())
                    .horizontalPadding(1)
                    .ansi(ansi)
                    .build()
                    .renderLines(maxWidth);
        };
    }
}
