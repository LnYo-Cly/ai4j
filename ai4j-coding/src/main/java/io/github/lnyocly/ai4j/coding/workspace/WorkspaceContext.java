package io.github.lnyocly.ai4j.coding.workspace;

import io.github.lnyocly.ai4j.coding.skill.CodingSkillDescriptor;
import io.github.lnyocly.ai4j.coding.prompt.CodingPromptDescriptor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WorkspaceContext {

    public enum WriteProtectionKind {
        NONE,
        CONTROL_PLANE,
        CUSTOM_POLICY
    }

    private static final Set<String> DEFAULT_CONTROL_PLANE_DIRS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(".git", ".ai4j", ".harness", ".worktrees"))
    );

    private static final Set<String> DEFAULT_SEARCH_ONLY_EXCLUDES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("target", "node_modules", ".idea", ".tmp", "dist", "build"))
    );

    @Builder.Default
    private String rootPath = Paths.get(".").toAbsolutePath().normalize().toString();

    @Builder.Default
    private List<String> excludedPaths = defaultExcludedPaths();

    /**
     * Optional explicit write-protection rules (segment names or globs).
     * When {@code null} (default), writes are blocked only for internal control-plane
     * directories ({@link #defaultProtectedWritePaths()}) plus any non-build-noise
     * custom rules explicitly appended to {@link #excludedPaths}.
     */
    private List<String> protectedWritePaths;

    @Builder.Default
    private boolean allowOutsideWorkspace = false;

    private String description;

    @Builder.Default
    private List<String> skillDirectories = new ArrayList<String>();

    @Builder.Default
    private List<String> allowedReadRoots = new ArrayList<String>();

    @Builder.Default
    private List<String> additionalWritableRoots = new ArrayList<String>();

    @Builder.Default
    private List<WorkspaceFolder> additionalFolders = new ArrayList<WorkspaceFolder>();

    @Builder.Default
    private List<CodingSkillDescriptor> availableSkills = new ArrayList<CodingSkillDescriptor>();

    @Builder.Default
    private List<CodingPromptDescriptor> availablePrompts = new ArrayList<CodingPromptDescriptor>();

    public Path getRoot() {
        return Paths.get(rootPath).toAbsolutePath().normalize();
    }

    public Path resolveWorkspacePath(String path) {
        Path root = getRoot();
        if (isBlank(path)) {
            return root;
        }
        Path candidate = Paths.get(path);
        if (!candidate.isAbsolute()) {
            candidate = root.resolve(path);
        }
        candidate = candidate.toAbsolutePath().normalize();
        if (allowOutsideWorkspace || findContainingWritableRoot(candidate) != null) {
            return candidate;
        }
        WorkspaceFolder readOnlyFolder = findReadOnlyAdditionalFolder(candidate);
        if (readOnlyFolder != null) {
            throw new IllegalArgumentException(
                    "Path is inside a read-only reference folder (" + readOnlyFolder.displayName() + "): " + path
                            + ". Inspect it for reference, or enable write access for this folder in workspace settings.");
        }
        throw new IllegalArgumentException("Path escapes workspace root: " + path);
    }

    public Path resolveReadablePath(String path) {
        Path root = getRoot();
        if (isBlank(path)) {
            return root;
        }
        Path candidate = Paths.get(path);
        if (!candidate.isAbsolute()) {
            candidate = root.resolve(path);
        }
        candidate = candidate.toAbsolutePath().normalize();
        if (allowOutsideWorkspace || findContainingRoot(candidate) != null) {
            return candidate;
        }
        throw new IllegalArgumentException("Path escapes workspace root: " + path);
    }

    public List<Path> getAllowedReadRootPaths() {
        Set<Path> unique = new LinkedHashSet<Path>();
        if (allowedReadRoots != null) {
            for (String allowedReadRoot : allowedReadRoots) {
                if (!isBlank(allowedReadRoot)) {
                    unique.add(Paths.get(allowedReadRoot).toAbsolutePath().normalize());
                }
            }
        }
        if (additionalFolders != null) {
            for (WorkspaceFolder folder : additionalFolders) {
                Path resolved = folder == null ? null : folder.resolvePath();
                if (resolved != null) {
                    unique.add(resolved);
                }
            }
        }
        if (additionalWritableRoots != null) {
            for (String writableRoot : additionalWritableRoots) {
                if (!isBlank(writableRoot)) {
                    unique.add(Paths.get(writableRoot).toAbsolutePath().normalize());
                }
            }
        }
        return unique.isEmpty() ? Collections.<Path>emptyList() : new ArrayList<Path>(unique);
    }

    public List<Path> getAdditionalWritableRootPaths() {
        Set<Path> unique = new LinkedHashSet<Path>();
        if (additionalWritableRoots != null) {
            for (String writableRoot : additionalWritableRoots) {
                if (!isBlank(writableRoot)) {
                    unique.add(Paths.get(writableRoot).toAbsolutePath().normalize());
                }
            }
        }
        if (additionalFolders != null) {
            for (WorkspaceFolder folder : additionalFolders) {
                if (folder != null && folder.isWritable()) {
                    Path resolved = folder.resolvePath();
                    if (resolved != null) {
                        unique.add(resolved);
                    }
                }
            }
        }
        return unique.isEmpty() ? Collections.<Path>emptyList() : new ArrayList<Path>(unique);
    }

    public Path findContainingWritableRoot(Path absolutePath) {
        if (absolutePath == null) {
            return null;
        }
        Path normalized = absolutePath.toAbsolutePath().normalize();
        Path root = getRoot();
        if (normalized.startsWith(root)) {
            return root;
        }
        for (Path writableRoot : getAdditionalWritableRootPaths()) {
            if (normalized.startsWith(writableRoot)) {
                return writableRoot;
            }
        }
        return null;
    }

    public Path findContainingRoot(Path absolutePath) {
        if (absolutePath == null) {
            return null;
        }
        Path normalized = absolutePath.toAbsolutePath().normalize();
        Path writable = findContainingWritableRoot(normalized);
        if (writable != null) {
            return writable;
        }
        for (Path allowedRoot : getAllowedReadRootPaths()) {
            if (normalized.startsWith(allowedRoot)) {
                return allowedRoot;
            }
        }
        return null;
    }

    public WorkspaceFolder findReadOnlyAdditionalFolder(Path absolutePath) {
        if (absolutePath == null || additionalFolders == null || additionalFolders.isEmpty()) {
            return null;
        }
        Path normalized = absolutePath.toAbsolutePath().normalize();
        for (WorkspaceFolder folder : additionalFolders) {
            if (folder == null || folder.isWritable()) {
                continue;
            }
            Path resolved = folder.resolvePath();
            if (resolved != null && normalized.startsWith(resolved)) {
                return folder;
            }
        }
        return null;
    }

    /**
     * Search/scan exclusion check used by {@code grep}, {@code glob}, and file listing.
     * Matches plain segment names anywhere under the matched workspace root and globs
     * over the root-relative {@code /}-separated path.
     */
    public boolean isExcluded(Path absolutePath) {
        Path relative = relativizeAgainstKnownRoot(absolutePath);
        if (relative == null) {
            return false;
        }
        return matchesPathPatterns(relative, excludedPaths);
    }

    /**
     * Write-policy check used by {@code WorkspacePathGuard}.
     * Decouples search noise exclusions ({@code dist}, {@code build}, {@code target},
     * {@code node_modules}) from write protection (control-plane dirs and explicit policy rules).
     */
    public boolean isWriteProtected(Path absolutePath) {
        return inspectWriteProtection(absolutePath) != WriteProtectionKind.NONE;
    }

    public WriteProtectionKind inspectWriteProtection(Path absolutePath) {
        Path relative = relativizeAgainstKnownRoot(absolutePath);
        if (relative == null) {
            return WriteProtectionKind.NONE;
        }
        if (protectedWritePaths != null) {
            if (!matchesPathPatterns(relative, protectedWritePaths)) {
                return WriteProtectionKind.NONE;
            }
            return matchesPathPatterns(relative, defaultProtectedWritePaths())
                    ? WriteProtectionKind.CONTROL_PLANE
                    : WriteProtectionKind.CUSTOM_POLICY;
        }
        if (matchesPathPatterns(relative, defaultProtectedWritePaths())) {
            return WriteProtectionKind.CONTROL_PLANE;
        }
        if (excludedPaths != null && !excludedPaths.isEmpty()) {
            List<String> customPolicies = new ArrayList<String>();
            for (String entry : excludedPaths) {
                if (isBlank(entry)) {
                    continue;
                }
                if (!DEFAULT_SEARCH_ONLY_EXCLUDES.contains(entry) && !DEFAULT_CONTROL_PLANE_DIRS.contains(entry)) {
                    customPolicies.add(entry);
                }
            }
            if (!customPolicies.isEmpty() && matchesPathPatterns(relative, customPolicies)) {
                return WriteProtectionKind.CUSTOM_POLICY;
            }
        }
        return WriteProtectionKind.NONE;
    }

    protected Path relativizeAgainstKnownRoot(Path absolutePath) {
        Path matchedRoot = findContainingRoot(absolutePath);
        if (absolutePath == null || matchedRoot == null) {
            return null;
        }
        return matchedRoot.relativize(absolutePath.toAbsolutePath().normalize());
    }

    private static boolean matchesPathPatterns(Path relative, List<String> patterns) {
        if (relative == null || patterns == null || patterns.isEmpty()) {
            return false;
        }
        for (Path part : relative) {
            if (patterns.contains(part.toString())) {
                return true;
            }
        }
        String relativePath = relative.toString().replace('\\', '/');
        for (String pattern : patterns) {
            if (isGlobPattern(pattern) && globMatches(pattern, relativePath)) {
                return true;
            }
        }
        return false;
    }

    static boolean isGlobPattern(String pattern) {
        return pattern != null && (pattern.indexOf('*') >= 0 || pattern.indexOf('?') >= 0);
    }

    /**
     * Minimal glob matcher for root-relative {@code /}-separated paths:
     * {@code **} spans directory boundaries, {@code *} matches within one
     * segment, {@code ?} matches one non-separator character.
     */
    static boolean globMatches(String pattern, String relativePath) {
        return globMatches(pattern, 0, relativePath, 0);
    }

    private static boolean globMatches(String pattern, int p, String path, int i) {
        while (p < pattern.length()) {
            char pc = pattern.charAt(p);
            if (pc == '*') {
                boolean doubleStar = p + 1 < pattern.length() && pattern.charAt(p + 1) == '*';
                if (doubleStar) {
                    p += 2;
                    // "**/" collapses to zero or more segments: try the rest
                    // directly at i (zero dirs), then after every separator.
                    if (p < pattern.length() && pattern.charAt(p) == '/') {
                        p++;
                        if (globMatches(pattern, p, path, i)) {
                            return true;
                        }
                        for (int skip = i; skip < path.length(); skip++) {
                            if (path.charAt(skip) == '/' && globMatches(pattern, p, path, skip + 1)) {
                                return true;
                            }
                        }
                        return false;
                    }
                    if (globMatches(pattern, p, path, path.length())) {
                        return true;
                    }
                    for (int skip = i; skip < path.length(); skip++) {
                        if (globMatches(pattern, p, path, skip)) {
                            return true;
                        }
                    }
                    return false;
                }
                int nextSlash = path.indexOf('/', i);
                int segmentEnd = nextSlash < 0 ? path.length() : nextSlash;
                for (int end = path.length(); end >= i; end--) {
                    if (end <= segmentEnd && globMatches(pattern, p + 1, path, end)) {
                        return true;
                    }
                }
                return false;
            }
            if (pc == '?') {
                if (i >= path.length() || path.charAt(i) == '/') {
                    return false;
                }
                p++;
                i++;
                continue;
            }
            if (i >= path.length() || path.charAt(i) != pc) {
                return false;
            }
            p++;
            i++;
        }
        return i == path.length();
    }

    /**
     * Default search/scan exclusion entries (VCS/build/IDE noise areas).
     * Build artifact directories such as {@code dist}, {@code build}, {@code target},
     * and {@code node_modules} are excluded from search/indexing by default, while
     * remaining writable unless explicitly added to {@link #protectedWritePaths}.
     */
    public static List<String> defaultExcludedPaths() {
        return new ArrayList<>(Arrays.asList(
                ".git", "target", "node_modules", ".idea",
                ".worktrees", ".tmp", ".harness", ".ai4j", "dist", "build"
        ));
    }

    /**
     * Default write-protected control-plane directories (aligned with Codex CLI / DeepSeek Harness).
     */
    public static List<String> defaultProtectedWritePaths() {
        return new ArrayList<>(Arrays.asList(
                ".git", ".ai4j", ".harness", ".worktrees"
        ));
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
