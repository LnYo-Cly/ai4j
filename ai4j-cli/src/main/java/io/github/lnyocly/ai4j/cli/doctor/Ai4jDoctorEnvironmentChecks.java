package io.github.lnyocly.ai4j.cli.doctor;

import io.github.lnyocly.ai4j.coding.shell.DefaultShellProfileProvider;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;
import io.github.lnyocly.ai4j.tool.RipgrepBinaryResolver;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Host runtime environment diagnostic checks (Shell profile detection & Ripgrep engine availability)
 * extracted from {@link Ai4jDoctorService}.
 */
final class Ai4jDoctorEnvironmentChecks {

    private Ai4jDoctorEnvironmentChecks() {
    }

    static Map<String, Object> checkShell(String configuredProfile) {
        List<Map<String, Object>> detected = new ArrayList<Map<String, Object>>();
        String activeId = configuredProfile;
        try {
            DefaultShellProfileProvider provider = new DefaultShellProfileProvider();
            List<ShellProfile> profiles = provider.listProfiles();
            if (profiles != null) {
                for (ShellProfile p : profiles) {
                    if (p == null) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("id", p.getId());
                    row.put("label", p.getLabel());
                    row.put("kind", p.getKind() == null ? null : p.getKind().name());
                    row.put("executablePath", p.getExecutablePath());
                    detected.add(row);
                }
                if (DefaultShellProfileProvider.PROFILE_AUTO.equalsIgnoreCase(configuredProfile) && !profiles.isEmpty()) {
                    activeId = profiles.get(0).getId();
                }
            }
        } catch (Throwable ignored) {
        }

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("configuredProfile", configuredProfile);
        details.put("activeProfile", activeId);
        details.put("detectedCount", Integer.valueOf(detected.size()));
        details.put("profiles", detected);

        String status = detected.isEmpty() ? Ai4jDoctorService.STATUS_WARN : Ai4jDoctorService.STATUS_OK;
        String summary = detected.isEmpty()
                ? "No shell profiles detected (configured=" + configuredProfile + ")"
                : "Active=" + activeId + " (" + detected.size() + " detected shell profile(s))";
        return buildCheck("shell", "Shell Environment", status, summary, details);
    }

    static Map<String, Object> checkRipgrep(Path ai4jHome, Map<String, String> env, Properties properties) {
        RipgrepBinaryResolver.Resolution resolution = RipgrepBinaryResolver.resolve(null, env, properties, ai4jHome);
        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("available", Boolean.valueOf(resolution.isAvailable()));
        details.put("source", resolution.getSource());
        if (resolution.isAvailable()) {
            String binPath = resolution.getBinaryPath().toString();
            String version = RipgrepBinaryResolver.probeVersion(resolution.getBinaryPath(), 2000L);
            details.put("binaryPath", binPath);
            details.put("engine", "ripgrep");
            if (version != null && !version.trim().isEmpty()) {
                details.put("version", version);
            }
            String summary = (version == null || version.trim().isEmpty())
                    ? "Native rg ready (source=" + resolution.getSource() + ", path=" + binPath + ")"
                    : "Native " + version + " ready (source=" + resolution.getSource() + ")";
            return buildCheck("ripgrep", "Ripgrep Search Engine", Ai4jDoctorService.STATUS_OK, summary, details);
        }
        details.put("engine", "java-fallback");
        String summary = "Using built-in Java fallback (install rg or set AI4J_RG_PATH for native speed)";
        return buildCheck("ripgrep", "Ripgrep Search Engine", Ai4jDoctorService.STATUS_OK, summary, details);
    }

    private static Map<String, Object> buildCheck(String id,
                                                  String name,
                                                  String status,
                                                  String summary,
                                                  Map<String, Object> details) {
        Map<String, Object> check = new LinkedHashMap<String, Object>();
        check.put("id", id);
        check.put("name", name);
        check.put("status", status);
        check.put("summary", summary);
        check.put("details", details);
        return check;
    }
}
