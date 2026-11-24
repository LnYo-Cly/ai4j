package io.github.lnyocly.ai4j.tui.ui;

import java.util.Collections;
import java.util.List;

/**
 * Horizontal flex-like two-sided row component aligning left content and right status badge cleanly within {@code maxWidth}.
 */
public class HStack implements TuiComponent {

    private final String leftText;
    private final String rightText;
    private final String bgHex;
    private final boolean ansi;

    public HStack(String leftText, String rightText, String bgHex, boolean ansi) {
        this.leftText = leftText == null ? "" : leftText;
        this.rightText = rightText == null ? "" : rightText;
        this.bgHex = bgHex;
        this.ansi = ansi;
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        if (maxWidth <= 0) {
            String plain = rightText.isEmpty() ? leftText : leftText + "  " + rightText;
            return Collections.singletonList(plain);
        }
        int rightWidth = AnsiStyledText.visibleWidth(rightText);
        if (rightWidth == 0) {
            return Collections.singletonList(AnsiStyledText.padRight(leftText, maxWidth, bgHex, ansi));
        }
        if (rightWidth >= maxWidth - 2) {
            return Collections.singletonList(AnsiStyledText.padRight(AnsiStyledText.clipColumns(rightText, maxWidth, true),
                    maxWidth, bgHex, ansi));
        }
        int leftBudget = Math.max(0, maxWidth - rightWidth - 1);
        String clippedLeft = AnsiStyledText.clipColumns(leftText, leftBudget, true);
        int leftUsed = AnsiStyledText.visibleWidth(clippedLeft);
        int gap = Math.max(1, maxWidth - leftUsed - rightWidth);
        String filler = ansi && bgHex != null
                ? AnsiStyledText.style(AnsiStyledText.repeatChar(' ', gap), null, bgHex, false, false, true)
                : AnsiStyledText.repeatChar(' ', gap);
        return Collections.singletonList(clippedLeft + filler + rightText);
    }
}
