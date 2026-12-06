package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Safe directory scanner and lightweight incremental diff detector for Linked Folder knowledge sets.
 *
 * <p>Enforces built-in safety ignores ({@code .git}, {@code node_modules}, {@code target},
 * {@code build}, {@code dist}, {@code .harness}, {@code .worktrees}, binary files, and files
 * exceeding 20 MiB) in addition to {@code .gitignore} rules, and detects added/modified/deleted
 * files via fast {@code mtime}/{@code size} + {@code sha256} verification.</p>
 */
public final class LinkedFolderScanner {

    public static final long DEFAULT_MAX_FILE_BYTES = 20L * 1024L * 1024L;

    private static final Set<String> BUILTIN_IGNORED_DIRS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    ".git", "node_modules", "target", "build", "dist", ".harness", ".worktrees",
                    ".idea", ".vscode", ".gradle", "__pycache__", "out", ".next", ".nuxt", "vendor", ".ai4j",
                    ".obsidian", ".trash"
            ))
    );

    public static boolean isObsidianVault(Path rootDir) {
        return rootDir != null && Files.isDirectory(rootDir.resolve(".obsidian"));
    }

    private static final Set<String> BINARY_EXTENSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "class", "jar", "war", "ear", "exe", "dll", "so", "dylib", "o", "a", "obj", "bin",
                    "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "png", "jpg", "jpeg", "gif",
                    "webp", "bmp", "ico", "mp3", "wav", "ogg", "mp4", "mov", "avi", "mkv", "wasm", "pyc"
            ))
    );

    private final long maxFileBytes;

    public LinkedFolderScanner() {
        this(DEFAULT_MAX_FILE_BYTES);
    }

    public LinkedFolderScanner(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes <= 0L ? DEFAULT_MAX_FILE_BYTES : maxFileBytes;
    }

    public ScanDiff scanDiff(Path rootDir,
                             Path workspaceRoot,
                             Map<String, KnowledgeDatasetModels.FileFingerprint> previousManifest) throws IOException {
        if (rootDir == null || !Files.isDirectory(rootDir)) {
            throw new IllegalArgumentException("Linked folder does not exist: " + rootDir);
        }
        final Path normalizedRoot = rootDir.toAbsolutePath().normalize();
        final String wsRelPrefix = resolveWorkspaceRelativePrefix(normalizedRoot, workspaceRoot);
        final List<IgnoreRule> rules = loadGitIgnoreRules(normalizedRoot, workspaceRoot, wsRelPrefix);
        final Map<String, KnowledgeDatasetModels.FileFingerprint> prev = previousManifest == null
                ? Collections.<String, KnowledgeDatasetModels.FileFingerprint>emptyMap()
                : previousManifest;

        final Map<String, ScannedFile> currentFiles = new LinkedHashMap<String, ScannedFile>();
        final Map<Path, Integer> nestedRuleRestoreSizes = new LinkedHashMap<Path, Integer>();
        final int[] skipped = new int[]{0};

        Files.walkFileTree(normalizedRoot, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(normalizedRoot)) {
                    return FileVisitResult.CONTINUE;
                }
                Path nameObj = dir.getFileName();
                String dirName = nameObj == null ? "" : nameObj.toString();
                if (BUILTIN_IGNORED_DIRS.contains(dirName)) {
                    skipped[0]++;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (Files.isRegularFile(dir.resolve(ObsidianWikiMirrorService.SENTINEL_FILE))) {
                    skipped[0]++;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                String relDir = normalizedRoot.relativize(dir).toString().replace('\\', '/');
                if (isIgnoredByGitIgnore(relDir, true, rules, wsRelPrefix)) {
                    skipped[0]++;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                // Load nested .gitignore if present and restore rule stack when leaving dir
                Path nestedIgnore = dir.resolve(".gitignore");
                if (Files.isRegularFile(nestedIgnore)) {
                    nestedRuleRestoreSizes.put(dir, Integer.valueOf(rules.size()));
                    rules.addAll(parseGitIgnoreFile(nestedIgnore, relDir + "/", false));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                Integer restoreSize = nestedRuleRestoreSizes.remove(dir);
                if (restoreSize != null) {
                    int target = restoreSize.intValue();
                    while (rules.size() > target) {
                        rules.remove(rules.size() - 1);
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs == null || !attrs.isRegularFile()) {
                    return FileVisitResult.CONTINUE;
                }
                Path nameObj = file.getFileName();
                String fileName = nameObj == null ? "" : nameObj.toString();
                if (".gitignore".equals(fileName) || ".DS_Store".equals(fileName)) {
                    return FileVisitResult.CONTINUE;
                }
                String relPath = normalizedRoot.relativize(file).toString().replace('\\', '/');
                if (isIgnoredByGitIgnore(relPath, false, rules, wsRelPrefix)) {
                    skipped[0]++;
                    return FileVisitResult.CONTINUE;
                }
                long size = attrs.size();
                if (size <= 0L || size > maxFileBytes) {
                    skipped[0]++;
                    return FileVisitResult.CONTINUE;
                }
                String ext = DocumentParserLoaderAdapter.extractExtension(fileName);
                if (BINARY_EXTENSIONS.contains(ext) || !DocumentParserLoaderAdapter.isSupportedExtension(ext)) {
                    skipped[0]++;
                    return FileVisitResult.CONTINUE;
                }
                if (!DocumentParserService.isDocumentExtension(ext) && isBinaryHead(file)) {
                    skipped[0]++;
                    return FileVisitResult.CONTINUE;
                }
                long mtime = attrs.lastModifiedTime().toMillis();
                currentFiles.put(relPath, new ScannedFile(relPath, file, mtime, size));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                skipped[0]++;
                return FileVisitResult.CONTINUE;
            }
        });

        List<ScannedFile> added = new ArrayList<ScannedFile>();
        List<ScannedFile> modified = new ArrayList<ScannedFile>();
        List<String> unchanged = new ArrayList<String>();
        List<String> deleted = new ArrayList<String>();

        for (ScannedFile current : currentFiles.values()) {
            KnowledgeDatasetModels.FileFingerprint old = prev.get(current.relativePath);
            if (old == null) {
                current.sha256 = sha256File(current.absolutePath);
                added.add(current);
                continue;
            }
            if (old.sizeBytes == current.sizeBytes && old.mtimeMs == current.mtimeMs && old.sha256 != null) {
                current.sha256 = old.sha256;
                unchanged.add(current.relativePath);
                continue;
            }
            String actualHash = sha256File(current.absolutePath);
            current.sha256 = actualHash;
            if (old.sha256 != null && old.sha256.equals(actualHash)) {
                unchanged.add(current.relativePath);
            } else {
                modified.add(current);
            }
        }

        for (String oldRel : prev.keySet()) {
            if (!currentFiles.containsKey(oldRel)) {
                deleted.add(oldRel);
            }
        }
        Collections.sort(deleted);
        Collections.sort(unchanged);
        return new ScanDiff(added, modified, deleted, unchanged, skipped[0]);
    }

    private static String resolveWorkspaceRelativePrefix(Path linkedRoot, Path workspaceRoot) {
        if (workspaceRoot == null || linkedRoot == null) {
            return null;
        }
        Path absWs = workspaceRoot.toAbsolutePath().normalize();
        if (!linkedRoot.startsWith(absWs) || absWs.equals(linkedRoot)) {
            return null;
        }
        String rel = absWs.relativize(linkedRoot).toString().replace('\\', '/');
        return rel.isEmpty() ? null : rel;
    }

    private static List<IgnoreRule> loadGitIgnoreRules(Path linkedRoot, Path workspaceRoot, String wsRelPrefix) {
        List<IgnoreRule> rules = new ArrayList<IgnoreRule>();
        if (workspaceRoot != null && wsRelPrefix != null) {
            Path absWs = workspaceRoot.toAbsolutePath().normalize();
            Path wsIgnore = absWs.resolve(".gitignore");
            if (Files.isRegularFile(wsIgnore)) {
                rules.addAll(parseGitIgnoreFile(wsIgnore, "", true));
            }
        }
        Path rootIgnore = linkedRoot.resolve(".gitignore");
        if (Files.isRegularFile(rootIgnore)) {
            rules.addAll(parseGitIgnoreFile(rootIgnore, "", false));
        }
        return rules;
    }

    private static List<IgnoreRule> parseGitIgnoreFile(Path ignoreFile, String prefixDir, boolean matchWorkspaceRel) {
        List<IgnoreRule> rules = new ArrayList<IgnoreRule>();
        try {
            List<String> lines = Files.readAllLines(ignoreFile, StandardCharsets.UTF_8);
            for (String rawLine : lines) {
                if (rawLine == null) {
                    continue;
                }
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                boolean negated = false;
                if (line.startsWith("!")) {
                    negated = true;
                    line = line.substring(1).trim();
                    if (line.isEmpty()) {
                        continue;
                    }
                }
                boolean dirOnly = line.endsWith("/");
                if (dirOnly) {
                    line = line.substring(0, line.length() - 1);
                }
                boolean anchored = line.startsWith("/");
                if (anchored) {
                    line = line.substring(1);
                }
                if (line.isEmpty()) {
                    continue;
                }
                boolean anchoredToPrefix = anchored || line.contains("/");
                Pattern regex = compileGlobPattern(prefixDir, line, anchoredToPrefix, false);
                Pattern dirChildrenRegex = dirOnly
                        ? compileGlobPattern(prefixDir, line, anchoredToPrefix, true)
                        : null;
                rules.add(new IgnoreRule(regex, dirChildrenRegex, negated, dirOnly, matchWorkspaceRel));
            }
        } catch (IOException ignored) {
        }
        return rules;
    }

    private static Pattern compileGlobPattern(String prefixDir,
                                              String glob,
                                              boolean anchoredToPrefix,
                                              boolean childrenOnly) {
        StringBuilder sb = new StringBuilder();
        sb.append('^');
        if (prefixDir != null && !prefixDir.isEmpty()) {
            sb.append(Pattern.quote(prefixDir));
        }
        if (!anchoredToPrefix) {
            sb.append("(?:.*/)?");
        }
        int i = 0;
        while (i < glob.length()) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    sb.append(".*");
                    i += 2;
                    if (i < glob.length() && glob.charAt(i) == '/') {
                        sb.append("(?:/)?");
                        i++;
                    }
                } else {
                    sb.append("[^/]*");
                    i++;
                }
            } else if (c == '?') {
                sb.append("[^/]");
                i++;
            } else if ("\\.[]{}()+-^$|".indexOf(c) >= 0) {
                sb.append('\\').append(c);
                i++;
            } else {
                sb.append(c);
                i++;
            }
        }
        sb.append(childrenOnly ? "/.*" : "(?:$|/.*)");
        return Pattern.compile(sb.toString());
    }

    private static boolean isIgnoredByGitIgnore(String relativePath,
                                                boolean isDir,
                                                List<IgnoreRule> rules,
                                                String wsRelPrefix) {
        if (rules == null || rules.isEmpty()) {
            return false;
        }
        String normalized = relativePath.replace('\\', '/');
        String wsNormalized = wsRelPrefix == null ? normalized : (wsRelPrefix + "/" + normalized);
        boolean ignored = false;
        for (IgnoreRule rule : rules) {
            String candidate = rule.matchWorkspaceRel ? wsNormalized : normalized;
            if (rule.dirOnly && !isDir) {
                if (rule.dirChildrenPattern != null && rule.dirChildrenPattern.matcher(candidate).matches()) {
                    ignored = !rule.negated;
                }
                continue;
            }
            if (rule.pattern.matcher(candidate).matches()) {
                ignored = !rule.negated;
            }
        }
        return ignored;
    }

    private static boolean isBinaryHead(Path file) {
        byte[] buf = new byte[2048];
        try (InputStream in = Files.newInputStream(file)) {
            int n = in.read(buf);
            if (n <= 0) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                if (buf[i] == 0) {
                    return true;
                }
            }
            return false;
        } catch (IOException ex) {
            return true;
        }
    }

    private static String sha256File(Path file) throws IOException {
        return DocumentParserService.sha256Hex(Files.readAllBytes(file));
    }

    private static final class IgnoreRule {
        final Pattern pattern;
        final Pattern dirChildrenPattern;
        final boolean negated;
        final boolean dirOnly;
        final boolean matchWorkspaceRel;

        IgnoreRule(Pattern pattern,
                   Pattern dirChildrenPattern,
                   boolean negated,
                   boolean dirOnly,
                   boolean matchWorkspaceRel) {
            this.pattern = pattern;
            this.dirChildrenPattern = dirChildrenPattern;
            this.negated = negated;
            this.dirOnly = dirOnly;
            this.matchWorkspaceRel = matchWorkspaceRel;
        }
    }

    public static final class ScannedFile {
        public final String relativePath;
        public final Path absolutePath;
        public final long mtimeMs;
        public final long sizeBytes;
        public String sha256;

        public ScannedFile(String relativePath, Path absolutePath, long mtimeMs, long sizeBytes) {
            this.relativePath = relativePath;
            this.absolutePath = absolutePath;
            this.mtimeMs = mtimeMs;
            this.sizeBytes = sizeBytes;
        }
    }

    public static final class ScanDiff {
        public final List<ScannedFile> added;
        public final List<ScannedFile> modified;
        public final List<String> deleted;
        public final List<String> unchanged;
        public final int skippedCount;

        public ScanDiff(List<ScannedFile> added,
                        List<ScannedFile> modified,
                        List<String> deleted,
                        List<String> unchanged,
                        int skippedCount) {
            this.added = added;
            this.modified = modified;
            this.deleted = deleted;
            this.unchanged = unchanged;
            this.skippedCount = skippedCount;
        }

        public int dirtyCount() {
            return added.size() + modified.size() + deleted.size();
        }
    }
}
