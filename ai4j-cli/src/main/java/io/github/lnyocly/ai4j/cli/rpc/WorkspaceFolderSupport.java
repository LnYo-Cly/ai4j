package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Helper for multi-directory workspace persistence, validation, live updates,
 * agent WorkspaceContext enrichment, and multi-root file tree/search/read.
 */
final class WorkspaceFolderSupport {

    private WorkspaceFolderSupport() {
    }

    static final class FolderEntry {
        String path;
        String alias;
        boolean writable;

        FolderEntry() {
        }

        FolderEntry(String path, String alias, boolean writable) {
            this.path = path;
            this.alias = alias;
            this.writable = writable;
        }

        FolderEntry copy() {
            return new FolderEntry(path, alias, writable);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("path", path);
            if (!isBlank(alias)) {
                m.put("alias", alias);
            }
            m.put("writable", Boolean.valueOf(writable));
            return m;
        }

        WorkspaceFolder toCodingFolder() {
            return WorkspaceFolder.builder()
                    .path(path)
                    .alias(alias)
                    .writable(writable)
                    .build();
        }
    }

    static List<FolderEntry> copyEntries(List<FolderEntry> src) {
        if (src == null || src.isEmpty()) {
            return new ArrayList<FolderEntry>();
        }
        List<FolderEntry> out = new ArrayList<FolderEntry>(src.size());
        for (FolderEntry e : src) {
            if (e != null && !isBlank(e.path)) {
                out.add(e.copy());
            }
        }
        return out;
    }

    static List<Map<String, Object>> toMapList(List<FolderEntry> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(src.size());
        for (FolderEntry e : src) {
            if (e != null && !isBlank(e.path)) {
                out.add(e.toMap());
            }
        }
        return out;
    }

    static List<Map<String, Object>> codingFoldersToMaps(List<WorkspaceFolder> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(src.size());
        for (WorkspaceFolder f : src) {
            if (f == null || isBlank(f.getPath())) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("path", f.getPath());
            if (!isBlank(f.getAlias())) {
                m.put("alias", f.getAlias());
            }
            m.put("writable", Boolean.valueOf(f.isWritable()));
            out.add(m);
        }
        return out;
    }

    static List<WorkspaceFolder> toCodingFolders(List<FolderEntry> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        List<WorkspaceFolder> out = new ArrayList<WorkspaceFolder>(src.size());
        for (FolderEntry e : src) {
            if (e != null && !isBlank(e.path)) {
                out.add(e.toCodingFolder());
            }
        }
        return out;
    }

