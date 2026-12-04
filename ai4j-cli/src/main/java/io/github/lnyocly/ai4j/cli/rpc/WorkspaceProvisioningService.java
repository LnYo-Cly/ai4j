package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Persistent multi-source workspace registry and provisioning service.
 *
 * <p>Supports two top-level workspace paradigms:
 * <ul>
 *   <li><b>Project</b>: local computer folder (with visual directory browsing), GitHub/Git repository clone,
 *       cloud resource import (Google Drive / Dropbox / OneDrive / direct archive URL), and local file/folder/zip upload.</li>
 *   <li><b>SSH</b>: remote SSH host workspaces with {@code ~/.ssh/config} &amp; key discovery, live connection test,
 *       and managed local metadata bridge.</li>
 * </ul>
 */
final class WorkspaceProvisioningService {

    static final String KIND_PROJECT = "project";
    static final String KIND_SSH = "ssh";

    static final String SOURCE_LOCAL = "local";
    static final String SOURCE_GITHUB = "github";
    static final String SOURCE_CLOUD = "cloud";
    static final String SOURCE_UPLOAD = "upload";
    static final String SOURCE_SSH = "ssh";

    private static final int MAX_CLOUD_DOWNLOAD_BYTES = 25 * 1024 * 1024;
    private static final int MAX_UPLOAD_TOTAL_BYTES = 28 * 1024 * 1024;
    private static final int MAX_ZIP_ENTRIES = 4000;
    private static final Pattern GDRIVE_FILE_ID = Pattern.compile(
            "(?:drive\\.google\\.com/(?:file/d/|open\\?id=|uc\\?(?:[^#]*&)?id=))([a-zA-Z0-9_-]{10,})"
    );
    private static final Pattern GDRIVE_CONFIRM_TOKEN = Pattern.compile(
            "confirm=([0-9A-Za-z_-]+)"
    );
    private static final Pattern GITHUB_SHORTHAND = Pattern.compile(
            "^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$"
    );

    private final Object lock = new Object();
    private final Path ai4jHome;
    private final Path registryFile;
    private final Path managedWorkspacesRoot;
    private final Path sshWorkspacesRoot;
    private final Map<String, WorkspaceRecord> records = new LinkedHashMap<String, WorkspaceRecord>();

    WorkspaceProvisioningService() {
        this(resolveDefaultAi4jHome());
    }

    WorkspaceProvisioningService(Path ai4jHome) {
        this.ai4jHome = ai4jHome.toAbsolutePath().normalize();
        this.registryFile = this.ai4jHome.resolve("workspaces.json");
        this.managedWorkspacesRoot = this.ai4jHome.resolve("workspaces");
        this.sshWorkspacesRoot = this.ai4jHome.resolve("ssh-workspaces");
        loadRegistry();
    }

    private static Path resolveDefaultAi4jHome() {
        String home = System.getProperty("user.home");
        if (home == null || home.trim().isEmpty()) {
            return Paths.get(".ai4j").toAbsolutePath().normalize();
        }
        return Paths.get(home).resolve(".ai4j").toAbsolutePath().normalize();
    }

