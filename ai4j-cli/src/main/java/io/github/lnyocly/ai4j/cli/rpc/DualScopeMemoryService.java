package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Dual-scope categorized memory service for AI4J Studio.
 *
 * <p>Manages two isolated memory roots:
 * <ul>
 *   <li>Global scope: {@code ~/.ai4j/memory/} ({@code user}, general {@code feedback})</li>
 *   <li>Project scope: {@code ~/.ai4j/projects/<sha256-12-of-workspace>/memory/}
 *       ({@code project}, {@code reference}, project {@code feedback})</li>
 * </ul>
 *
 * <p>Writes canonical YAML frontmatter ({@code name}, {@code description}, nested {@code metadata}
 * containing {@code node_type: memory}, {@code type}, {@code scope}, {@code originSessionId},
 * {@code modified}, {@code provenance}) while seamlessly reading both nested {@code metadata.type}
 * and flat Claude Code {@code type:} frontmatter. Maintains {@code MEMORY.md} in each directory
 * capped at 200 lines and 25KB for clean session context injection.
 */
public final class DualScopeMemoryService {

    static final String SCOPE_GLOBAL = "global";
    static final String SCOPE_PROJECT = "project";

    static final String TYPE_USER = "user";
    static final String TYPE_FEEDBACK = "feedback";
    static final String TYPE_PROJECT = "project";
    static final String TYPE_REFERENCE = "reference";

    static final String MEMORY_INDEX_FILENAME = "MEMORY.md";
    static final int MAX_INDEX_LINES = 200;
    static final int MAX_INDEX_BYTES = 25 * 1024;

    private final Path workspacePath;
    private final Path globalMemoryDir;
    private final Path projectMemoryDir;
    private final Path claudeProjectsDir;
    private final ProjectIsolationPolicyStore projectPolicy;
    private final Object lock = new Object();

    DualScopeMemoryService(Path workspacePath) {
        this(workspacePath, resolveUserHome());
    }

    DualScopeMemoryService(Path workspacePath, Path userHomeDir) {
        this(workspacePath,
                userHomeDir.resolve(".ai4j").resolve("memory"),
                userHomeDir.resolve(".ai4j").resolve("projects")
                        .resolve(computeWorkspaceHash12(workspacePath)).resolve("memory"),
                userHomeDir.resolve(".claude").resolve("projects"));
    }

    DualScopeMemoryService(Path workspacePath,
                           Path globalMemoryDir,
                           Path projectMemoryDir,
                           Path claudeProjectsDir) {
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.globalMemoryDir = globalMemoryDir.toAbsolutePath().normalize();
        this.projectMemoryDir = projectMemoryDir.toAbsolutePath().normalize();
        this.claudeProjectsDir = claudeProjectsDir == null
                ? resolveUserHome().resolve(".claude").resolve("projects")
                : claudeProjectsDir.toAbsolutePath().normalize();
        this.projectPolicy = new ProjectIsolationPolicyStore(this.workspacePath);
    }

    Path getGlobalMemoryDir() { return globalMemoryDir; }
    Path getProjectMemoryDir() { return projectMemoryDir; }
    Path getGlobalIndexFile() { return globalMemoryDir.resolve(MEMORY_INDEX_FILENAME); }
    Path getProjectIndexFile() { return projectMemoryDir.resolve(MEMORY_INDEX_FILENAME); }
    boolean isForbidGlobalMemory() { return projectPolicy.isForbidGlobalMemory(); }
    void setForbidGlobalMemory(boolean forbid) { projectPolicy.setForbidGlobalMemory(forbid); }

