package io.github.lnyocly.ai4j.cli.plugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses plugin install sources from CLI or TUI Marketplace:
 * <ul>
 *   <li>{@code https://github.com/owner/repo}</li>
 *   <li>{@code https://github.com/owner/repo/tree/branch/sub/dir}</li>
 *   <li>{@code owner/repo}</li>
 *   <li>{@code owner/repo#ref}</li>
 *   <li>{@code owner/repo#ref:sub/dir}</li>
 *   <li>{@code https://.../plugin.jar}</li>
 *   <li>Local file or directory paths</li>
 * </ul>
 */
public final class GitHubSourceSpec {

    public enum Kind {
        GITHUB,
        JAR_URL,
        LOCAL_PATH
    }

    private static final Pattern GITHUB_TREE_URL = Pattern.compile(
            "^https://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?(?:/tree/([^/]+)(?:/(.*))?)?/?$"
    );
    private static final Pattern GITHUB_SHORTHAND = Pattern.compile(
            "^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?(?:#([^:]+))?(?::(.+))?$"
    );

    private final Kind kind;
    private final String rawSource;
    private final String owner;
    private final String repo;
    private final String ref;
    private final String subdir;
    private final String url;
    private final Path localPath;

    private GitHubSourceSpec(Kind kind,
                             String rawSource,
                             String owner,
                             String repo,
                             String ref,
                             String subdir,
                             String url,
                             Path localPath) {
        this.kind = kind;
        this.rawSource = rawSource;
        this.owner = owner;
        this.repo = repo;
        this.ref = ref;
        this.subdir = subdir;
        this.url = url;
        this.localPath = localPath;
    }

    public static GitHubSourceSpec parse(String rawInput, Path baseDir) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            throw new IllegalArgumentException("Plugin source is required (GitHub URL, owner/repo, or local path)");
        }
        String trimmed = rawInput.trim();
        PluginSupplyChainGuard.rejectPlaintextHttp(trimmed);

        // 0. Local file:// URL
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file://")) {
            try {
                Path localFromFileUrl = PluginSupplyChainGuard.resolveFileUrlToPath(trimmed);
                return new GitHubSourceSpec(Kind.LOCAL_PATH, trimmed, null, null, null, null, null, localFromFileUrl);
            } catch (java.io.IOException ex) {
                throw new IllegalArgumentException("Invalid local file:// plugin source: " + trimmed, ex);
            }
        }

        // 1. Direct remote HTTPS .jar URL (plaintext http:// is rejected above)
        if (lower.startsWith("https://") && lower.endsWith(".jar")) {
            PluginSupplyChainGuard.requireHttpsUrl(trimmed);
            return new GitHubSourceSpec(Kind.JAR_URL, trimmed, null, null, null, null, trimmed, null);
        }

        // 2. Full HTTPS GitHub URL (with optional /tree/<ref>/<subdir> or #ref:subdir)
        if (lower.startsWith("https://github.com/")) {
            String mainPart = trimmed;
            String hashRef = null;
            String hashSubdir = null;
            int hashIdx = trimmed.indexOf('#');
            if (hashIdx > 0) {
                mainPart = trimmed.substring(0, hashIdx);
                String fragment = trimmed.substring(hashIdx + 1);
                int colon = fragment.indexOf(':');
                if (colon >= 0) {
                    hashRef = trimToNull(fragment.substring(0, colon));
                    hashSubdir = sanitizeSubdir(fragment.substring(colon + 1));
                } else {
                    hashRef = trimToNull(fragment);
                }
            }
            Matcher m = GITHUB_TREE_URL.matcher(mainPart);
            if (!m.matches()) {
                throw new IllegalArgumentException("Unsupported GitHub URL format: " + trimmed);
            }
            String owner = m.group(1);
            String repo = stripDotGit(m.group(2));
            String ref = firstNonBlank(trimToNull(m.group(3)), hashRef);
            String subdir = firstNonBlank(sanitizeSubdir(m.group(4)), hashSubdir);
            String repoUrl = PluginSupplyChainGuard.requireHttpsUrl("https://github.com/" + owner + "/" + repo);
            return new GitHubSourceSpec(Kind.GITHUB, trimmed, owner, repo, ref, subdir, repoUrl, null);
        }

        if (lower.startsWith("https://")) {
            throw new IllegalArgumentException("Unsupported HTTPS plugin source (expected https://github.com/owner/repo or https://.../plugin.jar): " + trimmed);
        }

        // 3. Explicit local path (starts with ./ ../ / ~ or drive letter, or exists on disk)
        boolean looksLocal = trimmed.startsWith("./")
                || trimmed.startsWith("../")
                || trimmed.startsWith(".\\")
                || trimmed.startsWith("..\\")
                || trimmed.startsWith("/")
                || trimmed.startsWith("~")
                || (trimmed.length() >= 2 && trimmed.charAt(1) == ':')
                || trimmed.contains("\\");
        Path candidateLocal = resolveLocalPath(trimmed, baseDir);
        if (looksLocal || (candidateLocal != null && Files.exists(candidateLocal))) {
            return new GitHubSourceSpec(Kind.LOCAL_PATH, trimmed, null, null, null, null, null, candidateLocal);
        }

        // 4. GitHub shorthand: owner/repo[#ref][:subdir]
        Matcher sm = GITHUB_SHORTHAND.matcher(trimmed);
        if (sm.matches()) {
            String owner = sm.group(1);
            String repo = stripDotGit(sm.group(2));
            String ref = trimToNull(sm.group(3));
            String subdir = sanitizeSubdir(sm.group(4));
            String repoUrl = "https://github.com/" + owner + "/" + repo;
            return new GitHubSourceSpec(Kind.GITHUB, trimmed, owner, repo, ref, subdir, repoUrl, null);
        }

        throw new IllegalArgumentException("Unrecognized plugin source: " + trimmed
                + ". Expected GitHub URL (https://github.com/owner/repo), shorthand (owner/repo), or local path.");
    }

    public Kind getKind() {
        return kind;
    }

    public String getRawSource() {
        return rawSource;
    }

    public String getOwner() {
        return owner;
    }

    public String getRepo() {
        return repo;
    }

    public String getRef() {
        return ref;
    }

    public String getSubdir() {
        return subdir;
    }

    public String getUrl() {
        return url;
    }

    public Path getLocalPath() {
        return localPath;
    }

    public String buildArchiveZipUrl(String effectiveRef) {
        String branchOrTag = firstNonBlank(effectiveRef, "main");
        return PluginSupplyChainGuard.requireHttpsUrl("https://github.com/" + owner + "/" + repo + "/archive/" + branchOrTag + ".zip");
    }

    private static Path resolveLocalPath(String raw, Path baseDir) {
        try {
            if (raw.startsWith("~/") || raw.startsWith("~\\")) {
                String home = System.getProperty("user.home", ".");
                return Paths.get(home).resolve(raw.substring(2)).toAbsolutePath().normalize();
            }
            Path p = Paths.get(raw);
            if (!p.isAbsolute() && baseDir != null) {
                p = baseDir.resolve(p);
            }
            return p.toAbsolutePath().normalize();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String stripDotGit(String repo) {
        if (repo != null && repo.endsWith(".git")) {
            return repo.substring(0, repo.length() - 4);
        }
        return repo;
    }

    private static String sanitizeSubdir(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        while (cleaned.endsWith("/")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.contains("..")) {
            throw new IllegalArgumentException("Invalid plugin subdirectory (path traversal not allowed): " + raw);
        }
        return cleaned;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isEmpty() ? a : b;
    }
}
