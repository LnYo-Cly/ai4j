package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Resolves Worker runtime credentials and endpoints directly from {@link CliProviderProfile}
 * entries stored in {@code <configDir>/providers.json} (D22: key entered once in Models,
 * never duplicated in compute accounts or {@code runtime-instances.json}).
 */
public final class ProviderProfileRuntimeResolver {

    private final Path configDir;
    private final Path workspacePath;

    public ProviderProfileRuntimeResolver(Path configDir, Path workspacePath) {
        this.configDir = configDir == null
                ? Paths.get(System.getProperty("user.home", "."), ".ai4j").toAbsolutePath().normalize()
                : configDir.toAbsolutePath().normalize();
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
    }

    public Path getProvidersFile() {
        return configDir.resolve("providers.json").toAbsolutePath().normalize();
    }

    public CliProvidersConfig loadProvidersConfig() {
        Path file = getProvidersFile();
        if (!Files.isRegularFile(file)) {
            return new CliProvidersConfig();
        }
        try {
            CliProvidersConfig parsed = CliJson.fromJson(Files.readAllBytes(file), CliProvidersConfig.class);
            return parsed == null ? new CliProvidersConfig() : parsed;
        } catch (IOException | RuntimeException ignored) {
            return new CliProvidersConfig();
        }
    }

    public void saveProfile(String profileName, CliProviderProfile profile) throws IOException {
        String name = safeTrim(profileName);
        if (name == null) {
            throw new IllegalArgumentException("profileName is required");
        }
        CliProvidersConfig cfg = loadProvidersConfig();
        if (profile == null) {
            cfg.getProfiles().remove(name);
        } else {
            cfg.getProfiles().put(name, profile);
        }
        Path file = getProvidersFile();
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(file, CliJson.toPrettyJsonBytes(cfg));
    }

