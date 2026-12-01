package io.github.lnyocly.ai4j.ambient.memory;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Dual-scope categorized markdown memory store managing both user-global memory
 * ({@code ~/.ai4j/memory/}) and workspace-scoped project memory
 * ({@code ~/.ai4j/projects/<sha256-12>/memory/}), together with strictly capped
 * {@code MEMORY.md} index files and Claude Code memory import.
 */
public class DualScopeMemoryStore {

    public static final String INDEX_FILENAME = "MEMORY.md";
    public static final String DEFAULT_PROVENANCE = "user";
    public static final String IMPORT_PROVENANCE = "claude-code-import";
    public static final int MAX_INDEX_LINES = 200;
    public static final int MAX_INDEX_BYTES = 25 * 1024;
    private static final int MAX_ID_LENGTH = 80;

    private static final Comparator<StructuredMemoryEntry> BY_MODIFIED_DESC = new Comparator<StructuredMemoryEntry>() {
        @Override
        public int compare(StructuredMemoryEntry a, StructuredMemoryEntry b) {
            int cmp = compareModifiedDesc(a == null ? null : a.getModified(), b == null ? null : b.getModified());
            if (cmp != 0) {
                return cmp;
            }
            String nameA = a == null || a.getName() == null ? "" : a.getName();
            String nameB = b == null || b.getName() == null ? "" : b.getName();
            cmp = nameA.compareToIgnoreCase(nameB);
            if (cmp != 0) {
                return cmp;
            }
            String idA = a == null || a.getId() == null ? "" : a.getId();
            String idB = b == null || b.getId() == null ? "" : b.getId();
            return idA.compareTo(idB);
        }
    };

    private final Path ai4jHomeDir;
    private final Path workspaceRoot;
    private final Path globalMemoryDir;
    private final Path projectMemoryDir;

    public DualScopeMemoryStore(Path workspaceRoot) {
        this(defaultAi4jHomeDir(), workspaceRoot);
    }

    public DualScopeMemoryStore(Path ai4jHomeDir, Path workspaceRoot) {
        this.ai4jHomeDir = (ai4jHomeDir == null ? defaultAi4jHomeDir() : ai4jHomeDir).toAbsolutePath().normalize();
        this.workspaceRoot = workspaceRoot == null ? null : workspaceRoot.toAbsolutePath().normalize();
        this.globalMemoryDir = this.ai4jHomeDir.resolve("memory");
        this.projectMemoryDir = this.workspaceRoot == null
                ? null
                : this.ai4jHomeDir.resolve("projects").resolve(projectHash(this.workspaceRoot)).resolve("memory");
    }

