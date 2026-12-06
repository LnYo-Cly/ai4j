package io.github.lnyocly.ai4j.cli.rpc;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure, single-source-of-truth math for context window breakdown accounting.
 *
 * <p>Guarantees two invariants across backend snapshots and Studio UI:
 * <ol>
 *   <li>Core {@code systemPromptTokens} excludes sections already itemized into
 *       {@code skillsTokens} ({@code <available_skills>}) or {@code memoryFilesTokens}
 *       ({@code <agents_md>}, {@code <claude_md>}, {@code <ai4j_agents_md>},
 *       {@code <project_system_md>}) so nothing is double-counted.</li>
 *   <li>{@code contextTokens == messages + systemTools + mcpTools + skills + systemPrompt + memoryFiles}
 *       and {@code freeSpaceTokens == max(0, compactTrigger - contextTokens)}, with
 *       {@code autoCompactBufferTokens == 0} whenever auto-compact is disabled.</li>
 * </ol>
 */
final class PromptContextBreakdownMath {

    private static final String[] EMBEDDED_SECTION_TAGS = new String[]{
            "available_skills",
            "agents_md",
            "claude_md",
            "ai4j_agents_md",
            "project_system_md"
    };

    private PromptContextBreakdownMath() {
    }

    /**
     * Strips XML-wrapped skill catalog and project instruction/memory blocks embedded
     * inside {@code systemPrompt} so core system prompt measurement does not double-count
     * buckets already reported separately under {@code skillsTokens} and {@code memoryFilesTokens}.
     */
    static String stripEmbeddedBreakdownSections(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String current = raw;
        for (String tag : EMBEDDED_SECTION_TAGS) {
            current = stripXmlTagBlock(current, tag);
        }
        return current.trim();
    }

