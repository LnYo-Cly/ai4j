package io.github.lnyocly.ai4j.tui.ui.widgets;

import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.AnsiStyledText;
import io.github.lnyocly.ai4j.tui.ui.BoxFrame;
import io.github.lnyocly.ai4j.tui.ui.TuiComponent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rich terminal Markdown & Unified Diff renderer supporting headings, blockquotes,
 * fenced code blocks with syntax highlighting, and +/- diff background tinting.
 */
public class RichMarkdownView implements TuiComponent {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");
    private static final Set<String> KEYWORDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "abstract", "async", "await", "boolean", "break", "byte", "case", "catch", "cd",
            "char", "class", "const", "continue", "default", "do", "echo", "else", "enum",
            "export", "extends", "false", "final", "finally", "float", "for", "function",
            "if", "implements", "import", "in", "int", "interface", "let", "long", "mvn",
            "new", "npm", "null", "package", "private", "protected", "public", "return",
            "static", "switch", "this", "throw", "throws", "true", "try", "var", "void", "while"
    )));

    private final String markdown;
    private final TuiTheme theme;
    private final boolean ansi;
    private final boolean thinkingMode;

    public RichMarkdownView(String markdown, TuiTheme theme, boolean ansi) {
        this(markdown, theme, ansi, false);
    }

    public RichMarkdownView(String markdown, TuiTheme theme, boolean ansi, boolean thinkingMode) {
        this.markdown = markdown == null ? "" : markdown;
        this.theme = theme == null ? new TuiTheme() : theme;
        this.ansi = ansi;
        this.thinkingMode = thinkingMode;
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        int safeWidth = maxWidth <= 0 ? 80 : Math.max(16, maxWidth);
        String normalized = markdown.replace("\r\n", "\n").replace("\r", "\n");
        if (thinkingMode) {
            return renderThinkingBlock(normalized, safeWidth);
        }

        String[] rawLines = normalized.split("\n", -1);
        List<String> out = new ArrayList<String>();
        boolean inCodeBlock = false;
        String codeLang = "";
        List<String> codeBuffer = new ArrayList<String>();

        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (trimmed.startsWith("```")) {
                if (!inCodeBlock) {
                    inCodeBlock = true;
                    codeLang = trimmed.length() > 3 ? trimmed.substring(3).trim() : "";
                    codeBuffer.clear();
                } else {
                    appendCodeFence(out, codeLang, codeBuffer, safeWidth);
                    inCodeBlock = false;
                    codeLang = "";
                    codeBuffer.clear();
                }
                continue;
            }
            if (inCodeBlock) {
                codeBuffer.add(rawLine);
                continue;
            }
            if (trimmed.isEmpty()) {
                if (!out.isEmpty() && !out.get(out.size() - 1).isEmpty()) {
                    out.add("");
                }
                continue;
            }
            if (trimmed.startsWith("### ") || trimmed.startsWith("## ") || trimmed.startsWith("# ")) {
                String heading = trimmed.replaceFirst("^#{1,3}\\s+", "");
                String styled = AnsiStyledText.boldFg(heading, theme.getBrand(), ansi);
                out.addAll(AnsiStyledText.wrap(styled, safeWidth));
                continue;
            }
            if (trimmed.startsWith("> ")) {
                String quoteBody = renderInline(trimmed.substring(2), theme.getMuted());
                String bar = AnsiStyledText.fg("\u258e ", theme.getAccent(), ansi);
                List<String> wrapped = AnsiStyledText.wrap(quoteBody, Math.max(8, safeWidth - 2));
                for (String w : wrapped) {
                    out.add(bar + w);
                }
                continue;
            }
            String styledLine = renderInline(rawLine, theme.getText());
            out.addAll(AnsiStyledText.wrap(styledLine, safeWidth));
        }

        if (inCodeBlock && !codeBuffer.isEmpty()) {
            appendCodeFence(out, codeLang, codeBuffer, safeWidth);
        }
        return out;
    }

    private List<String> renderThinkingBlock(String text, int width) {
        final List<String> innerLines = new ArrayList<String>();
        String fg = theme.getThinkingMuted() != null ? theme.getThinkingMuted() : theme.getMuted();
        String header = AnsiStyledText.boldFg("Thinking", theme.getAccent(), ansi);
        innerLines.add(header);
        for (String line : text.split("\n", -1)) {
            if (line.trim().isEmpty()) {
                continue;
            }
            for (String w : AnsiStyledText.wrap(AnsiStyledText.fg(line, fg, ansi), Math.max(8, width - 4))) {
                innerLines.add(w);
            }
        }
        return BoxFrame.builder(w -> innerLines)
                .borderStyle(BoxFrame.BorderStyle.LEFT_ACCENT)
                .borderHex(theme.getPanelBorder())
                .surfaceBgHex(null)
                .horizontalPadding(0)
                .ansi(ansi)
                .build()
                .renderLines(width);
    }

    private void appendCodeFence(List<String> out, String lang, final List<String> codeLines, int width) {
        final boolean isDiff = "diff".equalsIgnoreCase(lang) || "patch".equalsIgnoreCase(lang) || looksLikeUnifiedDiff(codeLines);
        final String label = (lang == null || lang.isEmpty()) ? (isDiff ? "diff" : "code") : lang;
        TuiComponent body = innerWidth -> {
            List<String> rendered = new ArrayList<String>(codeLines.size());
            for (String line : codeLines) {
                String highlighted = isDiff ? highlightDiffLine(line) : highlightCodeLine(line);
                rendered.addAll(AnsiStyledText.wrap(highlighted, innerWidth));
            }
            return rendered;
        };
        List<String> boxed = BoxFrame.builder(body)
                .borderStyle(BoxFrame.BorderStyle.SHARP)
                .title(label)
                .borderHex(theme.getCodeBorder())
                .titleHex(theme.getAccent())
                .surfaceBgHex(theme.getCodeBackground())
                .horizontalPadding(1)
                .ansi(ansi)
                .build()
                .renderLines(width);
        out.addAll(boxed);
    }

    private String highlightDiffLine(String line) {
        if (line.startsWith("+") && !line.startsWith("+++")) {
            return AnsiStyledText.style(line, theme.getDiffAddFg(), theme.getDiffAddBg(), false, false, ansi);
        }
        if (line.startsWith("-") && !line.startsWith("---")) {
            return AnsiStyledText.style(line, theme.getDiffRemoveFg(), theme.getDiffRemoveBg(), false, false, ansi);
        }
        if (line.startsWith("@@") || line.startsWith("+++") || line.startsWith("---")) {
            return AnsiStyledText.boldFg(line, theme.getAccent(), ansi);
        }
        return AnsiStyledText.fg(line, theme.getCodeText(), ansi);
    }

    private String highlightCodeLine(String line) {
        if (!ansi || line.isEmpty()) {
            return line;
        }
        String trimmed = line.trim();
        if (trimmed.startsWith("//") || trimmed.startsWith("#")) {
            return AnsiStyledText.fg(line, theme.getCodeComment(), true);
        }
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < line.length()) {
            char ch = line.charAt(i);
            if (ch == '"' || ch == '\'') {
                int end = findClosingQuote(line, i, ch);
                out.append(AnsiStyledText.fg(line.substring(i, end), theme.getCodeString(), true));
                i = end;
                continue;
            }
            if (Character.isJavaIdentifierStart(ch)) {
                int end = i + 1;
                while (end < line.length() && (Character.isJavaIdentifierPart(line.charAt(end)) || line.charAt(end) == '-')) {
                    end++;
                }
                String word = line.substring(i, end);
                if (KEYWORDS.contains(word.toLowerCase(Locale.ROOT))) {
                    out.append(AnsiStyledText.fg(word, theme.getCodeKeyword(), true));
                } else {
                    out.append(AnsiStyledText.fg(word, theme.getCodeText(), true));
                }
                i = end;
                continue;
            }
            if (Character.isDigit(ch)) {
                Matcher m = NUMBER_PATTERN.matcher(line);
                if (m.find(i) && m.start() == i) {
                    out.append(AnsiStyledText.fg(m.group(), theme.getCodeNumber(), true));
                    i = m.end();
                    continue;
                }
            }
            out.append(AnsiStyledText.fg(String.valueOf(ch), theme.getCodeText(), true));
            i++;
        }
        return out.toString();
    }

    private String renderInline(String raw, String baseHex) {
        if (!ansi || raw == null || raw.isEmpty()) {
            return raw == null ? "" : raw;
        }
        StringBuilder out = new StringBuilder();
        int i = 0;
        StringBuilder plain = new StringBuilder();
        while (i < raw.length()) {
            if (raw.charAt(i) == '`') {
                int end = raw.indexOf('`', i + 1);
                if (end > i) {
                    flushPlain(out, plain, baseHex);
                    String codeSpan = raw.substring(i + 1, end);
                    out.append(AnsiStyledText.style(codeSpan, theme.getAccent(), theme.getPillBg(), false, false, true));
                    i = end + 1;
                    continue;
                }
            }
            if (i + 1 < raw.length() && raw.charAt(i) == '*' && raw.charAt(i + 1) == '*') {
                int end = raw.indexOf("**", i + 2);
                if (end > i + 1) {
                    flushPlain(out, plain, baseHex);
                    out.append(AnsiStyledText.boldFg(raw.substring(i + 2, end), theme.getText(), true));
                    i = end + 2;
                    continue;
                }
            }
            plain.append(raw.charAt(i));
            i++;
        }
        flushPlain(out, plain, baseHex);
        return out.toString();
    }

    private void flushPlain(StringBuilder out, StringBuilder plain, String baseHex) {
        if (plain.length() > 0) {
            out.append(AnsiStyledText.fg(plain.toString(), baseHex, true));
            plain.setLength(0);
        }
    }

    private static int findClosingQuote(String line, int start, char quote) {
        int i = start + 1;
        while (i < line.length()) {
            char ch = line.charAt(i);
            if (ch == '\\' && i + 1 < line.length()) {
                i += 2;
                continue;
            }
            if (ch == quote) {
                return i + 1;
            }
            i++;
        }
        return line.length();
    }

    private static boolean looksLikeUnifiedDiff(List<String> lines) {
        for (String l : lines) {
            if (l.startsWith("@@ ") || l.startsWith("*** Begin Patch") || l.startsWith("--- ")) {
                return true;
            }
        }
        return false;
    }
}
