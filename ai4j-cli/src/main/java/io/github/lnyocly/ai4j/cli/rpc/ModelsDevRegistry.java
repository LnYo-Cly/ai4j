package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Local-first model metadata and pricing registry backed by a bundled {@code models-dev-snapshot.json}
 * plus optional 24-hour ETag SWR sync against {@code https://models.dev/api.json} (or a custom mirror).
 *
 * <p>All network operations run asynchronously on a daemon thread and silently fall back to the
 * bundled snapshot on offline / timeout / parse failures.</p>
 */
public final class ModelsDevRegistry {

    static final String DEFAULT_MIRROR_URL = "https://models.dev/api.json";
    static final long DEFAULT_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final String BUNDLED_RESOURCE = "/models-dev-snapshot.json";

    private static final Pattern DATE_SUFFIX_PATTERN = Pattern.compile(
            "(?i)(?:[-_](?:20\\d{2}[-_]?\\d{2}[-_]?\\d{2}|\\d{4})|[-_](?:preview|latest|exp|beta)(?:[-_][0-9a-z]+)*)$");
    private static final Pattern VERSION_TAG_PATTERN = Pattern.compile("[:@][^/:@]+$");

    static final class CostInfo {
        final double input;
        final double output;
        final double cacheRead;
        final double cacheWrite;
        final boolean hasCacheRead;

        CostInfo(double input, double output, double cacheRead, double cacheWrite, boolean hasCacheRead) {
            this.input = Math.max(0.0d, input);
            this.output = Math.max(0.0d, output);
            this.cacheRead = Math.max(0.0d, cacheRead);
            this.cacheWrite = Math.max(0.0d, cacheWrite);
            this.hasCacheRead = hasCacheRead;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("input", Double.valueOf(input));
            m.put("output", Double.valueOf(output));
            m.put("cache_read", Double.valueOf(cacheRead));
            m.put("cache_write", Double.valueOf(cacheWrite));
            return m;
        }
    }

    static final class ModelInfo {
        final String id;
        final String name;
        final String provider;
        final int contextWindow;
        final int maxOutputTokens;
        final boolean reasoning;
        final List<String> reasoningLevels;
        final String defaultReasoningLevel;
        final List<String> inputModalities;
        final List<String> outputModalities;
        final String interleavedField;
        final boolean toolCall;
        final CostInfo cost;

        ModelInfo(String id,
                  String name,
                  String provider,
                  int contextWindow,
                  int maxOutputTokens,
                  boolean reasoning,
                  List<String> reasoningLevels,
                  String defaultReasoningLevel,
                  List<String> inputModalities,
                  List<String> outputModalities,
                  String interleavedField,
                  boolean toolCall,
                  CostInfo cost) {
            this.id = id;
            this.name = name;
            this.provider = provider;
            this.contextWindow = contextWindow;
            this.maxOutputTokens = maxOutputTokens;
            this.reasoning = reasoning;
            this.reasoningLevels = reasoningLevels == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(reasoningLevels));
            this.defaultReasoningLevel = defaultReasoningLevel;
            this.inputModalities = inputModalities == null || inputModalities.isEmpty()
                    ? Collections.singletonList("text")
                    : Collections.unmodifiableList(new ArrayList<String>(inputModalities));
            this.outputModalities = outputModalities == null || outputModalities.isEmpty()
                    ? Collections.singletonList("text")
                    : Collections.unmodifiableList(new ArrayList<String>(outputModalities));
            this.interleavedField = interleavedField;
            this.toolCall = toolCall;
            this.cost = cost;
        }

        Map<String, Object> toCatalogMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("id", id);
            map.put("displayName", name != null && !name.isEmpty() ? name : id);
            if (provider != null && !provider.isEmpty()) {
                map.put("ownedBy", provider);
            }
            if (contextWindow > 0) {
                map.put("contextWindow", Integer.valueOf(contextWindow));
            }
            if (maxOutputTokens > 0) {
                map.put("maxOutputTokens", Integer.valueOf(maxOutputTokens));
            }
            map.put("reasoning", Boolean.valueOf(reasoning));
            map.put("reasoningLevels", new ArrayList<String>(reasoningLevels));
            if (defaultReasoningLevel != null && !defaultReasoningLevel.isEmpty()) {
                map.put("defaultReasoningLevel", defaultReasoningLevel);
            }
            map.put("inputModalities", new ArrayList<String>(inputModalities));
            Map<String, Object> modalities = new LinkedHashMap<String, Object>();
            modalities.put("input", new ArrayList<String>(inputModalities));
            modalities.put("output", new ArrayList<String>(outputModalities));
            map.put("modalities", modalities);
            if (interleavedField != null && !interleavedField.isEmpty()) {
                map.put("interleavedField", interleavedField);
            }
            map.put("toolCall", Boolean.valueOf(toolCall));
            if (cost != null) {
                map.put("cost", cost.toMap());
            }
            map.put("metadataSource", "models.dev");
            return map;
        }
    }

    private final Path cacheFile;
    private final Path metaFile;
    private final Map<String, ModelInfo> modelsByCanonicalKey = new ConcurrentHashMap<String, ModelInfo>();
    private final Map<String, ModelInfo> modelsByProviderKey = new ConcurrentHashMap<String, ModelInfo>();
    private final AtomicBoolean syncInFlight = new AtomicBoolean(false);
    private volatile boolean syncEnabled = true;
    private volatile String mirrorUrl = DEFAULT_MIRROR_URL;
    private volatile String cachedEtag;
    private volatile long lastSyncAtMs = 0L;

    private static final ConcurrentHashMap<Path, ModelsDevRegistry> SHARED_BY_PATH =
            new ConcurrentHashMap<Path, ModelsDevRegistry>();

    public static ModelsDevRegistry sharedDefault() {
        Path defaultPath = Paths.get(System.getProperty("user.home", "."), ".ai4j", "cache", "models-dev.json")
                .toAbsolutePath().normalize();
        ModelsDevRegistry existing = SHARED_BY_PATH.get(defaultPath);
        if (existing != null) {
            return existing;
        }
        ModelsDevRegistry created = new ModelsDevRegistry(defaultPath);
        ModelsDevRegistry prev = SHARED_BY_PATH.putIfAbsent(defaultPath, created);
        return prev != null ? prev : created;
    }

    public ModelsDevRegistry() {
        this(Paths.get(System.getProperty("user.home", "."), ".ai4j", "cache", "models-dev.json"));
    }

    public ModelsDevRegistry(Path cacheFile) {
        this.cacheFile = cacheFile.toAbsolutePath().normalize();
        Path parent = this.cacheFile.getParent();
        this.metaFile = parent == null
                ? Paths.get("models-dev.meta.json")
                : parent.resolve("models-dev.meta.json");
        loadBundledSnapshot();
        loadDiskCache();
    }

    void configure(boolean syncEnabled, String mirrorUrl) {
        this.syncEnabled = syncEnabled;
        this.mirrorUrl = (mirrorUrl == null || mirrorUrl.trim().isEmpty())
                ? DEFAULT_MIRROR_URL
                : mirrorUrl.trim();
    }

    public int size() {
        return modelsByCanonicalKey.size();
    }

    public Path getCacheFile() {
        return cacheFile;
    }

    public Path getMetaFile() {
        return metaFile;
    }

    public long getLastSyncAtMs() {
        return lastSyncAtMs;
    }

    public boolean hasCachedEtag() {
        return cachedEtag != null && !cachedEtag.trim().isEmpty();
    }

    void triggerBackgroundSyncIfStale() {
        if (!syncEnabled) {
            return;
        }
        long now = System.currentTimeMillis();
        if (lastSyncAtMs > 0L && (now - lastSyncAtMs) < DEFAULT_TTL_MS) {
            return;
        }
        if (!syncInFlight.compareAndSet(false, true)) {
            return;
        }
        final String targetUrl = this.mirrorUrl;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    syncNow(targetUrl);
                } catch (Exception ignored) {
                } finally {
                    syncInFlight.set(false);
                }
            }
        }, "ai4j-models-dev-sync");
        t.setDaemon(true);
        t.start();
    }

    boolean syncNow(String targetUrl) {
        if (targetUrl == null || targetUrl.trim().isEmpty()) {
            return false;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(targetUrl.trim());
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "AI4J-Studio/1.0");
            if (cachedEtag != null && !cachedEtag.trim().isEmpty()) {
                conn.setRequestProperty("If-None-Match", cachedEtag.trim());
            }
            int status = conn.getResponseCode();
            if (status == 304) {
                lastSyncAtMs = System.currentTimeMillis();
                saveMetaToDisk();
                return true;
            }
            if (status < 200 || status >= 300) {
                return false;
            }
            byte[] payload = readAllBytes(conn.getInputStream());
            if (payload == null || payload.length == 0) {
                return false;
            }
            ObjectNode root = CliJson.parseObject(payload);
            if (root == null) {
                return false;
            }
            int loaded = ingestModelsDevRoot(root);
            if (loaded <= 0) {
                return false;
            }
            String etag = conn.getHeaderField("ETag");
            if (etag != null && !etag.trim().isEmpty()) {
                cachedEtag = etag.trim();
            }
            lastSyncAtMs = System.currentTimeMillis();
            saveCacheToDisk(payload);
            saveMetaToDisk();
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    ModelInfo lookup(String rawModelId) {
        if (rawModelId == null || rawModelId.trim().isEmpty()) {
            return null;
        }
        String trimmed = rawModelId.trim().toLowerCase(Locale.ROOT);
        // 1. Exact provider/model match
        ModelInfo hit = modelsByProviderKey.get(trimmed);
        if (hit != null) {
            return hit;
        }
        // 2. Exact canonical match
        hit = modelsByCanonicalKey.get(trimmed);
        if (hit != null) {
            return hit;
        }
        // 3. Strip provider prefixes (e.g. openai/gpt-4.1, openrouter/anthropic/claude-sonnet-4)
        String stripped = stripProviderPrefix(trimmed);
        hit = modelsByCanonicalKey.get(stripped);
        if (hit != null) {
            return hit;
        }
        // 4. Strip version tag (:latest, @...) and date/preview suffixes
        String noTag = VERSION_TAG_PATTERN.matcher(stripped).replaceAll("");
        hit = modelsByCanonicalKey.get(noTag);
        if (hit != null) {
            return hit;
        }
        String noDate = stripDateSuffixes(noTag);
        hit = modelsByCanonicalKey.get(noDate);
        if (hit != null) {
            return hit;
        }
        // 5. Dot/hyphen normalization (claude-sonnet-4.5 <-> claude-sonnet-4-5)
        String hyphenated = noDate.replace('.', '-');
        hit = modelsByCanonicalKey.get(hyphenated);
        if (hit != null) {
            return hit;
        }
        String dotted = noDate.replace('-', '.');
        hit = modelsByCanonicalKey.get(dotted);
        if (hit != null) {
            return hit;
        }
        // 6. Longest canonical prefix match (e.g. gpt-4.1-2025-04-14-custom -> gpt-4.1)
        ModelInfo best = null;
        int bestLen = 0;
        for (Map.Entry<String, ModelInfo> entry : modelsByCanonicalKey.entrySet()) {
            String key = entry.getKey();
            if (key.length() > bestLen && matchesWithBoundary(noDate, key)) {
                best = entry.getValue();
                bestLen = key.length();
            } else if (key.length() > bestLen && matchesWithBoundary(hyphenated, key.replace('.', '-'))) {
                best = entry.getValue();
                bestLen = key.length();
            }
        }
        return best;
    }

    Map<String, Object> lookupAsCatalogMap(String modelId) {
        ModelInfo info = lookup(modelId);
        return info == null ? null : info.toCatalogMap();
    }

    /**
     * Merges missing metadata from {@link ModelsDevRegistry} into a {@code /v1/models} descriptor
     * without overriding fields explicitly returned by the provider gateway.
     */
    Map<String, Object> enrichCatalogItem(Map<String, Object> rawItem) {
        if (rawItem == null) {
            return null;
        }
        String id = rawItem.get("id") == null ? null : String.valueOf(rawItem.get("id")).trim();
        ModelInfo info = lookup(id);
        if (info == null) {
            return rawItem;
        }
        Map<String, Object> merged = new LinkedHashMap<String, Object>(rawItem);
        if (asPositiveInt(merged.get("contextWindow")) <= 0 && info.contextWindow > 0) {
            merged.put("contextWindow", Integer.valueOf(info.contextWindow));
        }
        if (asPositiveInt(merged.get("maxOutputTokens")) <= 0 && info.maxOutputTokens > 0) {
            merged.put("maxOutputTokens", Integer.valueOf(info.maxOutputTokens));
        }
        boolean hasGatewayReasoning = Boolean.TRUE.equals(merged.get("reasoning"));
        @SuppressWarnings("unchecked")
        List<String> existingLevels = merged.get("reasoningLevels") instanceof List
                ? (List<String>) merged.get("reasoningLevels")
                : null;
        if (!hasGatewayReasoning && info.reasoning) {
            merged.put("reasoning", Boolean.TRUE);
        }
        if ((existingLevels == null || existingLevels.isEmpty()) && !info.reasoningLevels.isEmpty()) {
            merged.put("reasoningLevels", new ArrayList<String>(info.reasoningLevels));
        }
        if (merged.get("defaultReasoningLevel") == null && info.defaultReasoningLevel != null) {
            merged.put("defaultReasoningLevel", info.defaultReasoningLevel);
        }
        @SuppressWarnings("unchecked")
        List<String> existingMods = merged.get("inputModalities") instanceof List
                ? (List<String>) merged.get("inputModalities")
                : null;
        if ((existingMods == null || existingMods.isEmpty()
                || (existingMods.size() == 1 && "text".equalsIgnoreCase(existingMods.get(0))))
                && info.inputModalities.size() > 1) {
            merged.put("inputModalities", new ArrayList<String>(info.inputModalities));
        }
        if (!merged.containsKey("modalities")) {
            Map<String, Object> mods = new LinkedHashMap<String, Object>();
            mods.put("input", merged.get("inputModalities") instanceof List
                    ? new ArrayList<Object>((List<?>) merged.get("inputModalities"))
                    : new ArrayList<String>(info.inputModalities));
            mods.put("output", new ArrayList<String>(info.outputModalities));
            merged.put("modalities", mods);
        }
        if (!merged.containsKey("interleavedField") && info.interleavedField != null) {
            merged.put("interleavedField", info.interleavedField);
        }
        if (!merged.containsKey("cost") && info.cost != null) {
            merged.put("cost", info.cost.toMap());
        }
        return merged;
    }

    double estimateCostUsd(String modelId, long inputTokens, long outputTokens, long cacheReadTokens) {
        ModelInfo info = lookup(modelId);
        if (info == null || info.cost == null) {
            return 0.0d;
        }
        long safeInput = Math.max(0L, inputTokens);
        long safeOutput = Math.max(0L, outputTokens);
        long safeCacheRead = Math.min(safeInput, Math.max(0L, cacheReadTokens));
        long uncachedInput = Math.max(0L, safeInput - safeCacheRead);
        double cacheReadRate = info.cost.hasCacheRead ? info.cost.cacheRead : info.cost.input;
        double usd = (uncachedInput * info.cost.input
                + safeCacheRead * cacheReadRate
                + safeOutput * info.cost.output) / 1_000_000.0d;
        return Math.max(0.0d, usd);
    }

    private static boolean matchesWithBoundary(String candidate, String key) {
        if (!candidate.startsWith(key)) {
            return false;
        }
        if (candidate.length() == key.length()) {
            return true;
        }
        char next = candidate.charAt(key.length());
        return next == '-' || next == '_' || next == '.' || next == ':' || next == '@';
    }

    private static String stripProviderPrefix(String modelId) {
        int slash = modelId.lastIndexOf('/');
        return slash >= 0 && slash + 1 < modelId.length() ? modelId.substring(slash + 1) : modelId;
    }

    private static String stripDateSuffixes(String modelId) {
        String cur = modelId;
        for (int i = 0; i < 3; i++) {
            String next = DATE_SUFFIX_PATTERN.matcher(cur).replaceAll("");
            if (next.equals(cur) || next.isEmpty()) {
                break;
            }
            cur = next;
        }
        return cur;
    }

    private void loadBundledSnapshot() {
        try (InputStream is = ModelsDevRegistry.class.getResourceAsStream(BUNDLED_RESOURCE)) {
            if (is == null) {
                return;
            }
            byte[] bytes = readAllBytes(is);
            ObjectNode root = CliJson.parseObject(bytes);
            if (root != null) {
                ingestModelsDevRoot(root);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void loadDiskCache() {
        try {
            if (Files.isRegularFile(metaFile)) {
                ObjectNode meta = CliJson.parseObject(Files.readAllBytes(metaFile));
                if (meta != null) {
                    cachedEtag = CliJson.getString(meta, "etag");
                    if (meta.has("lastSyncAtMs") && meta.get("lastSyncAtMs").isNumber()) {
                        lastSyncAtMs = meta.get("lastSyncAtMs").asLong(0L);
                    }
                }
            }
            if (Files.isRegularFile(cacheFile)) {
                ObjectNode root = CliJson.parseObject(Files.readAllBytes(cacheFile));
                if (root != null) {
                    ingestModelsDevRoot(root);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveCacheToDisk(byte[] bytes) {
        try {
            Path parent = cacheFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(cacheFile, bytes);
        } catch (IOException ignored) {
        }
    }

    private void saveMetaToDisk() {
        try {
            Path parent = metaFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("etag", cachedEtag == null ? "" : cachedEtag);
            meta.put("lastSyncAtMs", Long.valueOf(lastSyncAtMs));
            meta.put("mirrorUrl", mirrorUrl);
            Files.write(metaFile, CliJson.toPrettyJsonBytes(meta));
        } catch (IOException ignored) {
        }
    }

    int ingestModelsDevRoot(ObjectNode root) {
        if (root == null) {
            return 0;
        }
        int count = 0;
        Iterator<Map.Entry<String, JsonNode>> providerIt = root.fields();
        while (providerIt.hasNext()) {
            Map.Entry<String, JsonNode> providerEntry = providerIt.next();
            String providerKey = providerEntry.getKey();
            JsonNode providerNode = providerEntry.getValue();
            if (providerNode == null || !providerNode.isObject()) {
                continue;
            }
            String providerId = CliJson.getString(providerNode, "id");
            if (providerId == null || providerId.trim().isEmpty()) {
                providerId = providerKey;
            }
            JsonNode modelsNode = providerNode.get("models");
            if (modelsNode == null || !modelsNode.isObject()) {
                continue;
            }
            Iterator<Map.Entry<String, JsonNode>> modelIt = modelsNode.fields();
            while (modelIt.hasNext()) {
                Map.Entry<String, JsonNode> modelEntry = modelIt.next();
                JsonNode mNode = modelEntry.getValue();
                if (mNode == null || !mNode.isObject()) {
                    continue;
                }
                ModelInfo parsed = parseModelNode(providerId, modelEntry.getKey(), (ObjectNode) mNode);
                if (parsed != null) {
                    String canon = parsed.id.toLowerCase(Locale.ROOT);
                    modelsByCanonicalKey.put(canon, parsed);
                    String stripped = stripProviderPrefix(canon);
                    if (!stripped.equals(canon)) {
                        modelsByCanonicalKey.putIfAbsent(stripped, parsed);
                    }
                    modelsByProviderKey.put(providerId.toLowerCase(Locale.ROOT) + "/" + stripped, parsed);
                    count++;
                }
            }
        }
        return count;
    }

    private static ModelInfo parseModelNode(String providerId, String keyId, ObjectNode node) {
        String id = CliJson.getString(node, "id");
        if (id == null || id.trim().isEmpty()) {
            id = keyId;
        }
        if (id == null || id.trim().isEmpty()) {
            return null;
        }
        id = id.trim();
        String name = CliJson.getString(node, "name");
        if (name == null || name.trim().isEmpty()) {
            name = id;
        }
        int contextWindow = 0;
        int maxOutputTokens = 0;
        ObjectNode limit = CliJson.getObject(node, "limit");
        if (limit != null) {
            contextWindow = positiveInt(limit.get("context"));
            maxOutputTokens = positiveInt(limit.get("output"));
        }
        boolean reasoning = node.has("reasoning") && node.get("reasoning").asBoolean(false);
        List<String> reasoningLevels = new ArrayList<String>();
        ArrayNode levelsArr = CliJson.getArray(node, "reasoning_levels");
        if (levelsArr != null) {
            for (int i = 0; i < levelsArr.size(); i++) {
                JsonNode ln = levelsArr.get(i);
                if (ln != null && ln.isTextual()) {
                    String lvl = ln.asText().trim().toLowerCase(Locale.ROOT);
                    if (!lvl.isEmpty() && !"default".equals(lvl) && !reasoningLevels.contains(lvl)) {
                        reasoningLevels.add(lvl);
                    }
                }
            }
        }
        if (reasoning && reasoningLevels.isEmpty()) {
            reasoningLevels.addAll(Arrays.asList("low", "medium", "high"));
        }
        String defaultLevel = CliJson.getString(node, "default_reasoning_level");
        if (defaultLevel != null) {
            defaultLevel = defaultLevel.trim().toLowerCase(Locale.ROOT);
            if (defaultLevel.isEmpty() || "default".equals(defaultLevel)) {
                defaultLevel = null;
            }
        }
        if (reasoning && defaultLevel == null) {
            defaultLevel = "medium";
        }

        List<String> inputMods = new ArrayList<String>();
        List<String> outputMods = new ArrayList<String>();
        ObjectNode mods = CliJson.getObject(node, "modalities");
        if (mods != null) {
            readStringArray(CliJson.getArray(mods, "input"), inputMods);
            readStringArray(CliJson.getArray(mods, "output"), outputMods);
        }
        if (inputMods.isEmpty()) {
            inputMods.add("text");
        }
        if (outputMods.isEmpty()) {
            outputMods.add("text");
        }

        String interleavedField = null;
        JsonNode interleavedNode = node.get("interleaved");
        if (interleavedNode != null && interleavedNode.isObject()) {
            interleavedField = CliJson.getString(interleavedNode, "field");
        } else if (interleavedNode != null && interleavedNode.isBoolean() && interleavedNode.asBoolean(false)) {
            interleavedField = "reasoning_content";
        }

        boolean toolCall = !node.has("tool_call") || node.get("tool_call").asBoolean(true);

        CostInfo cost = null;
        ObjectNode costNode = CliJson.getObject(node, "cost");
        if (costNode != null) {
            double in = doubleVal(costNode.get("input"));
            double out = doubleVal(costNode.get("output"));
            boolean hasCacheRead = costNode.has("cache_read") && costNode.get("cache_read").isNumber();
            double cacheRead = hasCacheRead ? costNode.get("cache_read").asDouble(0.0d) : 0.0d;
            double cacheWrite = doubleVal(costNode.get("cache_write"));
            cost = new CostInfo(in, out, cacheRead, cacheWrite, hasCacheRead);
        }

        return new ModelInfo(
                id,
                name.trim(),
                providerId,
                contextWindow,
                maxOutputTokens,
                reasoning,
                reasoningLevels,
                defaultLevel,
                inputMods,
                outputMods,
                interleavedField,
                toolCall,
                cost
        );
    }

    private static void readStringArray(ArrayNode arr, List<String> out) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            if (n != null && n.isTextual()) {
                String v = n.asText().trim().toLowerCase(Locale.ROOT);
                if (!v.isEmpty() && !out.contains(v)) {
                    out.add(v);
                }
            }
        }
    }

    private static int positiveInt(JsonNode n) {
        if (n != null && n.isNumber()) {
            int v = n.asInt(0);
            return v > 0 ? v : 0;
        }
        return 0;
    }

    private static int asPositiveInt(Object o) {
        if (o instanceof Number) {
            int v = ((Number) o).intValue();
            return v > 0 ? v : 0;
        }
        return 0;
    }

    private static double doubleVal(JsonNode n) {
        if (n != null && n.isNumber()) {
            return n.asDouble(0.0d);
        }
        return 0.0d;
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) {
                baos.write(buf, 0, n);
            }
        }
        return baos.toByteArray();
    }
}
