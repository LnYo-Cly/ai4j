package io.github.lnyocly.ai4j.harness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Renders byte-budgeted RFC #4998 dispatch {@code <collision>} XML and Resident CEO / Ambient
 * daemon wake digests without leaking foreign task plan prose.
 */
final class SurfaceOverlapContextRenderer {

    private SurfaceOverlapContextRenderer() {
    }

    static String renderCollisionContextXml(SurfaceOverlapReport report) {
        if (report == null) {
            return "";
        }
        List<SurfaceOverlapAdvisory> overlaps = report.getOverlaps();
        if ((overlaps == null || overlaps.isEmpty()) && !report.isTruncated()) {
            return "";
        }
        List<SurfaceOverlapAdvisory> sorted = new ArrayList<SurfaceOverlapAdvisory>(
                overlaps == null ? Collections.<SurfaceOverlapAdvisory>emptyList() : overlaps);
        TaskSurfaceOverlapEngine.sortAdvisories(sorted);

        StringBuilder sb = new StringBuilder();
        sb.append("<collisions>\n");
        int usedBytes = utf8Length(sb.toString()) + utf8Length("</collisions>\n");
        String truncWarning = report.isTruncated()
                ? "  <warning ref=\"overlap-scan\">Active candidate tasks exceeded cap ("
                        + report.getCap() + "); overlap scan was truncated.</warning>\n"
                : "";
        int warningBytes = utf8Length(truncWarning);
        if (usedBytes + warningBytes <= TaskSurfaceOverlapEngine.DISPATCH_COLLISION_BUDGET_BYTES
                && !truncWarning.isEmpty()) {
            sb.append(truncWarning);
            usedBytes += warningBytes;
        }

        Set<String> emittedKeys = new HashSet<String>();
        for (SurfaceOverlapAdvisory adv : sorted) {
            if (adv == null || adv.getTargetTaskId() == null) {
                continue;
            }
            List<String> paths = adv.getPaths();
            if (paths == null || paths.isEmpty()) {
                continue;
            }
            for (String path : paths) {
                String dedupKey = adv.getTargetTaskId() + "::" + path;
                if (!emittedKeys.add(dedupKey)) {
                    continue;
                }
                StringBuilder line = new StringBuilder();
                line.append("  <collision ref=\"task/").append(escapeXml(adv.getTargetTaskId()))
                        .append("\" trace-path=\"").append(escapeXml(path))
                        .append("\" source=\"").append(escapeXml(nonBlankOr(
                                adv.getSource(), SurfaceOverlapAdvisory.SOURCE_ACTIVE_PLAN)))
                        .append("\"");
                if (adv.getTargetNodeId() != null && !adv.getTargetNodeId().trim().isEmpty()) {
                    line.append(" node=\"").append(escapeXml(adv.getTargetNodeId())).append("\"");
                }
                line.append(" confidence=\"").append(escapeXml(resolvePathConfidence(path, adv.getConfidence())))
                        .append("\">")
                        .append(escapeXml(nonBlankOr(adv.getTargetStatus(), "ACTIVE")))
                        .append(" — ").append(escapeXml(clip(adv.getTargetTitle(), 96)))
                        .append("</collision>\n");
                int lineBytes = utf8Length(line.toString());
                if (usedBytes + lineBytes > TaskSurfaceOverlapEngine.DISPATCH_COLLISION_BUDGET_BYTES) {
                    break;
                }
                sb.append(line);
                usedBytes += lineBytes;
            }
        }
        sb.append("</collisions>\n");
        return sb.toString();
    }

    private static String resolvePathConfidence(String path, String pairConfidence) {
        if (path != null && DeclaredWriteSurfaceExtractor.isHotspotManifestPath(path)) {
            return SurfaceOverlapAdvisory.CONFIDENCE_LOW;
        }
        if (path != null && path.endsWith("/")
                && !SurfaceOverlapAdvisory.CONFIDENCE_LOW.equalsIgnoreCase(pairConfidence)) {
            return SurfaceOverlapAdvisory.CONFIDENCE_MEDIUM;
        }
        return nonBlankOr(pairConfidence, SurfaceOverlapAdvisory.CONFIDENCE_HIGH);
    }

