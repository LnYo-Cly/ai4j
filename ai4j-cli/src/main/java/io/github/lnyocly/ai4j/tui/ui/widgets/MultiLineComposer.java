package io.github.lnyocly.ai4j.tui.ui.widgets;

import io.github.lnyocly.ai4j.tui.TuiInteractionState;
import io.github.lnyocly.ai4j.tui.TuiPanelId;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.AnsiStyledText;
import io.github.lnyocly.ai4j.tui.ui.BoxFrame;
import io.github.lnyocly.ai4j.tui.ui.TuiComponent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Rounded multi-line composer card with active focus border, paste collapse badge, and keybind footer hint.
 */
public class MultiLineComposer implements TuiComponent {

    private final TuiInteractionState state;
    private final TuiTheme theme;
    private final boolean ansi;

    public MultiLineComposer(TuiInteractionState state, TuiTheme theme, boolean ansi) {
        this.state = state;
        this.theme = theme == null ? new TuiTheme() : theme;
        this.ansi = ansi;
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        boolean processMode = state != null && state.isProcessInspectorOpen();
        boolean focused = state == null || state.getFocusedPanel() == TuiPanelId.INPUT || processMode;
        final String prompt = processMode ? "stdin\u203a " : "\u276f ";
        final String buffer = resolveBuffer(processMode);

        String borderHex = focused ? theme.getBorderFocused() : theme.getPanelBorder();
        String title = processMode ? "process stdin" : "prompt";
        String footer = "[Enter] Send  [/] Commands  [Ctrl+R] History  [Esc] Cancel";

        TuiComponent body = innerWidth -> {
            List<String> lines = new ArrayList<String>();
            if (buffer == null || buffer.trim().isEmpty()) {
                String placeholder = processMode
                        ? "Type stdin payload to send to active process..."
                        : "Ask AI4J to inspect or edit code, / for commands...";
                String prefix = AnsiStyledText.boldFg(prompt, theme.getBrand(), ansi);
                String hint = AnsiStyledText.fg(placeholder, theme.getMuted(), ansi);
                lines.addAll(AnsiStyledText.wrap(prefix + hint, innerWidth));
                return lines;
            }

            List<String> rawLines = Arrays.asList(buffer.replace("\r", "").split("\n", -1));
            if (rawLines.size() > 6) {
                String first = AnsiStyledText.boldFg(prompt, theme.getBrand(), ansi)
                        + AnsiStyledText.fg(rawLines.get(0), theme.getText(), ansi);
                lines.addAll(AnsiStyledText.wrap(first, innerWidth));
                String pastePill = AnsiStyledText.badge("Pasted " + rawLines.size() + " lines",
                        theme.getBadgeForeground(), theme.getAccent(), ansi);
                lines.add("  " + pastePill);
                return lines;
            }
            for (int i = 0; i < rawLines.size(); i++) {
                String p = i == 0 ? AnsiStyledText.boldFg(prompt, theme.getBrand(), ansi)
                        : AnsiStyledText.fg("  ", theme.getMuted(), ansi);
                String cursor = (i == rawLines.size() - 1 && ansi)
                        ? AnsiStyledText.fg("\u258e", theme.getBrand(), true)
                        : "";
                lines.addAll(AnsiStyledText.wrap(p + AnsiStyledText.fg(rawLines.get(i), theme.getText(), ansi) + cursor, innerWidth));
            }
            return lines;
        };

        return BoxFrame.builder(body)
                .borderStyle(BoxFrame.BorderStyle.ROUNDED)
                .title(title)
                .footerHint(footer)
                .borderHex(borderHex)
                .titleHex(focused ? theme.getBrand() : theme.getMuted())
                .surfaceBgHex(theme.getSurfaceInput())
                .horizontalPadding(1)
                .ansi(ansi)
                .build()
                .renderLines(maxWidth);
    }

    private String resolveBuffer(boolean processMode) {
        if (state == null) {
            return "";
        }
        return processMode ? state.getProcessInputBuffer() : state.getInputBuffer();
    }
}