    public CliProviderProfile findProfile(String profileName) {
        String name = safeTrim(profileName);
        if (name == null) {
            return null;
        }
        CliProvidersConfig cfg = loadProvidersConfig();
        Map<String, CliProviderProfile> profiles = cfg.getProfiles();
        if (profiles == null || profiles.isEmpty()) {
            return null;
        }
        CliProviderProfile exact = profiles.get(name);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, CliProviderProfile> e : profiles.entrySet()) {
            if (e.getKey() != null && name.equalsIgnoreCase(e.getKey().trim())) {
                return e.getValue();
            }
        }
        return null;
    }

    public String resolveWorkspaceActiveProfile() {
        Path wsFile = workspacePath.resolve(".ai4j").resolve("workspace.json");
        if (Files.isRegularFile(wsFile)) {
            try {
                CliWorkspaceConfig ws = CliJson.fromJson(Files.readAllBytes(wsFile), CliWorkspaceConfig.class);
                if (ws != null && safeTrim(ws.getActiveProfile()) != null) {
                    return safeTrim(ws.getActiveProfile());
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        CliProvidersConfig cfg = loadProvidersConfig();
        return safeTrim(cfg.getDefaultProfile());
    }

    /**
     * Hydrates a runtime entry for internal execution/probing, resolving {@code apiKey},
     * {@code baseUrl}, {@code providerId}, {@code protocol}, and fallback {@code model}
     * live from {@link CliProviderProfile} when {@code profileName} is configured.
     */
    public Map<String, Object> hydrateWithProfile(Map<String, Object> entry,
                                                  RuntimeSecretVault secretVault,
                                                  List<Map<String, Object>> storedInstances) {
        Map<String, Object> hydrated = secretVault == null
                ? (entry == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(entry))
                : secretVault.hydrateSecretsForInternalUse(entry, storedInstances);

        String profileName = resolveProfileName(hydrated, storedInstances);
        if (profileName == null) {
            return hydrated;
        }
        hydrated.put("profileName", profileName);
        hydrated.put("credentialSource", "provider-profile");
        CliProviderProfile profile = findProfile(profileName);
        if (profile == null) {
            hydrated.put("profileMissing", Boolean.TRUE);
            return hydrated;
        }
        hydrated.remove("profileMissing");
        if (safeTrim(hydrated.get("providerId")) == null && safeTrim(profile.getProvider()) != null) {
            hydrated.put("providerId", safeTrim(profile.getProvider()));
        }
        if (safeTrim(hydrated.get("protocol")) == null && safeTrim(profile.getProtocol()) != null) {
            hydrated.put("protocol", safeTrim(profile.getProtocol()));
        }
        if (safeTrim(hydrated.get("baseUrl")) == null && safeTrim(profile.getBaseUrl()) != null) {
            hydrated.put("baseUrl", safeTrim(profile.getBaseUrl()));
        }
        if (safeTrim(hydrated.get("model")) == null && safeTrim(profile.getModel()) != null) {
            hydrated.put("model", safeTrim(profile.getModel()));
        }
        if (safeTrim(hydrated.get("apiKey")) == null && safeTrim(hydrated.get("token")) == null
                && safeTrim(profile.getApiKey()) != null) {
            hydrated.put("apiKey", safeTrim(profile.getApiKey()));
        }
        return hydrated;
    }

    /**
     * Enriches a client-safe sanitized runtime map with live metadata from its referenced
     * {@link CliProviderProfile} without ever exposing plaintext credentials.
     */
    public void enrichSanitizedEntryWithProfile(Map<String, Object> sanitized, Map<String, Object> raw) {
        if (sanitized == null) {
            return;
        }
        if (RuntimePoolFailureClassifier.isBuiltin(sanitized)) {
            sanitized.put("credentialSource", "builtin");
            return;
        }
        String profileName = firstNonBlank(
                safeTrim(sanitized.get("profileName")),
                raw == null ? null : firstNonBlank(safeTrim(raw.get("profileName")), safeTrim(raw.get("providerProfile"))));
        if (profileName == null) {
            sanitized.put("credentialSource", "vault");
            return;
        }
        sanitized.put("profileName", profileName);
        sanitized.put("credentialSource", "provider-profile");
        if (!sanitized.containsKey("workerWhitelist") || sanitized.get("workerWhitelist") == null) {
            sanitized.put("workerWhitelist", Boolean.TRUE);
        }
        CliProviderProfile profile = findProfile(profileName);
        if (profile == null) {
            sanitized.put("profileMissing", Boolean.TRUE);
            return;
        }
        sanitized.remove("profileMissing");
        if (safeTrim(sanitized.get("providerId")) == null && safeTrim(profile.getProvider()) != null) {
            sanitized.put("providerId", safeTrim(profile.getProvider()));
        }
        if (safeTrim(sanitized.get("protocol")) == null && safeTrim(profile.getProtocol()) != null) {
            sanitized.put("protocol", safeTrim(profile.getProtocol()));
        }
        if (safeTrim(sanitized.get("baseUrl")) == null && safeTrim(profile.getBaseUrl()) != null) {
            sanitized.put("baseUrl", safeTrim(profile.getBaseUrl()));
        }
        if (safeTrim(sanitized.get("model")) == null && safeTrim(profile.getModel()) != null) {
            sanitized.put("model", safeTrim(profile.getModel()));
        }
        if (safeTrim(profile.getApiKey()) != null) {
            sanitized.put("apiKeyConfigured", Boolean.TRUE);
        }
    }

    public static String buildWhitelistId(String profileName, String model) {
        return "wl-" + sanitizeSlug(profileName) + "--" + sanitizeSlug(model);
    }

    public static boolean isWhitelistEntry(Map<String, Object> entry) {
        if (entry == null || RuntimePoolFailureClassifier.isBuiltin(entry)) {
            return false;
        }
        if (Boolean.FALSE.equals(entry.get("workerWhitelist"))) {
            return false;
        }
        if (Boolean.TRUE.equals(entry.get("workerWhitelist"))) {
            return true;
        }
        return firstNonBlank(safeTrim(entry.get("profileName")), safeTrim(entry.get("providerProfile"))) != null;
    }

    public static boolean hasWorkerWhitelist(List<Map<String, Object>> instances) {
        if (instances == null || instances.isEmpty()) {
            return false;
        }
        for (Map<String, Object> inst : instances) {
            if (isWhitelistEntry(inst)) {
                return true;
            }
        }
        return false;
    }

    public static List<Map<String, Object>> buildWhitelistEntries(List<Map<String, Object>> sanitizedRuntimes) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (sanitizedRuntimes == null) {
            return out;
        }
        for (Map<String, Object> rt : sanitizedRuntimes) {
            if (!isWhitelistEntry(rt)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", rt.get("id"));
            item.put("profileName", firstNonBlank(safeTrim(rt.get("profileName")), safeTrim(rt.get("providerProfile"))));
            item.put("model", safeTrim(rt.get("model")));
            item.put("enabled", Boolean.valueOf(RuntimePoolFailureClassifier.enabledOf(rt)));
            if (safeTrim(rt.get("providerId")) != null) {
                item.put("providerId", safeTrim(rt.get("providerId")));
            }
            item.put("healthState", rt.get("healthState") == null ? "HEALTHY" : String.valueOf(rt.get("healthState")));
            item.put("inFlight", rt.get("inFlight") instanceof Number ? rt.get("inFlight") : Integer.valueOf(0));
            item.put("maxConcurrent", Integer.valueOf(RuntimePoolFailureClassifier.maxConcurrentOf(rt)));
            out.add(item);
        }
        return out;
    }

    public static List<Map<String, Object>> buildModelFailoverPools(List<Map<String, Object>> sanitizedRuntimes) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (sanitizedRuntimes == null) {
            return out;
        }
        Map<String, List<Map<String, Object>>> byModel = new LinkedHashMap<String, List<Map<String, Object>>>();
        Map<String, String> displayModelByKey = new LinkedHashMap<String, String>();
        for (Map<String, Object> rt : sanitizedRuntimes) {
            if (rt == null || RuntimePoolFailureClassifier.isBuiltin(rt)
                    || !RuntimePoolFailureClassifier.enabledOf(rt)) {
                continue;
            }
            String model = safeTrim(rt.get("model"));
            if (model == null) {
                continue;
            }
            String key = model.toLowerCase(Locale.ROOT);
            List<Map<String, Object>> bucket = byModel.get(key);
            if (bucket == null) {
                bucket = new ArrayList<Map<String, Object>>();
                byModel.put(key, bucket);
                displayModelByKey.put(key, model);
            }
            bucket.add(rt);
        }
        for (Map.Entry<String, List<Map<String, Object>>> e : byModel.entrySet()) {
            List<Map<String, Object>> group = e.getValue();
            if (group.size() < 2) {
                continue;
            }
            List<String> runtimeIds = new ArrayList<String>();
            Set<String> profileNames = new LinkedHashSet<String>();
            int healthyCount = 0;
            for (Map<String, Object> rt : group) {
                String id = safeTrim(rt.get("id"));
                if (id != null) {
                    runtimeIds.add(id);
                }
                String prof = firstNonBlank(safeTrim(rt.get("profileName")), safeTrim(rt.get("providerProfile")));
                if (prof != null) {
                    profileNames.add(prof);
                }
                if (Boolean.TRUE.equals(rt.get("routable"))) {
                    healthyCount++;
                }
            }
            Map<String, Object> pool = new LinkedHashMap<String, Object>();
            pool.put("model", displayModelByKey.get(e.getKey()));
            pool.put("runtimeIds", runtimeIds);
            pool.put("profileNames", new ArrayList<String>(profileNames));
            pool.put("healthyCount", Integer.valueOf(healthyCount));
            pool.put("totalCount", Integer.valueOf(group.size()));
            out.add(pool);
        }
        return out;
    }

    private static String resolveProfileName(Map<String, Object> entry, List<Map<String, Object>> storedInstances) {
        String direct = firstNonBlank(safeTrim(entry.get("profileName")), safeTrim(entry.get("providerProfile")));
        if (direct != null) {
            return direct;
        }
        String id = safeTrim(entry.get("id"));
        if (id != null && storedInstances != null) {
            for (Map<String, Object> stored : storedInstances) {
                if (stored != null && id.equals(safeTrim(stored.get("id")))) {
                    return firstNonBlank(safeTrim(stored.get("profileName")), safeTrim(stored.get("providerProfile")));
                }
            }
        }
        return null;
    }

    private static String sanitizeSlug(String raw) {
        String trimmed = safeTrim(raw);
        if (trimmed == null) {
            return "default";
        }
        String cleaned = trimmed.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-+|-+$", "");
        return cleaned.isEmpty() ? "entry" : cleaned;
    }

    private static String safeTrim(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }
}