    public static Path defaultAi4jHomeDir() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, ".ai4j").toAbsolutePath().normalize();
    }

    public static String normalizeWorkspacePath(Path workspaceRoot) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("workspaceRoot must not be null");
        }
        String raw = workspaceRoot.toAbsolutePath().normalize().toString().replace('\\', '/');
        while (raw.length() > 1 && raw.endsWith("/") && !(raw.length() == 3 && raw.charAt(1) == ':')) {
            raw = raw.substring(0, raw.length() - 1);
        }
        if (raw.length() >= 2 && raw.charAt(1) == ':' && raw.charAt(0) >= 'A' && raw.charAt(0) <= 'Z') {
            raw = Character.toLowerCase(raw.charAt(0)) + raw.substring(1);
        }
        return raw;
    }

    public static String projectHash(Path workspaceRoot) {
        return AmbientSupport.sha256Hex(normalizeWorkspacePath(workspaceRoot)).substring(0, 12);
    }

    public Path getAi4jHomeDir() {
        return ai4jHomeDir;
    }

    public Path getWorkspaceRoot() {
        return workspaceRoot;
    }

    public Path getGlobalMemoryDir() {
        return globalMemoryDir;
    }

    public Path getProjectMemoryDir() {
        return projectMemoryDir;
    }

    public Path getMemoryDir(StructuredMemoryScope scope) {
        StructuredMemoryScope resolved = scope == null ? defaultScope() : scope;
        if (resolved == StructuredMemoryScope.GLOBAL) {
            return globalMemoryDir;
        }
        if (projectMemoryDir == null) {
            throw new IllegalStateException("Project memory scope is unavailable because workspaceRoot is null");
        }
        return projectMemoryDir;
    }

    public Path getIndexFile(StructuredMemoryScope scope) {
        return getMemoryDir(scope).resolve(INDEX_FILENAME);
    }

    public StructuredMemoryEntry save(StructuredMemoryEntry entry) throws IOException {
        StructuredMemoryEntry persisted = writeEntryFile(entry);
        rebuildIndex(persisted.getScope());
        return persisted;
    }

    public StructuredMemoryEntry get(StructuredMemoryScope scope, String id) throws IOException {
        String normalizedId = sanitizeId(id, null);
        if (normalizedId == null) {
            return null;
        }
        Path dir = getMemoryDir(scope);
        Path file = dir.resolve(normalizedId + ".md");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        return readEntryFile(file, scope == null ? defaultScope() : scope);
    }

    public List<StructuredMemoryEntry> list(StructuredMemoryScope scope) throws IOException {
        StructuredMemoryScope resolved = scope == null ? defaultScope() : scope;
        Path dir = getMemoryDir(resolved);
        if (!Files.isDirectory(dir)) {
            return Collections.emptyList();
        }
        List<StructuredMemoryEntry> entries = new ArrayList<StructuredMemoryEntry>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path file : stream) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                Path fileNamePath = file.getFileName();
                if (fileNamePath == null) {
                    continue;
                }
                String fileName = fileNamePath.toString();
                if (INDEX_FILENAME.equalsIgnoreCase(fileName)) {
                    continue;
                }
                entries.add(readEntryFile(file, resolved));
            }
        }
        Collections.sort(entries, BY_MODIFIED_DESC);
        return entries;
    }

    public List<StructuredMemoryEntry> listAll() throws IOException {
        List<StructuredMemoryEntry> combined = new ArrayList<StructuredMemoryEntry>();
        if (projectMemoryDir != null) {
            combined.addAll(list(StructuredMemoryScope.PROJECT));
        }
        combined.addAll(list(StructuredMemoryScope.GLOBAL));
        Collections.sort(combined, BY_MODIFIED_DESC);
        return combined;
    }

    public List<StructuredMemoryEntry> listByType(StructuredMemoryScope scope, StructuredMemoryType type) throws IOException {
        List<StructuredMemoryEntry> source = scope == null ? listAll() : list(scope);
        if (type == null) {
            return source;
        }
        List<StructuredMemoryEntry> filtered = new ArrayList<StructuredMemoryEntry>();
        for (StructuredMemoryEntry entry : source) {
            if (entry != null && entry.getType() == type) {
                filtered.add(entry);
            }
        }
        return filtered;
    }

    public List<StructuredMemoryEntry> search(String query) throws IOException {
        String needle = AmbientSupport.trimToNull(query);
        if (needle == null) {
            return listAll();
        }
        String lower = needle.toLowerCase(Locale.ROOT);
        List<StructuredMemoryEntry> matches = new ArrayList<StructuredMemoryEntry>();
        for (StructuredMemoryEntry entry : listAll()) {
            if (matchesQuery(entry, lower)) {
                matches.add(entry);
            }
        }
        return matches;
    }

    public boolean delete(StructuredMemoryScope scope, String id) throws IOException {
        String normalizedId = sanitizeId(id, null);
        if (normalizedId == null) {
            return false;
        }
        StructuredMemoryScope resolved = scope == null ? defaultScope() : scope;
        Path file = getMemoryDir(resolved).resolve(normalizedId + ".md");
        boolean deleted = Files.deleteIfExists(file);
        if (deleted) {
            rebuildIndex(resolved);
        }
        return deleted;
    }

    public String readIndex(StructuredMemoryScope scope) throws IOException {
        Path indexFile = getIndexFile(scope);
        if (!Files.isRegularFile(indexFile)) {
            return "";
        }
        return new String(Files.readAllBytes(indexFile), StandardCharsets.UTF_8);
    }

    public String rebuildIndex(StructuredMemoryScope scope) throws IOException {
        StructuredMemoryScope resolved = scope == null ? defaultScope() : scope;
        Path dir = getMemoryDir(resolved);
        Files.createDirectories(dir);
        List<StructuredMemoryEntry> entries = list(resolved);
        String rendered = renderIndex(entries);
        Path indexFile = dir.resolve(INDEX_FILENAME);
        Files.write(indexFile, rendered.getBytes(StandardCharsets.UTF_8));
        return rendered;
    }

    /**
     * Scans {@code <claudeRoot>/projects/*&#47;memory/*.md} (skipping {@code MEMORY.md}),
     * parses both flat and nested YAML frontmatter formats, deduplicates by entry name,
     * and imports entries into the appropriate global or project memory store.
     */
    public ImportReport importFromClaudeCode(Path claudeRoot, boolean dryRun) throws IOException {
        List<StructuredMemoryEntry> importedEntries = new ArrayList<StructuredMemoryEntry>();
        List<String> skippedNames = new ArrayList<String>();
        List<String> errors = new ArrayList<String>();
        int scannedCount = 0;
        int skippedDuplicateCount = 0;
        int skippedInvalidCount = 0;

        if (claudeRoot == null || !Files.isDirectory(claudeRoot)) {
            return ImportReport.builder()
                    .dryRun(dryRun)
                    .scannedCount(0)
                    .importedCount(0)
                    .skippedDuplicateCount(0)
                    .skippedInvalidCount(0)
                    .importedEntries(importedEntries)
                    .skippedNames(skippedNames)
                    .errors(errors)
                    .build();
        }

        Path projectsDir = claudeRoot.resolve("projects");
        if (!Files.isDirectory(projectsDir)) {
            return ImportReport.builder()
                    .dryRun(dryRun)
                    .scannedCount(0)
                    .importedCount(0)
                    .skippedDuplicateCount(0)
                    .skippedInvalidCount(0)
                    .importedEntries(importedEntries)
                    .skippedNames(skippedNames)
                    .errors(errors)
                    .build();
        }

        Set<String> knownNames = new HashSet<String>();
        for (StructuredMemoryEntry existing : listAll()) {
            String key = normalizeNameKey(existing == null ? null : existing.getName());
            if (key != null) {
                knownNames.add(key);
            }
        }

        List<Path> projectDirs = listSortedChildren(projectsDir);
        boolean touchedGlobal = false;
        boolean touchedProject = false;

        for (Path projectDir : projectDirs) {
            if (!Files.isDirectory(projectDir)) {
                continue;
            }
            Path memoryDir = projectDir.resolve("memory");
            if (!Files.isDirectory(memoryDir)) {
                continue;
            }
            List<Path> memoryFiles = listSortedMarkdownFiles(memoryDir);
            for (Path file : memoryFiles) {
                Path fileNamePath = file.getFileName();
                if (fileNamePath == null) {
                    continue;
                }
                String fileName = fileNamePath.toString();
                if (INDEX_FILENAME.equalsIgnoreCase(fileName)) {
                    continue;
                }
                scannedCount++;
                try {
                    String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                    StructuredMemoryEntry parsed = parseMarkdown(raw, null, file);
                    String name = AmbientSupport.trimToNull(parsed.getName());
                    if (name == null) {
                        skippedInvalidCount++;
                        errors.add("Missing memory name in " + file);
                        continue;
                    }
                    String nameKey = normalizeNameKey(name);
                    if (knownNames.contains(nameKey)) {
                        skippedDuplicateCount++;
                        skippedNames.add(name);
                        continue;
                    }

                    StructuredMemoryType resolvedType = parsed.getType() == null
                            ? StructuredMemoryType.PROJECT
                            : parsed.getType();
                    StructuredMemoryScope targetScope = resolveImportScope(parsed.getScope(), resolvedType);
                    String modified = AmbientSupport.trimToNull(parsed.getModified());
                    if (modified == null) {
                        modified = fileLastModifiedIso(file);
                    }
                    String provenance = AmbientSupport.trimToNull(parsed.getProvenance());
                    if (provenance == null) {
                        provenance = IMPORT_PROVENANCE;
                    }
                    String baseId = sanitizeId(parsed.getId(), name);
                    String uniqueId = dryRun
                            ? baseId
                            : resolveUniqueImportId(targetScope, baseId, nameKey);

                    StructuredMemoryEntry candidate = parsed.toBuilder()
                            .id(uniqueId)
                            .name(name)
                            .type(resolvedType)
                            .scope(targetScope)
                            .modified(modified)
                            .provenance(provenance)
                            .build();

                    if (dryRun) {
                        candidate.setFilePath(getMemoryDir(targetScope).resolve(uniqueId + ".md").toString());
                        importedEntries.add(candidate);
                    } else {
                        StructuredMemoryEntry saved = writeEntryFile(candidate);
                        importedEntries.add(saved);
                        if (targetScope == StructuredMemoryScope.GLOBAL) {
                            touchedGlobal = true;
                        } else {
                            touchedProject = true;
                        }
                    }
                    knownNames.add(nameKey);
                } catch (Exception ex) {
                    skippedInvalidCount++;
                    errors.add(file + ": " + ex.getMessage());
                }
            }
        }

        if (!dryRun) {
            if (touchedGlobal) {
                rebuildIndex(StructuredMemoryScope.GLOBAL);
            }
            if (touchedProject) {
                rebuildIndex(StructuredMemoryScope.PROJECT);
            }
        }

        return ImportReport.builder()
                .dryRun(dryRun)
                .scannedCount(scannedCount)
                .importedCount(importedEntries.size())
                .skippedDuplicateCount(skippedDuplicateCount)
                .skippedInvalidCount(skippedInvalidCount)
                .importedEntries(importedEntries)
                .skippedNames(skippedNames)
                .errors(errors)
                .build();
    }

    public static String renderMarkdown(StructuredMemoryEntry entry) {
        if (entry == null) {
            throw new IllegalArgumentException("entry must not be null");
        }
        String name = AmbientSupport.requireNonBlank(entry.getName(), "memory entry name");
        String description = collapseSingleLine(entry.getDescription());
        StructuredMemoryType type = entry.getType() == null ? StructuredMemoryType.PROJECT : entry.getType();
        StructuredMemoryScope scope = entry.getScope() == null ? StructuredMemoryScope.PROJECT : entry.getScope();
        String originSessionId = AmbientSupport.trimToNull(entry.getOriginSessionId());
        String modified = AmbientSupport.trimToNull(entry.getModified());
        if (modified == null) {
            modified = nowUtcIso();
        }
        String provenance = AmbientSupport.trimToNull(entry.getProvenance());
        if (provenance == null) {
            provenance = DEFAULT_PROVENANCE;
        }
        String body = normalizeBody(entry.getBody());

        StringBuilder sb = new StringBuilder(256);
        sb.append("---\n");
        sb.append("name: ").append(formatYamlScalar(name)).append('\n');
        sb.append("description: ").append(quoteYamlString(description)).append('\n');
        sb.append("metadata:\n");
        sb.append("  node_type: memory\n");
        sb.append("  type: ").append(type.getKey()).append('\n');
        sb.append("  scope: ").append(scope.getKey()).append('\n');
        if (originSessionId != null) {
            sb.append("  originSessionId: ").append(formatYamlScalar(originSessionId)).append('\n');
        }
        sb.append("  modified: ").append(formatYamlScalar(modified)).append('\n');
        sb.append("  provenance: ").append(formatYamlScalar(provenance)).append('\n');
        sb.append("---\n");
        if (!body.isEmpty()) {
            sb.append(body);
            if (!body.endsWith("\n")) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    public static StructuredMemoryEntry parseMarkdown(String rawContent,
                                                      StructuredMemoryScope defaultScope,
                                                      Path sourcePath) {
        String normalized = stripBom(rawContent == null ? "" : rawContent)
                .replace("\r\n", "\n")
                .replace('\r', '\n');

        Map<String, String> topLevel = new LinkedHashMap<String, String>();
        Map<String, String> metadata = new LinkedHashMap<String, String>();
        String body = normalized;

        String[] lines = normalized.split("\n", -1);
        if (lines.length >= 2 && "---".equals(lines[0].trim())) {
            int closingIndex = -1;
            for (int i = 1; i < lines.length; i++) {
                String trimmed = lines[i].trim();
                if ("---".equals(trimmed) || "...".equals(trimmed)) {
                    closingIndex = i;
                    break;
                }
            }
            if (closingIndex > 0) {
                parseFrontmatterLines(lines, 1, closingIndex, topLevel, metadata);
                StringBuilder bodyBuilder = new StringBuilder();
                for (int i = closingIndex + 1; i < lines.length; i++) {
                    if (i > closingIndex + 1) {
                        bodyBuilder.append('\n');
                    }
                    bodyBuilder.append(lines[i]);
                }
                body = trimLeadingBlankLines(bodyBuilder.toString());
            }
        }

        String stem = extractFileStem(sourcePath);
        String name = firstNonBlank(topLevel.get("name"), metadata.get("name"), inferHeadingTitle(body), stem);
        String description = firstNonBlank(topLevel.get("description"), metadata.get("description"));
        String rawType = firstNonBlank(metadata.get("type"), topLevel.get("type"));
        String rawScope = firstNonBlank(metadata.get("scope"), topLevel.get("scope"));
        String originSessionId = firstNonBlank(
                metadata.get("originSessionId"),
                metadata.get("origin_session_id"),
                topLevel.get("originSessionId"),
                topLevel.get("origin_session_id")
        );
        String modified = firstNonBlank(metadata.get("modified"), topLevel.get("modified"));
        String provenance = firstNonBlank(metadata.get("provenance"), topLevel.get("provenance"));

        StructuredMemoryType type = StructuredMemoryType.fromStringOrDefault(rawType, StructuredMemoryType.PROJECT);
        StructuredMemoryScope scope = StructuredMemoryScope.fromStringOrDefault(rawScope, defaultScope);

        return StructuredMemoryEntry.builder()
                .id(stem != null ? stem : sanitizeId(null, name))
                .name(name)
                .description(description == null ? "" : description)
                .type(type)
                .scope(scope)
                .originSessionId(originSessionId)
                .modified(modified)
                .provenance(provenance)
                .body(normalizeBody(body))
                .filePath(sourcePath == null ? null : sourcePath.toAbsolutePath().normalize().toString())
                .build();
    }

    static String renderIndex(List<StructuredMemoryEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }
        List<StructuredMemoryEntry> sorted = new ArrayList<StructuredMemoryEntry>(entries);
        Collections.sort(sorted, BY_MODIFIED_DESC);

        StringBuilder sb = new StringBuilder();
        int lineCount = 0;
        int byteCount = 0;

        for (StructuredMemoryEntry entry : sorted) {
            if (entry == null) {
                continue;
            }
            if (lineCount >= MAX_INDEX_LINES) {
                break;
            }
            String line = formatIndexLine(entry);
            String candidate = line + "\n";
            int candidateBytes = candidate.getBytes(StandardCharsets.UTF_8).length;
            if (byteCount + candidateBytes > MAX_INDEX_BYTES) {
                break;
            }
            sb.append(candidate);
            lineCount++;
            byteCount += candidateBytes;
        }
        return sb.toString();
    }

    private StructuredMemoryEntry writeEntryFile(StructuredMemoryEntry entry) throws IOException {
        if (entry == null) {
            throw new IllegalArgumentException("entry must not be null");
        }
        String name = AmbientSupport.requireNonBlank(entry.getName(), "memory entry name");
        StructuredMemoryScope scope = entry.getScope() == null ? defaultScope() : entry.getScope();
        StructuredMemoryType type = entry.getType() == null ? StructuredMemoryType.PROJECT : entry.getType();
        String id = sanitizeId(entry.getId(), name);
        String modified = AmbientSupport.trimToNull(entry.getModified());
        if (modified == null) {
            modified = nowUtcIso();
        }
        String provenance = AmbientSupport.trimToNull(entry.getProvenance());
        if (provenance == null) {
            provenance = DEFAULT_PROVENANCE;
        }

        Path dir = getMemoryDir(scope);
        Files.createDirectories(dir);
        Path file = dir.resolve(id + ".md").toAbsolutePath().normalize();

        StructuredMemoryEntry normalized = entry.toBuilder()
                .id(id)
                .name(name)
                .description(collapseSingleLine(entry.getDescription()))
                .type(type)
                .scope(scope)
                .originSessionId(AmbientSupport.trimToNull(entry.getOriginSessionId()))
                .modified(modified)
                .provenance(provenance)
                .body(normalizeBody(entry.getBody()))
                .filePath(file.toString())
                .build();

        String rendered = renderMarkdown(normalized);
        Files.write(file, rendered.getBytes(StandardCharsets.UTF_8));
        return normalized;
    }

    private StructuredMemoryEntry readEntryFile(Path file, StructuredMemoryScope scope) throws IOException {
        String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        StructuredMemoryEntry parsed = parseMarkdown(raw, scope, file);
        if (AmbientSupport.trimToNull(parsed.getModified()) == null) {
            parsed.setModified(fileLastModifiedIso(file));
        }
        if (parsed.getScope() == null) {
            parsed.setScope(scope);
        }
        return parsed;
    }

    private StructuredMemoryScope defaultScope() {
        return projectMemoryDir != null ? StructuredMemoryScope.PROJECT : StructuredMemoryScope.GLOBAL;
    }

    private StructuredMemoryScope resolveImportScope(StructuredMemoryScope explicitScope, StructuredMemoryType type) {
        if (explicitScope == StructuredMemoryScope.GLOBAL) {
            return StructuredMemoryScope.GLOBAL;
        }
        if (explicitScope == StructuredMemoryScope.PROJECT) {
            return projectMemoryDir != null ? StructuredMemoryScope.PROJECT : StructuredMemoryScope.GLOBAL;
        }
        if (type == StructuredMemoryType.USER || type == StructuredMemoryType.FEEDBACK) {
            return StructuredMemoryScope.GLOBAL;
        }
        return projectMemoryDir != null ? StructuredMemoryScope.PROJECT : StructuredMemoryScope.GLOBAL;
    }

    private String resolveUniqueImportId(StructuredMemoryScope scope, String baseId, String nameKey) throws IOException {
        Path dir = getMemoryDir(scope);
        String candidate = baseId;
        int suffix = 2;
        while (Files.exists(dir.resolve(candidate + ".md"))) {
            StructuredMemoryEntry existing = readEntryFile(dir.resolve(candidate + ".md"), scope);
            String existingKey = normalizeNameKey(existing.getName());
            if (nameKey != null && nameKey.equals(existingKey)) {
                return candidate;
            }
            candidate = baseId + "-" + suffix;
            suffix++;
        }
        return candidate;
    }

    private static List<Path> listSortedChildren(Path dir) throws IOException {
        List<Path> children = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                children.add(child);
            }
        }
        Collections.sort(children);
        return children;
    }

    private static List<Path> listSortedMarkdownFiles(Path dir) throws IOException {
        List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path file : stream) {
                if (Files.isRegularFile(file)) {
                    files.add(file);
                }
            }
        }
        Collections.sort(files);
        return files;
    }

    private static void parseFrontmatterLines(String[] lines,
                                              int startInclusive,
                                              int endExclusive,
                                              Map<String, String> topLevel,
                                              Map<String, String> metadata) {
        boolean inMetadataBlock = false;
        for (int i = startInclusive; i < endExclusive; i++) {
            String line = lines[i];
            if (line == null) {
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            boolean indented = line.startsWith(" ") || line.startsWith("\t");
            if (!indented) {
                inMetadataBlock = false;
            }
            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = trimmed.substring(0, colon).trim();
            String rawValue = trimmed.substring(colon + 1).trim();
            if (!indented && "metadata".equals(key) && rawValue.isEmpty()) {
                inMetadataBlock = true;
                continue;
            }
            String unquoted = unquoteYamlValue(rawValue);
            if (inMetadataBlock && indented) {
                metadata.put(key, unquoted);
            } else {
                topLevel.put(key, unquoted);
            }
        }
    }

    private static String unquoteYamlValue(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            String inner = trimmed.substring(1, trimmed.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(i + 1);
                    if (next == '"') {
                        sb.append('"');
                        i++;
                    } else if (next == '\\') {
                        sb.append('\\');
                        i++;
                    } else if (next == 'n') {
                        sb.append('\n');
                        i++;
                    } else if (next == 't') {
                        sb.append('\t');
                        i++;
                    } else {
                        sb.append(c);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        if (trimmed.length() >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'")) {
            return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
        }
        return trimmed;
    }

    private static String formatYamlScalar(String value) {
        String singleLine = collapseSingleLine(value);
        if (needsYamlQuoting(singleLine)) {
            return quoteYamlString(singleLine);
        }
        return singleLine;
    }

    private static boolean needsYamlQuoting(String value) {
        if (value == null || value.isEmpty()) {
            return true;
        }
        if (!value.equals(value.trim())) {
            return true;
        }
        char first = value.charAt(0);
        if (first == '"' || first == '\'' || first == '[' || first == '{' || first == '-'
                || first == '?' || first == ':' || first == '#' || first == '&' || first == '*'
                || first == '!' || first == '|' || first == '>' || first == '%' || first == '@'
                || first == '`') {
            return true;
        }
        return value.contains(": ") || value.contains(" #");
    }

    private static String quoteYamlString(String value) {
        String safe = value == null ? "" : value;
        StringBuilder sb = new StringBuilder(safe.length() + 2);
        sb.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '"') {
                sb.append("\\\"");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                // skip CR
            } else if (c == '\t') {
                sb.append("\\t");
            } else {
                sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String formatIndexLine(StructuredMemoryEntry entry) {
        String name = collapseSingleLine(entry.getName());
        if (name.isEmpty()) {
            name = entry.getId() == null ? "unnamed" : entry.getId();
        }
        String fileName = resolveFileName(entry);
        String description = collapseSingleLine(entry.getDescription());
        if (description.isEmpty()) {
            return "- [" + name + "](" + fileName + ")";
        }
        return "- [" + name + "](" + fileName + ") \u2014 " + description;
    }

    private static String resolveFileName(StructuredMemoryEntry entry) {
        String id = AmbientSupport.trimToNull(entry.getId());
        if (id != null) {
            return id.endsWith(".md") ? id : id + ".md";
        }
        String filePath = AmbientSupport.trimToNull(entry.getFilePath());
        if (filePath != null) {
            Path p = Paths.get(filePath).getFileName();
            if (p != null) {
                return p.toString();
            }
        }
        return sanitizeId(null, entry.getName()) + ".md";
    }

    private static String sanitizeId(String explicitId, String fallbackName) {
        String raw = AmbientSupport.trimToNull(explicitId);
        if (raw != null) {
            if (raw.toLowerCase(Locale.ROOT).endsWith(".md")) {
                raw = raw.substring(0, raw.length() - 3);
            }
            String cleaned = slugify(raw);
            if (cleaned != null) {
                return preventReservedId(cleaned);
            }
        }
        String name = AmbientSupport.trimToNull(fallbackName);
        if (name == null) {
            return null;
        }
        String slug = slugify(name);
        if (slug != null) {
            return preventReservedId(slug);
        }
        return "mem-" + AmbientSupport.sha256Hex(name).substring(0, 12);
    }

    private static String preventReservedId(String id) {
        if ("memory".equalsIgnoreCase(id)) {
            return "memory-entry";
        }
        return id;
    }

    private static String slugify(String value) {
        if (value == null) {
            return null;
        }
        String lower = value.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        boolean lastDash = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
                lastDash = false;
            } else if (!lastDash && sb.length() > 0) {
                sb.append('-');
                lastDash = true;
            }
            if (sb.length() >= MAX_ID_LENGTH) {
                break;
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') {
            sb.setLength(sb.length() - 1);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String extractFileStem(Path sourcePath) {
        if (sourcePath == null) {
            return null;
        }
        Path fileNamePath = sourcePath.getFileName();
        if (fileNamePath == null) {
            return null;
        }
        String fileName = fileNamePath.toString();
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".md")) {
            fileName = fileName.substring(0, fileName.length() - 3);
        }
        return AmbientSupport.trimToNull(fileName);
    }

    private static String inferHeadingTitle(String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        String[] lines = body.split("\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("#")) {
                String heading = trimmed.replaceFirst("^#+\\s*", "").trim();
                return heading.isEmpty() ? null : heading;
            }
            break;
        }
        return null;
    }

    private static String normalizeBody(String body) {
        if (body == null) {
            return "";
        }
        String normalized = body.replace("\r\n", "\n").replace('\r', '\n');
        return trimLeadingBlankLines(normalized).trim();
    }

    private static String trimLeadingBlankLines(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int idx = 0;
        while (idx < text.length()) {
            int nextNl = text.indexOf('\n', idx);
            if (nextNl < 0) {
                break;
            }
            if (text.substring(idx, nextNl).trim().isEmpty()) {
                idx = nextNl + 1;
            } else {
                break;
            }
        }
        return text.substring(idx);
    }

    private static String collapseSingleLine(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", " ")
                .replace('\n', ' ')
                .replace('\r', ' ')
                .replace('\t', ' ')
                .trim();
    }

    private static String stripBom(String raw) {
        if (raw != null && !raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
            return raw.substring(1);
        }
        return raw;
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            String trimmed = AmbientSupport.trimToNull(candidate);
            if (trimmed != null) {
                return trimmed;
            }
        }
        return null;
    }

    private static String normalizeNameKey(String name) {
        String trimmed = AmbientSupport.trimToNull(name);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private static boolean matchesQuery(StructuredMemoryEntry entry, String lowerQuery) {
        if (entry == null) {
            return false;
        }
        return containsIgnoreCase(entry.getName(), lowerQuery)
                || containsIgnoreCase(entry.getDescription(), lowerQuery)
                || containsIgnoreCase(entry.getBody(), lowerQuery)
                || containsIgnoreCase(entry.getProvenance(), lowerQuery)
                || (entry.getType() != null && entry.getType().getKey().contains(lowerQuery));
    }

    private static boolean containsIgnoreCase(String value, String lowerQuery) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerQuery);
    }

    private static String nowUtcIso() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String fileLastModifiedIso(Path file) {
        try {
            return Files.getLastModifiedTime(file).toInstant().truncatedTo(ChronoUnit.SECONDS).toString();
        } catch (IOException ignored) {
            return nowUtcIso();
        }
    }

    private static int compareModifiedDesc(String a, String b) {
        Instant instA = parseInstantOrNull(a);
        Instant instB = parseInstantOrNull(b);
        if (instA != null && instB != null) {
            return instB.compareTo(instA);
        }
        if (instA != null) {
            return -1;
        }
        if (instB != null) {
            return 1;
        }
        String normA = a == null ? "" : a;
        String normB = b == null ? "" : b;
        return normB.compareTo(normA);
    }

    private static Instant parseInstantOrNull(String value) {
        String trimmed = AmbientSupport.trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(trimmed).toInstant();
            } catch (DateTimeParseException ignoredAgain) {
                return null;
            }
        }
    }

    /**
     * Summary report returned by {@link #importFromClaudeCode(Path, boolean)}.
     */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ImportReport {
        private boolean dryRun;
        private int scannedCount;
        private int importedCount;
        private int skippedDuplicateCount;
        private int skippedInvalidCount;
        @Builder.Default
        private List<StructuredMemoryEntry> importedEntries = new ArrayList<StructuredMemoryEntry>();
        @Builder.Default
        private List<String> skippedNames = new ArrayList<String>();
        @Builder.Default
        private List<String> errors = new ArrayList<String>();
    }
}
