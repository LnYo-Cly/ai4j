package io.github.lnyocly.ai4j.a2ui.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lightweight Java 8 unified-diff synthesis helper for A2UI {@code DiffView} components.
 *
 * <p>Accepts either a pre-formatted {@code patch} or {@code before}/{@code after} strings,
 * producing clean unified diff headers and hunk markers when {@code patch} is omitted.</p>
 */
public final class A2uiDiffSupport {

    private static final int MAX_LCS_LINES = 400;

    private A2uiDiffSupport() {
    }

    /**
     * Resolves a unified diff string from {@code comp}'s {@code patch} property, falling back to
     * synthesizing a unified diff from {@code before} and {@code after} when {@code patch} is absent.
     */
    public static String resolveUnifiedPatch(A2uiComponent comp, Map<String, Object> dataModel) {
        if (comp == null) {
            return "";
        }
        String filePath = resolveString(comp.getProperty("filePath"), dataModel);
        if (filePath.isEmpty()) {
            filePath = resolveString(comp.getProperty("path"), dataModel);
        }
        if (filePath.isEmpty()) {
            filePath = "diff.txt";
        }
        String patch = resolveString(comp.getProperty("patch"), dataModel);
        if (!patch.isEmpty()) {
            return patch;
        }
        Object rawBefore = resolveValue(comp.getProperty("before"), dataModel);
        Object rawAfter = resolveValue(comp.getProperty("after"), dataModel);
        if (rawBefore == null && rawAfter == null) {
            return "";
        }
        String before = rawBefore == null ? "" : String.valueOf(rawBefore);
        String after = rawAfter == null ? "" : String.valueOf(rawAfter);
        return buildUnifiedDiff(filePath, before, after);
    }

    /** Synthesizes a standard unified diff between {@code before} and {@code after}. */
    public static String buildUnifiedDiff(String filePath, String before, String after) {
        String safePath = (filePath == null || filePath.trim().isEmpty()) ? "diff.txt" : filePath.trim();
        String[] oldLines = splitLines(before);
        String[] newLines = splitLines(after);

        StringBuilder sb = new StringBuilder();
        sb.append("--- a/").append(safePath).append('\n');
        sb.append("+++ b/").append(safePath).append('\n');
        sb.append("@@ -1,").append(oldLines.length).append(" +1,").append(newLines.length).append(" @@\n");

        if (oldLines.length <= MAX_LCS_LINES && newLines.length <= MAX_LCS_LINES) {
            appendLcsLines(oldLines, newLines, sb);
        } else {
            for (String line : oldLines) {
                sb.append('-').append(line).append('\n');
            }
            for (String line : newLines) {
                sb.append('+').append(line).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static void appendLcsLines(String[] a, String[] b, StringBuilder sb) {
        int n = a.length;
        int m = b.length;
        int[][] dp = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                if (a[i].equals(b[j])) {
                    dp[i][j] = dp[i + 1][j + 1] + 1;
                } else {
                    dp[i][j] = Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
        }
        List<String> ops = new ArrayList<String>(n + m);
        int i = 0;
        int j = 0;
        while (i < n && j < m) {
            if (a[i].equals(b[j])) {
                ops.add(" " + a[i]);
                i++;
                j++;
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                ops.add("-" + a[i]);
                i++;
            } else {
                ops.add("+" + b[j]);
                j++;
            }
        }
        while (i < n) {
            ops.add("-" + a[i++]);
        }
        while (j < m) {
            ops.add("+" + b[j++]);
        }
        for (String op : ops) {
            sb.append(op).append('\n');
        }
    }

    private static String[] splitLines(String raw) {
        if (raw == null || raw.isEmpty()) {
            return new String[0];
        }
        String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
        if (normalized.endsWith("\n")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? new String[0] : normalized.split("\n", -1);
    }

    private static Object resolveValue(Object raw, Map<String, Object> dataModel) {
        if (A2uiDynamicValue.isPathBinding(raw)) {
            String path = A2uiDynamicValue.extractPath(raw);
            return A2uiConditionEvaluator.resolvePointer(dataModel, path);
        }
        return raw;
    }

    private static String resolveString(Object raw, Map<String, Object> dataModel) {
        Object val = resolveValue(raw, dataModel);
        return val == null ? "" : String.valueOf(val).trim();
    }
}