    public static String computeWorkspaceHash12(Path workspacePath) {
        Path normalized = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        String canonical = normalized.toString().replace('\\', '/');
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            canonical = canonical.toLowerCase(Locale.ROOT);
        }
        return sha256Hex(canonical).substring(0, 12);
    }

    Map<String, Object> listMemories(String scopeFilter, String typeFilter) {
        String normScope = normalizeFilter(scopeFilter);
        String normType = normalizeFilter(typeFilter);
        boolean includeGlobal = "all".equals(normScope) || SCOPE_GLOBAL.equals(normScope);
        boolean includeProject = "all".equals(normScope) || SCOPE_PROJECT.equals(normScope);

        List<Map<String, Object>> memories = new ArrayList<Map<String, Object>>();
        int indexLines = 0;

        synchronized (lock) {
            if (includeGlobal) {
                for (MemoryEntry entry : loadEntriesInDirLocked(globalMemoryDir, SCOPE_GLOBAL)) {
                    if (matchesType(entry.type, normType)) {
                        memories.add(entry.toMap());
                    }
                }
                indexLines += countLinesQuietly(getGlobalIndexFile());
            }
            if (includeProject) {
                for (MemoryEntry entry : loadEntriesInDirLocked(projectMemoryDir, SCOPE_PROJECT)) {
                    if (matchesType(entry.type, normType)) {
                        memories.add(entry.toMap());
                    }
                }
                indexLines += countLinesQuietly(getProjectIndexFile());
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("memories", memories);
        out.put("indexLines", Integer.valueOf(indexLines));
        out.put("globalDir", globalMemoryDir.toString());
        out.put("projectDir", projectMemoryDir.toString());
        out.put("forbidGlobalMemory", Boolean.valueOf(isForbidGlobalMemory()));
        return out;
    }

    Map<String, Object> saveMemory(ObjectNode params, String defaultSessionId) throws IOException {
        if (params == null) {
            throw new IllegalArgumentException("memory payload is required");
        }
        String rawId = trimToNull(CliJson.getString(params, "id"));
        String name = trimToNull(CliJson.getString(params, "name"));
        String description = trimToNull(CliJson.getString(params, "description"));
        String rawType = trimToNull(CliJson.getString(params, "type"));
        String rawScope = trimToNull(CliJson.getString(params, "scope"));
        String content = CliJson.getString(params, "content");
        if (content == null) {
            content = CliJson.getString(params, "body");
        }
        if (content == null) {
            content = "";
        }
        String originSessionId = firstNonBlank(
                trimToNull(CliJson.getString(params, "originSessionId")),
                trimToNull(defaultSessionId)
        );
        String provenance = firstNonBlank(trimToNull(CliJson.getString(params, "provenance")), "user");

        if (name == null && rawId == null) {
            throw new IllegalArgumentException("name or id is required");
        }
        if (name == null) {
            name = rawId;
        }
        String type = normalizeType(rawType, rawScope);
        String scope = resolveScope(rawScope, type);
        if (SCOPE_GLOBAL.equals(scope) && isForbidGlobalMemory()) {
            throw new IllegalStateException(ProjectScopedMemoryProvenanceGate.REJECT_GLOBAL_REASON);
        }
        if (description == null) {
            description = summarizeFirstLine(content, name);
        }
        String id = sanitizeId(rawId != null ? rawId : name);
        String modified = Instant.now().toString();

        MemoryEntry entry = new MemoryEntry();
        entry.id = id;
        entry.filename = id + ".md";
        entry.name = name;
        entry.description = description;
        entry.nodeType = "memory";
        entry.type = type;
        entry.scope = scope;
        entry.originSessionId = originSessionId;
        entry.modified = modified;
        entry.provenance = provenance;
        entry.content = content.trim();

        synchronized (lock) {
            Path targetDir = SCOPE_GLOBAL.equals(scope) ? globalMemoryDir : projectMemoryDir;
            Files.createDirectories(targetDir);
            Path file = targetDir.resolve(entry.filename).toAbsolutePath().normalize();
            if (!file.startsWith(targetDir)) {
                throw new IllegalArgumentException("Invalid memory id: " + id);
            }
            entry.path = file.toString();
            String markdown = formatCanonicalMarkdown(entry);
            Files.write(file, markdown.getBytes(StandardCharsets.UTF_8));
            rebuildIndexLocked(targetDir, scope);
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("saved", Boolean.TRUE);
        out.put("memory", entry.toMap());
        return out;
    }

    Map<String, Object> deleteMemory(String id, String scope) throws IOException {
        String cleanId = trimToNull(id);
        if (cleanId == null) {
            throw new IllegalArgumentException("id is required");
        }
        String safeId = sanitizeId(cleanId.endsWith(".md") ? cleanId.substring(0, cleanId.length() - 3) : cleanId);
        String normScope = normalizeFilter(scope);
        boolean deleted = false;

        synchronized (lock) {
            if ("all".equals(normScope) || SCOPE_GLOBAL.equals(normScope)) {
                if (deleteInDirLocked(globalMemoryDir, safeId)) {
                    deleted = true;
                    rebuildIndexLocked(globalMemoryDir, SCOPE_GLOBAL);
                }
            }
            if ("all".equals(normScope) || SCOPE_PROJECT.equals(normScope)) {
                if (deleteInDirLocked(projectMemoryDir, safeId)) {
                    deleted = true;
                    rebuildIndexLocked(projectMemoryDir, SCOPE_PROJECT);
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("deleted", Boolean.valueOf(deleted));
        out.put("id", safeId);
        return out;
    }

    Map<String, Object> importFromClaudeCode(boolean dryRun) throws IOException {
        List<Map<String, Object>> filesReport = new ArrayList<Map<String, Object>>();
        int importedCount = 0;
        int skippedCount = 0;

        List<Path> discovered = discoverClaudeMemoryFiles();
        synchronized (lock) {
            List<MemoryEntry> existingGlobal = loadEntriesInDirLocked(globalMemoryDir, SCOPE_GLOBAL);
            List<MemoryEntry> existingProject = loadEntriesInDirLocked(projectMemoryDir, SCOPE_PROJECT);

            Set<String> globalSignatures = collectDedupeSignatures(existingGlobal);
            Set<String> projectSignatures = collectDedupeSignatures(existingProject);
            Set<String> globalIds = collectIds(existingGlobal);
            Set<String> projectIds = collectIds(existingProject);

            boolean globalTouched = false;
            boolean projectTouched = false;

            for (Path sourceFile : discovered) {
                MemoryEntry parsed = parseMemoryFile(sourceFile, SCOPE_PROJECT);
                if (parsed == null) {
                    skippedCount++;
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("sourcePath", sourceFile.toString());
                    row.put("status", "skipped");
                    row.put("reason", "unreadable_or_empty");
                    filesReport.add(row);
                    continue;
                }
                String resolvedScope = resolveImportScope(parsed);
                if (SCOPE_GLOBAL.equals(resolvedScope) && isForbidGlobalMemory()) {
                    skippedCount++;
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("sourcePath", sourceFile.toString()); row.put("id", parsed.id); row.put("scope", resolvedScope);
                    row.put("status", "skipped"); row.put("reason", "forbid_global_memory");
                    filesReport.add(row);
                    continue;
                }
                parsed.scope = resolvedScope;
                parsed.nodeType = "memory";
                if (isBlank(parsed.provenance) || "file".equals(parsed.provenance)) {
                    parsed.provenance = "claude-import";
                }
                if (isBlank(parsed.modified)) {
                    parsed.modified = Instant.now().toString();
                }

                Set<String> targetSigs = SCOPE_GLOBAL.equals(resolvedScope) ? globalSignatures : projectSignatures;
                Set<String> targetIds = SCOPE_GLOBAL.equals(resolvedScope) ? globalIds : projectIds;

                String nameTypeSig = buildNameTypeSignature(parsed.type, parsed.name);
                String bodySig = buildBodySignature(parsed.content);
                if (targetSigs.contains(nameTypeSig) || (bodySig != null && targetSigs.contains(bodySig))) {
                    skippedCount++;
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("sourcePath", sourceFile.toString());
                    row.put("id", parsed.id);
                    row.put("name", parsed.name);
                    row.put("type", parsed.type);
                    row.put("scope", resolvedScope);
                    row.put("status", "skipped");
                    row.put("reason", "duplicate");
                    filesReport.add(row);
                    continue;
                }

                String finalId = uniqueId(parsed.id, targetIds);
                parsed.id = finalId;
                parsed.filename = finalId + ".md";

                if (!dryRun) {
                    Path targetDir = SCOPE_GLOBAL.equals(resolvedScope) ? globalMemoryDir : projectMemoryDir;
                    Files.createDirectories(targetDir);
                    Path targetFile = targetDir.resolve(parsed.filename).toAbsolutePath().normalize();
                    parsed.path = targetFile.toString();
                    Files.write(targetFile, formatCanonicalMarkdown(parsed).getBytes(StandardCharsets.UTF_8));
                    if (SCOPE_GLOBAL.equals(resolvedScope)) {
                        globalTouched = true;
                    } else {
                        projectTouched = true;
                    }
                }

                targetIds.add(finalId);
                targetSigs.add(nameTypeSig);
                if (bodySig != null) {
                    targetSigs.add(bodySig);
                }
                importedCount++;

                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("sourcePath", sourceFile.toString());
                row.put("id", parsed.id);
                row.put("name", parsed.name);
                row.put("type", parsed.type);
                row.put("scope", resolvedScope);
                row.put("status", dryRun ? "would_import" : "imported");
                filesReport.add(row);
            }

            if (!dryRun) {
                if (globalTouched) {
                    rebuildIndexLocked(globalMemoryDir, SCOPE_GLOBAL);
                }
                if (projectTouched) {
                    rebuildIndexLocked(projectMemoryDir, SCOPE_PROJECT);
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("importedCount", Integer.valueOf(importedCount));
        out.put("skippedCount", Integer.valueOf(skippedCount));
        out.put("dryRun", Boolean.valueOf(dryRun));
        out.put("files", filesReport);
        return out;
    }

    /**
     * Called by {@link HarnessDreamEngine} during consolidation to deduplicate categorized
     * memories in both global and project scopes and rebuild both {@code MEMORY.md} indexes.
     */
    Map<String, Object> consolidateAndRebuild() {
        return consolidateAndRebuild(isForbidGlobalMemory());
    }

    Map<String, Object> consolidateAndRebuild(boolean forbidGlobal) {
        boolean skipGlobal = forbidGlobal || isForbidGlobalMemory();
        int deduplicatedGlobal = 0, deduplicatedProject = 0, globalCount = 0, projectCount = 0, globalIndexLines = 0, projectIndexLines = 0;

        synchronized (lock) {
            if (!skipGlobal) {
                deduplicatedGlobal = deduplicateDirLocked(globalMemoryDir, SCOPE_GLOBAL);
            }
            deduplicatedProject = deduplicateDirLocked(projectMemoryDir, SCOPE_PROJECT);

            List<MemoryEntry> globals = loadEntriesInDirLocked(globalMemoryDir, SCOPE_GLOBAL);
            List<MemoryEntry> projects = loadEntriesInDirLocked(projectMemoryDir, SCOPE_PROJECT);
            globalCount = globals.size();
            projectCount = projects.size();

            if (!skipGlobal) {
                try { if (Files.isDirectory(globalMemoryDir) || !globals.isEmpty()) globalIndexLines = rebuildIndexLocked(globalMemoryDir, SCOPE_GLOBAL); } catch (IOException ignored) { }
            }
            try { if (Files.isDirectory(projectMemoryDir) || !projects.isEmpty()) projectIndexLines = rebuildIndexLocked(projectMemoryDir, SCOPE_PROJECT); } catch (IOException ignored) { }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("deduplicatedCount", Integer.valueOf(deduplicatedGlobal + deduplicatedProject));
        out.put("deduplicatedGlobal", Integer.valueOf(deduplicatedGlobal));
        out.put("deduplicatedProject", Integer.valueOf(deduplicatedProject));
        out.put("globalCount", Integer.valueOf(globalCount));
        out.put("projectCount", Integer.valueOf(projectCount));
        out.put("globalIndexLines", Integer.valueOf(globalIndexLines));
        out.put("projectIndexLines", Integer.valueOf(projectIndexLines));
        out.put("forbidGlobalMemory", Boolean.valueOf(skipGlobal));
        out.put("globalWriteSkipped", Boolean.valueOf(skipGlobal));
        return out;
    }

    /**
     * Builds a clean session context snippet from both Global and Project {@code MEMORY.md}
     * indexes for injection into the active session prompt context.
     */
    String buildSessionContextExcerpt(int maxChars) {
        String globalIdx;
        String projectIdx;
        synchronized (lock) {
            globalIdx = readFileTrimmedQuietly(getGlobalIndexFile());
            projectIdx = readFileTrimmedQuietly(getProjectIndexFile());
        }
        if (isBlank(globalIdx) && isBlank(projectIdx)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<memory_index>\n");
        if (!isBlank(globalIdx)) {
            sb.append("## Global Memory Index (").append(globalMemoryDir).append(")\n");
            sb.append(globalIdx).append("\n\n");
        }
        if (!isBlank(projectIdx)) {
            sb.append("## Project Memory Index (").append(projectMemoryDir).append(")\n");
            sb.append(projectIdx).append("\n");
        }
        sb.append("</memory_index>");
        String full = sb.toString().trim();
        if (maxChars > 0 && full.length() > maxChars) {
            return full.substring(0, maxChars) + "\n...[truncated]\n</memory_index>";
        }
        return full;
    }

    int rebuildIndex(String scope) throws IOException {
        synchronized (lock) {
            if (SCOPE_GLOBAL.equalsIgnoreCase(scope)) {
                return rebuildIndexLocked(globalMemoryDir, SCOPE_GLOBAL);
            }
            return rebuildIndexLocked(projectMemoryDir, SCOPE_PROJECT);
        }
    }

    private int deduplicateDirLocked(Path dir, String scope) {
        if (dir == null || !Files.isDirectory(dir)) {
            return 0;
        }
        List<MemoryEntry> entries = loadEntriesInDirLocked(dir, scope);
        if (entries.size() <= 1) {
            return 0;
        }
        // Sort newest-first so we keep the most recent copy when deduplicating
        Collections.sort(entries, new Comparator<MemoryEntry>() {
            @Override
            public int compare(MemoryEntry a, MemoryEntry b) {
                int cmp = safeCompareDesc(a.modified, b.modified);
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(b.fileLastModifiedMs, a.fileLastModifiedMs);
            }
        });
        Set<String> seenNameType = new HashSet<String>();
        Set<String> seenBodies = new HashSet<String>();
        int removed = 0;
        for (MemoryEntry entry : entries) {
            String ntSig = buildNameTypeSignature(entry.type, entry.name);
            String bodySig = buildBodySignature(entry.content);
            boolean isDup = !seenNameType.add(ntSig) || (bodySig != null && !seenBodies.add(bodySig));
            if (isDup && entry.path != null) {
                try {
                    if (Files.deleteIfExists(Paths.get(entry.path))) {
                        removed++;
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return removed;
    }

    private int rebuildIndexLocked(Path dir, String scope) throws IOException {
        Files.createDirectories(dir);
        List<MemoryEntry> entries = loadEntriesInDirLocked(dir, scope);
        Collections.sort(entries, new Comparator<MemoryEntry>() {
            @Override
            public int compare(MemoryEntry a, MemoryEntry b) {
                int ordA = typeOrder(a.type);
                int ordB = typeOrder(b.type);
                if (ordA != ordB) {
                    return Integer.compare(ordA, ordB);
                }
                int modCmp = safeCompareDesc(a.modified, b.modified);
                if (modCmp != 0) {
                    return modCmp;
                }
                return safeString(a.name).compareToIgnoreCase(safeString(b.name));
            }
        });

        String headerTitle = SCOPE_GLOBAL.equals(scope)
                ? "# AI4J Global Memory Index"
                : "# AI4J Project Memory Index";

        List<String> lines = new ArrayList<String>();
        lines.add(headerTitle);
        lines.add("");
        int byteCount = utf8Length(headerTitle) + 2; // "\n\n"

        String truncationNotice = "<!-- Truncated to stay within 200-line / 25KB MEMORY.md budget -->";
        int noticeReserveBytes = utf8Length(truncationNotice) + 1;
        boolean truncated = false;

        for (MemoryEntry entry : entries) {
            String line = formatIndexLine(entry);
            int lineBytes = utf8Length(line) + 1;
            if (lines.size() >= MAX_INDEX_LINES - 1
                    || (byteCount + lineBytes + noticeReserveBytes) > MAX_INDEX_BYTES) {
                truncated = true;
                break;
            }
            lines.add(line);
            byteCount += lineBytes;
        }
        if (truncated) {
            if (lines.size() < MAX_INDEX_LINES && (byteCount + noticeReserveBytes) <= MAX_INDEX_BYTES) {
                lines.add(truncationNotice);
            }
        }

        StringBuilder rendered = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                rendered.append('\n');
            }
            rendered.append(lines.get(i));
        }
        if (lines.size() > 0) {
            rendered.append('\n');
        }
        byte[] bytes = rendered.toString().getBytes(StandardCharsets.UTF_8);
        Path indexFile = dir.resolve(MEMORY_INDEX_FILENAME);
        Files.write(indexFile, bytes);
        return lines.size();
    }

    private static String formatIndexLine(MemoryEntry entry) {
        String name = escapeMarkdownBrackets(firstNonBlank(entry.name, entry.id));
        String file = firstNonBlank(entry.filename, entry.id + ".md");
        String type = firstNonBlank(entry.type, TYPE_PROJECT);
        String desc = firstNonBlank(entry.description, summarizeFirstLine(entry.content, ""));
        desc = desc.replace('\r', ' ').replace('\n', ' ').trim();
        if (desc.length() > 140) {
            desc = desc.substring(0, 140).trim() + "...";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("- [").append(name).append("](").append(file).append(")");
        sb.append(" [").append(type).append("]");
        if (!desc.isEmpty()) {
            sb.append(" — ").append(desc);
        }
        return sb.toString();
    }

    private List<MemoryEntry> loadEntriesInDirLocked(Path dir, String defaultScope) {
        List<MemoryEntry> entries = new ArrayList<MemoryEntry>();
        if (dir == null || !Files.isDirectory(dir)) {
            return entries;
        }
        List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path p : stream) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                Path fn = p.getFileName();
                if (fn != null && MEMORY_INDEX_FILENAME.equalsIgnoreCase(fn.toString())) {
                    continue;
                }
                files.add(p);
            }
        } catch (IOException ignored) {
            return entries;
        }
        Collections.sort(files, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                Path fa = a == null ? null : a.getFileName();
                Path fb = b == null ? null : b.getFileName();
                String sa = fa == null ? "" : fa.toString();
                String sb = fb == null ? "" : fb.toString();
                return sa.compareToIgnoreCase(sb);
            }
        });
        for (Path file : files) {
            MemoryEntry parsed = parseMemoryFile(file, defaultScope);
            if (parsed != null) {
                entries.add(parsed);
            }
        }
        return entries;
    }

    private boolean deleteInDirLocked(Path dir, String safeId) throws IOException {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        Path candidate = dir.resolve(safeId + ".md").toAbsolutePath().normalize();
        if (!candidate.startsWith(dir)) {
            return false;
        }
        return Files.deleteIfExists(candidate);
    }

    private List<Path> discoverClaudeMemoryFiles() {
        List<Path> found = new ArrayList<Path>();
        if (claudeProjectsDir == null || !Files.isDirectory(claudeProjectsDir)) {
            return found;
        }
        try (DirectoryStream<Path> projectDirs = Files.newDirectoryStream(claudeProjectsDir)) {
            for (Path projectDir : projectDirs) {
                if (!Files.isDirectory(projectDir)) {
                    continue;
                }
                Path memDir = projectDir.resolve("memory");
                if (!Files.isDirectory(memDir)) {
                    continue;
                }
                try (DirectoryStream<Path> mdFiles = Files.newDirectoryStream(memDir, "*.md")) {
                    for (Path md : mdFiles) {
                        if (!Files.isRegularFile(md)) {
                            continue;
                        }
                        Path fn = md.getFileName();
                        if (fn != null && MEMORY_INDEX_FILENAME.equalsIgnoreCase(fn.toString())) {
                            continue;
                        }
                        found.add(md.toAbsolutePath().normalize());
                    }
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
        Collections.sort(found, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                return a.toString().compareToIgnoreCase(b.toString());
            }
        });
        return found;
    }

    static MemoryEntry parseMemoryFile(Path file, String defaultScope) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        String raw;
        long mtime = 0L;
        try {
            raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            mtime = Files.getLastModifiedTime(file).toMillis();
        } catch (IOException ex) {
            return null;
        }
        Path fnObj = file.getFileName();
        String filename = fnObj == null ? "memory.md" : fnObj.toString();
        String baseId = filename.toLowerCase(Locale.ROOT).endsWith(".md")
                ? filename.substring(0, filename.length() - 3)
                : filename;

        ParsedFrontmatter fm = parseFrontmatter(raw);
        if (fm.body.isEmpty() && fm.topLevel.isEmpty() && fm.metadata.isEmpty()) {
            return null;
        }

        String name = firstNonBlank(fm.topLevel.get("name"), baseId);
        String description = firstNonBlank(fm.topLevel.get("description"), summarizeFirstLine(fm.body, name));
        // Read BOTH nested metadata.type AND flat type: (Claude Code compatibility)
        String rawType = firstNonBlank(fm.metadata.get("type"), fm.topLevel.get("type"));
        String rawScope = firstNonBlank(fm.metadata.get("scope"), fm.topLevel.get("scope"), defaultScope);
        String type = normalizeType(rawType, rawScope);
        String scope = SCOPE_GLOBAL.equalsIgnoreCase(defaultScope)
                ? SCOPE_GLOBAL
                : (SCOPE_GLOBAL.equalsIgnoreCase(rawScope) ? SCOPE_GLOBAL : SCOPE_PROJECT);

        MemoryEntry entry = new MemoryEntry();
        entry.id = sanitizeId(baseId);
        entry.filename = filename;
        entry.name = name;
        entry.description = description;
        entry.nodeType = firstNonBlank(fm.metadata.get("node_type"), fm.topLevel.get("node_type"), "memory");
        entry.type = type;
        entry.scope = scope;
        entry.originSessionId = firstNonBlank(fm.metadata.get("originSessionId"), fm.topLevel.get("originSessionId"));
        entry.modified = firstNonBlank(
                fm.metadata.get("modified"),
                fm.topLevel.get("modified"),
                mtime > 0L ? Instant.ofEpochMilli(mtime).toString() : Instant.now().toString()
        );
        entry.provenance = firstNonBlank(fm.metadata.get("provenance"), fm.topLevel.get("provenance"), "file");
        entry.content = fm.body;
        entry.path = file.toAbsolutePath().normalize().toString();
        entry.fileLastModifiedMs = mtime;
        return entry;
    }

    static String formatCanonicalMarkdown(MemoryEntry entry) {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("name: ").append(yamlScalar(firstNonBlank(entry.name, entry.id))).append('\n');
        sb.append("description: ").append(yamlScalar(firstNonBlank(entry.description, ""))).append('\n');
        sb.append("metadata:\n");
        sb.append("  node_type: ").append(yamlScalar(firstNonBlank(entry.nodeType, "memory"))).append('\n');
        sb.append("  type: ").append(yamlScalar(firstNonBlank(entry.type, TYPE_PROJECT))).append('\n');
        sb.append("  scope: ").append(yamlScalar(firstNonBlank(entry.scope, SCOPE_PROJECT))).append('\n');
        if (!isBlank(entry.originSessionId)) {
            sb.append("  originSessionId: ").append(yamlScalar(entry.originSessionId)).append('\n');
        }
        sb.append("  modified: ").append(yamlScalar(firstNonBlank(entry.modified, Instant.now().toString()))).append('\n');
        sb.append("  provenance: ").append(yamlScalar(firstNonBlank(entry.provenance, "user"))).append('\n');
        sb.append("---\n\n");
        if (entry.content != null && !entry.content.isEmpty()) {
            sb.append(entry.content);
            if (!entry.content.endsWith("\n")) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    static ParsedFrontmatter parseFrontmatter(String raw) {
        Map<String, String> top = new LinkedHashMap<String, String>();
        Map<String, String> meta = new LinkedHashMap<String, String>();
        if (raw == null) {
            return new ParsedFrontmatter(top, meta, "");
        }
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.startsWith("\uFEFF")) {
            normalized = normalized.substring(1);
        }
        String[] lines = normalized.split("\n", -1);
        if (lines.length < 3 || !"---".equals(lines[0].trim())) {
            return new ParsedFrontmatter(top, meta, normalized.trim());
        }
        int closingLine = -1;
        for (int i = 1; i < lines.length; i++) {
            String t = lines[i].trim();
            if ("---".equals(t) || "...".equals(t)) {
                closingLine = i;
                break;
            }
        }
        if (closingLine < 0) {
            return new ParsedFrontmatter(top, meta, normalized.trim());
        }

        boolean inMetadata = false;
        for (int i = 1; i < closingLine; i++) {
            String line = lines[i];
            if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                continue;
            }
            int indent = countLeadingSpaces(line);
            String trimmed = line.trim();
            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = trimmed.substring(0, colon).trim();
            String val = unquoteYaml(trimmed.substring(colon + 1).trim());
            if (indent == 0) {
                if ("metadata".equals(key) && val.isEmpty()) {
                    inMetadata = true;
                } else {
                    inMetadata = false;
                    top.put(key, val);
                }
            } else if (inMetadata) {
                meta.put(key, val);
            }
        }

        StringBuilder body = new StringBuilder();
        for (int i = closingLine + 1; i < lines.length; i++) {
            if (body.length() > 0) {
                body.append('\n');
            }
            body.append(lines[i]);
        }
        return new ParsedFrontmatter(top, meta, body.toString().trim());
    }

    private static String resolveImportScope(MemoryEntry entry) {
        if (SCOPE_GLOBAL.equalsIgnoreCase(entry.scope)) {
            return SCOPE_GLOBAL;
        }
        if (TYPE_USER.equalsIgnoreCase(entry.type)) {
            return SCOPE_GLOBAL;
        }
        return SCOPE_PROJECT;
    }

    private static String resolveScope(String rawScope, String normalizedType) {
        if (SCOPE_GLOBAL.equalsIgnoreCase(rawScope)) {
            return SCOPE_GLOBAL;
        }
        if (SCOPE_PROJECT.equalsIgnoreCase(rawScope)) {
            return SCOPE_PROJECT;
        }
        if (TYPE_USER.equals(normalizedType)) {
            return SCOPE_GLOBAL;
        }
        return SCOPE_PROJECT;
    }

    private static String normalizeType(String rawType, String rawScope) {
        if (!isBlank(rawType)) {
            String lower = rawType.trim().toLowerCase(Locale.ROOT);
            if (TYPE_USER.equals(lower) || TYPE_FEEDBACK.equals(lower)
                    || TYPE_PROJECT.equals(lower) || TYPE_REFERENCE.equals(lower)) {
                return lower;
            }
        }
        return SCOPE_GLOBAL.equalsIgnoreCase(rawScope) ? TYPE_USER : TYPE_PROJECT;
    }

    private static String normalizeFilter(String raw) {
        if (isBlank(raw)) {
            return "all";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean matchesType(String entryType, String filter) {
        return "all".equals(filter) || filter.equalsIgnoreCase(entryType);
    }

    private static int typeOrder(String type) {
        if (TYPE_USER.equals(type)) return 1;
        if (TYPE_FEEDBACK.equals(type)) return 2;
        if (TYPE_PROJECT.equals(type)) return 3;
        if (TYPE_REFERENCE.equals(type)) return 4;
        return 5;
    }

    private static Set<String> collectDedupeSignatures(List<MemoryEntry> entries) {
        Set<String> sigs = new HashSet<String>();
        for (MemoryEntry e : entries) {
            sigs.add(buildNameTypeSignature(e.type, e.name));
            String bodySig = buildBodySignature(e.content);
            if (bodySig != null) {
                sigs.add(bodySig);
            }
        }
        return sigs;
    }

    private static Set<String> collectIds(List<MemoryEntry> entries) {
        Set<String> ids = new HashSet<String>();
        for (MemoryEntry e : entries) {
            if (e.id != null) {
                ids.add(e.id.toLowerCase(Locale.ROOT));
            }
        }
        return ids;
    }

    private static String uniqueId(String candidate, Set<String> existingLowerIds) {
        String base = sanitizeId(candidate);
        if (!existingLowerIds.contains(base.toLowerCase(Locale.ROOT))) {
            return base;
        }
        int suffix = 2;
        while (existingLowerIds.contains((base + "-" + suffix).toLowerCase(Locale.ROOT))) {
            suffix++;
        }
        return base + "-" + suffix;
    }

    private static String buildNameTypeSignature(String type, String name) {
        return "nt:" + safeString(type).trim().toLowerCase(Locale.ROOT)
                + "|" + safeString(name).trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String buildBodySignature(String content) {
        if (isBlank(content)) {
            return null;
        }
        String norm = content.trim().replaceAll("\\s+", " ");
        return "body:" + sha256Hex(norm);
    }

    private static String sanitizeId(String raw) {
        if (isBlank(raw)) {
            return "mem-" + UUID.randomUUID().toString().substring(0, 8);
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\u4e00-\\u9fa5._-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^[-.]+|[-.]+$", "");
        if (cleaned.isEmpty() || "memory".equalsIgnoreCase(cleaned)) {
            return "mem-" + sha256Hex(raw).substring(0, 8);
        }
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64).replaceAll("-+$", "");
        }
        return cleaned.isEmpty() ? ("mem-" + sha256Hex(raw).substring(0, 8)) : cleaned;
    }

    private static String yamlScalar(String value) {
        if (value == null) {
            return "\"\"";
        }
        String singleLine = value.replace('\r', ' ').replace('\n', ' ').trim();
        if (singleLine.isEmpty()) {
            return "\"\"";
        }
        boolean needsQuotes = singleLine.contains(":")
                || singleLine.contains("#")
                || singleLine.contains("\"")
                || singleLine.contains("'")
                || singleLine.startsWith("-")
                || singleLine.startsWith("[")
                || singleLine.startsWith("{")
                || singleLine.startsWith("*")
                || singleLine.startsWith("&")
                || singleLine.startsWith("!");
        if (!needsQuotes) {
            return singleLine;
        }
        return "\"" + singleLine.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String unquoteYaml(String value) {
        if (value == null || value.length() < 2) {
            return value == null ? "" : value;
        }
        if (value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\");
        }
        if (value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        return value;
    }

    private static int countLeadingSpaces(String line) {
        int count = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') {
                count++;
            } else if (c == '\t') {
                count += 2;
            } else {
                break;
            }
        }
        return count;
    }

    private static String summarizeFirstLine(String content, String fallback) {
        if (!isBlank(content)) {
            for (String line : content.replace("\r", "").split("\n")) {
                String t = line.trim().replaceFirst("^#+\\s*", "");
                if (!t.isEmpty()) {
                    return t.length() > 120 ? t.substring(0, 120).trim() + "..." : t;
                }
            }
        }
        return fallback == null ? "" : fallback;
    }

    private static String escapeMarkdownBrackets(String text) {
        return text == null ? "" : text.replace("[", "\\[").replace("]", "\\]");
    }

    private static int countLinesQuietly(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return 0;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (raw.isEmpty()) {
                return 0;
            }
            String trimmed = raw.endsWith("\n") ? raw.substring(0, raw.length() - 1) : raw;
            if (trimmed.isEmpty()) {
                return 0;
            }
            return trimmed.split("\n", -1).length;
        } catch (IOException ignored) {
            return 0;
        }
    }

    private static String readFileTrimmedQuietly(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
            return raw.isEmpty() ? null : raw;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static int utf8Length(String s) {
        return s == null ? 0 : s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static Path resolveUserHome() { return Paths.get(System.getProperty("user.home", ".")).toAbsolutePath().normalize(); }
    private static int safeCompareDesc(String a, String b) { return (b == null ? "" : b).compareTo(a == null ? "" : a); }
    private static String safeString(String s) { return s == null ? "" : s; }
    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }
    private static String trimToNull(String s) { if (s == null) return null; String t = s.trim(); return t.isEmpty() ? null : t; }
    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) { if (!isBlank(v)) return v.trim(); }
        return null;
    }

    static final class ParsedFrontmatter {
        final Map<String, String> topLevel;
        final Map<String, String> metadata;
        final String body;

        ParsedFrontmatter(Map<String, String> topLevel, Map<String, String> metadata, String body) {
            this.topLevel = topLevel == null ? new HashMap<String, String>() : topLevel;
            this.metadata = metadata == null ? new HashMap<String, String>() : metadata;
            this.body = body == null ? "" : body;
        }
    }

    static final class MemoryEntry {
        String id;
        String filename;
        String name;
        String description;
        String nodeType;
        String type;
        String scope;
        String originSessionId;
        String modified;
        String provenance;
        String content;
        String path;
        long fileLastModifiedMs;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id);
            m.put("filename", filename);
            m.put("name", name);
            m.put("description", description);
            m.put("type", type);
            m.put("scope", scope);
            m.put("content", content);
            m.put("modified", modified);
            m.put("provenance", provenance);
            if (originSessionId != null) {
                m.put("originSessionId", originSessionId);
            }
            if (path != null) {
                m.put("path", path);
            }
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("node_type", nodeType == null ? "memory" : nodeType);
            meta.put("type", type);
            meta.put("scope", scope);
            if (originSessionId != null) {
                meta.put("originSessionId", originSessionId);
            }
            meta.put("modified", modified);
            meta.put("provenance", provenance);
            m.put("metadata", meta);
            return m;
        }
    }
}
