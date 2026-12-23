package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * {@code da 0.3.14+} execution options and deterministic argument builder.
 *
 * <p>Supports native selectors ({@code --config}, {@code --project},
 * {@code --suite}, {@code --layer}, {@code --tag}, {@code --skip-tag}),
 * changed-file selection ({@code --changed-file}), parallelism ({@code --jobs}),
 * fail-fast ({@code --bail}), reporting
 * ({@code --summary-md}, {@code --report-link}), Goodhart lint baselines
 * ({@code --against}), and repeat classification ({@code --repeat}).</p>
 *
 * <p>Model calls are strictly opt-in: {@code --allow-ai} is only ever appended
 * when {@link #allowAi} is explicitly {@code true}; the default is 0-token.</p>
 */
final class DoAnythingRunOptions {

    static final String META_CONFIG = "daConfig";
    static final String META_PROJECT = "daProject";
    static final String META_SUITE = "daSuite";
    static final String META_LAYER = "daLayer";
    static final String META_TAGS = "daTags";
    static final String META_SKIP_TAGS = "daSkipTags";
    static final String META_JOBS = "daJobs";
    static final String META_BAIL = "daBail";
    static final String META_SUMMARY_MD = "daSummaryMd";
    static final String META_REPORT_LINK = "daReportLink";
    static final String META_REPEAT = "daRepeat";

    String config;
    String project;
    String suite;
    String layer;
    final List<String> tags = new ArrayList<String>();
    final List<String> skipTags = new ArrayList<String>();
    /** Repo-relative changed paths selected through each case's {@code covers} globs. */
    final List<String> changedFiles = new ArrayList<String>();
    Integer jobs;
    boolean bail;
    String summaryMd;
    String reportLink;
    Integer repeat;
    String against;
    boolean allowAi;

    static DoAnythingRunOptions fromMetadata(Map<String, Object> metadata) {
        DoAnythingRunOptions options = new DoAnythingRunOptions();
        if (metadata == null || metadata.isEmpty()) {
            return options;
        }
        options.config = stringValue(metadata.get(META_CONFIG));
        options.project = stringValue(metadata.get(META_PROJECT));
        options.suite = stringValue(metadata.get(META_SUITE));
        options.layer = stringValue(metadata.get(META_LAYER));
        options.tags.addAll(stringList(metadata.get(META_TAGS)));
        options.skipTags.addAll(stringList(metadata.get(META_SKIP_TAGS)));
        options.jobs = positiveInteger(metadata.get(META_JOBS));
        options.bail = parseBoolean(metadata.get(META_BAIL), false);
        options.summaryMd = stringValue(metadata.get(META_SUMMARY_MD));
        options.reportLink = stringValue(metadata.get(META_REPORT_LINK));
        options.repeat = positiveInteger(metadata.get(META_REPEAT));
        return options;
    }

    /** Reads optional da selector parameters from schedule creation JSON into metadata. */
    static void populateMetadata(ObjectNode params, Map<String, Object> metadata) {
        if (params == null || metadata == null) {
            return;
        }
        putIfPresent(params, META_CONFIG, metadata);
        putIfPresent(params, META_PROJECT, metadata);
        putIfPresent(params, META_SUITE, metadata);
        putIfPresent(params, META_LAYER, metadata);
        putIfPresent(params, META_SUMMARY_MD, metadata);
        putIfPresent(params, META_REPORT_LINK, metadata);
        putIfPresent(params, META_TAGS, metadata);
        putIfPresent(params, META_SKIP_TAGS, metadata);
        Integer jobs = positiveInteger(nodeValue(params, META_JOBS));
        if (jobs != null) {
            metadata.put(META_JOBS, jobs);
        }
        Integer repeat = positiveInteger(nodeValue(params, META_REPEAT));
        if (repeat != null) {
            metadata.put(META_REPEAT, repeat);
        }
        if (params.has(META_BAIL) && !params.get(META_BAIL).isNull()) {
            metadata.put(META_BAIL, Boolean.valueOf(params.get(META_BAIL).asBoolean(false)));
        }
    }

    private static void putIfPresent(ObjectNode params, String key, Map<String, Object> metadata) {
        JsonNode node = params.get(key);
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            List<String> values = new ArrayList<String>();
            for (JsonNode item : node) {
                String value = stringValue(item == null || item.isNull() ? null : item.asText());
                if (value != null) {
                    values.add(value);
                }
            }
            if (!values.isEmpty()) {
                metadata.put(key, values);
            }
            return;
        }
        String value = stringValue(node.asText());
        if (value != null) {
            metadata.put(key, value);
        }
    }

    private static Object nodeValue(ObjectNode params, String key) {
        JsonNode node = params.get(key);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return Integer.valueOf(node.asInt());
        }
        return node.asText();
    }

    /**
     * Appends {@code da run} selector and execution arguments to a command
     * already containing the binary, {@code --output json}, and {@code run}.
     * When {@code --config} is set, the positional target path is omitted
     * because {@code da} rejects combining both.
     */
    void appendRunArguments(List<String> command, String target, String varsFile, String recordDir) {
        appendRunArguments(command, Collections.singletonList(target), varsFile, recordDir);
    }

    /**
     * Appends {@code da run} arguments for an explicit list of selected case
     * files; used when the selection was already resolved by {@code da list}.
     */
    void appendRunArguments(List<String> command, List<String> targets, String varsFile, String recordDir) {
        if (config != null) {
            addOption(command, "--config", config);
        } else if (targets != null) {
            for (String target : targets) {
                addOption(command, null, target);
            }
        }
        addOption(command, "--vars-file", varsFile);
        addOption(command, "--record", recordDir);
        appendSelectors(command);
        if (jobs != null && jobs.intValue() > 1) {
            addOption(command, "--jobs", String.valueOf(jobs));
        }
        if (bail) {
            command.add("--bail");
        }
        if (repeat != null && repeat.intValue() > 1) {
            addOption(command, "--repeat", String.valueOf(repeat));
        }
        addOption(command, "--summary-md", summaryMd);
        addOption(command, "--report-link", reportLink);
        if (allowAi) {
            command.add("--allow-ai");
        }
    }

    /**
     * Appends {@code da list} selection arguments to a command already
     * containing the binary, {@code --output json}, and {@code list}.
     * {@code --allow-empty} keeps an empty selection a normal result so the
     * caller can distinguish "nothing covers this change" from a real error.
     */
    void appendListArguments(List<String> command, String target) {
        addOption(command, null, target);
        appendSelectors(command);
        appendChangedFiles(command);
        command.add("--allow-empty");
    }

    /** Appends {@code da lint} selector arguments and an optional {@code --against} baseline. */
    void appendLintArguments(List<String> command, String target) {
        addOption(command, null, target);
        addOption(command, "--against", against);
        appendSelectors(command);
    }

    private void appendSelectors(List<String> command) {
        addOption(command, "--project", project);
        addOption(command, "--suite", suite);
        addOption(command, "--layer", layer);
        for (String tag : tags) {
            addOption(command, "--tag", tag);
        }
        for (String skipTag : skipTags) {
            addOption(command, "--skip-tag", skipTag);
        }
    }

    /** Appends one {@code --changed-file} per changed path; a case is only selected when its {@code covers} globs match. */
    private void appendChangedFiles(List<String> command) {
        for (String changedFile : changedFiles) {
            addOption(command, "--changed-file", changedFile);
        }
    }

    /** True when the caller declared its own case selection, which cannot be combined with impact routing. */
    boolean hasExplicitSelection() {
        return config != null || project != null || suite != null || layer != null
                || !tags.isEmpty() || !skipTags.isEmpty();
    }

    /** Human-readable description of the dimension this option set selects. */
    String describeSelection() {
        List<String> parts = new ArrayList<String>();
        if (project != null) {
            parts.add("project=" + project);
        }
        if (suite != null) {
            parts.add("suite=" + suite);
        }
        if (layer != null) {
            parts.add("layer=" + layer);
        }
        for (String tag : tags) {
            parts.add("tag=" + tag);
        }
        for (String skipTag : skipTags) {
            parts.add("skip-tag=" + skipTag);
        }
        return parts.isEmpty() ? "(no dimension filter)" : join(parts, ",");
    }

    private static String join(List<String> parts, String separator) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                text.append(separator);
            }
            text.append(parts.get(i));
        }
        return text.toString();
    }

    private static void addOption(List<String> command, String flag, String value) {
        String trimmed = stringValue(value);
        if (trimmed == null) {
            return;
        }
        if (flag != null) {
            command.add(flag);
        }
        command.add(trimmed);
    }

    static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String trimmed = String.valueOf(value).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static List<String> stringList(Object raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) {
            return out;
        }
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                String value = stringValue(item);
                if (value != null) {
                    out.add(value);
                }
            }
            return out;
        }
        String text = stringValue(raw);
        if (text != null) {
            for (String part : text.split(",")) {
                String value = stringValue(part);
                if (value != null) {
                    out.add(value);
                }
            }
        }
        return out;
    }

    private static Integer positiveInteger(Object value) {
        if (value == null) {
            return null;
        }
        int parsed;
        if (value instanceof Number) {
            parsed = ((Number) value).intValue();
        } else {
            String text = stringValue(value);
            if (text == null) {
                return null;
            }
            try {
                parsed = Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return parsed > 0 ? Integer.valueOf(parsed) : null;
    }

    private static boolean parseBoolean(Object value, boolean defaultVal) {
        if (value == null) {
            return defaultVal;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        String text = stringValue(value);
        if (text == null) {
            return defaultVal;
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return false;
        }
        return defaultVal;
    }
}