    static String renderResidentWakeDigest(HarnessState state,
                                           List<TaskRecord> activeTasks,
                                           SurfaceOverlapReport report) {
        java.util.Map<String, String> nodeByTaskId = new java.util.LinkedHashMap<String, String>();
        int shown = Math.min(activeTasks.size(), TaskSurfaceOverlapEngine.MAX_WAKE_IN_FLIGHT_TASKS);
        for (int i = 0; i < shown; i++) {
            TaskRecord t = activeTasks.get(i);
            if (t != null && t.getTaskId() != null) {
                String node = TaskSurfaceOverlapEngine.resolveTaskNodeFromState(state, t);
                if (node != null) {
                    nodeByTaskId.put(t.getTaskId(), node);
                }
            }
        }
        return renderResidentWakeDigest(nodeByTaskId, activeTasks, report);
    }

    static String renderResidentWakeDigest(java.util.Map<String, String> nodeByTaskId,
                                           List<TaskRecord> activeTasks,
                                           SurfaceOverlapReport report) {
        if (activeTasks.isEmpty() && (report.getOverlaps() == null || report.getOverlaps().isEmpty())) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("## Active Fleet Snapshot\n");
        int shown = Math.min(activeTasks.size(), TaskSurfaceOverlapEngine.MAX_WAKE_IN_FLIGHT_TASKS);
        for (int i = 0; i < shown; i++) {
            TaskRecord t = activeTasks.get(i);
            String node = nodeByTaskId == null ? null : nodeByTaskId.get(t.getTaskId());
            String line = "- " + t.getTaskId() + " [" + (t.getStatus() == null ? "ACTIVE" : t.getStatus().name())
                    + (node != null ? " @ " + node : "") + "]"
                    + (t.getWorkId() != null ? " (work=" + t.getWorkId() + ")" : "")
                    + " " + clip(t.getTitle(), 72) + "\n";
            if (utf8Length(sb.toString()) + utf8Length(line)
                    > TaskSurfaceOverlapEngine.WAKE_DIGEST_BUDGET_BYTES - 120) {
                break;
            }
            sb.append(line);
        }
        if (report.getOverlaps() != null && !report.getOverlaps().isEmpty()) {
            String header = "\n## Active Surface Overlaps\n";
            if (utf8Length(sb.toString()) + utf8Length(header)
                    <= TaskSurfaceOverlapEngine.WAKE_DIGEST_BUDGET_BYTES) {
                sb.append(header);
                for (SurfaceOverlapAdvisory ov : report.getOverlaps()) {
                    String pathsStr = ov.getPaths() == null ? "" : joinPaths(ov.getPaths(), 3);
                    String line = "- " + ov.getTaskId()
                            + (ov.getNodeId() != null ? "@" + ov.getNodeId() : "")
                            + " <-> " + ov.getTargetTaskId()
                            + (ov.getTargetNodeId() != null ? "@" + ov.getTargetNodeId() : "")
                            + " [" + ov.getConfidence() + ": " + pathsStr + "]\n";
                    if (utf8Length(sb.toString()) + utf8Length(line)
                            > TaskSurfaceOverlapEngine.WAKE_DIGEST_BUDGET_BYTES) {
                        break;
                    }
                    sb.append(line);
                }
            }
        }
        if (report.isTruncated()) {
            String note = "(overlap scan truncated at cap=" + report.getCap() + ")\n";
            if (utf8Length(sb.toString()) + utf8Length(note)
                    <= TaskSurfaceOverlapEngine.WAKE_DIGEST_BUDGET_BYTES) {
                sb.append(note);
            }
        }
        return sb.toString();
    }

    private static String joinPaths(List<String> paths, int max) {
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(paths.size(), max);
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(", ");
            sb.append(paths.get(i));
        }
        if (paths.size() > max) {
            sb.append(" +").append(paths.size() - max);
        }
        return sb.toString();
    }

    private static String nonBlankOr(String v, String fallback) {
        return (v == null || v.trim().isEmpty()) ? fallback : v.trim();
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    private static String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static int utf8Length(String s) {
        return s == null ? 0 : s.getBytes(StandardCharsets.UTF_8).length;
    }
}