    private static String stripXmlTagBlock(String text, String tag) {
        String openPrefix = "<" + tag;
        String close = "</" + tag + ">";
        int start = findOpeningTag(text, openPrefix, 0);
        if (start < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        while (start >= 0) {
            out.append(text, cursor, start);
            int openEnd = text.indexOf('>', start + openPrefix.length());
            if (openEnd < 0) {
                cursor = text.length();
                break;
            }
            int end = text.indexOf(close, openEnd + 1);
            if (end < 0) {
                cursor = text.length();
                break;
            }
            cursor = end + close.length();
            start = findOpeningTag(text, openPrefix, cursor);
        }
        if (cursor < text.length()) {
            out.append(text, cursor, text.length());
        }
        return out.toString();
    }

    private static int findOpeningTag(String text, String openPrefix, int fromIndex) {
        int idx = text.indexOf(openPrefix, fromIndex);
        while (idx >= 0) {
            int after = idx + openPrefix.length();
            if (after < text.length()) {
                char c = text.charAt(after);
                if (c == '>' || Character.isWhitespace(c)) {
                    return idx;
                }
            }
            idx = text.indexOf(openPrefix, after);
        }
        return -1;
    }

    static final class Result {
        final int effectiveContextLimit;
        final int systemPromptTokens;
        final int systemToolsTokens;
        final int mcpToolsTokens;
        final int toolDefTokens;
        final int mcpDeferredTokens;
        final int mcpToolCount;
        final List<Map<String, Object>> mcpServers;
        final int skillsTokens;
        final int memoryFilesTokens;
        final List<Map<String, Object>> memoryFiles;
        final int messagesTokens;
        final int effectiveContextTokens;
        final boolean autoCompactEnabled;
        final int autoCompactThresholdPercent;
        final int autoCompactBufferTokens;
        final int freeSpaceTokens;
        final int untilAutoCompactTokens;

        Result(int effectiveContextLimit,
               int systemPromptTokens,
               int systemToolsTokens,
               int mcpToolsTokens,
               int toolDefTokens,
               int mcpDeferredTokens,
               int mcpToolCount,
               List<Map<String, Object>> mcpServers,
               int skillsTokens,
               int memoryFilesTokens,
               List<Map<String, Object>> memoryFiles,
               int messagesTokens,
               int effectiveContextTokens,
               boolean autoCompactEnabled,
               int autoCompactThresholdPercent,
               int autoCompactBufferTokens,
               int freeSpaceTokens,
               int untilAutoCompactTokens) {
            this.effectiveContextLimit = effectiveContextLimit;
            this.systemPromptTokens = systemPromptTokens;
            this.systemToolsTokens = systemToolsTokens;
            this.mcpToolsTokens = mcpToolsTokens;
            this.toolDefTokens = toolDefTokens;
            this.mcpDeferredTokens = mcpDeferredTokens;
            this.mcpToolCount = mcpToolCount;
            this.mcpServers = mcpServers;
            this.skillsTokens = skillsTokens;
            this.memoryFilesTokens = memoryFilesTokens;
            this.memoryFiles = memoryFiles;
            this.messagesTokens = messagesTokens;
            this.effectiveContextTokens = effectiveContextTokens;
            this.autoCompactEnabled = autoCompactEnabled;
            this.autoCompactThresholdPercent = autoCompactThresholdPercent;
            this.autoCompactBufferTokens = autoCompactBufferTokens;
            this.freeSpaceTokens = freeSpaceTokens;
            this.untilAutoCompactTokens = untilAutoCompactTokens;
        }

        Map<String, Object> toBreakdownMap() {
            Map<String, Object> contextBreakdown = new LinkedHashMap<String, Object>();
            contextBreakdown.put("systemPromptTokens", Integer.valueOf(systemPromptTokens));
            contextBreakdown.put("systemToolsTokens", Integer.valueOf(systemToolsTokens));
            contextBreakdown.put("mcpToolsTokens", Integer.valueOf(mcpToolsTokens));
            contextBreakdown.put("mcpDeferredTokens", Integer.valueOf(mcpDeferredTokens));
            contextBreakdown.put("mcpToolCount", Integer.valueOf(mcpToolCount));
            contextBreakdown.put("mcpServers", mcpServers);
            contextBreakdown.put("skillsTokens", Integer.valueOf(skillsTokens));
            contextBreakdown.put("memoryFilesTokens", Integer.valueOf(memoryFilesTokens));
            contextBreakdown.put("memoryFiles", memoryFiles);
            contextBreakdown.put("messagesTokens", Integer.valueOf(messagesTokens));
            contextBreakdown.put("autoCompactEnabled", Boolean.valueOf(autoCompactEnabled));
            contextBreakdown.put("autoCompactThresholdPercent", Integer.valueOf(autoCompactThresholdPercent));
            contextBreakdown.put("autoCompactBufferTokens", Integer.valueOf(autoCompactBufferTokens));
            contextBreakdown.put("freeSpaceTokens", Integer.valueOf(freeSpaceTokens));
            contextBreakdown.put("untilAutoCompactTokens", Integer.valueOf(untilAutoCompactTokens));
            return contextBreakdown;
        }
    }

    static Result compute(int rawContextTokens,
                          int contextLimit,
                          int measuredSystemPromptTokens,
                          int measuredToolDefTokens,
                          int loadedSkillsTokens,
                          TrajectoryLedger.ContextBreakdownInput breakdownInput) {
        int effectiveContextLimit = Math.max(1024, contextLimit);
        int sysTokens = measuredSystemPromptTokens >= 0
                ? measuredSystemPromptTokens
                : (breakdownInput != null ? Math.max(0, breakdownInput.fallbackSystemPromptTokens) : 0);
        int mcpToolsTokens = breakdownInput != null ? Math.max(0, breakdownInput.mcpToolsTokens) : 0;
        int systemToolsTokens;
        if (measuredToolDefTokens >= 0) {
            systemToolsTokens = Math.max(0, measuredToolDefTokens - mcpToolsTokens);
        } else if (breakdownInput != null) {
            systemToolsTokens = Math.max(0, breakdownInput.fallbackSystemToolsTokens);
        } else {
            systemToolsTokens = 0;
        }
        int toolDefToks = systemToolsTokens + mcpToolsTokens;
        int mcpDeferredTokens = breakdownInput != null ? Math.max(0, breakdownInput.mcpDeferredTokens) : 0;
        int mcpToolCount = breakdownInput != null ? Math.max(0, breakdownInput.mcpToolCount) : 0;
        List<Map<String, Object>> mcpServers = (breakdownInput != null && breakdownInput.mcpServers != null)
                ? breakdownInput.mcpServers
                : Collections.<Map<String, Object>>emptyList();
        int safeLoadedSkills = Math.max(0, loadedSkillsTokens);
        int skillsTokens = (breakdownInput != null ? Math.max(0, breakdownInput.skillsTokens) : 0) + safeLoadedSkills;
        int memoryFilesTokens = breakdownInput != null ? Math.max(0, breakdownInput.memoryFilesTokens) : 0;
        List<Map<String, Object>> memoryFiles = (breakdownInput != null && breakdownInput.memoryFiles != null)
                ? breakdownInput.memoryFiles
                : Collections.<Map<String, Object>>emptyList();

        int fixedSum = sysTokens + systemToolsTokens + mcpToolsTokens + skillsTokens + memoryFilesTokens;
        int baseContext = Math.max(0, rawContextTokens);
        int messagesTokens;
        int effectiveContextTokens;
        if (breakdownInput != null && breakdownInput.messagesTokens >= 0) {
            int rawMessages = breakdownInput.messagesTokens;
            messagesTokens = Math.max(0, rawMessages - Math.min(rawMessages, safeLoadedSkills));
            effectiveContextTokens = Math.max(baseContext, fixedSum + messagesTokens);
        } else {
            messagesTokens = Math.max(0, baseContext - fixedSum);
            effectiveContextTokens = Math.max(baseContext, fixedSum + messagesTokens);
        }

        boolean autoCompactEnabled = breakdownInput == null || breakdownInput.autoCompactEnabled;
        int autoCompactThresholdPercent = breakdownInput == null
                ? 85
                : Math.max(50, Math.min(95, breakdownInput.autoCompactThresholdPercent));
        long compactTriggerTokens = autoCompactEnabled
                ? Math.round(effectiveContextLimit * autoCompactThresholdPercent / 100.0)
                : effectiveContextLimit;
        int autoCompactBufferTokens = autoCompactEnabled
                ? (int) Math.max(0L, effectiveContextLimit - compactTriggerTokens)
                : 0;
        int freeSpaceTokens = (int) Math.max(0L, compactTriggerTokens - effectiveContextTokens);
        int untilAutoCompactTokens = freeSpaceTokens;

        return new Result(
                effectiveContextLimit,
                sysTokens,
                systemToolsTokens,
                mcpToolsTokens,
                toolDefToks,
                mcpDeferredTokens,
                mcpToolCount,
                mcpServers,
                skillsTokens,
                memoryFilesTokens,
                memoryFiles,
                messagesTokens,
                effectiveContextTokens,
                autoCompactEnabled,
                autoCompactThresholdPercent,
                autoCompactBufferTokens,
                freeSpaceTokens,
                untilAutoCompactTokens
        );
    }
}