    static String canonicalKey(String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return null;
        }
        String s = Paths.get(rawPath.trim()).toAbsolutePath().normalize().toString();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win") ? s.toLowerCase(Locale.ROOT) : s;
    }

    WorkspaceRecord getRecord(String pathKey) {
        String key = canonicalKey(pathKey);
        if (key == null) {
            return null;
        }
        synchronized (lock) {
            WorkspaceRecord rec = records.get(key);
            return rec == null ? null : rec.copy();
        }
    }

    List<WorkspaceRecord> listRecords() {
        synchronized (lock) {
            List<WorkspaceRecord> out = new ArrayList<WorkspaceRecord>(records.size());
            for (WorkspaceRecord r : records.values()) {
                out.add(r.copy());
            }
            return out;
        }
    }

    WorkspaceRecord registerLocal(Path dir, String customName) {
        return registerLocal(dir, customName, null);
    }

    WorkspaceRecord registerLocal(Path dir, String customName, List<WorkspaceFolderSupport.FolderEntry> additionalFolders) {
        Path normalized = dir.toAbsolutePath().normalize();
        long now = System.currentTimeMillis();
        WorkspaceRecord rec = new WorkspaceRecord();
        rec.path = normalized.toString();
        rec.name = trimToNull(customName) != null ? customName.trim() : folderDisplayName(normalized);
        rec.kind = KIND_PROJECT; rec.sourceType = SOURCE_LOCAL; rec.createdAt = now; rec.lastOpenedAt = now;
        rec.additionalFolders = WorkspaceFolderSupport.copyEntries(additionalFolders);
        return putRecord(rec);
    }

    WorkspaceRecord updateWorkspace(Path currentDir, Path nextPrimaryDir, String customName, List<WorkspaceFolderSupport.FolderEntry> folders) {
        String oldKey = canonicalKey(currentDir.toString());
        Path normalizedNext = nextPrimaryDir.toAbsolutePath().normalize();
        String newKey = canonicalKey(normalizedNext.toString());
        long now = System.currentTimeMillis();
        synchronized (lock) {
            WorkspaceRecord existing = records.get(oldKey);
            if (existing == null) existing = records.get(newKey);
            WorkspaceRecord rec = existing == null ? new WorkspaceRecord() : existing.copy();
            rec.path = normalizedNext.toString();
            rec.name = trimToNull(customName) != null ? customName.trim() : (trimToNull(rec.name) != null ? rec.name : folderDisplayName(normalizedNext));
            if (rec.kind == null) rec.kind = KIND_PROJECT; if (rec.sourceType == null) rec.sourceType = SOURCE_LOCAL;
            if (rec.createdAt <= 0L) rec.createdAt = now; rec.lastOpenedAt = now;
            rec.additionalFolders = WorkspaceFolderSupport.copyEntries(folders);
            if (oldKey != null && !oldKey.equals(newKey)) records.remove(oldKey);
            records.put(newKey, rec);
            saveRegistryLocked();
            return rec.copy();
        }
    }

    /**
     * Persists {@code lastOpenedAt} for a workspace so desktop/CLI startup restores the user's
     * most recently used workspace instead of falling back to an arbitrary path.
     * Rate-limited to avoid excessive disk writes during rapid polling.
     */
    void touchLastOpened(Path dir) {
        if (dir == null) {
            return;
        }
        Path normalized = dir.toAbsolutePath().normalize();
        String key = canonicalKey(normalized.toString());
        if (key == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (lock) {
            WorkspaceRecord rec = records.get(key);
            if (rec == null) {
                return;
            }
            if (rec.lastOpenedAt > 0L && (now - rec.lastOpenedAt) < 15_000L) {
                return;
            }
            rec.lastOpenedAt = now;
            saveRegistryLocked();
        }
    }

    void removeRecord(String pathKey) {
        String key = canonicalKey(pathKey);
        if (key == null) {
            return;
        }
        synchronized (lock) {
            if (records.remove(key) != null) {
                saveRegistryLocked();
            }
        }
    }

    private WorkspaceRecord putRecord(WorkspaceRecord rec) {
        String key = canonicalKey(rec.path);
        synchronized (lock) {
            records.put(key, rec);
            saveRegistryLocked();
            return rec.copy();
        }
    }

    // =========================================================================
    // 1. Local File System Browser & Folder Creation
    // =========================================================================

    Map<String, Object> browseDirectory(String rawPath, Path fallbackWorkspace) throws IOException {
        Path target;
        if (rawPath == null || rawPath.trim().isEmpty()) {
            Path parent = fallbackWorkspace == null ? null : fallbackWorkspace.toAbsolutePath().normalize().getParent();
            if (parent != null && Files.isDirectory(parent)) {
                target = parent;
            } else {
                String home = System.getProperty("user.home");
                target = home != null && !home.trim().isEmpty()
                        ? Paths.get(home).toAbsolutePath().normalize()
                        : Paths.get(".").toAbsolutePath().normalize();
            }
        } else {
            target = Paths.get(rawPath.trim()).toAbsolutePath().normalize();
        }
        if (!Files.isDirectory(target)) {
            throw new IllegalArgumentException("Directory does not exist: " + target);
        }

        List<Map<String, Object>> dirs = new ArrayList<Map<String, Object>>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(target)) {
            for (Path entry : stream) {
                if (!Files.isDirectory(entry)) {
                    continue;
                }
                Path fileName = entry.getFileName();
                String name = fileName == null ? entry.toString() : fileName.toString();
                if (name.startsWith("$") || "System Volume Information".equalsIgnoreCase(name)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("name", name);
                item.put("path", entry.toAbsolutePath().normalize().toString());
                item.put("hidden", Boolean.valueOf(name.startsWith(".")));
                item.put("isGitRepo", Boolean.valueOf(Files.exists(entry.resolve(".git"))));
                dirs.add(item);
            }
        }
        Collections.sort(dirs, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                boolean ha = Boolean.TRUE.equals(a.get("hidden"));
                boolean hb = Boolean.TRUE.equals(b.get("hidden"));
                if (ha != hb) {
                    return ha ? 1 : -1;
                }
                String na = String.valueOf(a.get("name"));
                String nb = String.valueOf(b.get("name"));
                return na.compareToIgnoreCase(nb);
            }
        });

        List<String> roots = new ArrayList<String>();
        File[] fsRoots = File.listRoots();
        if (fsRoots != null) {
            for (File root : fsRoots) {
                if (root != null && root.exists()) {
                    roots.add(root.getAbsolutePath());
                }
            }
        }

        List<Map<String, Object>> shortcuts = buildQuickShortcuts(fallbackWorkspace);
        Path parent = target.getParent();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("currentPath", target.toString());
        result.put("parentPath", parent == null ? null : parent.toString());
        result.put("isGitRepo", Boolean.valueOf(Files.exists(target.resolve(".git"))));
        result.put("directories", dirs);
        result.put("roots", roots);
        result.put("shortcuts", shortcuts);
        return result;
    }

    Map<String, Object> createDirectory(String parentPath, String folderName) throws IOException {
        if (parentPath == null || parentPath.trim().isEmpty()) {
            throw new IllegalArgumentException("parentPath is required");
        }
        String cleanName = trimToNull(folderName);
        if (cleanName == null || cleanName.contains("/") || cleanName.contains("\\") || cleanName.contains("..")) {
            throw new IllegalArgumentException("Invalid folder name");
        }
        Path parent = Paths.get(parentPath.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(parent)) {
            throw new IllegalArgumentException("Parent directory does not exist: " + parent);
        }
        Path created = parent.resolve(cleanName).normalize();
        if (!created.startsWith(parent)) {
            throw new IllegalArgumentException("Invalid folder path");
        }
        Files.createDirectories(created);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", created.toString());
        out.put("name", cleanName);
        return out;
    }

    private List<Map<String, Object>> buildQuickShortcuts(Path fallbackWorkspace) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        String homeStr = System.getProperty("user.home");
        if (homeStr != null && !homeStr.trim().isEmpty()) {
            Path home = Paths.get(homeStr).toAbsolutePath().normalize();
            addShortcutIfDir(list, "主目录", home, "home");
            addShortcutIfDir(list, "桌面", home.resolve("Desktop"), "desktop");
            addShortcutIfDir(list, "文档", home.resolve("Documents"), "documents");
            addShortcutIfDir(list, "下载", home.resolve("Downloads"), "downloads");
            addShortcutIfDir(list, "Google Drive", home.resolve("Google Drive"), "cloud");
            addShortcutIfDir(list, "OneDrive", home.resolve("OneDrive"), "cloud");
            addShortcutIfDir(list, "AI4J 工作区", managedWorkspacesRoot, "workspace");
        }
        // Windows Google Drive virtual mount detection (e.g. G:\My Drive)
        File[] fsRoots = File.listRoots();
        if (fsRoots != null) {
            for (File root : fsRoots) {
                if (root == null) continue;
                Path myDrive = root.toPath().resolve("My Drive");
                if (Files.isDirectory(myDrive)) {
                    addShortcutIfDir(list, "Google Drive (" + root.getPath() + ")", myDrive, "cloud");
                }
            }
        }
        if (fallbackWorkspace != null) {
            Path parent = fallbackWorkspace.toAbsolutePath().normalize().getParent();
            if (parent != null) {
                addShortcutIfDir(list, "当前上级目录", parent, "folder");
            }
        }
        return list;
    }

    private void addShortcutIfDir(List<Map<String, Object>> list, String label, Path dir, String icon) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        String p = dir.toAbsolutePath().normalize().toString();
        for (Map<String, Object> existing : list) {
            if (p.equals(existing.get("path"))) {
                return;
            }
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("label", label);
        m.put("path", p);
        m.put("icon", icon);
        list.add(m);
    }

    // =========================================================================
    // 2. GitHub / Git Repository Clone
    // =========================================================================

    WorkspaceRecord cloneGitRepository(ObjectNode body) throws IOException, InterruptedException {
        String rawRepo = body == null ? null : trimToNull(CliJson.getString(body, "repoUrl"));
        if (rawRepo == null) {
            throw new IllegalArgumentException("repoUrl is required (e.g. https://github.com/owner/repo or owner/repo)");
        }
        String normalizedUrl = normalizeGitUrl(rawRepo);
        String branch = body == null ? null : trimToNull(CliJson.getString(body, "branch"));
        String customName = body == null ? null : trimToNull(CliJson.getString(body, "name"));
        String customTarget = body == null ? null : trimToNull(CliJson.getString(body, "targetDir"));
        String token = body == null ? null : trimToNull(CliJson.getString(body, "token"));
        boolean shallow = body == null || !body.has("shallow") || body.get("shallow").asBoolean(true);

        String repoName = customName != null ? customName : inferRepoName(normalizedUrl);
        Path targetDir = resolveManagedTargetDir(customTarget, managedWorkspacesRoot, slugify(repoName));
        if (Files.exists(targetDir) && !isDirectoryEmpty(targetDir)) {
            throw new IllegalArgumentException("Target directory is not empty: " + targetDir);
        }
        Path parent = targetDir.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        if (token != null && normalizedUrl.startsWith("https://")) {
            String basic = Base64.getEncoder().encodeToString(("x-access-token:" + token).getBytes(StandardCharsets.UTF_8));
            cmd.add("-c");
            cmd.add("http.extraHeader=Authorization: Basic " + basic);
        }
        cmd.add("clone");
        if (shallow) {
            cmd.add("--depth");
            cmd.add("1");
        }
        if (branch != null) {
            cmd.add("--branch");
            cmd.add(branch);
        }
        cmd.add(normalizedUrl);
        cmd.add(targetDir.toString());

        ProcessResult pr = runCommand(cmd, 120);
        if (pr.exitCode != 0) {
            String err = pr.output.isEmpty() ? ("git clone exited with code " + pr.exitCode) : pr.output;
            throw new IllegalStateException("Git 克隆失败: " + redactSecrets(err, token));
        }

        WorkspaceRecord rec = new WorkspaceRecord();
        rec.path = targetDir.toAbsolutePath().normalize().toString();
        rec.name = repoName;
        rec.kind = KIND_PROJECT;
        rec.sourceType = SOURCE_GITHUB;
        rec.sourceUrl = normalizedUrl;
        rec.branch = branch;
        rec.createdAt = System.currentTimeMillis();
        return putRecord(rec);
    }

    static String normalizeGitUrl(String raw) {
        String s = raw.trim();
        if (GITHUB_SHORTHAND.matcher(s).matches()) {
            return "https://github.com/" + s + ".git";
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")
                || lower.startsWith("ssh://") || lower.startsWith("git@")) {
            return s;
        }
        throw new IllegalArgumentException("Unsupported Git URL format. Use https://..., ssh://..., git@..., or owner/repo");
    }

    private static String inferRepoName(String url) {
        String cleaned = url;
        while (cleaned.endsWith("/")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        int slash = Math.max(cleaned.lastIndexOf('/'), cleaned.lastIndexOf(':'));
        String tail = slash >= 0 ? cleaned.substring(slash + 1) : cleaned;
        if (tail.endsWith(".git")) {
            tail = tail.substring(0, tail.length() - 4);
        }
        return tail.isEmpty() ? "git-project" : tail;
    }

    // =========================================================================
    // 3. Cloud Resource Import (Google Drive / Dropbox / OneDrive / Direct URL)
    // =========================================================================

    WorkspaceRecord importCloudResource(ObjectNode body) throws IOException {
        String rawUrl = body == null ? null : trimToNull(CliJson.getString(body, "url"));
        String provider = body == null ? null : trimToNull(CliJson.getString(body, "provider"));
        String customName = body == null ? null : trimToNull(CliJson.getString(body, "name"));
        String customTarget = body == null ? null : trimToNull(CliJson.getString(body, "targetDir"));
        if (rawUrl == null) {
            throw new IllegalArgumentException("Cloud resource URL is required");
        }
        if (rawUrl.contains("drive.google.com/drive/folders/")) {
            throw new IllegalArgumentException(
                    "Google Drive 文件夹链接需要 OAuth 授权或打包下载：请先在 Google Drive 下载为 .zip 后使用「上传文件」，"
                            + "或在「本地文件夹」中直接选择本地同步的 Google Drive 目录。"
            );
        }
        String downloadUrl = resolveCloudDownloadUrl(rawUrl, provider);
        DownloadedPayload payload = downloadRemoteBytes(downloadUrl, MAX_CLOUD_DOWNLOAD_BYTES);

        // Detect Google Drive HTML auth gate or virus-scan confirmation page
        if (isHtmlPayload(payload)) {
            String html = new String(payload.bytes, StandardCharsets.UTF_8);
            if (downloadUrl.contains("drive.google.com")) {
                Matcher confirm = GDRIVE_CONFIRM_TOKEN.matcher(html);
                if (confirm.find()) {
                    String confirmedUrl = downloadUrl + "&confirm=" + confirm.group(1);
                    payload = downloadRemoteBytes(confirmedUrl, MAX_CLOUD_DOWNLOAD_BYTES);
                }
            }
            if (isHtmlPayload(payload) && (rawUrl.contains("drive.google.com") || rawUrl.contains("onedrive") || rawUrl.contains("dropbox"))) {
                throw new IllegalArgumentException(
                        "该云端链接返回了登录/权限拦截页，无法匿名直链下载。请将分享权限设为「知道链接的任何人可查看」，"
                                + "或下载后通过「上传文件」导入。"
                );
            }
        }

        String fileName = payload.fileName != null ? payload.fileName : inferFileNameFromUrl(rawUrl);
        String wsName = customName != null ? customName : stripArchiveExtension(fileName);
        if (wsName.isEmpty()) {
            wsName = "cloud-project";
        }
        Path targetDir = resolveManagedTargetDir(customTarget, managedWorkspacesRoot, slugify(wsName));
        Files.createDirectories(targetDir);

        int fileCount;
        if (isZipBytes(payload.bytes) || fileName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            fileCount = extractZipSafely(payload.bytes, targetDir);
        } else {
            String safeName = sanitizeSingleFileName(fileName);
            Files.write(targetDir.resolve(safeName), payload.bytes);
            fileCount = 1;
        }

        WorkspaceRecord rec = new WorkspaceRecord();
        rec.path = targetDir.toAbsolutePath().normalize().toString();
        rec.name = wsName;
        rec.kind = KIND_PROJECT;
        rec.sourceType = SOURCE_CLOUD;
        rec.sourceUrl = rawUrl;
        rec.fileCount = fileCount;
        rec.createdAt = System.currentTimeMillis();
        return putRecord(rec);
    }

    static String resolveCloudDownloadUrl(String rawUrl, String provider) {
        String trimmed = rawUrl.trim();
        Matcher gdrive = GDRIVE_FILE_ID.matcher(trimmed);
        if (gdrive.find()) {
            return "https://drive.google.com/uc?export=download&id=" + gdrive.group(1);
        }
        if ("gdrive".equalsIgnoreCase(provider) && trimmed.matches("^[a-zA-Z0-9_-]{15,}$")) {
            return "https://drive.google.com/uc?export=download&id=" + trimmed;
        }
        if (trimmed.contains("dropbox.com") && trimmed.contains("dl=0")) {
            return trimmed.replace("dl=0", "dl=1");
        }
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("http://")
                && !trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
            throw new IllegalArgumentException("URL must start with http:// or https://");
        }
        return trimmed;
    }

    private DownloadedPayload downloadRemoteBytes(String urlStr, int maxBytes) throws IOException {
        String current = urlStr;
        for (int hops = 0; hops < 6; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setRequestProperty("User-Agent", "AI4J-Workspace-Importer/1.0");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new IOException("Redirect without Location header");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("Remote server returned HTTP " + code);
            }
            String contentType = conn.getContentType();
            String disposition = conn.getHeaderField("Content-Disposition");
            String fileName = parseContentDispositionFilename(disposition);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > maxBytes) {
                        throw new IllegalArgumentException("Cloud resource exceeds max size (" + (maxBytes / (1024 * 1024)) + " MB)");
                    }
                    out.write(buf, 0, n);
                }
            } finally {
                conn.disconnect();
            }
            return new DownloadedPayload(out.toByteArray(), contentType, fileName);
        }
        throw new IOException("Too many redirects while downloading cloud resource");
    }

    // =========================================================================
    // 4. Local File / Folder / Zip Upload Workspace
    // =========================================================================

    WorkspaceRecord createUploadedWorkspace(ObjectNode body) throws IOException {
        if (body == null) {
            throw new IllegalArgumentException("Request body is required");
        }
        String customName = trimToNull(CliJson.getString(body, "name"));
        String customTarget = trimToNull(CliJson.getString(body, "targetDir"));
        boolean extractZip = !body.has("extractZip") || body.get("extractZip").asBoolean(true);
        JsonNode filesNode = body.get("files");
        if (filesNode == null || !filesNode.isArray() || filesNode.size() == 0) {
            throw new IllegalArgumentException("At least one uploaded file is required");
        }

        String defaultName = customName;
        if (defaultName == null) {
            String firstRel = trimToNull(filesNode.get(0).path("relativePath").asText(""));
            if (firstRel != null && firstRel.contains("/")) {
                defaultName = firstRel.substring(0, firstRel.indexOf('/'));
            } else if (firstRel != null) {
                defaultName = stripArchiveExtension(firstRel);
            }
        }
        if (defaultName == null || defaultName.trim().isEmpty()) {
            defaultName = "uploaded-project";
        }
        Path targetDir = resolveManagedTargetDir(customTarget, managedWorkspacesRoot, slugify(defaultName));
        Files.createDirectories(targetDir);

        int written = 0;
        int totalBytes = 0;
        if (filesNode.size() == 1 && extractZip) {
            JsonNode only = filesNode.get(0);
            String rel = only.path("relativePath").asText("");
            String b64 = only.path("base64").asText("");
            byte[] decoded = Base64.getDecoder().decode(b64);
            if (decoded.length > MAX_UPLOAD_TOTAL_BYTES) {
                throw new IllegalArgumentException("Upload exceeds 28 MB limit");
            }
            if (isZipBytes(decoded) || rel.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                written = extractZipSafely(decoded, targetDir);
                WorkspaceRecord rec = new WorkspaceRecord();
                rec.path = targetDir.toAbsolutePath().normalize().toString();
                rec.name = defaultName;
                rec.kind = KIND_PROJECT;
                rec.sourceType = SOURCE_UPLOAD;
                rec.fileCount = written;
                rec.createdAt = System.currentTimeMillis();
                return putRecord(rec);
            }
        }

        for (JsonNode f : filesNode) {
            if (!f.isObject()) continue;
            String rel = f.path("relativePath").asText("").replace('\\', '/');
            while (rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            if (rel.isEmpty() || rel.contains("..") || rel.contains(":")) {
                throw new IllegalArgumentException("Invalid relativePath: " + rel);
            }
            String b64 = f.path("base64").asText("");
            byte[] bytes = Base64.getDecoder().decode(b64);
            totalBytes += bytes.length;
            if (totalBytes > MAX_UPLOAD_TOTAL_BYTES) {
                throw new IllegalArgumentException("Total upload size exceeds 28 MB limit");
            }
            Path dest = targetDir.resolve(rel).normalize();
            if (!dest.startsWith(targetDir)) {
                throw new IllegalArgumentException("Path escape blocked: " + rel);
            }
            Path parent = dest.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(dest, bytes);
            written++;
        }

        WorkspaceRecord rec = new WorkspaceRecord();
        rec.path = targetDir.toAbsolutePath().normalize().toString();
        rec.name = defaultName;
        rec.kind = KIND_PROJECT;
        rec.sourceType = SOURCE_UPLOAD;
        rec.fileCount = written;
        rec.createdAt = System.currentTimeMillis();
        return putRecord(rec);
    }

    static int extractZipSafely(byte[] zipBytes, Path targetDir) throws IOException {
        List<ZipEntryData> entries = new ArrayList<ZipEntryData>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            int count = 0;
            while ((entry = zis.getNextEntry()) != null) {
                count++;
                if (count > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("ZIP archive contains too many entries (max " + MAX_ZIP_ENTRIES + ")");
                }
                String name = entry.getName().replace('\\', '/');
                while (name.startsWith("/")) {
                    name = name.substring(1);
                }
                if (name.isEmpty() || name.startsWith("__MACOSX/") || name.endsWith("/")) {
                    continue;
                }
                if (name.contains("..") || name.contains(":")) {
                    throw new IllegalArgumentException("Blocked unsafe ZIP entry path: " + name);
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = zis.read(buf)) >= 0) {
                    baos.write(buf, 0, n);
                }
                entries.add(new ZipEntryData(name, baos.toByteArray()));
            }
        }
        // Unwrap single common root folder (e.g. repo-main/src/... -> src/...)
        String commonPrefix = detectSingleRootPrefix(entries);
        int written = 0;
        for (ZipEntryData e : entries) {
            String rel = commonPrefix != null && e.path.startsWith(commonPrefix)
                    ? e.path.substring(commonPrefix.length())
                    : e.path;
            if (rel.isEmpty()) continue;
            Path dest = targetDir.resolve(rel).normalize();
            if (!dest.startsWith(targetDir)) {
                throw new IllegalArgumentException("Blocked ZIP path escape: " + rel);
            }
            Path parent = dest.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(dest, e.bytes);
            written++;
        }
        return written;
    }

    private static String detectSingleRootPrefix(List<ZipEntryData> entries) {
        if (entries.isEmpty()) return null;
        String prefix = null;
        for (ZipEntryData e : entries) {
            int slash = e.path.indexOf('/');
            if (slash <= 0) {
                return null;
            }
            String root = e.path.substring(0, slash + 1);
            if (prefix == null) {
                prefix = root;
            } else if (!prefix.equals(root)) {
                return null;
            }
        }
        return prefix;
    }

    // =========================================================================
    // 5. SSH Remote Workspace Discovery, Test & Creation
    // =========================================================================

    Map<String, Object> discoverSshPresets() {
        List<Map<String, Object>> hosts = new ArrayList<Map<String, Object>>();
        List<String> keys = new ArrayList<String>();
        String home = System.getProperty("user.home");
        if (home != null && !home.trim().isEmpty()) {
            Path sshDir = Paths.get(home).resolve(".ssh");
            if (Files.isDirectory(sshDir)) {
                // Discover private key candidates (filenames only, NEVER read private key contents)
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(sshDir)) {
                    for (Path p : stream) {
                        if (!Files.isRegularFile(p)) continue;
                        Path fn = p.getFileName();
                        if (fn == null) continue;
                        String name = fn.toString();
                        if (name.endsWith(".pub") || "config".equals(name) || name.startsWith("known_hosts") || "authorized_keys".equals(name)) {
                            continue;
                        }
                        if (name.startsWith("id_") || name.endsWith(".pem") || name.endsWith(".key")) {
                            keys.add(p.toAbsolutePath().normalize().toString());
                        }
                    }
                } catch (IOException ignored) {
                }
                // Parse ~/.ssh/config Host blocks
                Path configFile = sshDir.resolve("config");
                if (Files.isRegularFile(configFile)) {
                    hosts.addAll(parseSshConfigHosts(configFile));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("hosts", hosts);
        out.put("identityFiles", keys);
        return out;
    }

    static List<Map<String, Object>> parseSshConfigHosts(Path configFile) {
        List<Map<String, Object>> hosts = new ArrayList<Map<String, Object>>();
        try {
            List<String> lines = Files.readAllLines(configFile, StandardCharsets.UTF_8);
            Map<String, Object> current = null;
            for (String raw : lines) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int hash = line.indexOf('#');
                if (hash > 0) {
                    line = line.substring(0, hash).trim();
                }
                String[] parts = line.split("\\s+", 2);
                if (parts.length < 2) continue;
                String k = parts[0].toLowerCase(Locale.ROOT);
                String v = parts[1].trim();
                if ("host".equals(k)) {
                    if (v.contains("*") || v.contains("?")) {
                        current = null;
                        continue;
                    }
                    String alias = v.split("\\s+")[0];
                    current = new LinkedHashMap<String, Object>();
                    current.put("alias", alias);
                    current.put("host", alias);
                    current.put("port", Integer.valueOf(22));
                    hosts.add(current);
                } else if (current != null) {
                    if ("hostname".equals(k)) {
                        current.put("host", v);
                    } else if ("user".equals(k)) {
                        current.put("username", v);
                    } else if ("port".equals(k)) {
                        try {
                            current.put("port", Integer.valueOf(Integer.parseInt(v)));
                        } catch (NumberFormatException ignored) {
                        }
                    } else if ("identityfile".equals(k)) {
                        current.put("identityFile", v);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return hosts;
    }

    Map<String, Object> testSshConnection(ObjectNode body) throws IOException, InterruptedException {
        SshConfig ssh = parseSshConfig(body);
        if ("password".equals(ssh.authType) && (ssh.password == null || ssh.password.isEmpty())) {
            throw new IllegalArgumentException("SSH 密码登录需要填写密码");
        }
        long start = System.currentTimeMillis();
        List<String> cmd = buildSshProbeCommand(ssh);
        ProcessResult pr = runSshCommand(cmd, ssh, 14);
        long latencyMs = System.currentTimeMillis() - start;

        boolean ok = pr.exitCode == 0;
        String remoteOs = null;
        boolean dirExists = false;
        if (ok) {
            for (String line : pr.output.replace('\r', '\n').split("\n")) {
                String t = line.trim();
                if (t.startsWith("AI4J_OS=")) {
                    remoteOs = t.substring("AI4J_OS=".length()).trim();
                } else if ("AI4J_DIR_OK".equals(t)) {
                    dirExists = true;
                }
            }
        }
        String sanitizedOut = redactSecrets(pr.output, ssh.password);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.valueOf(ok));
        result.put("host", ssh.host);
        result.put("port", Integer.valueOf(ssh.port));
        result.put("username", ssh.username);
        result.put("remotePath", ssh.remotePath);
        result.put("authType", ssh.authType);
        result.put("latencyMs", Long.valueOf(latencyMs));
        if (remoteOs != null) {
            result.put("remoteOs", remoteOs);
        }
        result.put("remoteDirExists", Boolean.valueOf(dirExists));
        result.put("message", ok
                ? (dirExists ? "SSH 连接成功且远程目录存在" : "SSH 连接成功（注意：远程目录尚未创建）")
                : (sanitizedOut.isEmpty() ? "SSH 连接失败（exit " + pr.exitCode + "）" : sanitizedOut));
        return result;
    }

    WorkspaceRecord createSshWorkspace(ObjectNode body) throws IOException {
        SshConfig ssh = parseSshConfig(body);
        boolean savePassword = body == null || !body.has("savePassword") || body.get("savePassword").asBoolean(true);
        if ("password".equals(ssh.authType) && (ssh.password == null || ssh.password.isEmpty())) {
            throw new IllegalArgumentException("SSH 密码登录需要填写密码");
        }
        String customName = trimToNull(CliJson.getString(body, "name"));
        String displayName = customName != null
                ? customName
                : (ssh.username + "@" + ssh.host + ":" + folderDisplayName(Paths.get(ssh.remotePath)));
        String slug = slugify(ssh.username + "-" + ssh.host + "-" + folderDisplayName(Paths.get(ssh.remotePath)));
        Path bridgeDir = resolveManagedTargetDir(null, sshWorkspacesRoot, slug);
        Files.createDirectories(bridgeDir.resolve(".ai4j"));

        if ("password".equals(ssh.authType) && savePassword && ssh.password != null && !ssh.password.isEmpty()) {
            String encoded = Base64.getEncoder().encodeToString(ssh.password.getBytes(StandardCharsets.UTF_8));
            Path secretFile = bridgeDir.resolve(".ai4j").resolve("ssh-secret.dat");
            Files.write(secretFile, encoded.getBytes(StandardCharsets.UTF_8));
            ssh.passwordSaved = true;
        }

        Map<String, Object> sshMeta = ssh.toMap();
        Files.write(bridgeDir.resolve(".ai4j").resolve("ssh-target.json"), CliJson.toPrettyJsonBytes(sshMeta));

        String readme = "# SSH Remote Workspace\n\n"
                + "- **Target**: `ssh://" + ssh.username + "@" + ssh.host + ":" + ssh.port + ssh.remotePath + "`\n"
                + "- **Auth**: `" + ssh.authType + "`"
                + ("key".equals(ssh.authType) && ssh.identityFile != null ? " (`" + ssh.identityFile + "`)" : "")
                + ("password".equals(ssh.authType) && ssh.passwordSaved ? " (local credential saved)" : "") + "\n"
                + "- **Local Bridge**: `" + bridgeDir.toAbsolutePath().normalize() + "`\n";
        Files.write(bridgeDir.resolve(".ai4j").resolve("ssh-context.md"), readme.getBytes(StandardCharsets.UTF_8));

        WorkspaceRecord rec = new WorkspaceRecord();
        rec.path = bridgeDir.toAbsolutePath().normalize().toString();
        rec.name = displayName;
        rec.kind = KIND_SSH;
        rec.sourceType = SOURCE_SSH;
        rec.sourceUrl = "ssh://" + ssh.username + "@" + ssh.host + ":" + ssh.port + ssh.remotePath;
        rec.ssh = ssh;
        rec.createdAt = System.currentTimeMillis();
        return putRecord(rec);
    }

    private SshConfig parseSshConfig(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("SSH configuration is required");
        }
        String host = trimToNull(CliJson.getString(body, "host"));
        String username = trimToNull(CliJson.getString(body, "username"));
        String remotePath = trimToNull(CliJson.getString(body, "remotePath"));
        int port = body.has("port") ? body.get("port").asInt(22) : 22;
        String authType = trimToNull(CliJson.getString(body, "authType"));
        String identityFile = trimToNull(CliJson.getString(body, "identityFile"));
        String password = body.has("password") && !body.get("password").isNull() ? body.get("password").asText("") : null;

        if (host == null || !host.matches("^[A-Za-z0-9._:-]+$")) {
            throw new IllegalArgumentException("Valid SSH host is required");
        }
        if (username == null || !username.matches("^[A-Za-z0-9._-]+$")) {
            throw new IllegalArgumentException("Valid SSH username is required");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("SSH port must be between 1 and 65535");
        }
        if (remotePath == null) {
            remotePath = "~";
        }
        if (remotePath.contains("\n") || remotePath.contains("\r") || remotePath.contains(";") || remotePath.contains("`")) {
            throw new IllegalArgumentException("Invalid characters in remotePath");
        }
        String normalizedAuth = authType == null ? "key" : authType.toLowerCase(Locale.ROOT);
        if (!"key".equals(normalizedAuth) && !"agent".equals(normalizedAuth) && !"password".equals(normalizedAuth)) {
            throw new IllegalArgumentException("Unsupported SSH authType: " + normalizedAuth);
        }
        SshConfig cfg = new SshConfig();
        cfg.host = host;
        cfg.port = port;
        cfg.username = username;
        cfg.remotePath = remotePath;
        cfg.authType = normalizedAuth;
        cfg.identityFile = "key".equals(normalizedAuth) ? identityFile : null;
        cfg.password = "password".equals(normalizedAuth) ? password : null;
        return cfg;
    }

    private List<String> buildSshProbeCommand(SshConfig ssh) {
        List<String> cmd = new ArrayList<String>();
        cmd.add("ssh");
        if ("password".equals(ssh.authType)) {
            cmd.add("-o");
            cmd.add("PreferredAuthentications=password,keyboard-interactive");
            cmd.add("-o");
            cmd.add("PubkeyAuthentication=no");
            cmd.add("-o");
            cmd.add("NumberOfPasswordPrompts=1");
        } else {
            cmd.add("-o");
            cmd.add("BatchMode=yes");
        }
        cmd.add("-o");
        cmd.add("StrictHostKeyChecking=accept-new");
        cmd.add("-o");
        cmd.add("ConnectTimeout=6");
        cmd.add("-p");
        cmd.add(String.valueOf(ssh.port));
        if ("key".equals(ssh.authType) && ssh.identityFile != null && !ssh.identityFile.isEmpty()) {
            cmd.add("-i");
            cmd.add(ssh.identityFile);
        }
        cmd.add(ssh.username + "@" + ssh.host);
        String quotedPath = "'" + ssh.remotePath.replace("'", "'\"'\"'") + "'";
        cmd.add("echo AI4J_OS=$(uname -srm 2>/dev/null || echo remote); if [ -d " + quotedPath + " ]; then echo AI4J_DIR_OK; else echo AI4J_DIR_MISSING; fi");
        return cmd;
    }

    static SshConfig loadWorkspaceSshTarget(Path workspacePath) {
        if (workspacePath == null) {
            return null;
        }
        Path targetFile = workspacePath.toAbsolutePath().normalize().resolve(".ai4j").resolve("ssh-target.json");
        if (!Files.isRegularFile(targetFile)) {
            return null;
        }
        try {
            ObjectNode obj = CliJson.parseObject(Files.readAllBytes(targetFile));
            if (obj == null) {
                return null;
            }
            SshConfig cfg = SshConfig.fromJson(obj);
            if (cfg.host == null || cfg.username == null) {
                return null;
            }
            if (cfg.passwordSaved) {
                Path secretFile = workspacePath.toAbsolutePath().normalize().resolve(".ai4j").resolve("ssh-secret.dat");
                if (Files.isRegularFile(secretFile)) {
                    String encoded = new String(Files.readAllBytes(secretFile), StandardCharsets.UTF_8).trim();
                    if (!encoded.isEmpty()) {
                        cfg.password = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
                    }
                }
            }
            return cfg;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static List<String> buildSshExecCommand(SshConfig ssh, String remoteShellCmd) {
        List<String> cmd = new ArrayList<String>();
        cmd.add("ssh");
        if ("password".equals(ssh.authType)) {
            cmd.add("-o");
            cmd.add("PreferredAuthentications=password,keyboard-interactive");
            cmd.add("-o");
            cmd.add("PubkeyAuthentication=no");
            cmd.add("-o");
            cmd.add("NumberOfPasswordPrompts=1");
        } else {
            cmd.add("-o");
            cmd.add("BatchMode=yes");
        }
        cmd.add("-o");
        cmd.add("StrictHostKeyChecking=accept-new");
        cmd.add("-o");
        cmd.add("ConnectTimeout=10");
        cmd.add("-p");
        cmd.add(String.valueOf(ssh.port));
        if ("key".equals(ssh.authType) && ssh.identityFile != null && !ssh.identityFile.isEmpty()) {
            cmd.add("-i");
            cmd.add(ssh.identityFile);
        }
        cmd.add(ssh.username + "@" + ssh.host);
        cmd.add(remoteShellCmd);
        return cmd;
    }

    static String resolveRemoteTargetPath(SshConfig ssh, String relOrAbsPath) {
        String base = (ssh == null || ssh.remotePath == null || ssh.remotePath.trim().isEmpty())
                ? "~"
                : ssh.remotePath.trim();
        if (relOrAbsPath == null || relOrAbsPath.trim().isEmpty() || ".".equals(relOrAbsPath.trim())) {
            return base;
        }
        String p = relOrAbsPath.trim().replace('\\', '/');
        if (p.startsWith("/") || p.startsWith("~")) {
            return p;
        }
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if ("~".equals(base) || "~/".equals(base)) {
            return "~/" + p;
        }
        return base.endsWith("/") ? (base + p) : (base + "/" + p);
    }

    private static String shellQuoteRemotePath(String path) {
        if ("~".equals(path) || "~/".equals(path)) {
            return "$HOME";
        }
        if (path.startsWith("~/")) {
            String rest = path.substring(2);
            return "\"$HOME/\"'" + rest.replace("'", "'\"'\"'") + "'";
        }
        return "'" + path.replace("'", "'\"'\"'") + "'";
    }

    static String executeRemoteBashCommand(SshConfig ssh, String command, String cwd)
            throws IOException, InterruptedException {
        if (ssh == null || command == null || command.trim().isEmpty()) {
            throw new IllegalArgumentException("SSH target and command are required");
        }
        String effectiveDir = resolveRemoteTargetPath(ssh, cwd);
        String dirPrefix = "cd " + shellQuoteRemotePath(effectiveDir);
        List<String> cmd = buildSshExecCommand(ssh, dirPrefix + " && " + command);

        ProcessResult pr = runSshCommand(cmd, ssh, 60);
        String cleanOut = redactSecrets(pr.output, ssh.password);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("host", ssh.username + "@" + ssh.host + ":" + ssh.port);
        out.put("remoteDir", effectiveDir);
        out.put("exitCode", Integer.valueOf(pr.exitCode));
        out.put("stdout", cleanOut);
        if (pr.exitCode != 0) {
            throw new IllegalStateException("SSH command failed (exit " + pr.exitCode + "): " + cleanOut);
        }
        return CliJson.toJson(out);
    }

    static Map<String, Object> listRemoteFileTree(SshConfig ssh, String relDir)
            throws IOException, InterruptedException {
        if (ssh == null) {
            throw new IllegalArgumentException("SSH target is required");
        }
        String cleanRel = relDir == null ? "" : relDir.trim().replace('\\', '/');
        while (cleanRel.startsWith("./")) {
            cleanRel = cleanRel.substring(2);
        }
        while (cleanRel.endsWith("/")) {
            cleanRel = cleanRel.substring(0, cleanRel.length() - 1);
        }
        String targetDir = resolveRemoteTargetPath(ssh, cleanRel);
        String script = "cd " + shellQuoteRemotePath(targetDir)
                + " && (find . -maxdepth 1 -mindepth 1 -printf '%y\\t%s\\t%f\\n' 2>/dev/null"
                + " || for f in .* *; do [ \"$f\" = '.' ] || [ \"$f\" = '..' ] || [ ! -e \"$f\" ] && continue;"
                + " if [ -d \"$f\" ]; then printf 'd\\t0\\t%s\\n' \"$f\"; else s=$(wc -c < \"$f\" 2>/dev/null || echo 0); printf 'f\\t%s\\t%s\\n' \"$s\" \"$f\"; fi; done)";
        ProcessResult pr = runSshCommand(buildSshExecCommand(ssh, script), ssh, 20);
        if (pr.exitCode != 0) {
            throw new IOException("SSH file tree failed (exit " + pr.exitCode + "): " + redactSecrets(pr.output, ssh.password));
        }
        List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>();
        String[] lines = pr.output == null ? new String[0] : pr.output.split("\\r?\\n");
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t", 3);
            if (parts.length < 3) {
                continue;
            }
            String type = parts[0].trim();
            String name = parts[2].trim();
            if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                continue;
            }
            boolean isDir = "d".equals(type);
            if (isDir && (".git".equals(name) || "node_modules".equals(name) || "__pycache__".equals(name))) {
                continue;
            }
            long size = 0L;
            if (!isDir) {
                try {
                    size = Long.parseLong(parts[1].trim());
                } catch (NumberFormatException ignored) {
                }
            }
            String entryPath = cleanRel.isEmpty() ? name : (cleanRel + "/" + name);
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", name);
            item.put("path", entryPath);
            item.put("isDir", Boolean.valueOf(isDir));
            item.put("size", Long.valueOf(size));
            entries.add(item);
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
        out.put("dir", cleanRel);
        out.put("remoteDir", targetDir);
        out.put("entries", entries);
        return out;
    }

    static Map<String, Object> readRemoteFile(SshConfig ssh, String relPath, Integer startLine, Integer endLine)
            throws IOException, InterruptedException {
        if (ssh == null || relPath == null || relPath.trim().isEmpty()) {
            throw new IllegalArgumentException("SSH target and path are required");
        }
        String target = resolveRemoteTargetPath(ssh, relPath);
        String qTarget = shellQuoteRemotePath(target);
        int maxBytes = 256 * 1024;
        String readCmd;
        if (startLine != null && startLine.intValue() > 0) {
            int s = startLine.intValue();
            int e = (endLine != null && endLine.intValue() >= s) ? endLine.intValue() : (s + 400);
            readCmd = "test -f " + qTarget + " && sz=$(wc -c < " + qTarget + ") && printf '__AI4J_SZ__%s\\n' \"$sz\" && sed -n '" + s + "," + e + "p' " + qTarget + " | head -c " + maxBytes;
        } else {
            readCmd = "test -f " + qTarget + " && sz=$(wc -c < " + qTarget + ") && printf '__AI4J_SZ__%s\\n' \"$sz\" && head -c " + maxBytes + " " + qTarget;
        }
        ProcessResult pr = runSshCommand(buildSshExecCommand(ssh, readCmd), ssh, 25);
        if (pr.exitCode != 0) {
            throw new IOException("Remote file not found or unreadable: " + target + " (" + redactSecrets(pr.output, ssh.password) + ")");
        }
        String raw = pr.output == null ? "" : pr.output;
        long size = 0L;
        String content = raw;
        if (raw.startsWith("__AI4J_SZ__")) {
            int nl = raw.indexOf('\n');
            if (nl > 0) {
                try {
                    size = Long.parseLong(raw.substring("__AI4J_SZ__".length(), nl).trim());
                } catch (NumberFormatException ignored) {
                }
                content = raw.substring(nl + 1);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", relPath.trim().replace('\\', '/'));
        out.put("remotePath", target);
        out.put("size", Long.valueOf(size > 0L ? size : content.getBytes(StandardCharsets.UTF_8).length));
        out.put("truncated", Boolean.valueOf(size > maxBytes));
        out.put("content", content);
        return out;
    }

    static String writeRemoteFile(SshConfig ssh, String relPath, String content)
            throws IOException, InterruptedException {
        if (ssh == null || relPath == null || relPath.trim().isEmpty()) {
            throw new IllegalArgumentException("SSH target and path are required");
        }
        String target = resolveRemoteTargetPath(ssh, relPath);
        String qTarget = shellQuoteRemotePath(target);
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        String b64 = Base64.getEncoder().encodeToString(bytes);
        String script = "d=$(dirname " + qTarget + ") && mkdir -p \"$d\" && printf '%s' '" + b64 + "' | base64 -d > " + qTarget;
        ProcessResult pr = runSshCommand(buildSshExecCommand(ssh, script), ssh, 30);
        if (pr.exitCode != 0) {
            throw new IOException("SSH write_file failed (exit " + pr.exitCode + "): " + redactSecrets(pr.output, ssh.password));
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("path", relPath.trim().replace('\\', '/'));
        out.put("remotePath", target);
        out.put("bytes", Integer.valueOf(bytes.length));
        return CliJson.toJson(out);
    }

    static String applyRemotePatch(SshConfig ssh, String patchText)
            throws IOException, InterruptedException {
        if (ssh == null || patchText == null || patchText.trim().isEmpty()) {
            throw new IllegalArgumentException("SSH target and patch are required");
        }
        // Apply unified diff via remote `git apply` or `patch -p0`, or handle *** Begin Patch blocks in Java
        if (patchText.contains("*** Begin Patch")) {
            List<String> modified = new ArrayList<String>();
            String[] lines = patchText.split("\\r?\\n", -1);
            int i = 0;
            while (i < lines.length) {
                String line = lines[i];
                if (line.startsWith("*** Add File:")) {
                    String path = line.substring("*** Add File:".length()).trim();
                    i++;
                    StringBuilder sb = new StringBuilder();
                    while (i < lines.length && !lines[i].startsWith("*** ")) {
                        String l = lines[i];
                        if (l.startsWith("+")) {
                            sb.append(l.substring(1)).append('\n');
                        }
                        i++;
                    }
                    writeRemoteFile(ssh, path, sb.toString());
                    modified.add(path);
                } else if (line.startsWith("*** Delete File:")) {
                    String path = line.substring("*** Delete File:".length()).trim();
                    String target = resolveRemoteTargetPath(ssh, path);
                    ProcessResult pr = runSshCommand(buildSshExecCommand(ssh, "rm -f " + shellQuoteRemotePath(target)), ssh, 20);
                    if (pr.exitCode != 0) {
                        throw new IOException("SSH delete failed: " + redactSecrets(pr.output, ssh.password));
                    }
                    modified.add(path);
                    i++;
                } else if (line.startsWith("*** Update File:")) {
                    String path = line.substring("*** Update File:".length()).trim();
                    i++;
                    List<String> oldChunk = new ArrayList<String>();
                    List<String> newChunk = new ArrayList<String>();
                    String existing = String.valueOf(readRemoteFile(ssh, path, null, null).get("content"));
                    while (i < lines.length && !lines[i].startsWith("*** ")) {
                        String l = lines[i];
                        if (l.startsWith("@@")) {
                            if (!oldChunk.isEmpty() || !newChunk.isEmpty()) {
                                existing = applyExactHunk(existing, oldChunk, newChunk, path);
                                oldChunk.clear();
                                newChunk.clear();
                            }
                        } else if (l.startsWith("-")) {
                            oldChunk.add(l.substring(1));
                        } else if (l.startsWith("+")) {
                            newChunk.add(l.substring(1));
                        } else if (l.startsWith(" ")) {
                            oldChunk.add(l.substring(1));
                            newChunk.add(l.substring(1));
                        }
                        i++;
                    }
                    if (!oldChunk.isEmpty() || !newChunk.isEmpty()) {
                        existing = applyExactHunk(existing, oldChunk, newChunk, path);
                    }
                    writeRemoteFile(ssh, path, existing);
                    modified.add(path);
                } else {
                    i++;
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("modifiedFiles", modified);
            return CliJson.toJson(out);
        }
        String b64 = Base64.getEncoder().encodeToString(patchText.getBytes(StandardCharsets.UTF_8));
        String script = "cd " + shellQuoteRemotePath(resolveRemoteTargetPath(ssh, null))
                + " && printf '%s' '" + b64 + "' | base64 -d | (git apply --whitespace=nowarn - 2>/dev/null || patch -p0)";
        ProcessResult pr = runSshCommand(buildSshExecCommand(ssh, script), ssh, 30);
        if (pr.exitCode != 0) {
            throw new IOException("SSH apply_patch failed (exit " + pr.exitCode + "): " + redactSecrets(pr.output, ssh.password));
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("stdout", redactSecrets(pr.output, ssh.password));
        return CliJson.toJson(out);
    }

    private static String applyExactHunk(String content, List<String> oldLines, List<String> newLines, String path) {
        String oldBlock = joinLines(oldLines);
        String newBlock = joinLines(newLines);
        int idx = content.indexOf(oldBlock);
        if (idx < 0) {
            throw new IllegalStateException("Patch hunk did not match remote file: " + path);
        }
        return content.substring(0, idx) + newBlock + content.substring(idx + oldBlock.length());
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    private static ProcessResult runSshCommand(List<String> cmd, SshConfig ssh, int timeoutSeconds)
            throws IOException, InterruptedException {
        if (!"password".equals(ssh.authType)) {
            return runCommand(cmd, timeoutSeconds);
        }
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path askpass = Files.createTempFile("ai4j-ssh-askpass-", isWindows ? ".cmd" : ".sh");
        try {
            if (isWindows) {
                String script = "@echo off\r\npowershell -NoProfile -Command \"[Console]::Write($env:AI4J_SSH_PW)\"\r\n";
                Files.write(askpass, script.getBytes(StandardCharsets.UTF_8));
            } else {
                String script = "#!/bin/sh\nprintf '%s' \"$AI4J_SSH_PW\"\n";
                Files.write(askpass, script.getBytes(StandardCharsets.UTF_8));
                if (!askpass.toFile().setExecutable(true, true)) {
                    throw new IOException("Unable to mark temporary SSH askpass helper executable");
                }
            }
            Map<String, String> extraEnv = new LinkedHashMap<String, String>();
            extraEnv.put("SSH_ASKPASS", askpass.toAbsolutePath().normalize().toString());
            extraEnv.put("SSH_ASKPASS_REQUIRE", "force");
            extraEnv.put("DISPLAY", "ai4j:0");
            extraEnv.put("AI4J_SSH_PW", ssh.password == null ? "" : ssh.password);
            return runCommand(cmd, extraEnv, timeoutSeconds);
        } finally {
            try {
                Files.deleteIfExists(askpass);
            } catch (IOException ignored) {
            }
        }
    }

    // =========================================================================
    // Registry Persistence & Helpers
    // =========================================================================

    private void loadRegistry() {
        if (!Files.isRegularFile(registryFile)) {
            return;
        }
        synchronized (lock) {
            try {
                ObjectNode root = CliJson.parseObject(Files.readAllBytes(registryFile));
                if (root == null) return;
                JsonNode arr = root.get("workspaces");
                if (arr == null || !arr.isArray()) return;
                for (JsonNode item : arr) {
                    if (!item.isObject()) continue;
                    WorkspaceRecord rec = WorkspaceRecord.fromJson((ObjectNode) item);
                    if (rec != null && rec.path != null && Files.isDirectory(Paths.get(rec.path))) {
                        records.put(canonicalKey(rec.path), rec);
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private void saveRegistryLocked() {
        try {
            Path parent = registryFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(records.size());
            for (WorkspaceRecord r : records.values()) {
                list.add(r.toMap());
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("workspaces", list);
            Files.write(registryFile, CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) {
        }
    }

    private Path resolveManagedTargetDir(String customTarget, Path managedRoot, String slug) {
        if (customTarget != null && !customTarget.trim().isEmpty()) {
            return Paths.get(customTarget.trim()).toAbsolutePath().normalize();
        }
        Path candidate = managedRoot.resolve(slug);
        int idx = 2;
        while (Files.exists(candidate)) {
            candidate = managedRoot.resolve(slug + "-" + idx);
            idx++;
        }
        return candidate.toAbsolutePath().normalize();
    }

    private static boolean isDirectoryEmpty(Path dir) throws IOException {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            return !ds.iterator().hasNext();
        }
    }

    private static ProcessResult runCommand(List<String> cmd, int timeoutSeconds) throws IOException, InterruptedException {
        return runCommand(cmd, null, timeoutSeconds);
    }

    private static ProcessResult runCommand(List<String> cmd, Map<String, String> extraEnv, int timeoutSeconds)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (extraEnv != null && !extraEnv.isEmpty()) {
            pb.environment().putAll(extraEnv);
        }
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() < 4000) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
        }
        boolean finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            return new ProcessResult(-1, "Command timed out after " + timeoutSeconds + "s");
        }
        return new ProcessResult(p.exitValue(), sb.toString().trim());
    }

    private static String redactSecrets(String text, String secret) {
        if (text == null || secret == null || secret.isEmpty()) {
            return text == null ? "" : text;
        }
        return text.replace(secret, "***");
    }

    private static boolean isZipBytes(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && bytes[0] == 0x50 && bytes[1] == 0x4B
                && (bytes[2] == 0x03 || bytes[2] == 0x05 || bytes[2] == 0x07);
    }

    private static boolean isHtmlPayload(DownloadedPayload p) {
        if (p == null) return false;
        if (p.contentType != null && p.contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
            return true;
        }
        if (p.bytes != null && p.bytes.length > 15) {
            String head = new String(p.bytes, 0, Math.min(200, p.bytes.length), StandardCharsets.UTF_8)
                    .trim().toLowerCase(Locale.ROOT);
            return head.startsWith("<!doctype html") || head.startsWith("<html");
        }
        return false;
    }

    private static String parseContentDispositionFilename(String header) {
        if (header == null || header.isEmpty()) return null;
        Matcher m = Pattern.compile("filename\\*?=(?:UTF-8''|\"?)([^\";]+)", Pattern.CASE_INSENSITIVE).matcher(header);
        if (m.find()) {
            return m.group(1).replace("\"", "").trim();
        }
        return null;
    }

    private static String inferFileNameFromUrl(String url) {
        int q = url.indexOf('?');
        String base = q >= 0 ? url.substring(0, q) : url;
        int slash = base.lastIndexOf('/');
        String name = slash >= 0 ? base.substring(slash + 1) : base;
        return name.isEmpty() ? "resource.bin" : name;
    }

    private static String stripArchiveExtension(String name) {
        if (name == null) return "";
        String s = name.trim();
        if (s.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return s.substring(0, s.length() - 4);
        }
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }

    private static String sanitizeSingleFileName(String name) {
        String s = name == null ? "file.dat" : name.replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        s = s.replaceAll("[<>:\"|?*]", "_").trim();
        return s.isEmpty() || "..".equals(s) ? "file.dat" : s;
    }

    private static String slugify(String raw) {
        String s = raw == null ? "workspace" : raw.trim().toLowerCase(Locale.ROOT);
        s = s.replaceAll("[^a-z0-9\\u4e00-\\u9fa5._-]+", "-").replaceAll("^-+|-+$", "");
        if (s.isEmpty()) return "workspace";
        return s.length() > 48 ? s.substring(0, 48) : s;
    }

    private static String folderDisplayName(Path p) {
        if (p == null) return "workspace";
        Path fn = p.getFileName();
        return fn == null ? p.toString() : fn.toString();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    // =========================================================================
    // Data Structures
    // =========================================================================

    static final class WorkspaceRecord {
        String path; String name; String kind; String sourceType; String sourceUrl; String branch;
        int fileCount; long createdAt; long lastOpenedAt; SshConfig ssh;
        List<WorkspaceFolderSupport.FolderEntry> additionalFolders = new ArrayList<WorkspaceFolderSupport.FolderEntry>();

        WorkspaceRecord copy() {
            WorkspaceRecord c = new WorkspaceRecord();
            c.path = this.path; c.name = this.name; c.kind = this.kind; c.sourceType = this.sourceType;
            c.sourceUrl = this.sourceUrl; c.branch = this.branch; c.fileCount = this.fileCount;
            c.createdAt = this.createdAt; c.lastOpenedAt = this.lastOpenedAt;
            c.ssh = this.ssh == null ? null : this.ssh.copy();
            c.additionalFolders = WorkspaceFolderSupport.copyEntries(this.additionalFolders);
            return c;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("path", path); m.put("name", name);
            m.put("kind", kind == null ? KIND_PROJECT : kind);
            m.put("sourceType", sourceType == null ? SOURCE_LOCAL : sourceType);
            if (sourceUrl != null) m.put("sourceUrl", sourceUrl);
            if (branch != null) m.put("branch", branch);
            if (fileCount > 0) m.put("fileCount", Integer.valueOf(fileCount));
            if (createdAt > 0L) m.put("createdAt", Long.valueOf(createdAt));
            if (lastOpenedAt > 0L) m.put("lastOpenedAt", Long.valueOf(lastOpenedAt));
            if (ssh != null) m.put("ssh", ssh.toMap());
            if (additionalFolders != null && !additionalFolders.isEmpty()) {
                m.put("additionalFolders", WorkspaceFolderSupport.toMapList(additionalFolders));
            }
            return m;
        }

        static WorkspaceRecord fromJson(ObjectNode obj) {
            String path = trimToNull(CliJson.getString(obj, "path"));
            if (path == null) return null;
            WorkspaceRecord r = new WorkspaceRecord();
            r.path = Paths.get(path).toAbsolutePath().normalize().toString();
            r.name = trimToNull(CliJson.getString(obj, "name"));
            r.kind = trimToNull(CliJson.getString(obj, "kind"));
            r.sourceType = trimToNull(CliJson.getString(obj, "sourceType"));
            r.sourceUrl = trimToNull(CliJson.getString(obj, "sourceUrl"));
            r.branch = trimToNull(CliJson.getString(obj, "branch"));
            r.fileCount = obj.has("fileCount") ? obj.get("fileCount").asInt(0) : 0;
            r.createdAt = obj.has("createdAt") ? obj.get("createdAt").asLong(0L) : 0L;
            r.lastOpenedAt = obj.has("lastOpenedAt") ? obj.get("lastOpenedAt").asLong(0L) : 0L;
            JsonNode sshNode = obj.get("ssh");
            if (sshNode != null && sshNode.isObject()) r.ssh = SshConfig.fromJson((ObjectNode) sshNode);
            r.additionalFolders = WorkspaceFolderSupport.parseFolders(obj.get("additionalFolders"), Paths.get(r.path), false);
            return r;
        }
    }

    static final class SshConfig {
        String host; int port = 22; String username; String remotePath = "~"; String authType = "key";
        String identityFile; boolean passwordSaved; transient String password;

        SshConfig copy() {
            SshConfig c = new SshConfig();
            c.host = this.host; c.port = this.port; c.username = this.username; c.remotePath = this.remotePath;
            c.authType = this.authType; c.identityFile = this.identityFile; c.passwordSaved = this.passwordSaved;
            return c;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("host", host); m.put("port", Integer.valueOf(port)); m.put("username", username);
            m.put("remotePath", remotePath); m.put("authType", authType);
            if (identityFile != null) m.put("identityFile", identityFile);
            if (passwordSaved) m.put("passwordSaved", Boolean.TRUE);
            return m;
        }

        static SshConfig fromJson(ObjectNode obj) {
            SshConfig c = new SshConfig();
            c.host = trimToNull(CliJson.getString(obj, "host"));
            c.port = obj.has("port") ? obj.get("port").asInt(22) : 22;
            c.username = trimToNull(CliJson.getString(obj, "username"));
            c.remotePath = trimToNull(CliJson.getString(obj, "remotePath"));
            if (c.remotePath == null) c.remotePath = "~";
            c.authType = trimToNull(CliJson.getString(obj, "authType"));
            if (c.authType == null) c.authType = "key";
            c.identityFile = trimToNull(CliJson.getString(obj, "identityFile"));
            c.passwordSaved = obj.has("passwordSaved") && obj.get("passwordSaved").asBoolean(false);
            return c;
        }
    }

    private static final class ProcessResult {
        final int exitCode;
        final String output;

        ProcessResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }
    }

    private static final class DownloadedPayload {
        final byte[] bytes;
        final String contentType;
        final String fileName;

        DownloadedPayload(byte[] bytes, String contentType, String fileName) {
            this.bytes = bytes;
            this.contentType = contentType;
            this.fileName = fileName;
        }
    }

    private static final class ZipEntryData {
        final String path;
        final byte[] bytes;

        ZipEntryData(String path, byte[] bytes) {
            this.path = path;
            this.bytes = bytes;
        }
    }
}
