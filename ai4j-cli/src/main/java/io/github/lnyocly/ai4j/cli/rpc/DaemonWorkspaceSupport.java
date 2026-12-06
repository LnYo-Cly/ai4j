package io.github.lnyocly.ai4j.cli.rpc;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Package-private helper for daemon workspace canonicalization, listing payload assembly,
 * and safe removal with default-workspace reassignment.
 */
final class DaemonWorkspaceSupport {

    static final String NO_PROJECT_WORKSPACE_ID = "__no_project__";

    private DaemonWorkspaceSupport() {
    }

    static Path resolveNoProjectDir() {
        String home = System.getProperty("user.home");
        Path dir = (home == null || home.trim().isEmpty())
                ? Paths.get(".ai4j").resolve("general-chat")
                : Paths.get(home).resolve(".ai4j").resolve("general-chat");
        Path normalized = dir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(normalized);
        } catch (IOException ignored) {
        }
        return resolveCanonicalWorkspacePath(normalized);
    }

    static boolean isNoProjectPath(Path path) {
        if (path == null) {
            return false;
        }
        String norm = path.toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        return norm.endsWith("/.ai4j/general-chat") || ".ai4j/general-chat".equals(norm);
    }

    private static String resolveMaybeNoProject(String raw) {
        if (NO_PROJECT_WORKSPACE_ID.equals(raw)) {
            return resolveNoProjectDir().toString();
        }
        return raw;
    }

    static Path resolveCanonicalWorkspacePath(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        try {
            if (Files.exists(normalized)) {
                normalized = normalized.toRealPath();
            }
        } catch (IOException ignored) {
        }
        return normalized;
    }

    static String canonicalWorkspaceKey(Path path) {
        String s = path.toAbsolutePath().normalize().toString();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win") ? s.toLowerCase(Locale.ROOT) : s;
    }

    static String resolveWorkspaceParam(Map<String, String> query,
                                        Map<String, String> headers,
                                        Path defaultWorkspace) {
        if (query != null) {
            String fromQuery = trimToNull(query.get("workspace"));
            if (fromQuery != null) {
                return resolveMaybeNoProject(fromQuery);
            }
        }
        if (headers != null) {
            String fromUtf8Header = trimToNull(headers.get(Ai4jHttpDaemonServer.HEADER_WORKSPACE_UTF8));
            if (fromUtf8Header != null) {
                String decoded = decodePercentHeader(fromUtf8Header);
                if (!isBlank(decoded)) {
                    return resolveMaybeNoProject(decoded);
                }
            }
            String fromHeader = trimToNull(headers.get(Ai4jHttpDaemonServer.HEADER_WORKSPACE));
            if (fromHeader != null) {
                return resolveMaybeNoProject(fromHeader);
            }
        }
        return defaultWorkspace == null ? "" : defaultWorkspace.toString();
    }

    static String decodePercentHeader(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        try {
            return URLDecoder.decode(raw.trim().replace("+", "%2B"), "UTF-8").trim();
        } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
            return raw.trim();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static Map<String, Object> buildWorkspacesPayload(Map<String, TuiBridgeService> workspaces,
                                                      WorkspaceProvisioningService provisioner,
                                                      Path builtinDefault) {
        Map<String, Map<String, Object>> byPath = new LinkedHashMap<String, Map<String, Object>>();
        String builtinDefaultKey = builtinDefault == null
                ? ""
                : canonicalWorkspaceKey(resolveCanonicalWorkspacePath(builtinDefault));
        String noProjectKey = canonicalWorkspaceKey(resolveNoProjectDir());
        for (Map.Entry<String, TuiBridgeService> entry : workspaces.entrySet()) {
            if (entry.getKey().equals(noProjectKey)) {
                continue;
            }
            Map<String, Object> snap = new LinkedHashMap<String, Object>(entry.getValue().buildSessionSnapshot());
            WorkspaceProvisioningService.WorkspaceRecord rec = provisioner.getRecord(entry.getKey());
            enrichWorkspaceRow(snap, rec);
            if (!builtinDefaultKey.isEmpty() && entry.getKey().equals(builtinDefaultKey)) {
                snap.put("workspaceName", "默认工作区");
                snap.put("kind", "default");
                snap.put("sourceType", "default");
            }
            byPath.put(entry.getKey(), snap);
        }
        for (WorkspaceProvisioningService.WorkspaceRecord rec : provisioner.listRecords()) {
            if (rec == null || rec.path == null) {
                continue;
            }
            Path recPath = resolveCanonicalWorkspacePath(Paths.get(rec.path));
            String recKey = canonicalWorkspaceKey(recPath);
            if (noProjectKey.equals(recKey) || byPath.containsKey(recKey)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            Path recFileName = recPath.getFileName();
            row.put("workspace", rec.path);
            row.put("workspaceName", rec.name != null ? rec.name : (recFileName == null ? rec.path : recFileName.toString()));
            row.put("busy", Boolean.FALSE);
            enrichWorkspaceRow(row, rec);
            if (!builtinDefaultKey.isEmpty() && recKey.equals(builtinDefaultKey)) {
                row.put("workspaceName", "默认工作区");
                row.put("kind", "default");
                row.put("sourceType", "default");
            }
            byPath.put(recKey, row);
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("workspaces", new ArrayList<Map<String, Object>>(byPath.values()));
        return result;
    }

    static RemoveOutcome removeWorkspace(String rawWsPath,
                                         Map<String, TuiBridgeService> workspaces,
                                         WorkspaceProvisioningService provisioner,
                                         Path currentDefaultWorkspace,
                                         Path builtinDefault) {
        if (rawWsPath == null || rawWsPath.trim().isEmpty()) {
            return RemoveOutcome.error(400, "Bad Request", "Workspace path is required");
        }
        Path rawDir = Paths.get(rawWsPath.trim()).toAbsolutePath().normalize();
        Path canonicalDir = resolveCanonicalWorkspacePath(rawDir);
        String key = canonicalWorkspaceKey(canonicalDir);
        String rawKey = canonicalWorkspaceKey(rawDir);
        String builtinDefaultKey = builtinDefault == null
                ? ""
                : canonicalWorkspaceKey(resolveCanonicalWorkspacePath(builtinDefault));
        if (!builtinDefaultKey.isEmpty() && key.equals(builtinDefaultKey)) {
            return RemoveOutcome.error(409, "Conflict", "Built-in default workspace cannot be removed");
        }

        Map<String, Path> knownWorkspaces = collectKnownWorkspaces(workspaces, provisioner);
        if (knownWorkspaces.containsKey(key) && knownWorkspaces.size() <= 1) {
            return RemoveOutcome.error(409, "Conflict", "Cannot remove the last remaining workspace");
        }

        provisioner.removeRecord(rawDir.toString());
        if (!rawKey.equals(key)) {
            provisioner.removeRecord(canonicalDir.toString());
        }
        for (WorkspaceProvisioningService.WorkspaceRecord rec : provisioner.listRecords()) {
            if (rec == null || rec.path == null) {
                continue;
            }
            String recKey = canonicalWorkspaceKey(resolveCanonicalWorkspacePath(Paths.get(rec.path)));
            if (key.equals(recKey)) {
                provisioner.removeRecord(rec.path);
            }
        }

        TuiBridgeService removed = workspaces.remove(key);
        if (removed == null && !rawKey.equals(key)) {
            removed = workspaces.remove(rawKey);
        }

        Path replacementDefault = null;
        if (currentDefaultWorkspace != null
                && key.equals(canonicalWorkspaceKey(resolveCanonicalWorkspacePath(currentDefaultWorkspace)))) {
            replacementDefault = selectReplacementDefaultWorkspace(key, workspaces, knownWorkspaces);
        }
        return RemoveOutcome.removed(removed, replacementDefault);
    }

    private static Map<String, Path> collectKnownWorkspaces(Map<String, TuiBridgeService> workspaces,
                                                            WorkspaceProvisioningService provisioner) {
        Map<String, Path> known = new LinkedHashMap<String, Path>();
        String noProjectKey = canonicalWorkspaceKey(resolveNoProjectDir());
        for (Map.Entry<String, TuiBridgeService> entry : workspaces.entrySet()) {
            if (noProjectKey.equals(entry.getKey())) {
                continue;
            }
            Object wsVal = entry.getValue().buildSessionSnapshot().get("workspace");
            Path path = wsVal instanceof String && !isBlank((String) wsVal)
                    ? resolveCanonicalWorkspacePath(Paths.get((String) wsVal))
                    : resolveCanonicalWorkspacePath(Paths.get(entry.getKey()));
            if (isNoProjectPath(path)) {
                continue;
            }
            known.put(entry.getKey(), path);
        }
        for (WorkspaceProvisioningService.WorkspaceRecord rec : provisioner.listRecords()) {
            if (rec == null || isBlank(rec.path)) {
                continue;
            }
            Path recPath = resolveCanonicalWorkspacePath(Paths.get(rec.path));
            String recKey = canonicalWorkspaceKey(recPath);
            if (noProjectKey.equals(recKey) || isNoProjectPath(recPath)) {
                continue;
            }
            if (!known.containsKey(recKey)) {
                known.put(recKey, recPath);
            }
        }
        return known;
    }

    private static Path selectReplacementDefaultWorkspace(String removedKey,
                                                          Map<String, TuiBridgeService> workspaces,
                                                          Map<String, Path> knownWorkspaces) {
        String noProjectKey = canonicalWorkspaceKey(resolveNoProjectDir());
        for (Map.Entry<String, TuiBridgeService> entry : workspaces.entrySet()) {
            if (!removedKey.equals(entry.getKey()) && !noProjectKey.equals(entry.getKey())) {
                Object wsVal = entry.getValue().buildSessionSnapshot().get("workspace");
                Path candidate = wsVal instanceof String && !isBlank((String) wsVal)
                        ? resolveCanonicalWorkspacePath(Paths.get((String) wsVal))
                        : resolveCanonicalWorkspacePath(Paths.get(entry.getKey()));
                if (!isNoProjectPath(candidate)) {
                    return candidate;
                }
            }
        }
        for (Map.Entry<String, Path> entry : knownWorkspaces.entrySet()) {
            if (!removedKey.equals(entry.getKey())
                    && !noProjectKey.equals(entry.getKey())
                    && entry.getValue() != null
                    && !isNoProjectPath(entry.getValue())
                    && Files.isDirectory(entry.getValue())) {
                return entry.getValue();
            }
        }
        return resolveCanonicalWorkspacePath(Ai4jHttpDaemonServer.ensureBuiltinDefaultWorkspace());
    }

    private static void enrichWorkspaceRow(Map<String, Object> row, WorkspaceProvisioningService.WorkspaceRecord rec) {
        if (rec == null) {
            row.put("kind", WorkspaceProvisioningService.KIND_PROJECT);
            row.put("sourceType", WorkspaceProvisioningService.SOURCE_LOCAL);
            return;
        }
        if (rec.name != null && !rec.name.trim().isEmpty()) {
            row.put("workspaceName", rec.name);
        }
        row.put("kind", rec.kind != null ? rec.kind : WorkspaceProvisioningService.KIND_PROJECT);
        row.put("sourceType", rec.sourceType != null ? rec.sourceType : WorkspaceProvisioningService.SOURCE_LOCAL);
        if (rec.sourceUrl != null) {
            row.put("sourceUrl", rec.sourceUrl);
        }
        if (rec.branch != null) {
            row.put("branch", rec.branch);
        }
        if (rec.ssh != null) {
            row.put("ssh", rec.ssh.toMap());
        }
        if (rec.additionalFolders != null && !rec.additionalFolders.isEmpty()) {
            row.put("additionalFolders", WorkspaceFolderSupport.toMapList(rec.additionalFolders));
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    static final class RemoveOutcome {
        final int errorStatus;
        final String errorReason;
        final String errorMessage;
        final TuiBridgeService removedService;
        final Path replacementDefaultWorkspace;

        private RemoveOutcome(int errorStatus,
                              String errorReason,
                              String errorMessage,
                              TuiBridgeService removedService,
                              Path replacementDefaultWorkspace) {
            this.errorStatus = errorStatus;
            this.errorReason = errorReason;
            this.errorMessage = errorMessage;
            this.removedService = removedService;
            this.replacementDefaultWorkspace = replacementDefaultWorkspace;
        }

        static RemoveOutcome error(int status, String reason, String message) {
            return new RemoveOutcome(status, reason, message, null, null);
        }

        static RemoveOutcome removed(TuiBridgeService removedService, Path replacementDefaultWorkspace) {
            return new RemoveOutcome(0, null, null, removedService, replacementDefaultWorkspace);
        }

        boolean hasError() {
            return errorStatus > 0;
        }
    }
}
