package io.github.lnyocly.ai4j.coding;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CodingSessionCheckpointFormatter {

    private static final Pattern ANALYSIS_BLOCK_PATTERN = Pattern.compile(
            "(?is)<analysis\\b[^>]*>.*?</analysis>"
    );
    private static final Pattern UNCLOSED_ANALYSIS_BEFORE_SUMMARY_PATTERN = Pattern.compile(
            "(?is)<analysis\\b[^>]*>.*?(?=<summary\\b[^>]*>)"
    );
    private static final Pattern UNCLOSED_ANALYSIS_TO_END_PATTERN = Pattern.compile(
            "(?is)<analysis\\b[^>]*>.*$"
    );
    private static final Pattern SUMMARY_BLOCK_PATTERN = Pattern.compile(
            "(?is)<summary\\b[^>]*>(.*?)</summary>"
    );
    private static final Pattern UNCLOSED_SUMMARY_PATTERN = Pattern.compile(
            "(?is)<summary\\b[^>]*>(.*)$"
    );
    private static final Pattern HAS_SUMMARY_TAG_PATTERN = Pattern.compile(
            "(?i)<summary\\b[^>]*>"
    );

    private CodingSessionCheckpointFormatter() {
    }

    public static String stripAnalysisAndExtractSummary(String rawOutput) {
        if (isBlank(rawOutput)) {
            return "";
        }
        String normalized = rawOutput.replace("\r\n", "\n").replace("\r", "\n");
        String withoutAnalysis = ANALYSIS_BLOCK_PATTERN.matcher(normalized).replaceAll("");
        withoutAnalysis = UNCLOSED_ANALYSIS_BEFORE_SUMMARY_PATTERN.matcher(withoutAnalysis).replaceAll("");
        withoutAnalysis = UNCLOSED_ANALYSIS_TO_END_PATTERN.matcher(withoutAnalysis).replaceAll("");

        Matcher closedSummary = SUMMARY_BLOCK_PATTERN.matcher(withoutAnalysis);
        if (closedSummary.find()) {
            return safeNonNull(closedSummary.group(1)).trim();
        }
        Matcher unclosedSummary = UNCLOSED_SUMMARY_PATTERN.matcher(withoutAnalysis);
        if (unclosedSummary.find()) {
            return safeNonNull(unclosedSummary.group(1)).trim();
        }
        return withoutAnalysis.trim();
    }

    public static CodingSessionCheckpoint parse(String summary) {
        CodingSessionCheckpoint checkpoint = CodingSessionCheckpoint.builder().build();
        if (isBlank(summary)) {
            return checkpoint;
        }
        boolean hadSummaryTag = HAS_SUMMARY_TAG_PATTERN.matcher(summary).find();
        String cleaned = stripAnalysisAndExtractSummary(summary);
        if (isBlank(cleaned)) {
            return checkpoint;
        }

        if (looksLikeDirectJsonObject(cleaned)) {
            CodingSessionCheckpoint structured = parseStructured(cleaned);
            if (structured != null) {
                return structured;
            }
        }

        CodingSessionCheckpoint nineSection = parseNineSectionMarkdown(cleaned, hadSummaryTag);
        if (nineSection != null) {
            return nineSection;
        }

        CodingSessionCheckpoint structured = parseStructured(cleaned);
        if (structured != null) {
            return structured;
        }

        CodingSessionCheckpoint legacySixSection = parseLegacySixSectionMarkdown(cleaned);
        if (hasParsedLegacyContent(legacySixSection)) {
            return legacySixSection;
        }

        if (hadSummaryTag) {
            checkpoint.setGoal(extractFirstMeaningfulLine(cleaned, 240));
            checkpoint.setMarkdownSummary(cleaned.trim());
            return checkpoint;
        }

        return legacySixSection;
    }

    public static String renderStructuredJson(CodingSessionCheckpoint checkpoint) {
        return CodingJson.toJson(toStructuredObject(checkpoint));
    }

    public static CodingSessionCheckpoint create(String summary,
                                                 List<StoredProcessSnapshot> processSnapshots,
                                                 int sourceItemCount,
                                                 boolean splitTurn) {
        CodingSessionCheckpoint checkpoint = parse(summary);
        checkpoint.setProcessSnapshots(copyProcesses(processSnapshots));
        checkpoint.setSourceItemCount(sourceItemCount);
        checkpoint.setSplitTurn(splitTurn);
        checkpoint.setGeneratedAtEpochMs(System.currentTimeMillis());
        if (isBlank(checkpoint.getGoal())) {
            checkpoint.setGoal("Continue the current coding session.");
        }
        return checkpoint;
    }

    public static String render(CodingSessionCheckpoint checkpoint) {
        if (checkpoint == null) {
            return "";
        }
        if (!isBlank(checkpoint.getMarkdownSummary())) {
            StringBuilder builder = new StringBuilder(checkpoint.getMarkdownSummary().trim());
            if (checkpoint.getProcessSnapshots() != null
                    && !checkpoint.getProcessSnapshots().isEmpty()
                    && !checkpoint.getMarkdownSummary().contains("## Process Snapshots")) {
                builder.append("\n\n## Process Snapshots\n");
                for (StoredProcessSnapshot snapshot : checkpoint.getProcessSnapshots()) {
                    builder.append("- ").append(renderProcessSnapshot(snapshot)).append('\n');
                }
            }
            return builder.toString().trim();
        }

        StringBuilder builder = new StringBuilder();
        builder.append("## Goal\n");
        builder.append(defaultText(checkpoint.getGoal(), "Continue the current coding session.")).append('\n');
        builder.append("## Constraints & Preferences\n");
        appendBulletSection(builder, checkpoint.getConstraints(), "(none)");
        builder.append("## Progress\n");
        builder.append("### Done\n");
        appendProgressSection(builder, checkpoint.getDoneItems(), "x");
        builder.append("### In Progress\n");
        appendProgressSection(builder, checkpoint.getInProgressItems(), " ");
        builder.append("### Blocked\n");
        appendBulletSection(builder, checkpoint.getBlockedItems(), "(none)");
        builder.append("## Key Decisions\n");
        appendBulletSection(builder, checkpoint.getKeyDecisions(), "(none)");
        builder.append("## Next Steps\n");
        appendNumberSection(builder, checkpoint.getNextSteps(), "Resume from the latest workspace state.");
        builder.append("## Critical Context\n");
        appendBulletSection(builder, checkpoint.getCriticalContext(), "(none)");
        if (checkpoint.getProcessSnapshots() != null && !checkpoint.getProcessSnapshots().isEmpty()) {
            builder.append("## Process Snapshots\n");
            for (StoredProcessSnapshot snapshot : checkpoint.getProcessSnapshots()) {
                builder.append("- ").append(renderProcessSnapshot(snapshot)).append('\n');
            }
        }
        return builder.toString().trim();
    }

    private static CodingSessionCheckpoint parseNineSectionMarkdown(String cleaned, boolean hadSummaryTag) {
        String[] lines = cleaned.replace("\r", "").split("\n");
        NineSection currentSection = null;
        Set<NineSection> matchedSections = EnumSet.noneOf(NineSection.class);
        CodingSessionCheckpoint checkpoint = CodingSessionCheckpoint.builder().build();
        StringBuilder goalBuilder = new StringBuilder();
        boolean inCodeFence = false;

        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.startsWith("```")) {
                inCodeFence = !inCodeFence;
                continue;
            }
            if (line.isEmpty()) {
                continue;
            }
            if (!inCodeFence) {
                NineSectionMatch match = matchNineSectionHeading(line);
                if (match != null) {
                    currentSection = match.section;
                    if (currentSection != NineSection.PROCESS_SNAPSHOTS) {
                        matchedSections.add(currentSection);
                    }
                    if (!isBlank(match.inlineContent)) {
                        appendNineSectionContent(checkpoint, goalBuilder, currentSection, match.inlineContent, false);
                    }
                    continue;
                }
            }
            if (currentSection == null || inCodeFence) {
                continue;
            }
            boolean isBullet = line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ");
            appendNineSectionContent(checkpoint, goalBuilder, currentSection, line, isBullet);
        }

        if (matchedSections.size() < 2 && !(hadSummaryTag && matchedSections.size() >= 1)) {
            return null;
        }

        if (goalBuilder.length() > 0) {
            checkpoint.setGoal(goalBuilder.toString().trim());
        } else if (!checkpoint.getConstraints().isEmpty()) {
            checkpoint.setGoal(checkpoint.getConstraints().get(0));
        } else {
            checkpoint.setGoal(extractFirstMeaningfulLine(cleaned, 240));
        }
        checkpoint.setMarkdownSummary(cleaned.trim());
        return checkpoint;
    }

    private static void appendNineSectionContent(CodingSessionCheckpoint checkpoint,
                                                 StringBuilder goalBuilder,
                                                 NineSection section,
                                                 String rawLine,
                                                 boolean isBullet) {
        String stripped = stripCheckboxPrefix(stripNumberPrefix(stripListPrefix(rawLine)));
        if (isBlank(stripped) || "(none)".equalsIgnoreCase(stripped) || "none".equalsIgnoreCase(stripped)
                || "n/a".equalsIgnoreCase(stripped)) {
            return;
        }
        switch (section) {
            case PRIMARY_REQUEST:
                if (isBullet) {
                    addUnique(checkpoint.getConstraints(), stripped);
                    if (goalBuilder.length() == 0) {
                        goalBuilder.append(stripped);
                    }
                } else {
                    if (goalBuilder.length() > 0) {
                        goalBuilder.append(' ');
                    }
                    goalBuilder.append(stripped);
                }
                break;
            case KEY_TECHNICAL_CONCEPTS:
                addUnique(checkpoint.getKeyDecisions(), stripped);
                addUnique(checkpoint.getConstraints(), stripped);
                break;
            case FILES_AND_CODE:
                addUnique(checkpoint.getCriticalContext(), stripped);
                break;
            case ERRORS_AND_FIXES:
                addUnique(checkpoint.getDoneItems(), stripped);
                addUnique(checkpoint.getKeyDecisions(), stripped);
                break;
            case PROBLEM_SOLVING:
                addUnique(checkpoint.getDoneItems(), stripped);
                break;
            case ALL_USER_MESSAGES:
                addUnique(checkpoint.getConstraints(), stripped);
                addUnique(checkpoint.getCriticalContext(), stripped);
                break;
            case PENDING_TASKS:
                addUnique(checkpoint.getInProgressItems(), stripped);
                addUnique(checkpoint.getNextSteps(), stripped);
                break;
            case CURRENT_WORK:
                addUnique(checkpoint.getInProgressItems(), stripped);
                break;
            case OPTIONAL_NEXT_STEP:
                addUnique(checkpoint.getNextSteps(), stripped);
                break;
            case PROCESS_SNAPSHOTS:
            default:
                break;
        }
    }

    private static NineSectionMatch matchNineSectionHeading(String trimmedLine) {
        if (isBlank(trimmedLine)) {
            return null;
        }
        String candidate = trimmedLine;
        boolean looksLikeHeading = candidate.startsWith("#")
                || candidate.startsWith("**")
                || isNumberedHeading(candidate);
        if (!looksLikeHeading) {
            return null;
        }

        while (candidate.startsWith("#")) {
            candidate = candidate.substring(1).trim();
        }
        if (candidate.startsWith("**")) {
            candidate = candidate.substring(2).trim();
        }
        candidate = stripLeadingSectionNumber(candidate);
        if (candidate.startsWith("**")) {
            candidate = candidate.substring(2).trim();
        }

        String inlineContent = null;
        int boldEnd = candidate.indexOf("**");
        if (boldEnd >= 0) {
            String afterBold = candidate.substring(boldEnd + 2).trim();
            candidate = candidate.substring(0, boldEnd).trim();
            if (afterBold.startsWith(":")) {
                afterBold = afterBold.substring(1).trim();
            }
            if (!afterBold.isEmpty()) {
                inlineContent = afterBold;
            }
        }
        int colonIdx = candidate.indexOf(':');
        if (colonIdx > 0) {
            String afterColon = candidate.substring(colonIdx + 1).trim();
            candidate = candidate.substring(0, colonIdx).trim();
            if (!afterColon.isEmpty()) {
                inlineContent = isBlank(inlineContent) ? afterColon : (afterColon + " " + inlineContent);
            }
        }
        while (candidate.endsWith("*")) {
            candidate = candidate.substring(0, candidate.length() - 1).trim();
        }

        String normalized = candidate.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        NineSection matched = resolveNineSection(normalized);
        if (matched == null) {
            return null;
        }
        return new NineSectionMatch(matched, inlineContent);
    }

    private static boolean isNumberedHeading(String line) {
        if (line == null || line.length() < 3) {
            return false;
        }
        char first = line.charAt(0);
        if (first < '1' || first > '9') {
            return false;
        }
        char second = line.charAt(1);
        return (second == '.' || second == ')') && (line.length() > 2 && Character.isWhitespace(line.charAt(2)));
    }

    private static String stripLeadingSectionNumber(String text) {
        if (isBlank(text)) {
            return "";
        }
        int idx = 0;
        while (idx < text.length() && Character.isDigit(text.charAt(idx))) {
            idx++;
        }
        if (idx > 0 && idx < text.length() && (text.charAt(idx) == '.' || text.charAt(idx) == ')')) {
            return text.substring(idx + 1).trim();
        }
        return text.trim();
    }

    private static NineSection resolveNineSection(String normalized) {
        if ("primary request and intent".equals(normalized) || normalized.startsWith("primary request")) {
            return NineSection.PRIMARY_REQUEST;
        }
        if ("key technical concepts".equals(normalized) || normalized.startsWith("key technical concept")) {
            return NineSection.KEY_TECHNICAL_CONCEPTS;
        }
        if ("files and code sections".equals(normalized) || normalized.startsWith("files and code")) {
            return NineSection.FILES_AND_CODE;
        }
        if ("errors and fixes".equals(normalized) || normalized.startsWith("errors and fix")) {
            return NineSection.ERRORS_AND_FIXES;
        }
        if ("problem solving".equals(normalized)) {
            return NineSection.PROBLEM_SOLVING;
        }
        if ("all user messages".equals(normalized) || normalized.startsWith("all user message")) {
            return NineSection.ALL_USER_MESSAGES;
        }
        if ("pending tasks".equals(normalized) || "pending task".equals(normalized)) {
            return NineSection.PENDING_TASKS;
        }
        if ("current work".equals(normalized)) {
            return NineSection.CURRENT_WORK;
        }
        if ("optional next step".equals(normalized) || "optional next steps".equals(normalized)) {
            return NineSection.OPTIONAL_NEXT_STEP;
        }
        if ("process snapshots".equals(normalized)) {
            return NineSection.PROCESS_SNAPSHOTS;
        }
        return null;
    }

    private static CodingSessionCheckpoint parseLegacySixSectionMarkdown(String summary) {
        CodingSessionCheckpoint checkpoint = CodingSessionCheckpoint.builder().build();
        String[] lines = summary.replace("\r", "").split("\n");
        Section section = null;
        ProgressSection progressSection = null;
        StringBuilder goal = new StringBuilder();

        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if ("## Goal".equals(line)) {
                section = Section.GOAL;
                progressSection = null;
                continue;
            }
            if ("## Constraints & Preferences".equals(line)) {
                section = Section.CONSTRAINTS;
                progressSection = null;
                continue;
            }
            if ("## Progress".equals(line)) {
                section = Section.PROGRESS;
                progressSection = null;
                continue;
            }
            if ("### Done".equals(line)) {
                section = Section.PROGRESS;
                progressSection = ProgressSection.DONE;
                continue;
            }
            if ("### In Progress".equals(line)) {
                section = Section.PROGRESS;
                progressSection = ProgressSection.IN_PROGRESS;
                continue;
            }
            if ("### Blocked".equals(line)) {
                section = Section.PROGRESS;
                progressSection = ProgressSection.BLOCKED;
                continue;
            }
            if ("## Key Decisions".equals(line)) {
                section = Section.KEY_DECISIONS;
                progressSection = null;
                continue;
            }
            if ("## Next Steps".equals(line)) {
                section = Section.NEXT_STEPS;
                progressSection = null;
                continue;
            }
            if ("## Critical Context".equals(line)) {
                section = Section.CRITICAL_CONTEXT;
                progressSection = null;
                continue;
            }
            if ("## Process Snapshots".equals(line)) {
                section = Section.PROCESS_SNAPSHOTS;
                progressSection = null;
                continue;
            }
            if (section == null) {
                continue;
            }

            switch (section) {
                case GOAL:
                    if (goal.length() > 0) {
                        goal.append('\n');
                    }
                    goal.append(stripListPrefix(line));
                    break;
                case CONSTRAINTS:
                    addIfPresent(checkpoint.getConstraints(), stripListPrefix(line));
                    break;
                case PROGRESS:
                    addProgressLine(checkpoint, progressSection, line);
                    break;
                case KEY_DECISIONS:
                    addIfPresent(checkpoint.getKeyDecisions(), stripListPrefix(line));
                    break;
                case NEXT_STEPS:
                    addIfPresent(checkpoint.getNextSteps(), stripNumberPrefix(stripListPrefix(line)));
                    break;
                case CRITICAL_CONTEXT:
                    addIfPresent(checkpoint.getCriticalContext(), stripListPrefix(line));
                    break;
                case PROCESS_SNAPSHOTS:
                    break;
                default:
                    break;
            }
        }

        if (goal.length() > 0) {
            checkpoint.setGoal(goal.toString().trim());
        }
        return checkpoint;
    }

    private static boolean hasParsedLegacyContent(CodingSessionCheckpoint checkpoint) {
        if (checkpoint == null) {
            return false;
        }
        return !isBlank(checkpoint.getGoal())
                || !checkpoint.getConstraints().isEmpty()
                || !checkpoint.getDoneItems().isEmpty()
                || !checkpoint.getInProgressItems().isEmpty()
                || !checkpoint.getBlockedItems().isEmpty()
                || !checkpoint.getKeyDecisions().isEmpty()
                || !checkpoint.getNextSteps().isEmpty()
                || !checkpoint.getCriticalContext().isEmpty();
    }

    private static boolean looksLikeDirectJsonObject(String text) {
        if (isBlank(text)) {
            return false;
        }
        String trimmed = stripCodeFence(text.trim());
        return trimmed.startsWith("{") && trimmed.endsWith("}");
    }

    private static CodingSessionCheckpoint parseStructured(String summary) {
        String json = extractJsonObject(summary);
        if (isBlank(json)) {
            return null;
        }
        try {
            ObjectNode object = CodingJson.parseObject(json);
            if (object == null || object.isEmpty()) {
                return null;
            }
            return fromStructuredObject(object);
        } catch (RuntimeException ignore) {
            return null;
        }
    }

    private static CodingSessionCheckpoint fromStructuredObject(ObjectNode object) {
        if (object == null) {
            return null;
        }
        ObjectNode progress = CodingJson.getObject(object, "progress");
        CodingSessionCheckpoint checkpoint = CodingSessionCheckpoint.builder()
                .goal(safeTrim(CodingJson.getString(object, "goal")))
                .constraints(readStringList(CodingJson.getArray(object, "constraints")))
                .doneItems(readStringList(progress == null ? CodingJson.getArray(object, "doneItems") : CodingJson.getArray(progress, "done")))
                .inProgressItems(readStringList(progress == null ? CodingJson.getArray(object, "inProgressItems") : CodingJson.getArray(progress, "inProgress")))
                .blockedItems(readStringList(progress == null ? CodingJson.getArray(object, "blockedItems") : CodingJson.getArray(progress, "blocked")))
                .keyDecisions(readStringList(CodingJson.getArray(object, "keyDecisions")))
                .nextSteps(readStringList(CodingJson.getArray(object, "nextSteps")))
                .criticalContext(readStringList(CodingJson.getArray(object, "criticalContext")))
                .markdownSummary(safeTrim(CodingJson.getString(object, "markdownSummary")))
                .build();
        if (checkpoint.getGoal() == null
                && checkpoint.getConstraints().isEmpty()
                && checkpoint.getDoneItems().isEmpty()
                && checkpoint.getInProgressItems().isEmpty()
                && checkpoint.getBlockedItems().isEmpty()
                && checkpoint.getKeyDecisions().isEmpty()
                && checkpoint.getNextSteps().isEmpty()
                && checkpoint.getCriticalContext().isEmpty()
                && checkpoint.getMarkdownSummary() == null) {
            return null;
        }
        return checkpoint;
    }

    private static ObjectNode toStructuredObject(CodingSessionCheckpoint checkpoint) {
        ObjectNode object = CodingJson.newObject();
        CodingSessionCheckpoint effective = checkpoint == null ? CodingSessionCheckpoint.builder().build() : checkpoint;
        object.put("goal", defaultText(effective.getGoal(), "Continue the current coding session."));
        object.set("constraints", CodingJson.valueToTree(normalize(effective.getConstraints())));
        ObjectNode progress = CodingJson.newObject();
        progress.set("done", CodingJson.valueToTree(normalize(effective.getDoneItems())));
        progress.set("inProgress", CodingJson.valueToTree(normalize(effective.getInProgressItems())));
        progress.set("blocked", CodingJson.valueToTree(normalize(effective.getBlockedItems())));
        object.set("progress", progress);
        object.set("keyDecisions", CodingJson.valueToTree(normalize(effective.getKeyDecisions())));
        object.set("nextSteps", CodingJson.valueToTree(normalize(effective.getNextSteps())));
        object.set("criticalContext", CodingJson.valueToTree(normalize(effective.getCriticalContext())));
        return object;
    }

    private static void addProgressLine(CodingSessionCheckpoint checkpoint, ProgressSection progressSection, String line) {
        String normalized = stripCheckboxPrefix(stripListPrefix(line));
        if (isBlank(normalized)) {
            return;
        }
        if (progressSection == ProgressSection.DONE) {
            checkpoint.getDoneItems().add(normalized);
            return;
        }
        if (progressSection == ProgressSection.IN_PROGRESS) {
            checkpoint.getInProgressItems().add(normalized);
            return;
        }
        if (progressSection == ProgressSection.BLOCKED) {
            checkpoint.getBlockedItems().add(normalized);
        }
    }

    private static void appendBulletSection(StringBuilder builder, List<String> values, String emptyValue) {
        List<String> normalized = normalize(values);
        if (normalized.isEmpty()) {
            builder.append("- ").append(emptyValue).append('\n');
            return;
        }
        for (String value : normalized) {
            builder.append("- ").append(value).append('\n');
        }
    }

    private static void appendProgressSection(StringBuilder builder, List<String> values, String marker) {
        List<String> normalized = normalize(values);
        if (normalized.isEmpty()) {
            builder.append("- [").append(marker).append("] ").append("(none)").append('\n');
            return;
        }
        for (String value : normalized) {
            builder.append("- [").append(marker).append("] ").append(value).append('\n');
        }
    }

    private static void appendNumberSection(StringBuilder builder, List<String> values, String emptyValue) {
        List<String> normalized = normalize(values);
        if (normalized.isEmpty()) {
            builder.append("1. ").append(emptyValue).append('\n');
            return;
        }
        for (int i = 0; i < normalized.size(); i++) {
            builder.append(i + 1).append(". ").append(normalized.get(i)).append('\n');
        }
    }

    private static String renderProcessSnapshot(StoredProcessSnapshot snapshot) {
        if (snapshot == null) {
            return "(unknown)";
        }
        StringBuilder builder = new StringBuilder();
        builder.append(defaultText(snapshot.getProcessId(), "(unknown)")).append(" | ");
        builder.append(snapshot.isControlAvailable() ? "live" : "metadata-only").append(" | ");
        builder.append("status=").append(snapshot.getStatus()).append(" | ");
        builder.append("cwd=").append(defaultText(snapshot.getWorkingDirectory(), "(unknown)")).append(" | ");
        builder.append("command=").append(defaultText(snapshot.getCommand(), "(none)"));
        if (snapshot.getLastLogOffset() > 0) {
            builder.append(" | lastLogOffset=").append(snapshot.getLastLogOffset());
        }
        if (!isBlank(snapshot.getLastLogPreview())) {
            builder.append(" | preview=").append(clip(snapshot.getLastLogPreview(), 160));
        }
        return builder.toString();
    }

    private static List<String> normalize(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<String>();
        for (String value : values) {
            if (!isBlank(value) && !"(none)".equalsIgnoreCase(value.trim())) {
                result.add(value.trim());
            }
        }
        return result;
    }

    private static void addIfPresent(List<String> target, String value) {
        if (target == null || isBlank(value) || "(none)".equalsIgnoreCase(value.trim())) {
            return;
        }
        target.add(value.trim());
    }

    private static void addUnique(List<String> target, String value) {
        if (target == null || isBlank(value) || "(none)".equalsIgnoreCase(value.trim())) {
            return;
        }
        String normalized = value.trim();
        for (String existing : target) {
            if (normalized.equals(existing == null ? null : existing.trim())) {
                return;
            }
        }
        target.add(normalized);
    }

    private static List<StoredProcessSnapshot> copyProcesses(List<StoredProcessSnapshot> processSnapshots) {
        if (processSnapshots == null || processSnapshots.isEmpty()) {
            return new ArrayList<StoredProcessSnapshot>();
        }
        List<StoredProcessSnapshot> copies = new ArrayList<StoredProcessSnapshot>();
        for (StoredProcessSnapshot snapshot : processSnapshots) {
            if (snapshot != null) {
                copies.add(snapshot.toBuilder().build());
            }
        }
        return copies;
    }

    private static String extractFirstMeaningfulLine(String text, int maxChars) {
        if (isBlank(text)) {
            return "Continue the current coding session.";
        }
        String[] lines = text.replace("\r", "").split("\n");
        for (String raw : lines) {
            String trimmed = raw == null ? "" : raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("```")) {
                continue;
            }
            return clip(stripListPrefix(trimmed), maxChars);
        }
        return "Continue the current coding session.";
    }

    private static String stripListPrefix(String value) {
        if (isBlank(value)) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ")) {
            return trimmed.substring(2).trim();
        }
        return trimmed;
    }

    private static String stripCheckboxPrefix(String value) {
        if (isBlank(value)) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("[x] ") || trimmed.startsWith("[X] ") || trimmed.startsWith("[ ] ")) {
            return trimmed.substring(4).trim();
        }
        return trimmed;
    }

    private static String stripNumberPrefix(String value) {
        if (isBlank(value)) {
            return "";
        }
        int index = value.indexOf('.');
        if (index > 0) {
            boolean digitsOnly = true;
            for (int i = 0; i < index; i++) {
                if (!Character.isDigit(value.charAt(i))) {
                    digitsOnly = false;
                    break;
                }
            }
            if (digitsOnly && index + 1 < value.length()) {
                return value.substring(index + 1).trim();
            }
        }
        return value.trim();
    }

    private static List<String> readStringList(ArrayNode values) {
        if (values == null || values.isEmpty()) {
            return new ArrayList<String>();
        }
        List<String> result = new ArrayList<String>();
        for (int i = 0; i < values.size(); i++) {
            String value = safeTrim(CodingJson.getString(values, i));
            if (!isBlank(value) && !"(none)".equalsIgnoreCase(value)) {
                result.add(value);
            }
        }
        return result;
    }

    private static String extractJsonObject(String summary) {
        if (isBlank(summary)) {
            return null;
        }
        String trimmed = stripCodeFence(summary.trim());
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return trimmed.substring(start, end + 1);
    }

    private static String stripCodeFence(String text) {
        if (isBlank(text) || !text.startsWith("```")) {
            return text;
        }
        int firstNewline = text.indexOf('\n');
        if (firstNewline < 0) {
            return text;
        }
        String body = text.substring(firstNewline + 1);
        int lastFence = body.lastIndexOf("```");
        if (lastFence >= 0) {
            body = body.substring(0, lastFence);
        }
        return body.trim();
    }

    private static String safeTrim(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static String safeNonNull(String value) {
        return value == null ? "" : value;
    }

    private static String defaultText(String value, String fallback) {
        return isBlank(value) ? fallback : value.trim();
    }

    private static String clip(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        String normalized = value.replace('\r', ' ').replace('\n', ' ').trim();
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        return normalized.substring(0, maxChars) + "...";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private enum Section {
        GOAL,
        CONSTRAINTS,
        PROGRESS,
        KEY_DECISIONS,
        NEXT_STEPS,
        CRITICAL_CONTEXT,
        PROCESS_SNAPSHOTS
    }

    private enum ProgressSection {
        DONE,
        IN_PROGRESS,
        BLOCKED
    }

    private enum NineSection {
        PRIMARY_REQUEST,
        KEY_TECHNICAL_CONCEPTS,
        FILES_AND_CODE,
        ERRORS_AND_FIXES,
        PROBLEM_SOLVING,
        ALL_USER_MESSAGES,
        PENDING_TASKS,
        CURRENT_WORK,
        OPTIONAL_NEXT_STEP,
        PROCESS_SNAPSHOTS
    }

    private static final class NineSectionMatch {
        private final NineSection section;
        private final String inlineContent;

        private NineSectionMatch(NineSection section, String inlineContent) {
            this.section = section;
            this.inlineContent = inlineContent;
        }
    }
}
