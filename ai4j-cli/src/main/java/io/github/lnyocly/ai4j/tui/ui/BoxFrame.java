package io.github.lnyocly.ai4j.tui.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Container component drawing rounded/sharp/left-accent frames with padding, surface fill,
 * and optional top-title or bottom-hint labels.
 */
public class BoxFrame implements TuiComponent {

    public enum BorderStyle {
        ROUNDED('\u256d', '\u256e', '\u2570', '\u256f', '\u2500', '\u2502'),
        SHARP('\u250c', '\u2510', '\u2514', '\u2518', '\u2500', '\u2502'),
        LEFT_ACCENT(' ', ' ', ' ', ' ', ' ', '\u258e');

        private final char topLeft;
        private final char topRight;
        private final char bottomLeft;
        private final char bottomRight;
        private final char horizontal;
        private final char vertical;

        BorderStyle(char tl, char tr, char bl, char br, char h, char v) {
            this.topLeft = tl;
            this.topRight = tr;
            this.bottomLeft = bl;
            this.bottomRight = br;
            this.horizontal = h;
            this.vertical = v;
        }
    }

    private final TuiComponent child;
    private final BorderStyle borderStyle;
    private final String title;
    private final String footerHint;
    private final String borderHex;
    private final String titleHex;
    private final String surfaceBgHex;
    private final int horizontalPadding;
    private final boolean ansi;

    private BoxFrame(Builder builder) {
        this.child = builder.child;
        this.borderStyle = builder.borderStyle;
        this.title = builder.title;
        this.footerHint = builder.footerHint;
        this.borderHex = builder.borderHex;
        this.titleHex = builder.titleHex;
        this.surfaceBgHex = builder.surfaceBgHex;
        this.horizontalPadding = Math.max(0, builder.horizontalPadding);
        this.ansi = builder.ansi;
    }

    public static Builder builder(TuiComponent child) {
        return new Builder(child);
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        int safeWidth = maxWidth <= 0 ? 80 : Math.max(12, maxWidth);
        if (borderStyle == BorderStyle.LEFT_ACCENT) {
            int innerWidth = Math.max(4, safeWidth - 2 - horizontalPadding);
            List<String> content = child == null ? Collections.<String>emptyList() : child.renderLines(innerWidth);
            List<String> out = new ArrayList<String>(content.size());
            String bar = AnsiStyledText.fg(String.valueOf(borderStyle.vertical), borderHex, ansi);
            String pad = AnsiStyledText.style(AnsiStyledText.repeatChar(' ', 1 + horizontalPadding), null, surfaceBgHex, false, false, ansi);
            for (String line : content) {
                String paddedBody = AnsiStyledText.padRight(line, innerWidth, surfaceBgHex, ansi);
                out.add(bar + pad + paddedBody);
            }
            return out;
        }

        int chromeWidth = 2 + (horizontalPadding * 2);
        int innerWidth = Math.max(4, safeWidth - chromeWidth);
        List<String> content = child == null ? Collections.singletonList("") : child.renderLines(innerWidth);
        if (content.isEmpty()) {
            content = Collections.singletonList("");
        }

        List<String> out = new ArrayList<String>(content.size() + 2);
        out.add(renderHorizontalBorder(borderStyle.topLeft, borderStyle.topRight, title, safeWidth, titleHex));

        String vert = AnsiStyledText.style(String.valueOf(borderStyle.vertical), borderHex, surfaceBgHex, false, false, ansi);
        String sidePad = horizontalPadding == 0 ? "" : AnsiStyledText.style(
                AnsiStyledText.repeatChar(' ', horizontalPadding), null, surfaceBgHex, false, false, ansi);
        for (String line : content) {
            String filled = AnsiStyledText.padRight(line, innerWidth, surfaceBgHex, ansi);
            out.add(vert + sidePad + filled + sidePad + vert);
        }

        out.add(renderHorizontalBorder(borderStyle.bottomLeft, borderStyle.bottomRight, footerHint, safeWidth, borderHex));
        return out;
    }

    private String renderHorizontalBorder(char leftCorner, char rightCorner, String label, int width, String labelHex) {
        int inner = Math.max(2, width - 2);
        String left = AnsiStyledText.style(String.valueOf(leftCorner), borderHex, surfaceBgHex, false, false, ansi);
        String right = AnsiStyledText.style(String.valueOf(rightCorner), borderHex, surfaceBgHex, false, false, ansi);
        if (label == null || label.trim().isEmpty()) {
            return left + AnsiStyledText.style(AnsiStyledText.repeatChar(borderStyle.horizontal, inner),
                    borderHex, surfaceBgHex, false, false, ansi) + right;
        }
        String clippedLabel = AnsiStyledText.clipColumns(" " + label.trim() + " ", Math.max(1, inner - 2), true);
        int labelCols = AnsiStyledText.visibleWidth(clippedLabel);
        int dashAfter = Math.max(0, inner - 1 - labelCols);
        String leadDash = AnsiStyledText.style(String.valueOf(borderStyle.horizontal), borderHex, surfaceBgHex, false, false, ansi);
        String styledLabel = AnsiStyledText.style(clippedLabel, labelHex, surfaceBgHex, true, false, ansi);
        String trailDash = AnsiStyledText.style(AnsiStyledText.repeatChar(borderStyle.horizontal, dashAfter),
                borderHex, surfaceBgHex, false, false, ansi);
        return left + leadDash + styledLabel + trailDash + right;
    }

    public static final class Builder {
        private final TuiComponent child;
        private BorderStyle borderStyle = BorderStyle.ROUNDED;
        private String title;
        private String footerHint;
        private String borderHex;
        private String titleHex;
        private String surfaceBgHex;
        private int horizontalPadding = 1;
        private boolean ansi = true;

        private Builder(TuiComponent child) {
            this.child = child;
        }

        public Builder borderStyle(BorderStyle borderStyle) {
            if (borderStyle != null) {
                this.borderStyle = borderStyle;
            }
            return this;
        }

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        public Builder footerHint(String footerHint) {
            this.footerHint = footerHint;
            return this;
        }

        public Builder borderHex(String borderHex) {
            this.borderHex = borderHex;
            return this;
        }

        public Builder titleHex(String titleHex) {
            this.titleHex = titleHex;
            return this;
        }

        public Builder surfaceBgHex(String surfaceBgHex) {
            this.surfaceBgHex = surfaceBgHex;
            return this;
        }

        public Builder horizontalPadding(int horizontalPadding) {
            this.horizontalPadding = horizontalPadding;
            return this;
        }

        public Builder ansi(boolean ansi) {
            this.ansi = ansi;
            return this;
        }

        public BoxFrame build() {
            return new BoxFrame(this);
        }
    }
}
