package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TypedArtifactRecord;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the Hub submission diff view with hard {@code 2000 lines / 2MB} truncation and
 * binary-artifact skipping so large diffs never exhaust Hub memory or overwhelm reviewers.
 */
final class HarnessSubmissionDiffSupport {

    static final int MAX_DIFF_LINES = 2000;
    static final int MAX_DIFF_BYTES = 2 * 1024 * 1024;

    private static final String[] BINARY_EXTENSIONS = new String[]{
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".pdf", ".zip", ".gz", ".tgz",
            ".jar", ".class", ".bin", ".exe", ".dll", ".so", ".dylib", ".wasm", ".mp3",
            ".mp4", ".mov", ".woff", ".woff2", ".ttf"
    };

    private HarnessSubmissionDiffSupport() {
    }

    static Map<String, Object> build(HarnessCenterSupport support,
                                     ArtifactStoreService artifactStoreService,
                                     String submissionId) {
        ArtifactStoreService.SubmissionDiffResult result =
                artifactStoreService.computeSubmissionDiff(submissionId);
        SubmissionRecord current = support.gateway.getSubmission(submissionId);

        List<Map<String, Object>> binarySkipped = new ArrayList<Map<String, Object>>();
        List<ArtifactStoreService.ArtifactDiffItem> added = nonBinaryItems(
                result.getAddedArtifacts(), artifactStoreService, binarySkipped);
        List<ArtifactStoreService.ArtifactDiffItem> removed = nonBinaryItems(
                result.getRemovedArtifacts(), artifactStoreService, binarySkipped);
        List<ArtifactStoreService.ArtifactDiffItem> changed = nonBinaryItems(
                result.getChangedArtifacts(), artifactStoreService, binarySkipped);

        String rawDiff = result.getDiffText();
        boolean synthesized = current == null
                || (HarnessCenterSupport.trimToNull(current.getDiffText()) == null
                && HarnessCenterSupport.trimToNull(current.getDiffBlobId()) == null);
        if (synthesized) {
            rawDiff = synthesizeDiffText(result, current, added, removed, changed);
        }
        boolean binaryDiffSkipped = false;
        if (rawDiff != null && rawDiff.indexOf('\0') >= 0) {
            rawDiff = "";
            binaryDiffSkipped = true;
        }
        TruncatedText truncated = truncate(rawDiff == null ? "" : rawDiff);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("submissionId", result.getSubmissionId());
        out.put("taskId", result.getTaskId());
        out.put("fromSubmissionId", result.getFromSubmissionId());
        out.put("toSubmissionId", result.getToSubmissionId());
        out.put("fromVersion", Integer.valueOf(result.getFromVersion()));
        out.put("toVersion", Integer.valueOf(result.getToVersion()));
        out.put("fromDigest", result.getFromDigest());
        out.put("toDigest", result.getToDigest());
        out.put("diffDigest", result.getDiffDigest());
        out.put("addedArtifacts", result.getAddedArtifacts());
        out.put("removedArtifacts", result.getRemovedArtifacts());
        out.put("changedArtifacts", result.getChangedArtifacts());
        out.put("diffText", truncated.text);
        out.put("truncated", Boolean.valueOf(truncated.truncated));
        out.put("truncationReasons", truncated.reasons);
        out.put("originalLineCount", Integer.valueOf(truncated.originalLines));
        out.put("originalByteCount", Long.valueOf(truncated.originalBytes));
        out.put("returnedLineCount", Integer.valueOf(truncated.returnedLines));
        out.put("returnedByteCount", Long.valueOf(truncated.returnedBytes));
        out.put("maxDiffLines", Integer.valueOf(MAX_DIFF_LINES));
        out.put("maxDiffBytes", Integer.valueOf(MAX_DIFF_BYTES));
        out.put("binaryArtifactsSkipped", binarySkipped);
        out.put("binarySkipped", Boolean.valueOf(binaryDiffSkipped || !binarySkipped.isEmpty()));
        return out;
    }

    private static List<ArtifactStoreService.ArtifactDiffItem> nonBinaryItems(
            List<ArtifactStoreService.ArtifactDiffItem> items,
            ArtifactStoreService artifactStoreService,
            List<Map<String, Object>> binarySkipped) {
        List<ArtifactStoreService.ArtifactDiffItem> kept =
                new ArrayList<ArtifactStoreService.ArtifactDiffItem>();
        if (items == null) {
            return kept;
        }
        for (ArtifactStoreService.ArtifactDiffItem item : items) {
            if (item == null) {
                continue;
            }
            String artifactId = item.getAfterArtifactId() != null
                    ? item.getAfterArtifactId() : item.getBeforeArtifactId();
            TypedArtifactRecord record = artifactId == null
                    ? null : artifactStoreService.getArtifact(artifactId);
            if (isBinary(record)) {
                Map<String, Object> skipped = new LinkedHashMap<String, Object>();
                skipped.put("name", item.getName());
                skipped.put("artifactId", artifactId);
                skipped.put("changeType", item.getChangeType());
                skipped.put("contentType", record == null ? null : record.getContentType());
                skipped.put("reason", "BINARY");
                binarySkipped.add(skipped);
            } else {
                kept.add(item);
            }
        }
        return kept;
    }

