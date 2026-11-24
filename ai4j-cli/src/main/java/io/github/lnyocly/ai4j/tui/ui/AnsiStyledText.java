package io.github.lnyocly.ai4j.tui.ui;

import io.github.lnyocly.ai4j.cli.render.CliDisplayWidth;
import org.jline.utils.AttributedString;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Column-accurate TrueColor ANSI styling and CJK-safe width/wrapping utilities for the modern TUI engine.
 */
public final class AnsiStyledText {

    private static final String ESC = "\u001b[";
    private static final String RESET = ESC + "0m";

    private AnsiStyledText() {
    }

    public static String style(String text, String fgHex, String bgHex, boolean bold, boolean dim, boolean ansi) {
        if (!ansi || text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        StringBuilder codes = new StringBuilder();
        if (bold) {
            codes.append('1');
        }
        if (dim) {
            appendSep(codes).append('2');
        }
        appendRgb(codes, "38;2;", fgHex);
        appendRgb(codes, "48;2;", bgHex);
        if (codes.length() == 0) {
            return text;
        }
        return ESC + codes + "m" + text + RESET;
    }

    public static String fg(String text, String fgHex, boolean ansi) {
        return style(text, fgHex, null, false, false, ansi);
    }

    public static String boldFg(String text, String fgHex, boolean ansi) {
        return style(text, fgHex, null, true, false, ansi);
    }

    public static String badge(String label, String fgHex, String bgHex, boolean ansi) {
        String safe = label == null ? "" : label;
        if (!ansi) {
            return "[" + safe + "]";
        }
        return style(" " + safe + " ", fgHex, bgHex, true, false, true);
    }

    public static int visibleWidth(String ansiText) {
        if (ansiText == null || ansiText.isEmpty()) {
            return 0;
        }
        if (ansiText.indexOf('\u001b') < 0) {
            return CliDisplayWidth.displayWidth(ansiText);
        }
        return AttributedString.fromAnsi(ansiText).columnLength();
    }

    public static String clipColumns(String ansiText, int maxWidth, boolean ellipsis) {
        if (ansiText == null || ansiText.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (visibleWidth(ansiText) <= maxWidth) {
            return ansiText;
        }
        AttributedString attr = AttributedString.fromAnsi(ansiText);
        if (ellipsis && maxWidth > 1) {
            AttributedString head = attr.columnSubSequence(0, maxWidth - 1);
            return head.toAnsi() + "\u2026";
        }
        return attr.columnSubSequence(0, maxWidth).toAnsi();
    }

    public static String padRight(String ansiText, int targetWidth, String bgHex, boolean ansi) {
        String clipped = targetWidth > 0 ? clipColumns(ansiText, targetWidth, true) : "";
        int used = visibleWidth(clipped);
        int remaining = Math.max(0, targetWidth - used);
        if (remaining == 0) {
            return clipped;
        }
        String spaces = repeatChar(' ', remaining);
        if (ansi && bgHex != null && !bgHex.trim().isEmpty()) {
            return clipped + style(spaces, null, bgHex, false, false, true);
        }
        return clipped + spaces;
    }

    public static List<String> wrap(String ansiText, int maxWidth) {
        if (ansiText == null || ansiText.isEmpty()) {
            return Collections.singletonList("");
        }
        if (maxWidth <= 0) {
            return Collections.singletonList(ansiText);
        }
        String wrapped = CliDisplayWidth.wrapAnsi(ansiText, maxWidth, 0).text();
        String[] split = wrapped.split("\n", -1);
        List<String> lines = new ArrayList<String>(split.length);
        Collections.addAll(lines, split);
        return lines;
    }

    public static String repeatChar(char ch, int count) {
        if (count <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(ch);
        }
        return sb.toString();
    }

    private static StringBuilder appendSep(StringBuilder codes) {
        if (codes.length() > 0) {
            codes.append(';');
        }
        return codes;
    }

    private static void appendRgb(StringBuilder codes, String prefix, String hex) {
        if (hex == null || hex.trim().isEmpty()) {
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
            appendSep(codes).append(prefix).append(r).append(';').append(g).append(';').append(b);
        } catch (NumberFormatException ignored) {
        }
    }
}