    static List<FolderEntry> parseFolders(JsonNode node, Path primaryDir, boolean requireExisting) {
        List<FolderEntry> out = new ArrayList<FolderEntry>();
        if (node == null || !node.isArray()) {
            return out;
        }
        String primaryKey = primaryDir == null
                ? ""
                : DaemonWorkspaceSupport.canonicalWorkspaceKey(DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(primaryDir));
        Set<String> seen = new LinkedHashSet<String>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            if (item == null || item.isNull()) {
                continue;
            }
            String rawPath;
            String alias = null;
            boolean writable = false;
            if (item.isTextual()) {
                rawPath = trimToNull(item.asText());
            } else if (item.isObject()) {
                ObjectNode obj = (ObjectNode) item;
                rawPath = trimToNull(CliJson.getString(obj, "path"));
                alias = trimToNull(CliJson.getString(obj, "alias"));
                writable = obj.has("writable") && obj.get("writable").asBoolean(false);
            } else {
                continue;
            }
            if (rawPath == null) {
                continue;
            }
            Path resolved = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(rawPath));
            if (requireExisting && !Files.isDirectory(resolved)) {
                throw new IllegalArgumentException("Additional folder does not exist: " + resolved);
            }
            String key = DaemonWorkspaceSupport.canonicalWorkspaceKey(resolved);
            if (key.equals(primaryKey) || !seen.add(key)) {
                continue;
            }
            out.add(new FolderEntry(resolved.toString(), alias, writable));
        }
        return out;
    }

    static WorkspaceContext applyFoldersToContext(WorkspaceContext base, List<WorkspaceFolder> folders) {
        if (base == null || folders == null || folders.isEmpty()) {
            return base;
        }
        List<String> readRoots = new ArrayList<String>();
        if (base.getAllowedReadRoots() != null) {
            readRoots.addAll(base.getAllowedReadRoots());
        }
        List<String> writeRoots = new ArrayList<String>();
        if (base.getAdditionalWritableRoots() != null) {
            writeRoots.addAll(base.getAdditionalWritableRoots());
        }
        List<WorkspaceFolder> attached = new ArrayList<WorkspaceFolder>();
        for (WorkspaceFolder folder : folders) {
            Path p = folder == null ? null : folder.resolvePath();
            if (p == null) {
                continue;
            }
            String normalized = p.toString();
            attached.add(WorkspaceFolder.builder()
                    .path(normalized)
                    .alias(folder.getAlias())
                    .writable(folder.isWritable())
                    .build());
            if (!readRoots.contains(normalized)) {
                readRoots.add(normalized);
            }
            if (folder.isWritable() && !writeRoots.contains(normalized)) {
                writeRoots.add(normalized);
            }
        }
        return base.toBuilder()
                .allowedReadRoots(readRoots)
                .additionalWritableRoots(writeRoots)
                .additionalFolders(attached)
                .build();
    }

    static UpdateOutcome updateWorkspace(ObjectNode body,
                                         WorkspaceProvisioningService provisioner,
                                         Map<String, TuiBridgeService> workspaces,
                                         Path currentDefaultWorkspace,
                                         Path builtinDefault) {
        if (body == null) {
            return UpdateOutcome.error(400, "Bad Request", "Request body is required");
        }
        String rawCurrentPath = trimToNull(CliJson.getString(body, "path"));
        if (rawCurrentPath == null) {
            return UpdateOutcome.error(400, "Bad Request", "Workspace path is required");
        }
        Path currentDir = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(rawCurrentPath));
        String currentKey = DaemonWorkspaceSupport.canonicalWorkspaceKey(currentDir);
        String builtinKey = builtinDefault == null
                ? ""
                : DaemonWorkspaceSupport.canonicalWorkspaceKey(DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(builtinDefault));

        String rawPrimaryPath = trimToNull(CliJson.getString(body, "primaryPath"));
        Path nextPrimaryDir = rawPrimaryPath == null
                ? currentDir
                : DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(rawPrimaryPath));
        if (!Files.isDirectory(nextPrimaryDir)) {
            return UpdateOutcome.error(400, "Bad Request", "Primary directory does not exist: " + nextPrimaryDir);
        }
        String nextKey = DaemonWorkspaceSupport.canonicalWorkspaceKey(nextPrimaryDir);
        boolean primaryChanged = !currentKey.equals(nextKey);
        if (primaryChanged) {
            if (!builtinKey.isEmpty() && currentKey.equals(builtinKey)) {
                return UpdateOutcome.error(409, "Conflict", "Built-in default workspace primary folder cannot be changed");
            }
            if (!builtinKey.isEmpty() && nextKey.equals(builtinKey)) {
                return UpdateOutcome.error(409, "Conflict", "Built-in default workspace cannot be promoted as another workspace's primary folder");
            }
            if (provisioner.getRecord(nextPrimaryDir.toString()) != null || workspaces.containsKey(nextKey)) {
                return UpdateOutcome.error(409, "Conflict", "Target primary folder is already registered as a separate workspace: " + nextPrimaryDir);
            }
            TuiBridgeService currentLive = workspaces.get(currentKey);
            if (currentLive != null && currentLive.isBusy()) {
                return UpdateOutcome.error(409, "Conflict", "Cannot change primary folder while a turn is currently running in this workspace");
            }
        }

        List<FolderEntry> folders;
        try {
            if (body.has("additionalFolders")) {
                folders = parseFolders(body.get("additionalFolders"), nextPrimaryDir, true);
            } else {
                WorkspaceProvisioningService.WorkspaceRecord existingRec = provisioner.getRecord(currentDir.toString());
                folders = new ArrayList<FolderEntry>();
                if (existingRec != null && existingRec.additionalFolders != null) {
                    for (FolderEntry e : existingRec.additionalFolders) {
                        if (e != null && !isBlank(e.path) && !nextKey.equals(DaemonWorkspaceSupport.canonicalWorkspaceKey(
                                DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(e.path))))) {
                            folders.add(e.copy());
                        }
                    }
                }
            }
        } catch (IllegalArgumentException ex) {
            return UpdateOutcome.error(400, "Bad Request", ex.getMessage());
        }

        String customName = trimToNull(CliJson.getString(body, "name"));
        WorkspaceProvisioningService.WorkspaceRecord updated = provisioner.updateWorkspace(
                currentDir,
                nextPrimaryDir,
                customName,
                folders
        );
        List<WorkspaceFolder> codingFolders = toCodingFolders(updated.additionalFolders);

        TuiBridgeService staleService = null;
        Path replacementDefault = null;
        if (primaryChanged) {
            staleService = workspaces.remove(currentKey);
            if (currentDefaultWorkspace != null
                    && currentKey.equals(DaemonWorkspaceSupport.canonicalWorkspaceKey(
                    DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(currentDefaultWorkspace)))) {
                replacementDefault = nextPrimaryDir;
            }
        } else {
            TuiBridgeService live = workspaces.get(currentKey);
            if (live != null) {
                live.updateWorkspaceFolders(updated.name, codingFolders);
            }
        }
        return UpdateOutcome.ok(updated, codingFolders, staleService, replacementDefault, primaryChanged);
    }

    static Map<String, Object> searchFiles(Path primaryRoot,
                                           List<WorkspaceFolder> additionalFolders,
                                           final Set<String> ignoredDirs,
                                           ObjectNode params) throws IOException {
        final String query = params == null ? "" : (CliJson.getString(params, "query") == null
                ? ""
                : CliJson.getString(params, "query").trim().toLowerCase(Locale.ROOT));
        int requestedLimit = params == null ? 0 : CliJson.getIntValue(params, "limit");
        final int limit = requestedLimit > 0 ? Math.min(50, requestedLimit) : 20;
        final int maxScan = 5000;
        final List<SearchCandidate> candidates = new ArrayList<SearchCandidate>();
        final AtomicInteger scanned = new AtomicInteger(0);

        scanRoot(primaryRoot, true, null, true, query, ignoredDirs, maxScan, scanned, candidates);
        if (additionalFolders != null) {
            for (WorkspaceFolder folder : additionalFolders) {
                Path folderRoot = folder == null ? null : folder.resolvePath();
                if (folderRoot != null && Files.isDirectory(folderRoot)) {
                    scanRoot(folderRoot, false, folder.displayName(), folder.isWritable(),
                            query, ignoredDirs, maxScan, scanned, candidates);
                }
            }
        }

        Collections.sort(candidates, new Comparator<SearchCandidate>() {
            @Override
            public int compare(SearchCandidate a, SearchCandidate b) {
                if (b.score != a.score) {
                    return Integer.compare(b.score, a.score);
                }
                if (a.displayPath.length() != b.displayPath.length()) {
                    return Integer.compare(a.displayPath.length(), b.displayPath.length());
                }
                return a.displayPath.compareTo(b.displayPath);
            }
        });

        List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < candidates.size() && i < limit; i++) {
            SearchCandidate c = candidates.get(i);
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("path", c.path);
            item.put("size", Long.valueOf(c.size));
            if (c.rootName != null) {
                item.put("displayPath", c.displayPath);
                item.put("rootName", c.rootName);
                item.put("rootPath", c.rootPath);
                item.put("writable", Boolean.valueOf(c.writable));
            }
            files.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("query", query);
        result.put("files", files);
        return result;
    }

    private static void scanRoot(final Path root,
                                 final boolean isPrimary,
                                 final String rootName,
                                 final boolean writable,
                                 final String query,
                                 final Set<String> ignoredDirs,
                                 final int maxScan,
                                 final AtomicInteger scanned,
                                 final List<SearchCandidate> candidates) throws IOException {
        if (root == null || !Files.isDirectory(root) || scanned.get() >= maxScan) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (scanned.get() >= maxScan) {
                    return FileVisitResult.TERMINATE;
                }
                if (!dir.equals(root)) {
                    Path name = dir.getFileName();
                    if (name != null && ignoredDirs.contains(name.toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (root.relativize(dir).getNameCount() > 10) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (scanned.incrementAndGet() > maxScan) {
                    return FileVisitResult.TERMINATE;
                }
                String rel = root.relativize(file).toString().replace('\\', '/');
                String display = isPrimary ? rel : (rootName + "/" + rel);
                String lowerDisplay = display.toLowerCase(Locale.ROOT);
                int slash = lowerDisplay.lastIndexOf('/');
                String baseName = slash >= 0 ? lowerDisplay.substring(slash + 1) : lowerDisplay;
                int score;
                if (query.isEmpty()) {
                    score = isPrimary ? 10 : 5;
                } else if (baseName.startsWith(query)) {
                    score = isPrimary ? 100 : 95;
                } else if (baseName.contains(query)) {
                    score = isPrimary ? 70 : 65;
                } else if (lowerDisplay.contains(query)) {
                    score = isPrimary ? 40 : 35;
                } else {
                    return FileVisitResult.CONTINUE;
                }
                String openPath = isPrimary ? rel : file.toAbsolutePath().normalize().toString().replace('\\', '/');
                candidates.add(new SearchCandidate(
                        openPath,
                        display,
                        isPrimary ? null : rootName,
                        isPrimary ? null : root.toString(),
                        writable,
                        attrs == null ? 0L : attrs.size(),
                        score
                ));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static Map<String, Object> listFileTree(Path primaryRoot,
                                            List<WorkspaceFolder> additionalFolders,
                                            Set<String> ignoredDirs,
                                            ObjectNode params) throws IOException {
        String relDir = params == null ? null : trimToNull(CliJson.getString(params, "dir"));
        String rawRoot = params == null ? null : trimToNull(CliJson.getString(params, "root"));
        Path activeRoot = resolveAllowedTreeRoot(primaryRoot, additionalFolders, rawRoot);
        boolean isPrimary = activeRoot.equals(primaryRoot);

        Path baseDir;
        if (relDir == null) {
            baseDir = activeRoot;
        } else {
            Path candidate = Paths.get(relDir);
            baseDir = candidate.isAbsolute()
                    ? candidate.toAbsolutePath().normalize()
                    : activeRoot.resolve(candidate).normalize();
        }
        if (!baseDir.startsWith(activeRoot) || !Files.isDirectory(baseDir)) {
            throw new IllegalArgumentException("Invalid directory inside workspace: " + relDir);
        }

        List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(baseDir)) {
            for (Path child : stream) {
                Path fn = child.getFileName();
                if (fn == null) {
                    continue;
                }
                String name = fn.toString();
                boolean isDir = Files.isDirectory(child);
                if (isDir && ignoredDirs.contains(name)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("name", name);
                item.put("path", isPrimary
                        ? activeRoot.relativize(child).toString().replace('\\', '/')
                        : child.toAbsolutePath().normalize().toString().replace('\\', '/'));
                item.put("isDir", Boolean.valueOf(isDir));
                item.put("size", isDir ? Long.valueOf(0L) : Long.valueOf(Files.size(child)));
                if (!isPrimary) {
                    item.put("rootPath", activeRoot.toString());
                }
                entries.add(item);
            }
        }
        Collections.sort(entries, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                boolean ad = Boolean.TRUE.equals(a.get("isDir"));
                boolean bd = Boolean.TRUE.equals(b.get("isDir"));
                if (ad != bd) {
                    return ad ? -1 : 1;
                }
                return String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name")));
            }
        });
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("dir", relDir == null ? "" : relDir);
        out.put("root", activeRoot.toString());
        out.put("entries", entries);
        return out;
    }

    static Map<String, Object> readWorkspaceFile(Path primaryRoot,
                                                 List<WorkspaceFolder> additionalFolders,
                                                 ObjectNode params) throws IOException {
        String rawPath = params == null ? null : trimToNull(CliJson.getString(params, "path"));
        if (isBlank(rawPath)) {
            throw new IllegalArgumentException("path is required");
        }
        Path candidate = Paths.get(rawPath);
        Path target = candidate.isAbsolute()
                ? candidate.toAbsolutePath().normalize()
                : primaryRoot.resolve(candidate).normalize();
        boolean underPrimary = target.startsWith(primaryRoot);
        boolean underAdditional = !underPrimary && isUnderAdditionalFolders(additionalFolders, target);
        if ((!underPrimary && !underAdditional) || !Files.isRegularFile(target)) {
            throw new IllegalArgumentException("File not found in workspace: " + rawPath);
        }
        long size = Files.size(target);
        int maxBytes = 256 * 1024;
        byte[] all = Files.readAllBytes(target);
        boolean truncated = all.length > maxBytes;
        String content = new String(all, 0, Math.min(all.length, maxBytes), StandardCharsets.UTF_8);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", underPrimary
                ? primaryRoot.relativize(target).toString().replace('\\', '/')
                : target.toString().replace('\\', '/'));
        out.put("size", Long.valueOf(size));
        out.put("truncated", Boolean.valueOf(truncated));
        out.put("content", content);
        return out;
    }

    private static Path resolveAllowedTreeRoot(Path primaryRoot,
                                               List<WorkspaceFolder> additionalFolders,
                                               String rawRoot) {
        if (isBlank(rawRoot)) {
            return primaryRoot;
        }
        Path requested = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(rawRoot));
        String reqKey = DaemonWorkspaceSupport.canonicalWorkspaceKey(requested);
        if (reqKey.equals(DaemonWorkspaceSupport.canonicalWorkspaceKey(primaryRoot))) {
            return primaryRoot;
        }
        if (additionalFolders != null) {
            for (WorkspaceFolder folder : additionalFolders) {
                Path fp = folder == null ? null : folder.resolvePath();
                if (fp != null && reqKey.equals(DaemonWorkspaceSupport.canonicalWorkspaceKey(
                        DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(fp)))) {
                    return fp;
                }
            }
        }
        throw new IllegalArgumentException("Directory root is not attached to this workspace: " + rawRoot);
    }

    private static boolean isUnderAdditionalFolders(List<WorkspaceFolder> additionalFolders, Path target) {
        if (additionalFolders == null || target == null) {
            return false;
        }
        for (WorkspaceFolder folder : additionalFolders) {
            Path fp = folder == null ? null : folder.resolvePath();
            if (fp != null && target.startsWith(fp)) {
                return true;
            }
        }
        return false;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class SearchCandidate {
        final String path;
        final String displayPath;
        final String rootName;
        final String rootPath;
        final boolean writable;
        final long size;
        final int score;

        SearchCandidate(String path, String displayPath, String rootName, String rootPath,
                        boolean writable, long size, int score) {
            this.path = path;
            this.displayPath = displayPath;
            this.rootName = rootName;
            this.rootPath = rootPath;
            this.writable = writable;
            this.size = size;
            this.score = score;
        }
    }

    static final class UpdateOutcome {
        final int errorStatus;
        final String errorReason;
        final String errorMessage;
        final WorkspaceProvisioningService.WorkspaceRecord updatedRecord;
        final List<WorkspaceFolder> codingFolders;
        final TuiBridgeService staleService;
        final Path replacementDefaultWorkspace;
        final boolean primaryChanged;

        private UpdateOutcome(int errorStatus,
                              String errorReason,
                              String errorMessage,
                              WorkspaceProvisioningService.WorkspaceRecord updatedRecord,
                              List<WorkspaceFolder> codingFolders,
                              TuiBridgeService staleService,
                              Path replacementDefaultWorkspace,
                              boolean primaryChanged) {
            this.errorStatus = errorStatus;
            this.errorReason = errorReason;
            this.errorMessage = errorMessage;
            this.updatedRecord = updatedRecord;
            this.codingFolders = codingFolders;
            this.staleService = staleService;
            this.replacementDefaultWorkspace = replacementDefaultWorkspace;
            this.primaryChanged = primaryChanged;
        }

        static UpdateOutcome error(int status, String reason, String message) {
            return new UpdateOutcome(status, reason, message, null, Collections.<WorkspaceFolder>emptyList(), null, null, false);
        }

        static UpdateOutcome ok(WorkspaceProvisioningService.WorkspaceRecord rec,
                                List<WorkspaceFolder> codingFolders,
                                TuiBridgeService staleService,
                                Path replacementDefaultWorkspace,
                                boolean primaryChanged) {
            return new UpdateOutcome(0, null, null, rec, codingFolders, staleService, replacementDefaultWorkspace, primaryChanged);
        }

        boolean hasError() {
            return errorStatus > 0;
        }
    }
}