    static boolean isBinary(TypedArtifactRecord record) {
        if (record == null) {
            return false;
        }
        String contentType = record.getContentType() == null
                ? "" : record.getContentType().toLowerCase(Locale.ROOT);
        if (contentType.startsWith("text/") || contentType.contains("json") || contentType.contains("xml")
                || contentType.contains("javascript") || contentType.contains("yaml")
                || contentType.contains("markdown") || contentType.contains("x-www-form-urlencoded")) {
            return false;
        }
        if (contentType.startsWith("image/") || contentType.startsWith("audio/")
                || contentType.startsWith("video/") || contentType.startsWith("font/")
                || contentType.contains("octet-stream") || contentType.contains("pdf")
                || contentType.contains("zip") || contentType.contains("gzip")
                || contentType.contains("java-archive") || contentType.contains("wasm")) {
            return true;
        }
        String name = record.getName() == null ? "" : record.getName().toLowerCase(Locale.ROOT);
        for (String extension : BINARY_EXTENSIONS) {
            if (name.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    private static String synthesizeDiffText(ArtifactStoreService.SubmissionDiffResult result,
                                             SubmissionRecord current,
                                             List<ArtifactStoreService.ArtifactDiffItem> added,
                                             List<ArtifactStoreService.ArtifactDiffItem> removed,
                                             List<ArtifactStoreService.ArtifactDiffItem> changed) {
        StringBuilder sb = new StringBuilder();
        String fromLabel = result.getFromSubmissionId() == null
                ? "baseline"
                : "v" + result.getFromVersion() + " (" + VersionedGovernanceSupport.shortDigest(result.getFromDigest()) + ")";
        sb.append("--- ").append(fromLabel).append('\n');
        sb.append("+++ v").append(result.getToVersion())
                .append(" (").append(VersionedGovernanceSupport.shortDigest(result.getToDigest())).append(")\n");
        for (ArtifactStoreService.ArtifactDiffItem item : added) {
            sb.append("+ ").append(item.getName()).append(" [").append(item.getAfterScope()).append("]\n");
        }
        for (ArtifactStoreService.ArtifactDiffItem item : changed) {
            sb.append("~ ").append(item.getName()).append(" [").append(item.getBeforeScope())
                    .append(" -> ").append(item.getAfterScope()).append("]\n");
        }
        for (ArtifactStoreService.ArtifactDiffItem item : removed) {
            sb.append("- ").append(item.getName()).append(" [").append(item.getBeforeScope()).append("]\n");
        }
        return sb.toString();
    }

    private static TruncatedText truncate(String raw) {
        String text = raw == null ? "" : raw;
        int originalLines = countLines(text);
        long originalBytes = utf8Length(text);
        boolean exceedsLines = originalLines > MAX_DIFF_LINES;
        boolean exceedsBytes = originalBytes > MAX_DIFF_BYTES;
        if (!exceedsLines && !exceedsBytes) {
            return new TruncatedText(text, false, Collections.<String>emptyList(),
                    originalLines, originalBytes, originalLines, originalBytes);
        }
        List<String> reasons = new ArrayList<String>();
        if (exceedsLines) {
            reasons.add("LINES");
        }
        if (exceedsBytes) {
            reasons.add("BYTES");
        }
        String marker = "\n... [diff truncated by Hub at " + MAX_DIFF_LINES + " lines / "
                + MAX_DIFF_BYTES + " bytes]";
        int markerBytes = (int) utf8Length(marker);
        int contentMaxLines = MAX_DIFF_LINES - 1;
        long contentMaxBytes = Math.max(0L, (long) MAX_DIFF_BYTES - markerBytes);

        StringBuilder kept = new StringBuilder();
        int lines = 0;
        long bytes = 0L;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            int byteLen = utf8CodePointLength(cp);
            if (cp == '\n') {
                if (lines >= contentMaxLines) {
                    break;
                }
                lines++;
            } else if (lines == 0) {
                lines = 1;
            }
            if (bytes + byteLen > contentMaxBytes) {
                break;
            }
            kept.appendCodePoint(cp);
            bytes += byteLen;
            i += charCount;
        }
        String truncatedText = kept.append(marker).toString();
        int returnedLines = countLines(truncatedText);
        long returnedBytes = utf8Length(truncatedText);
        return new TruncatedText(truncatedText, true, reasons,
                originalLines, originalBytes, returnedLines, returnedBytes);
    }

    private static int countLines(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    private static long utf8Length(String text) {
        if (text == null || text.isEmpty()) {
            return 0L;
        }
        long total = 0L;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            total += utf8CodePointLength(cp);
            i += Character.charCount(cp);
        }
        return total;
    }

    private static int utf8CodePointLength(int cp) {
        if (cp < 0x80) {
            return 1;
        }
        if (cp < 0x800) {
            return 2;
        }
        if (cp < 0x10000) {
            return 3;
        }
        return 4;
    }

    private static final class TruncatedText {
        final String text;
        final boolean truncated;
        final List<String> reasons;
        final int originalLines;
        final long originalBytes;
        final int returnedLines;
        final long returnedBytes;

        TruncatedText(String text, boolean truncated, List<String> reasons,
                      int originalLines, long originalBytes, int returnedLines, long returnedBytes) {
            this.text = text;
            this.truncated = truncated;
            this.reasons = reasons;
            this.originalLines = originalLines;
            this.originalBytes = originalBytes;
            this.returnedLines = returnedLines;
            this.returnedBytes = returnedBytes;
        }
    }
}


