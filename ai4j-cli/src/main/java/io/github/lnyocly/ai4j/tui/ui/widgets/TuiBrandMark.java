package io.github.lnyocly.ai4j.tui.ui.widgets;

import java.util.ArrayList;
import java.util.List;

/**
 * Dual-tone Braille dot-matrix brand mark paired with AI4J welcome surfaces.
 */
public final class TuiBrandMark {

    public static final int WIDTH = 20;
    public static final int HEIGHT = 10;

    private static final String LAVENDER_HEX = "#9B94F2";
    private static final String CORAL_HEX = "#F5A285";
    private static final String ESC = "\u001b[";
    private static final String RESET = ESC + "0m";

    private static final String[] PLAIN_ROWS = {
            "         \u2880\u28c0\u28c0\u2840       ",
            "    \u2880\u28e0\u28f6\u28fe\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28f7\u28e6\u2840   ",
            "  \u2880\u28f4\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u283f\u281b\u281b\u281b\u281b   ",
            " \u28a0\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u281f\u2809      \u2880\u28ff ",
            " \u28ff\u28ff\u28ff\u28ff\u28ff\u287f\u280b       \u2880\u28e0\u28ff\u28ff\u2847",
            "\u28b0\u28ff\u28ff\u28ff\u281f\u2809       \u28e0\u28f4\u28ff\u28ff\u28ff\u28ff ",
            " \u28ff\u28ff\u280b     \u2880\u28e0\u28f4\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u2807 ",
            " \u2818\u2807\u2880\u28c0\u28e0\u28e4\u28f6\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u287f\u2803  ",
            "   \u2808\u281b\u28bf\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u28ff\u283f\u281f\u2809    ",
            "       \u2808\u2809\u2809\u2809         "
    };

    private static final int[] SPLIT_COLS = {20, 20, 20, 12, 9, 7, 5, 3, 0, 0};

    private TuiBrandMark() {
    }

    public static List<String> renderMarkLines(String surfaceBgHex, boolean ansi) {
        List<String> lines = new ArrayList<String>(HEIGHT);
        for (int i = 0; i < HEIGHT; i++) {
            lines.add(renderMarkLine(i, surfaceBgHex, ansi));
        }
        return lines;
    }

    public static List<String> composeWithInfo(int innerWidth, List<String> infoLines, String surfaceBgHex, boolean ansi) {
        if (innerWidth < 56 || infoLines == null || infoLines.isEmpty()) {
            List<String> stacked = new ArrayList<String>();
            if (infoLines != null) {
                stacked.addAll(infoLines);
            }
            return stacked;
        }
        int totalRows = Math.max(HEIGHT, infoLines.size());
        int topOffset = Math.max(0, (totalRows - infoLines.size()) / 2);
        String gap = styleRgb("  ", null, surfaceBgHex, ansi);
        String blankLeft = styleRgb(spaces(WIDTH), null, surfaceBgHex, ansi);
        List<String> combined = new ArrayList<String>(totalRows);
        for (int r = 0; r < totalRows; r++) {
            String left = r < HEIGHT ? renderMarkLine(r, surfaceBgHex, ansi) : blankLeft;
            int infoIdx = r - topOffset;
            String right = (infoIdx >= 0 && infoIdx < infoLines.size()) ? infoLines.get(infoIdx) : "";
            combined.add(left + gap + right);
        }
        return combined;
    }

    private static String renderMarkLine(int row, String surfaceBgHex, boolean ansi) {
        String plain = PLAIN_ROWS[row];
        if (!ansi) {
            return plain;
        }
        int split = SPLIT_COLS[row];
        if (split >= WIDTH) {
            return styleRgb(plain, LAVENDER_HEX, surfaceBgHex, true);
        }
        if (split <= 0) {
            return styleRgb(plain, CORAL_HEX, surfaceBgHex, true);
        }
        return styleRgb(plain.substring(0, split), LAVENDER_HEX, surfaceBgHex, true)
                + styleRgb(plain.substring(split), CORAL_HEX, surfaceBgHex, true);
    }

    private static String styleRgb(String text, String fgHex, String bgHex, boolean ansi) {
        if (!ansi || text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        StringBuilder codes = new StringBuilder();
        appendRgb(codes, "38;2;", fgHex);
        appendRgb(codes, "48;2;", bgHex);
        if (codes.length() == 0) {
            return text;
        }
        return ESC + codes + "m" + text + RESET;
    }

    private static void appendRgb(StringBuilder sb, String prefix, String hex) {
        if (hex == null) {
            return;
        }
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (clean.length() != 6) {
            return;
        }
        try {
            int r = Integer.parseInt(clean.substring(0, 2), 16);
            int g = Integer.parseInt(clean.substring(2, 4), 16);
            int b = Integer.parseInt(clean.substring(4, 6), 16);
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(prefix).append(r).append(';').append(g).append(';').append(b);
        } catch (NumberFormatException ignored) {
        }
    }

    private static String spaces(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(' ');
        }
        return sb.toString();
    }
}
