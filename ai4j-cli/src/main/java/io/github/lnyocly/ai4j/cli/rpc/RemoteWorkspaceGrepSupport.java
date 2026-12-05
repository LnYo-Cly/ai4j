package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Remote SSH workspace grep bridge preferring remote {@code rg} with POSIX {@code grep -rn} fallback.
 */
final class RemoteWorkspaceGrepSupport {

    private RemoteWorkspaceGrepSupport() {
    }

    static String grepRemoteWorkspace(WorkspaceProvisioningService.SshConfig ssh,
                                      String pattern,
                                      String relPath,
                                      String glob,
                                      String type,
                                      String outputMode,
                                      boolean caseInsensitive,
                                      boolean fixedStrings,
                                      int maxResults) throws IOException, InterruptedException {
        if (ssh == null || pattern == null || pattern.trim().isEmpty()) {
            throw new IllegalArgumentException("SSH target and pattern are required");
        }
        String effectivePath = (relPath == null || relPath.trim().isEmpty()) ? "." : relPath.trim();
        String target = WorkspaceProvisioningService.resolveRemoteTargetPath(ssh, effectivePath);
        String qTarget = WorkspaceProvisioningService.shellQuoteRemotePath(target);
        String qPattern = WorkspaceProvisioningService.shellQuoteRemotePath(pattern.trim());
        int limit = maxResults <= 0 ? 100 : maxResults;
        String mode = (outputMode == null || outputMode.trim().isEmpty())
                ? "content" : outputMode.trim().toLowerCase(Locale.ROOT);

        StringBuilder rgFlags = new StringBuilder("--no-config --color=never --no-heading --with-filename --line-number");
        StringBuilder grepFlags = new StringBuilder("-rn");
        if (caseInsensitive) {
            rgFlags.append(" -i");
            grepFlags.append(" -i");
        }
        if (fixedStrings) {
            rgFlags.append(" -F");
            grepFlags.append(" -F");
        } else {
            grepFlags.append(" -E");
        }
        if ("files_with_matches".equals(mode)) {
            rgFlags.append(" -l");
            grepFlags.append(" -l");
        } else if ("count".equals(mode)) {
            rgFlags.append(" -c");
            grepFlags.append(" -c");
        }
        if (type != null && !type.trim().isEmpty()) {
            rgFlags.append(" -t ").append(WorkspaceProvisioningService.shellQuoteRemotePath(type.trim()));
        }
        if (glob != null && !glob.trim().isEmpty()) {
            rgFlags.append(" -g ").append(WorkspaceProvisioningService.shellQuoteRemotePath(glob.trim()));
            grepFlags.append(" --include=").append(WorkspaceProvisioningService.shellQuoteRemotePath(glob.trim()));
        }
        grepFlags.append(" --exclude-dir=.git --exclude-dir=node_modules --exclude-dir=target --exclude-dir=dist --exclude-dir=build");

        String script = "if command -v rg >/dev/null 2>&1; then "
                + "printf '__AI4J_ENG__ssh-ripgrep\\n'; "
                + "rg " + rgFlags + " -- " + qPattern + " " + qTarget + " | head -n " + (limit + 1) + "; "
                + "else "
                + "printf '__AI4J_ENG__ssh-grep\\n'; "
                + "grep " + grepFlags + " -- " + qPattern + " " + qTarget + " 2>/dev/null | head -n " + (limit + 1) + "; "
                + "fi";

        WorkspaceProvisioningService.ProcessResult pr = WorkspaceProvisioningService.runSshCommand(
                WorkspaceProvisioningService.buildSshExecCommand(ssh, script), ssh, 30);
        String raw = pr.output == null ? "" : pr.output;
        String engine = "ssh-grep";
        String body = raw;
        if (raw.startsWith("__AI4J_ENG__")) {
            int nl = raw.indexOf('\n');
            if (nl > 0) {
                engine = raw.substring("__AI4J_ENG__".length(), nl).trim();
                body = raw.substring(nl + 1);
            }
        }

        String rootPrefix = ssh.remotePath == null ? "" : ssh.remotePath.replace('\\', '/');
        if (!rootPrefix.isEmpty() && !rootPrefix.endsWith("/")) {
            rootPrefix = rootPrefix + "/";
        }

        List<Map<String, Object>> matches = new ArrayList<Map<String, Object>>();
        List<String> files = new ArrayList<String>();
        Set<String> matchedFiles = new LinkedHashSet<String>();
        boolean truncated = false;
        int totalMatches = 0;

        for (String line : body.split("\\r?\\n")) {
            if (line == null || line.isEmpty()) {
                continue;
            }
            if ("files_with_matches".equals(mode)) {
                if (files.size() >= limit) {
                    truncated = true;
                    break;
                }
                String relFile = stripRemotePrefix(line.trim(), rootPrefix);
                files.add(relFile);
                matchedFiles.add(relFile);
                totalMatches++;
            } else if ("count".equals(mode)) {
                int colon = line.lastIndexOf(':');
                if (colon <= 0) {
                    continue;
                }
                int cnt;
                try {
                    cnt = Integer.parseInt(line.substring(colon + 1).trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (cnt <= 0) {
                    continue;
                }
                if (matches.size() >= limit) {
                    truncated = true;
                    break;
                }
                String relFile = stripRemotePrefix(line.substring(0, colon).trim(), rootPrefix);
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("file", relFile);
                row.put("count", Integer.valueOf(cnt));
                matches.add(row);
                matchedFiles.add(relFile);
                totalMatches += cnt;
            } else {
                int firstColon = line.indexOf(':');
                int secondColon = firstColon > 0 ? line.indexOf(':', firstColon + 1) : -1;
                if (firstColon <= 0 || secondColon <= firstColon) {
                    continue;
                }
                int lineNum;
                try {
                    lineNum = Integer.parseInt(line.substring(firstColon + 1, secondColon).trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (matches.size() >= limit) {
                    truncated = true;
                    break;
                }
                String relFile = stripRemotePrefix(line.substring(0, firstColon).trim(), rootPrefix);
                String content = line.substring(secondColon + 1);
                if (content.length() > 500) {
                    content = content.substring(0, 500) + "...";
                }
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("file", relFile);
                row.put("line", Integer.valueOf(lineNum));
                row.put("content", content);
                matches.add(row);
                matchedFiles.add(relFile);
                totalMatches++;
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("pattern", pattern.trim());
        out.put("path", effectivePath);
        out.put("engine", engine);
        out.put("outputMode", mode);
        if ("files_with_matches".equals(mode)) {
            out.put("files", files);
        } else {
            out.put("matches", matches);
        }
        out.put("filesMatched", Integer.valueOf(matchedFiles.size()));
        out.put("totalMatches", Integer.valueOf(totalMatches));
        out.put("truncated", Boolean.valueOf(truncated));
        return CliJson.toJson(out);
    }

    private static String stripRemotePrefix(String rawPath, String rootPrefix) {
        String normalized = rawPath.replace('\\', '/');
        if (!rootPrefix.isEmpty() && normalized.startsWith(rootPrefix)) {
            return normalized.substring(rootPrefix.length());
        }
        return normalized;
    }
}
