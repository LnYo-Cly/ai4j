package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Typed DTOs and the {@link RefreshRegionPolicy} frontmatter/body separator
 * for bidirectional Markdown derived-document synchronization.
 */
public final class DocSyncModels {

    private DocSyncModels() {
    }

    /**
     * Refresh-region-policy: machine-managed YAML frontmatter ({@code --- ... ---})
     * is owned strictly by the canonical ledger, while the Markdown prose body below
     * the closing {@code ---} delimiter is freely editable by humans and editors.
     */
    public static final class RefreshRegionPolicy {

        public static final String DELIMITER = "---";

        private RefreshRegionPolicy() {
        }

        public static String renderDocument(Map<String, String> managedFrontmatter, String proseBody) {
            StringBuilder sb = new StringBuilder();
            sb.append(DELIMITER).append('\n');
            if (managedFrontmatter != null) {
                for (Map.Entry<String, String> entry : managedFrontmatter.entrySet()) {
                    if (entry.getKey() == null) {
                        continue;
                    }
                    String val = entry.getValue() == null ? "" : sanitizeYamlSingleLine(entry.getValue());
                    sb.append(entry.getKey()).append(": ").append(val).append('\n');
                }
            }
            sb.append(DELIMITER).append('\n');
            String normalizedBody = normalizeBody(proseBody);
            if (!normalizedBody.isEmpty()) {
                sb.append('\n').append(normalizedBody);
            }
            if (sb.charAt(sb.length() - 1) != '\n') {
                sb.append('\n');
            }
            return sb.toString();
        }

        public static ParsedDocument parseDocument(String rawMarkdown) {
            String normalized = normalizeLineEndings(rawMarkdown == null ? "" : rawMarkdown);
            if (!normalized.startsWith(DELIMITER + "\n")) {
                return ParsedDocument.builder()
                        .hasFrontmatter(false)
                        .rawFrontmatter("")
                        .frontmatterSha256(HarnessDigests.sha256Hex(""))
                        .frontmatter(new LinkedHashMap<String, String>())
                        .body(normalizeBody(normalized))
                        .bodySha256(HarnessDigests.sha256Hex(normalizeBody(normalized)))
                        .fullSha256(HarnessDigests.sha256Hex(normalized))
                        .build();
            }
            int closingIdx = normalized.indexOf("\n" + DELIMITER + "\n", DELIMITER.length());
            int bodyStart;
            if (closingIdx < 0) {
                if (normalized.endsWith("\n" + DELIMITER)) {
                    closingIdx = normalized.length() - (DELIMITER.length() + 1);
                    bodyStart = normalized.length();
                } else {
                    return ParsedDocument.builder()
                            .hasFrontmatter(false)
                            .rawFrontmatter("")
                            .frontmatterSha256(HarnessDigests.sha256Hex(""))
                            .frontmatter(new LinkedHashMap<String, String>())
                            .body(normalizeBody(normalized))
                            .bodySha256(HarnessDigests.sha256Hex(normalizeBody(normalized)))
                            .fullSha256(HarnessDigests.sha256Hex(normalized))
                            .build();
                }
            } else {
                bodyStart = closingIdx + DELIMITER.length() + 2;
            }
            String rawFm = normalized.substring(DELIMITER.length() + 1, closingIdx);
            Map<String, String> fmMap = parseFrontmatterLines(rawFm);
            String body = normalizeBody(normalized.substring(bodyStart));
            return ParsedDocument.builder()
                    .hasFrontmatter(true)
                    .rawFrontmatter(rawFm)
                    .frontmatterSha256(HarnessDigests.sha256Hex(rawFm))
                    .frontmatter(fmMap)
                    .body(body)
                    .bodySha256(HarnessDigests.sha256Hex(body))
                    .fullSha256(HarnessDigests.sha256Hex(normalized))
                    .build();
        }

        public static String normalizeBody(String body) {
            if (body == null) {
                return "";
            }
            String normalized = normalizeLineEndings(body);
            while (normalized.startsWith("\n")) {
                normalized = normalized.substring(1);
            }
            while (normalized.endsWith("\n\n")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            return normalized.trim();
        }

        public static String normalizeLineEndings(String text) {
            return text.replace("\r\n", "\n").replace('\r', '\n');
        }

        private static Map<String, String> parseFrontmatterLines(String rawFm) {
            Map<String, String> map = new LinkedHashMap<String, String>();
            if (rawFm == null || rawFm.isEmpty()) {
                return map;
            }
            String[] lines = rawFm.split("\n");
            for (String line : lines) {
                if (line == null || line.trim().isEmpty() || line.trim().startsWith("#")) {
                    continue;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim();
                    String val = line.substring(colon + 1).trim();
                    if (val.length() >= 2 && ((val.startsWith("\"") && val.endsWith("\""))
                            || (val.startsWith("'") && val.endsWith("'")))) {
                        val = val.substring(1, val.length() - 1);
                    }
                    map.put(key, val);
                }
            }
            return map;
        }

        private static String sanitizeYamlSingleLine(String value) {
            return value.replace('\r', ' ').replace('\n', ' ').trim();
        }
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ParsedDocument {
        private boolean hasFrontmatter;
        private String rawFrontmatter;
        private String frontmatterSha256;
        private String body;
        private String bodySha256;
        private String fullSha256;

        @Builder.Default
        private Map<String, String> frontmatter = new LinkedHashMap<String, String>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocStatusEntry {
        private String docId;
        private String entityType;
        private String entityId;
        private String relativePath;
        private DocSyncRecord.Status status;
        private String detail;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocStatusReport {
        private String scopeKey;
        private boolean gitLocked;
        private int cleanCount;
        private int localModifiedCount;
        private int centerModifiedCount;
        private int conflictCount;
        private int frontmatterViolationCount;
        private int missingLocalCount;

        @Builder.Default
        private List<DocStatusEntry> entries = new ArrayList<DocStatusEntry>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocMaterializeResult {
        private String scopeKey;
        private boolean pausedByGitLock;
        private int materializedCount;
        private int unchangedCount;

        @Builder.Default
        private List<String> writtenPaths = new ArrayList<String>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocSyncChange {
        public enum Action {
            NO_OP,
            PUSH_LOCAL_TO_CENTER,
            PULL_CENTER_TO_LOCAL,
            CONFLICT,
            REJECT_FRONTMATTER_EDIT,
            SKIP_ECHO_SUPPRESSED
        }

        private String docId;
        private String entityType;
        private String entityId;
        private String relativePath;
        private Action action;
        private String detail;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocSyncPlan {
        private String scopeKey;
        private boolean pausedByGitLock;
        private int pushCount;
        private int pullCount;
        private int conflictCount;
        private int frontmatterViolationCount;

        @Builder.Default
        private List<DocSyncChange> changes = new ArrayList<DocSyncChange>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocSyncResult {
        private String scopeKey;
        private boolean pausedByGitLock;
        private boolean clean;
        private int pushedToCenterCount;
        private int pulledToLocalCount;
        private int conflictCount;
        private int frontmatterViolationCount;
        private int echoSuppressedCount;

        @Builder.Default
        private List<DocSyncChange> changes = new ArrayList<DocSyncChange>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DocConflictResolutionResult {
        private String docId;
        private String entityType;
        private String entityId;
        private String relativePath;
        private String strategy;
        private DocSyncRecord.Status resultingStatus;
        private String contentSha256;
    }
}
