package io.github.lnyocly.ai4j.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Package-private execution support for {@code write}, {@code edit}, {@code glob}, and {@code grep}
 * built-in workspace tools invoked via {@link BuiltInToolExecutor}.
 */
final class BuiltInWorkspaceToolsSupport {

    private BuiltInWorkspaceToolsSupport() {
    }

    static Map<String, Object> tryExecute(String functionName, BuiltInToolContext context, ObjectNode arguments) throws IOException {
        if (BuiltInTools.WRITE.equals(functionName)) {
            return writeFile(context, arguments);
        }
        if (BuiltInTools.EDIT.equals(functionName)) {
            return editFile(context, arguments);
        }
        if (BuiltInTools.GLOB.equals(functionName)) {
            return runGlob(context, arguments);
        }
        if (BuiltInTools.GREP.equals(functionName)) {
            return runGrep(context, arguments);
        }
        return null;
    }

    private static Map<String, Object> writeFile(BuiltInToolContext context, ObjectNode arguments) throws IOException {
        String path = safeTrim(getString(arguments, "path"));
        if (isBlank(path)) {
            throw new IllegalArgumentException("path is required");
        }
        String rawContent = getString(arguments, "content");
        String content = rawContent != null ? rawContent : "";
        String mode = firstNonBlank(safeTrim(getString(arguments, "mode")), "overwrite").toLowerCase(Locale.ROOT);
        Path file = context.resolveWorkspacePath(path);
        if (Files.exists(file) && Files.isDirectory(file)) {
            throw new IllegalArgumentException("Target is a directory: " + path);
        }

        boolean existed = Files.exists(file);
        boolean appended = false;
        boolean created;
        byte[] bytes = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);

        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        if ("create".equals(mode)) {
            if (existed) {
                throw new IllegalArgumentException("File already exists: " + path);
            }
            Files.write(file, bytes, new OpenOption[]{StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE});
            created = true;
        } else if ("overwrite".equals(mode)) {
            Files.write(file, bytes, new OpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE});
            created = !existed;
        } else if ("append".equals(mode)) {
            Files.write(file, bytes, new OpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE});
            created = !existed;
            appended = true;
        } else {
            throw new IllegalArgumentException("Unsupported write mode: " + mode);
        }

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("path", path);
        result.put("resolvedPath", file.toString());
        result.put("mode", mode);
        result.put("created", created);
        result.put("appended", appended);
        result.put("bytesWritten", bytes.length);
        return result;
    }

    private static Map<String, Object> editFile(BuiltInToolContext context, ObjectNode arguments) throws IOException {
        String path = safeTrim(getString(arguments, "path"));
        if (isBlank(path)) {
            throw new IllegalArgumentException("path is required");
        }
        JsonNode oldNode = arguments.get("old_string");
        if (oldNode == null || oldNode.isNull() || !oldNode.isTextual()) {
            throw new IllegalArgumentException("old_string is required");
        }
        JsonNode newNode = arguments.get("new_string");
        if (newNode == null || newNode.isNull() || !newNode.isTextual()) {
            throw new IllegalArgumentException("new_string is required");
        }
        String oldString = oldNode.asText();
        String newString = newNode.asText();
        if (oldString.isEmpty()) {
            throw new IllegalArgumentException("old_string must not be empty");
        }
        if (oldString.equals(newString)) {
            throw new IllegalArgumentException("old_string and new_string are identical");
        }
        boolean replaceAll = getBoolean(arguments, "replaceAll");
        Path file = context.resolveWorkspacePath(path);
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("File does not exist: " + path);
        }
        if (Files.isDirectory(file)) {
            throw new IllegalArgumentException("Target is a directory: " + path);
        }
        String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        int occurrences = countOccurrences(content, oldString);
        if (occurrences == 0) {
            throw new IllegalArgumentException("old_string not found in file: " + path);
        }
        if (!replaceAll && occurrences > 1) {
            throw new IllegalArgumentException("old_string is not unique (" + occurrences + " occurrences) in " + path);
        }
        String updated = content.replace(oldString, newString);
        Files.write(file, updated.getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("path", path);
        result.put("resolvedPath", file.toString());
        result.put("replacements", Integer.valueOf(replaceAll ? occurrences : 1));
        result.put("success", Boolean.TRUE);
        return result;
    }

    private static Map<String, Object> runGlob(BuiltInToolContext context, ObjectNode arguments) throws IOException {
        String pattern = safeTrim(getString(arguments, "pattern"));
        if (isBlank(pattern)) {
            throw new IllegalArgumentException("pattern is required");
        }
        String basePath = firstNonBlank(safeTrim(getString(arguments, "path")), ".");
        Integer maxResultsRaw = getInteger(arguments, "maxResults");
        int maxResults = maxResultsRaw == null || maxResultsRaw.intValue() <= 0
                ? RipgrepSearchEngine.DEFAULT_GLOB_MAX_RESULTS
                : maxResultsRaw.intValue();
        Path searchBase = context.resolveReadablePath(basePath);
        if (!Files.exists(searchBase)) {
            throw new IllegalArgumentException("Path does not exist: " + basePath);
        }
        RipgrepSearchEngine.GlobResult result = RipgrepSearchEngine.glob(
                RipgrepSearchEngine.GlobRequest.builder()
                        .workspaceRoot(context.getWorkspaceRootPath())
                        .searchBase(searchBase)
                        .pattern(pattern)
                        .maxResults(maxResults)
                        .timeoutMs(context.getDefaultCommandTimeoutMs())
                        .build()
        );
        return result.toResponseMap(pattern, basePath);
    }

    private static Map<String, Object> runGrep(BuiltInToolContext context, ObjectNode arguments) throws IOException {
        String pattern = safeTrim(getString(arguments, "pattern"));
        if (isBlank(pattern)) {
            throw new IllegalArgumentException("pattern is required");
        }
        String basePath = firstNonBlank(safeTrim(getString(arguments, "path")), ".");
        String glob = firstNonBlank(safeTrim(getString(arguments, "glob")), safeTrim(getString(arguments, "include")));
        String type = safeTrim(getString(arguments, "type"));
        String outputMode = safeTrim(getString(arguments, "outputMode"));
        Integer contextLines = getInteger(arguments, "context");
        Integer before = getInteger(arguments, "before");
        Integer after = getInteger(arguments, "after");
        int beforeCtx = before != null ? Math.max(0, before.intValue()) : (contextLines != null ? Math.max(0, contextLines.intValue()) : 0);
        int afterCtx = after != null ? Math.max(0, after.intValue()) : (contextLines != null ? Math.max(0, contextLines.intValue()) : 0);
        boolean caseInsensitive = getBoolean(arguments, "caseInsensitive");
        boolean fixedStrings = getBoolean(arguments, "fixedStrings");
        boolean multiline = getBoolean(arguments, "multiline");
        Integer maxResultsRaw = getInteger(arguments, "maxResults");
        int maxResults = maxResultsRaw == null || maxResultsRaw.intValue() <= 0
                ? RipgrepSearchEngine.DEFAULT_GREP_MAX_RESULTS
                : maxResultsRaw.intValue();

        Path searchBase = context.resolveReadablePath(basePath);
        if (!Files.exists(searchBase)) {
            throw new IllegalArgumentException("Path does not exist: " + basePath);
        }
        RipgrepSearchEngine.GrepResult result = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(context.getWorkspaceRootPath())
                        .searchBase(searchBase)
                        .pattern(pattern)
                        .glob(glob)
                        .type(type)
                        .outputMode(outputMode)
                        .beforeContext(beforeCtx)
                        .afterContext(afterCtx)
                        .caseInsensitive(caseInsensitive)
                        .fixedStrings(fixedStrings)
                        .multiline(multiline)
                        .maxResults(maxResults)
                        .timeoutMs(context.getDefaultCommandTimeoutMs())
                        .build()
        );
        return result.toResponseMap(pattern, basePath);
    }

    private static int countOccurrences(String haystack, String needle) {
        if (haystack == null || needle == null || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static String getString(ObjectNode node, String key) {
        if (node == null) {
            return null;
        }
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return null;
        }
        return child.isValueNode() ? child.asText() : child.toString();
    }

    private static boolean getBoolean(ObjectNode node, String key) {
        if (node == null) {
            return false;
        }
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return false;
        }
        if (child.isBoolean()) {
            return child.asBoolean();
        }
        if (child.isTextual()) {
            return "true".equalsIgnoreCase(child.asText().trim());
        }
        return false;
    }

    private static Integer getInteger(ObjectNode node, String key) {
        if (node == null) {
            return null;
        }
        JsonNode child = node.get(key);
        if (child == null || child.isNull()) {
            return null;
        }
        if (child.isNumber()) {
            return Integer.valueOf(child.intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(child.asText().trim()));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String safeTrim(String value) {
        return value == null ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }
}
