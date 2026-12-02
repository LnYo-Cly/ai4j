package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.runtime.CliHarnessSummarySupport;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Native proxy adapter for the local official Harness Anything ({@code ha}) CLI.
 *
 * <p>When a workspace contains an upstream {@code <workspace>/harness/} ledger and the local
 * {@code ha} CLI is available on PATH, this adapter projects real {@code ha} JSON receipts
 * directly into the AI4J Desktop / TUI {@code HarnessOverview} contract and proxies Owner
 * governance actions back to {@code ha} without touching or duplicating ledger files.</p>
 */
final class HaCliBridgeAdapter implements Closeable {

    static final String BACKEND_AUTO = "auto";
    static final String BACKEND_HA_CLI = "ha-cli";
    static final String BACKEND_BUILTIN = "builtin";

    private static final long OVERVIEW_CACHE_TTL_MS = 12000L;
    private static final long STALE_SERVE_TTL_MS = 180000L;
    private static final long CATALOG_CACHE_TTL_MS = 60000L;
    private static final long CLI_TIMEOUT_SEC = 10L;

    private final Path workspacePath;
    private final boolean isWindows;
    private final ExecutorService probePool;
    private final Runnable onAsyncRefreshListener;

    private volatile String preference = resolveInitialPreference();
    private volatile boolean cliChecked;
    private volatile boolean cliAvailable;
    private volatile String cliVersion;

    private static String resolveInitialPreference() {
        String v = System.getProperty("ai4j.harness.backend", System.getenv("AI4J_HARNESS_BACKEND"));
        return v != null && BACKEND_HA_CLI.equals(v.trim().toLowerCase(Locale.ROOT)) ? BACKEND_HA_CLI : BACKEND_BUILTIN;
    }

    private final Object cacheLock = new Object();
    private Map<String, Object> cachedProjection;
    private long cachedProjectionAtMs;
    private CompletableFuture<Map<String, Object>> inflightProjection;
    private Map<String, Object> cachedCatalogSnapshot;
    private long cachedCatalogAtMs;
    private final AtomicBoolean backgroundRevalidating = new AtomicBoolean(false);
    private final ConcurrentHashMap<String, CachedGoal> goalCache = new ConcurrentHashMap<String, CachedGoal>();
    private final ConcurrentHashMap<String, CachedArtifacts> artifactCache = new ConcurrentHashMap<String, CachedArtifacts>();

    HaCliBridgeAdapter(Path workspacePath) {
        this(workspacePath, null);
    }

    HaCliBridgeAdapter(Path workspacePath, Runnable onAsyncRefreshListener) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.onAsyncRefreshListener = onAsyncRefreshListener;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        this.isWindows = os.contains("win");
        this.probePool = DaemonRuntimeExecutors.newBoundedFallbackIoExecutor(6, "ai4j-ha-proxy");
    }

    boolean hasWorkspaceHaLedger() {
        Path ledgerDir = workspacePath.resolve("harness");
        if (!Files.isDirectory(ledgerDir)) {
            return false;
        }
        return Files.isRegularFile(ledgerDir.resolve("harness.yaml"))
                || Files.isDirectory(ledgerDir.resolve("tasks"));
    }

    boolean isHaCliAvailable() {
        ensureCliChecked();
        return cliAvailable;
    }

    String getHaVersion() {
        ensureCliChecked();
        return cliVersion;
    }

    String getPreference() {
        return preference;
    }

    String setPreference(String next) {
        String norm = next == null ? BACKEND_AUTO : next.trim().toLowerCase(Locale.ROOT);
        if (!BACKEND_AUTO.equals(norm) && !BACKEND_HA_CLI.equals(norm) && !BACKEND_BUILTIN.equals(norm)) {
            throw new IllegalArgumentException("Unsupported harness backend: " + next + " (expected auto, ha-cli, or builtin)");
        }
        this.preference = norm;
        invalidateCache();
        return this.preference;
    }

    boolean isProxyActive() {
        if (!BACKEND_HA_CLI.equals(preference)) {
            return false;
        }
        if (!hasWorkspaceHaLedger()) {
            return false;
        }
        return isHaCliAvailable();
    }

    void invalidateCache() {
        synchronized (cacheLock) {
            cachedProjection = null;
            cachedProjectionAtMs = 0L;
            cachedCatalogSnapshot = null;
            cachedCatalogAtMs = 0L;
        }
    }

    Map<String, Object> buildStatusMetadata() {
        boolean ledger = hasWorkspaceHaLedger();
        boolean proxyActive = isProxyActive();
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("ledgerBackend", proxyActive ? BACKEND_HA_CLI : BACKEND_BUILTIN);
        meta.put("backendPreference", preference);
        meta.put("haLedgerDetected", Boolean.valueOf(ledger));
        meta.put("haAvailable", Boolean.valueOf(proxyActive));
        if (proxyActive && cliVersion != null) {
            meta.put("haVersion", cliVersion);
        }
        return meta;
    }

    void warmAsync() {
        if (!BACKEND_HA_CLI.equals(preference) || !hasWorkspaceHaLedger()) {
            return;
        }
        if (!backgroundRevalidating.compareAndSet(false, true)) {
            return;
        }
        probePool.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    if (isProxyActive()) {
                        buildProxiedOverview(Collections.<String, Object>emptyMap());
                    }
                } catch (Exception ignored) {
                } finally {
                    backgroundRevalidating.set(false);
                }
            }
        });
    }

    /**
     * Builds a complete {@code HarnessOverview}-compatible payload sourced from the local
     * {@code ha} CLI while preserving AI4J's local runtime/agent/closeout metadata.
     */
    Map<String, Object> buildProxiedOverview(Map<String, Object> builtinBase) {
        long now = System.currentTimeMillis();
        Map<String, Object> snapshot = null;
        boolean triggerStaleRefresh = false;
        CompletableFuture<Map<String, Object>> joinFuture = null;
        CompletableFuture<Map<String, Object>> leaderFuture = null;
        synchronized (cacheLock) {
            if (cachedProjection != null) {
                long age = now - cachedProjectionAtMs;
                if (age < OVERVIEW_CACHE_TTL_MS) {
                    snapshot = deepShallowCopy(cachedProjection);
                } else if (age < STALE_SERVE_TTL_MS) {
                    snapshot = deepShallowCopy(cachedProjection);
                    if (inflightProjection == null) {
                        triggerStaleRefresh = true;
                    }
                }
            }
            if (snapshot == null) {
                if (inflightProjection != null) {
                    joinFuture = inflightProjection;
                } else {
                    leaderFuture = new CompletableFuture<Map<String, Object>>();
                    inflightProjection = leaderFuture;
                }
            }
        }
        if (triggerStaleRefresh) {
            scheduleBackgroundRefresh();
        }
        if (snapshot == null && joinFuture != null) {
            try {
                Map<String, Object> joined = joinFuture.get(CLI_TIMEOUT_SEC + 4L, TimeUnit.SECONDS);
                snapshot = joined == null ? fetchFreshHaProjection() : deepShallowCopy(joined);
            } catch (Exception ignored) {
                synchronized (cacheLock) {
                    if (cachedProjection != null) {
                        snapshot = deepShallowCopy(cachedProjection);
                    }
                }
                if (snapshot == null) {
                    snapshot = fetchFreshHaProjection();
                }
            }
        } else if (snapshot == null && leaderFuture != null) {
            try {
                Map<String, Object> fresh = fetchFreshHaProjection();
                synchronized (cacheLock) {
                    cachedProjection = fresh;
                    cachedProjectionAtMs = System.currentTimeMillis();
                    if (inflightProjection == leaderFuture) {
                        inflightProjection = null;
                    }
                }
                leaderFuture.complete(fresh);
                snapshot = deepShallowCopy(fresh);
            } catch (Throwable ex) {
                synchronized (cacheLock) {
                    if (inflightProjection == leaderFuture) {
                        inflightProjection = null;
                    }
                }
                leaderFuture.completeExceptionally(ex);
                if (ex instanceof RuntimeException) {
                    throw (RuntimeException) ex;
                }
                throw new IllegalStateException("Failed to fetch HA projection", ex);
            }
        }

        // Merge local AI4J non-ledger metadata (activeGoal, closeoutSettings, agents, remoteNodes, acpPresets)
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (builtinBase != null) {
            out.putAll(builtinBase);
        }
        if (snapshot != null) {
            out.putAll(snapshot);
        }

        // Merge HA runtime instances alongside AI4J built-in runtimes
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> baseRuntimes = builtinBase != null && builtinBase.get("runtimes") instanceof List
                ? new ArrayList<Map<String, Object>>((List<Map<String, Object>>) builtinBase.get("runtimes"))
                : new ArrayList<Map<String, Object>>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> haRuntimes = snapshot != null && snapshot.get("haRuntimes") instanceof List
                ? (List<Map<String, Object>>) snapshot.get("haRuntimes")
                : Collections.<Map<String, Object>>emptyList();
        if (!haRuntimes.isEmpty()) {
            List<Map<String, Object>> mergedRuntimes = new ArrayList<Map<String, Object>>(haRuntimes);
            mergedRuntimes.addAll(baseRuntimes);
            out.put("runtimes", mergedRuntimes);
        }
        out.putAll(buildStatusMetadata());
        return out;
    }

    private void scheduleBackgroundRefresh() {
        if (!backgroundRevalidating.compareAndSet(false, true)) {
            return;
        }
        probePool.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, Object> fresh = fetchFreshHaProjection();
                    synchronized (cacheLock) {
                        cachedProjection = fresh;
                        cachedProjectionAtMs = System.currentTimeMillis();
                    }
                    if (onAsyncRefreshListener != null) {
                        onAsyncRefreshListener.run();
                    }
                } catch (Exception ignored) {
                } finally {
                    backgroundRevalidating.set(false);
                }
            }
        });
    }

    Map<String, Object> explain(String entityRef) {
        String id = stripEntityPrefix(entityRef);
        ObjectNode receipt = runHaJson(Arrays.asList("explain", id, "--json"));
        Map<String, Object> exp = new LinkedHashMap<String, Object>();
        exp.put("entityRef", entityRef);
        exp.put("entityId", id);
        if (receipt == null) {
            exp.put("blocked", Boolean.FALSE);
            exp.put("summary", "未从本机 ha CLI 获取到门禁诊断信息");
            exp.put("blockers", Collections.emptyList());
            return Collections.<String, Object>singletonMap("explanation", exp);
        }
        JsonNode ev = parseEvidenceJson(receipt);
        boolean ok = receipt.path("ok").asBoolean(true);
        String summary = firstNonBlank(
                textOf(ev, "summary"),
                textOf(receipt, "summary"),
                ok ? "ha 门禁检查完成" : "ha 返回未满足条件"
        );
        List<Map<String, Object>> blockers = new ArrayList<Map<String, Object>>();
        JsonNode unmet = receipt.path("unmetCriteria");
        if (unmet.isArray()) {
            for (JsonNode u : unmet) {
                Map<String, Object> b = new LinkedHashMap<String, Object>();
                b.put("code", u.isObject() ? firstNonBlank(textOf(u, "code"), "UNMET_CRITERION") : "UNMET_CRITERION");
                b.put("message", u.isObject() ? firstNonBlank(textOf(u, "message"), u.toString()) : u.asText());
                if (u.isObject() && !isBlank(textOf(u, "hint"))) {
                    b.put("remediationHint", textOf(u, "hint"));
                }
                blockers.add(b);
            }
        }
        if (ev != null && ev.path("blockers").isArray()) {
            for (JsonNode u : ev.path("blockers")) {
                Map<String, Object> b = new LinkedHashMap<String, Object>();
                b.put("code", firstNonBlank(textOf(u, "code"), textOf(u, "kind"), "BLOCKER"));
                b.put("message", firstNonBlank(textOf(u, "message"), textOf(u, "reason"), u.toString()));
                String hint = firstNonBlank(textOf(u, "remediationHint"), textOf(u, "hint"), textOf(u, "nextAction"));
                if (hint != null) {
                    b.put("remediationHint", hint);
                }
                blockers.add(b);
            }
        }
        boolean blocked = !blockers.isEmpty() || (ev != null && ev.path("blocked").asBoolean(false));
        exp.put("status", firstNonBlank(textOf(ev, "status"), receipt.path("outcome").asText("ready")));
        exp.put("blocked", Boolean.valueOf(blocked));
        exp.put("summary", summary);
        exp.put("blockers", blockers);
        return Collections.<String, Object>singletonMap("explanation", exp);
    }

    Map<String, Object> completeTask(String taskId) {
        invalidateCache();
        ObjectNode receipt = runHaJson(Arrays.asList("--actor", "human:owner", "task", "complete", taskId, "--json"));
        assertReceiptOk(receipt, "ha task complete failed");
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        Map<String, Object> task = new LinkedHashMap<String, Object>();
        task.put("taskId", taskId);
        task.put("status", "DONE");
        out.put("task", task);
        Map<String, Object> cert = new LinkedHashMap<String, Object>();
        cert.put("certificateId", firstNonBlank(textOf(receipt, "opId"), "ha-cert-" + taskId));
        cert.put("taskId", taskId);
        cert.put("submissionDigest", "rev-" + receipt.path("revision").asText("0"));
        out.put("deliveryCertificate", cert);
        return out;
    }

    Map<String, Object> resolveDecision(String decisionId, String status) {
        invalidateCache();
        String verb = "REJECTED".equalsIgnoreCase(status) ? "reject" : "accept";
        ObjectNode receipt = runHaJson(Arrays.asList("--actor", "human:owner", "decision", verb, decisionId, "--json"));
        assertReceiptOk(receipt, "ha decision " + verb + " failed");
        Map<String, Object> dec = new LinkedHashMap<String, Object>();
        dec.put("decisionId", decisionId);
        dec.put("status", "REJECTED".equalsIgnoreCase(status) ? "REJECTED" : "ACCEPTED");
        return Collections.<String, Object>singletonMap("decision", dec);
    }

    Map<String, Object> promoteTodo(String todoId) {
        invalidateCache();
        ObjectNode receipt = runHaJson(Arrays.asList("--actor", "human:owner", "todo", "promote", todoId, "--json"));
        assertReceiptOk(receipt, "ha todo promote failed");
        Map<String, Object> task = new LinkedHashMap<String, Object>();
        task.put("todoId", todoId);
        task.put("summary", textOf(receipt, "summary"));
        return Collections.<String, Object>singletonMap("task", task);
    }

    Map<String, Object> rebuildProjection() {
        invalidateCache();
        ObjectNode receipt = runHaJson(Arrays.asList("daemon", "projection", "rebuild", "--json"));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("rebuiltEntities", Integer.valueOf(receipt != null && receipt.path("ok").asBoolean(false) ? 1 : 0));
        out.put("writerEpoch", Long.valueOf(receipt == null ? 0L : receipt.path("revision").asLong(0L)));
        return out;
    }

    Map<String, Object> probeRuntimeInstance(String runtimeId) {
        invalidateCache();
        ObjectNode rRuntimes = runHaJson(Arrays.asList("runtime", "instance", "list", "--json"));
        List<Map<String, Object>> list = parseRuntimeInstances(rRuntimes);
        for (Map<String, Object> rt : list) {
            if (runtimeId != null && runtimeId.equals(rt.get("id"))) {
                return Collections.<String, Object>singletonMap("runtime", rt);
            }
        }
        Map<String, Object> fallback = new LinkedHashMap<String, Object>();
        fallback.put("id", runtimeId);
        fallback.put("name", runtimeId);
        fallback.put("runtimeType", "ha:runtime");
        fallback.put("health", "partial");
        fallback.put("probeMessage", "未在当前 ha CLI 运行实例列表中找到该节点");
        return Collections.<String, Object>singletonMap("runtime", fallback);
    }

    /**
     * Lazily reads canonical Markdown documents inside {@code harness/tasks/<taskId>*}
     * ({@code task_plan.md}, {@code progress.md}, {@code facts.md}, {@code closeout.md}, {@code INDEX.md})
     * without hydrating them on the overview list request.
     */
    Map<String, Object> readTaskDocs(String taskId) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("taskId", taskId);
        List<Map<String, Object>> docs = new ArrayList<Map<String, Object>>();
        out.put("docs", docs);
        if (isBlank(taskId)) {
            return out;
        }
        String safeId = taskId.trim();
        if (safeId.contains("..") || safeId.contains("/") || safeId.contains("\\")) {
            return out;
        }
        Path tasksRoot = workspacePath.resolve("harness").resolve("tasks").toAbsolutePath().normalize();
        if (!Files.isDirectory(tasksRoot)) {
            return out;
        }
        Path matchedDir = null;
        try (java.util.stream.Stream<Path> stream = Files.list(tasksRoot)) {
            java.util.Iterator<Path> it = stream.iterator();
            while (it.hasNext()) {
                Path candidate = it.next();
                if (!Files.isDirectory(candidate)) continue;
                String name = candidate.getFileName() == null ? "" : candidate.getFileName().toString();
                if (name.equals(safeId) || name.startsWith(safeId + "-")) {
                    matchedDir = candidate.toAbsolutePath().normalize();
                    break;
                }
            }
        } catch (IOException ignored) {
            return out;
        }
        if (matchedDir == null || !matchedDir.startsWith(tasksRoot)) {
            return out;
        }
        final Path baseDir = matchedDir;
        out.put("packageDir", workspacePath.relativize(baseDir).toString().replace('\\', '/'));
        final List<Path> discovered = new ArrayList<Path>();
        try {
            Files.walkFileTree(baseDir, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 6,
                    new java.nio.file.SimpleFileVisitor<Path>() {
                        @Override
                        public java.nio.file.FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes attrs) {
                            Path fileName = dir.getFileName();
                            if (!dir.equals(baseDir) && fileName != null && fileName.toString().startsWith(".")) {
                                return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                            }
                            return java.nio.file.FileVisitResult.CONTINUE;
                        }

                        @Override
                        public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                            if (discovered.size() >= 100) {
                                return java.nio.file.FileVisitResult.TERMINATE;
                            }
                            Path fileName = file.getFileName();
                            if (fileName == null) {
                                return java.nio.file.FileVisitResult.CONTINUE;
                            }
                            String fn = fileName.toString();
                            if (fn.startsWith(".")) {
                                return java.nio.file.FileVisitResult.CONTINUE;
                            }
                            if (isSupportedTaskPackageFile(fn)) {
                                discovered.add(file.toAbsolutePath().normalize());
                            }
                            return java.nio.file.FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException ignored) {
        }

        Collections.sort(discovered, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                String relA = baseDir.relativize(a).toString().replace('\\', '/');
                String relB = baseDir.relativize(b).toString().replace('\\', '/');
                int rankA = taskFileSortRank(relA);
                int rankB = taskFileSortRank(relB);
                if (rankA != rankB) {
                    return Integer.compare(rankA, rankB);
                }
                return relA.compareToIgnoreCase(relB);
            }
        });

        int maxBytesPerFile = 262144;
        for (Path docFile : discovered) {
            if (!docFile.startsWith(matchedDir) || !Files.isRegularFile(docFile)) {
                continue;
            }
            try {
                long totalSize = Files.size(docFile);
                byte[] bytes = readPrefixBytes(docFile, maxBytesPerFile);
                boolean truncated = totalSize > maxBytesPerFile || bytes.length > maxBytesPerFile;
                String content = new String(bytes, 0, Math.min(bytes.length, maxBytesPerFile), StandardCharsets.UTF_8);
                String relInPkg = matchedDir.relativize(docFile).toString().replace('\\', '/');
                int slashIdx = relInPkg.lastIndexOf('/');
                String dirPart = slashIdx >= 0 ? relInPkg.substring(0, slashIdx) : "";
                String baseName = slashIdx >= 0 ? relInPkg.substring(slashIdx + 1) : relInPkg;
                Map<String, Object> d = new LinkedHashMap<String, Object>();
                d.put("name", baseName);
                d.put("relativePath", relInPkg);
                d.put("dir", dirPart);
                d.put("kind", detectTaskFileKind(baseName));
                d.put("path", workspacePath.relativize(docFile).toString().replace('\\', '/'));
                d.put("content", content);
                d.put("truncated", Boolean.valueOf(truncated));
                d.put("sizeBytes", Long.valueOf(totalSize));
                docs.add(d);
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private static boolean isSupportedTaskPackageFile(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md")
                || lower.endsWith(".markdown")
                || lower.endsWith(".html")
                || lower.endsWith(".htm")
                || lower.endsWith(".json")
                || lower.endsWith(".yaml")
                || lower.endsWith(".yml")
                || lower.endsWith(".txt")
                || lower.endsWith(".log")
                || lower.endsWith(".csv")
                || lower.endsWith(".xml")
                || lower.endsWith(".svg");
    }

    private static String detectTaskFileKind(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "html";
        }
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
            return "markdown";
        }
        if (lower.endsWith(".json")) {
            return "json";
        }
        if (lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".xml") || lower.endsWith(".svg")) {
            return "code";
        }
        return "text";
    }

    private static int taskFileSortRank(String relPath) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        if (lower.startsWith("artifacts/")) return 10;
        if (lower.startsWith("executions/")) return 20;
        if (lower.startsWith("reviews/")) return 30;
        if (lower.startsWith("consents/")) return 40;
        if (lower.indexOf('/') >= 0) return 50;
        if ("task_plan.md".equals(lower)) return 60;
        if ("progress.md".equals(lower)) return 61;
        if ("facts.md".equals(lower)) return 62;
        if ("review.md".equals(lower)) return 63;
        if ("closeout.md".equals(lower)) return 64;
        if ("index.md".equals(lower)) return 65;
        if ("task-contract.json".equals(lower)) return 66;
        return 70;
    }

    /**
     * Lazily inspects an {@code agent}, {@code squad}, or {@code preset} via the local {@code ha} CLI
     * to return full instructions, skills, prompts, runtime bindings, or preset manifest details.
     */
    Map<String, Object> inspectEntity(String kind, String id) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String normKind = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        out.put("kind", normKind);
        out.put("id", id);
        if (isBlank(id)) {
            return out;
        }
        if ("agent".equals(normKind)) {
            ObjectNode receipt = runHaJson(Arrays.asList("agent", "inspect", id, "--json"));
            JsonNode ev = parseEvidenceJson(receipt);
            JsonNode agent = ev == null ? null : ev.path("agent");
            if (agent != null && agent.isObject()) {
                out.put("name", firstNonBlank(textOf(agent, "name"), id));
                out.put("role", textOf(agent, "role"));
                out.put("instructions", textOf(agent, "instructions"));
                out.put("preset", textOf(agent, "preset"));
                out.put("hostAccess", textOf(ev, "hostAccess"));
                out.put("status", textOf(ev, "status"));
                List<String> prompts = new ArrayList<String>();
                if (agent.path("prompts").isArray()) {
                    for (JsonNode p : agent.path("prompts")) {
                        if (p.isTextual() && !isBlank(p.asText())) prompts.add(p.asText());
                    }
                }
                out.put("prompts", prompts);
                List<String> skills = new ArrayList<String>();
                if (agent.path("skills").isArray()) {
                    for (JsonNode s : agent.path("skills")) {
                        if (s.isTextual() && !isBlank(s.asText())) skills.add(s.asText());
                    }
                }
                out.put("skills", skills);
                List<String> runtimes = new ArrayList<String>();
                if (agent.path("runtimes").isArray()) {
                    for (JsonNode rt : agent.path("runtimes")) {
                        String t = textOf(rt, "type");
                        String m = textOf(rt, "model");
                        if (t != null) runtimes.add(m != null ? (t + ":" + m) : t);
                    }
                }
                out.put("runtimes", runtimes);
            }
            if (receipt != null && !isBlank(textOf(receipt, "summary"))) {
                out.put("summary", textOf(receipt, "summary"));
            }
            return out;
        }
        if ("squad".equals(normKind)) {
            ObjectNode receipt = runHaJson(Arrays.asList("squad", "inspect", id, "--json"));
            JsonNode ev = parseEvidenceJson(receipt);
            JsonNode sq = ev != null && ev.path("squad").isObject() ? ev.path("squad") : ev;
            if (sq != null && sq.isObject()) {
                out.put("name", firstNonBlank(textOf(sq, "name"), id));
                out.put("leader", textOf(sq, "leader"));
                out.put("leaderTurnBudget", Integer.valueOf(sq.path("leaderTurnBudget").asInt(1)));
                out.put("description", textOf(sq, "description"));
                out.put("synthesisReportPath", textOf(sq, "synthesisReportPath"));
                List<String> workers = new ArrayList<String>();
                if (sq.path("workers").isArray()) {
                    for (JsonNode w : sq.path("workers")) {
                        if (w.isTextual()) workers.add(w.asText());
                    }
                }
                out.put("workers", workers);
            }
            if (receipt != null && !isBlank(textOf(receipt, "summary"))) {
                out.put("summary", textOf(receipt, "summary"));
            }
            return out;
        }
        if ("preset".equals(normKind)) {
            ObjectNode receipt = runHaJson(Arrays.asList("preset", "inspect", id, "--json"));
            JsonNode ev = parseEvidenceJson(receipt);
            JsonNode manifest = ev != null && ev.path("manifest").isObject() ? ev.path("manifest") : ev;
            if (manifest != null && manifest.isObject()) {
                out.put("title", firstNonBlank(textOf(manifest, "title"), id));
                out.put("description", textOf(manifest, "description"));
                out.put("verticalId", firstNonBlank(textOf(manifest, "vertical"), textOf(manifest, "verticalId")));
                out.put("version", textOf(manifest, "version"));
                out.put("presetKind", textOf(manifest, "kind"));
                out.put("outputShape", textOf(manifest, "outputShape"));
                List<String> profiles = new ArrayList<String>();
                if (manifest.path("profiles").isArray()) {
                    for (JsonNode p : manifest.path("profiles")) {
                        String pid = textOf(p, "id");
                        String ptitle = textOf(p, "title");
                        if (pid != null) profiles.add(ptitle != null ? (pid + " · " + ptitle) : pid);
                    }
                }
                out.put("profiles", profiles);
            }
            JsonNode docsNode = ev == null ? null : (ev.path("documents").isArray() ? ev.path("documents") : ev.path("templates"));
            if (docsNode != null && docsNode.isArray()) {
                List<Map<String, Object>> templates = new ArrayList<Map<String, Object>>();
                for (JsonNode tpl : docsNode) {
                    if (!tpl.isObject()) continue;
                    Map<String, Object> tMap = new LinkedHashMap<String, Object>();
                    tMap.put("name", firstNonBlank(textOf(tpl, "path"), textOf(tpl, "filename"), textOf(tpl, "slot"), textOf(tpl, "id"), "template.md"));
                    String body = firstNonBlank(textOf(tpl, "body"), textOf(tpl, "content"));
                    if (body != null && body.length() > 16000) {
                        body = body.substring(0, 16000) + "\n\n…(truncated)";
                    }
                    tMap.put("content", body);
                    templates.add(tMap);
                }
                out.put("templates", templates);
            }
            if (receipt != null && !isBlank(textOf(receipt, "summary"))) {
                String sum = textOf(receipt, "summary");
                out.put("summary", sum.length() > 8000 ? sum.substring(0, 8000) : sum);
            }
            return out;
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchFreshHaProjection() {
        long now = System.currentTimeMillis();
        Map<String, Object> catalogSnap;
        synchronized (cacheLock) {
            catalogSnap = (cachedCatalogSnapshot != null && (now - cachedCatalogAtMs) < CATALOG_CACHE_TTL_MS)
                    ? cachedCatalogSnapshot
                    : null;
        }

        Future<ObjectNode> fTasks = submitHa("task", "list", "--limit", "500", "--json");
        Future<ObjectNode> fWorks = submitHa("work", "list", "--json");
        Future<ObjectNode> fDecisions = submitHa("decision", "list", "--json");
        Future<ObjectNode> fTodos = submitHa("todo", "list", "--json");
        Future<ObjectNode> fEvents = submitHa("event", "list", "--limit", "400", "--json");
        Future<ObjectNode> fAgenda = submitHa("agenda", "--json");

        Future<ObjectNode> fAgents = catalogSnap == null ? submitHa("agent", "list", "--json") : null;
        Future<ObjectNode> fSquads = catalogSnap == null ? submitHa("squad", "list", "--json") : null;
        Future<ObjectNode> fRuntimes = catalogSnap == null ? submitHa("runtime", "instance", "list", "--json") : null;
        Future<ObjectNode> fPresets = catalogSnap == null ? submitHa("preset", "list", "--json") : null;
        Future<ObjectNode> fVerticals = catalogSnap == null ? submitHa("vertical", "list", "--json") : null;

        ObjectNode rTasks = getQuietly(fTasks);
        ObjectNode rWorks = getQuietly(fWorks);
        ObjectNode rDecisions = getQuietly(fDecisions);
        ObjectNode rTodos = getQuietly(fTodos);
        ObjectNode rEvents = getQuietly(fEvents);
        ObjectNode rAgenda = getQuietly(fAgenda);

        List<Map<String, Object>> blueprints;
        List<Map<String, Object>> squadRuns;
        List<Map<String, Object>> haRuntimes;
        List<Map<String, Object>> detectedInstallations;
        List<Map<String, Object>> presets;
        List<Map<String, Object>> verticalCatalog;
        List<Map<String, Object>> facts;
        if (catalogSnap != null) {
            blueprints = (List<Map<String, Object>>) catalogSnap.get("agentBlueprints");
            squadRuns = (List<Map<String, Object>>) catalogSnap.get("squadRuns");
            haRuntimes = (List<Map<String, Object>>) catalogSnap.get("haRuntimes");
            detectedInstallations = (List<Map<String, Object>>) catalogSnap.get("detectedInstallations");
            presets = (List<Map<String, Object>>) catalogSnap.get("presets");
            verticalCatalog = (List<Map<String, Object>>) catalogSnap.get("verticalCatalog");
            facts = (List<Map<String, Object>>) catalogSnap.get("facts");
        } else {
            ObjectNode rAgents = getQuietly(fAgents);
            ObjectNode rSquads = getQuietly(fSquads);
            ObjectNode rRuntimes = getQuietly(fRuntimes);
            ObjectNode rPresets = getQuietly(fPresets);
            ObjectNode rVerticals = getQuietly(fVerticals);

            blueprints = parseAgentsAsBlueprints(rAgents);
            squadRuns = parseSquads(rSquads);
            haRuntimes = parseRuntimeInstances(rRuntimes);
            detectedInstallations = parseDetectedInstallations(rRuntimes);
            presets = parsePresets(rPresets);
            verticalCatalog = parseVerticalCatalog(rVerticals);
            facts = parseFactsDirectory(workspacePath);

            Map<String, Object> nextCatalog = new LinkedHashMap<String, Object>();
            nextCatalog.put("agentBlueprints", blueprints);
            nextCatalog.put("squadRuns", squadRuns);
            nextCatalog.put("haRuntimes", haRuntimes);
            nextCatalog.put("detectedInstallations", detectedInstallations);
            nextCatalog.put("presets", presets);
            nextCatalog.put("verticalCatalog", verticalCatalog);
            nextCatalog.put("facts", facts);
            synchronized (cacheLock) {
                cachedCatalogSnapshot = nextCatalog;
                cachedCatalogAtMs = System.currentTimeMillis();
            }
        }
        if (facts == null) {
            facts = Collections.emptyList();
        }

        long revision = 0L;
        if (rTasks != null) {
            revision = Math.max(revision, rTasks.path("revision").asLong(0L));
        }

        List<Map<String, Object>> tasks = parseTasks(rTasks);
        List<Map<String, Object>> escalations = parseAgendaEscalationsAndEnrichTasks(rAgenda, tasks);
        List<Map<String, Object>> decisions = parseDecisions(rDecisions);
        List<Map<String, Object>> todos = parseTodos(rTodos);
        Map<String, Object> workProgress = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> works = parseWorks(rWorks, workProgress);
        List<Map<String, Object>> events = parseEvents(rEvents);

        int activeTasks = 0;
        int inReviewTasks = 0;
        int doneTasks = 0;
        for (Map<String, Object> t : tasks) {
            String st = String.valueOf(t.get("status"));
            if ("IN_REVIEW".equals(st)) {
                inReviewTasks++;
            } else if ("DONE".equals(st)) {
                doneTasks++;
            } else if ("ACTIVE".equals(st) || "PLANNED".equals(st) || "BLOCKED".equals(st)) {
                activeTasks++;
            }
        }

        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        stats.put("totalTasks", Integer.valueOf(tasks.size()));
        stats.put("activeTasks", Integer.valueOf(activeTasks));
        stats.put("inReviewTasks", Integer.valueOf(inReviewTasks));
        stats.put("doneTasks", Integer.valueOf(doneTasks));
        stats.put("awaitingRuling", Integer.valueOf(inReviewTasks + escalations.size()));
        stats.put("openEscalations", Integer.valueOf(escalations.size()));
        stats.put("facts", Integer.valueOf(facts.size()));
        stats.put("decisions", Integer.valueOf(decisions.size()));
        stats.put("evidence", Integer.valueOf(0));
        stats.put("fleetNodes", Integer.valueOf(0));
        stats.put("remoteConnections", Integer.valueOf(1));
        stats.put("blueprints", Integer.valueOf(blueprints.size()));
        stats.put("squadRuns", Integer.valueOf(squadRuns.size()));
        stats.put("presets", Integer.valueOf(presets.size()));
        stats.put("verticals", Integer.valueOf(verticalCatalog.size()));
        stats.put("stateVersion", Long.valueOf(revision));
        stats.put("writerEpoch", Long.valueOf(revision));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("harnessId", "ha-cli:" + (workspacePath.getFileName() != null ? workspacePath.getFileName().toString() : "repo"));
        out.put("scopeKey", workspacePath.toString().replace('\\', '/'));
        out.put("stats", stats);
        out.put("tasks", tasks);
        out.put("executions", Collections.emptyList());
        out.put("submissions", Collections.emptyList());
        out.put("executionReviews", Collections.emptyList());
        out.put("consents", Collections.emptyList());
        out.put("escalations", escalations);
        out.put("facts", facts);
        out.put("decisions", decisions);
        out.put("evidence", Collections.emptyList());
        out.put("relations", Collections.emptyList());
        out.put("works", works);
        out.put("workProgress", workProgress);
        out.put("todos", todos);
        out.put("agentBlueprints", blueprints);
        out.put("squadRuns", squadRuns);
        out.put("presets", presets);
        out.put("verticalCatalog", verticalCatalog);
        out.put("detectedInstallations", detectedInstallations);
        out.put("haRuntimes", haRuntimes);
        out.put("events", events);
        return out;
    }

    private List<Map<String, Object>> parseTasks(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode rows = receipt.path("rows");
        if (!rows.isArray()) {
            JsonNode ev = parseEvidenceJson(receipt);
            rows = ev == null ? null : ev.path("rows");
        }
        if (rows == null || !rows.isArray()) return list;
        int goalReads = 0;
        for (JsonNode row : rows) {
            if (row == null || !row.isObject()) continue;
            Map<String, Object> t = new LinkedHashMap<String, Object>();
            String status = normalizeHaStatus(textOf(row, "status"));
            boolean pinned = row.path("pinned").asBoolean(false);
            t.put("taskId", textOf(row, "taskId"));
            t.put("title", firstNonBlank(textOf(row, "title"), textOf(row, "taskId")));
            t.put("status", status);
            t.put("verticalKind", firstNonBlank(textOf(row, "verticalKind"), textOf(row, "taskClass"), "coding"));
            t.put("targetNodeId", "ha-cli");
            if (pinned) {
                t.put("pinned", Boolean.TRUE);
            }
            String parentTaskId = textOf(row, "parentTaskId");
            if (parentTaskId != null) {
                t.put("workId", parentTaskId);
            }
            long updatedMs = parseIsoEpochMs(textOf(row, "updatedAt"));
            if (updatedMs > 0L) {
                t.put("updatedAtEpochMs", Long.valueOf(updatedMs));
            }
            String pkgPath = textOf(row, "workspacePackagePath");
            if (pkgPath != null) {
                t.put("packagePath", pkgPath);
                boolean openOrPinned = pinned
                        || "ACTIVE".equals(status)
                        || "IN_REVIEW".equals(status)
                        || "BLOCKED".equals(status)
                        || "WAITING".equals(status);
                if (openOrPinned || goalReads < 80) {
                    if (!openOrPinned) goalReads++;
                    String conciseGoal = extractConciseTaskGoalCached(pkgPath);
                    if (conciseGoal != null) {
                        t.put("goal", conciseGoal);
                    }
                    List<String> artifactNames = extractArtifactNamesCached(pkgPath);
                    if (!artifactNames.isEmpty()) {
                        t.put("artifactNames", artifactNames);
                    }
                }
            }
            list.add(t);
        }
        Collections.sort(list, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                boolean pinA = Boolean.TRUE.equals(a.get("pinned"));
                boolean pinB = Boolean.TRUE.equals(b.get("pinned"));
                if (pinA != pinB) {
                    return pinA ? -1 : 1;
                }
                long tsA = a.get("updatedAtEpochMs") instanceof Number ? ((Number) a.get("updatedAtEpochMs")).longValue() : 0L;
                long tsB = b.get("updatedAtEpochMs") instanceof Number ? ((Number) b.get("updatedAtEpochMs")).longValue() : 0L;
                return Long.compare(tsB, tsA);
            }
        });
        return list;
    }

    static List<Map<String, Object>> parseAgendaEscalationsAndEnrichTasks(
            ObjectNode agendaReceipt,
            List<Map<String, Object>> tasks) {
        List<Map<String, Object>> escalations = new ArrayList<Map<String, Object>>();
        if (agendaReceipt == null) {
            return escalations;
        }
        JsonNode root = agendaReceipt.path("awaitingYou").isArray() ? agendaReceipt : parseEvidenceJson(agendaReceipt);
        if (root == null) {
            return escalations;
        }
        JsonNode awaiting = root.path("awaitingYou");
        if (awaiting.isArray()) {
            int idx = 1;
            for (JsonNode row : awaiting) {
                if (row == null || !row.isObject()) continue;
                String id = firstNonBlank(textOf(row, "questionId"), textOf(row, "id"), textOf(row, "entityId"), "ha-await-" + (idx++));
                String question = firstNonBlank(textOf(row, "question"), textOf(row, "title"), textOf(row, "summary"));
                if (question == null) continue;
                Map<String, Object> esc = new LinkedHashMap<String, Object>();
                esc.put("escalationId", id);
                esc.put("taskId", stripTaskSlashPrefix(firstNonBlank(textOf(row, "taskId"), textOf(row, "ref"))));
                esc.put("question", question);
                String reason = firstNonBlank(textOf(row, "reason"), textOf(row, "nextAction"), textOf(row, "category"));
                if (reason != null) {
                    esc.put("reason", reason);
                }
                esc.put("status", "OPEN");
                escalations.add(esc);
            }
        }
        JsonNode attn = root.path("attentionItems");
        if (attn.isArray() && tasks != null && !tasks.isEmpty()) {
            Map<String, Map<String, Object>> byTaskId = new LinkedHashMap<String, Map<String, Object>>();
            for (Map<String, Object> t : tasks) {
                Object tid = t.get("taskId");
                if (tid != null) {
                    byTaskId.put(String.valueOf(tid), t);
                }
            }
            for (JsonNode item : attn) {
                if (item == null || !item.isObject()) continue;
                String ref = stripTaskSlashPrefix(firstNonBlank(textOf(item, "taskId"), textOf(item, "ref")));
                Map<String, Object> task = ref == null ? null : byTaskId.get(ref);
                if (task == null) continue;
                String reason = firstNonBlank(textOf(item, "reason"), textOf(item, "summary"), textOf(item, "next"));
                if (reason != null && !task.containsKey("blockedReason")) {
                    task.put("blockedReason", reason);
                }
            }
        }
        return escalations;
    }

    private String extractConciseTaskGoalCached(String pkgRelPath) {
        if (pkgRelPath == null || pkgRelPath.trim().isEmpty()) {
            return null;
        }
        try {
            Path planFile = workspacePath.resolve(pkgRelPath).resolve("task_plan.md").normalize();
            if (!planFile.startsWith(workspacePath) || !Files.isRegularFile(planFile)) {
                return null;
            }
            long mtime = Files.getLastModifiedTime(planFile).toMillis();
            CachedGoal hit = goalCache.get(pkgRelPath);
            if (hit != null && hit.mtimeMs == mtime) {
                return hit.goal;
            }
            String extracted = extractConciseTaskGoal(workspacePath, pkgRelPath);
            if (goalCache.size() > 256) {
                goalCache.clear();
            }
            goalCache.put(pkgRelPath, new CachedGoal(mtime, extracted));
            return extracted;
        } catch (IOException ignored) {
            return extractConciseTaskGoal(workspacePath, pkgRelPath);
        }
    }

    static String extractConciseTaskGoal(Path workspaceRoot, String pkgRelPath) {
        if (workspaceRoot == null || pkgRelPath == null || pkgRelPath.trim().isEmpty()) {
            return null;
        }
        try {
            Path wsNorm = workspaceRoot.toAbsolutePath().normalize();
            Path planFile = wsNorm.resolve(pkgRelPath).resolve("task_plan.md").normalize();
            if (!planFile.startsWith(wsNorm) || !Files.isRegularFile(planFile)) {
                return null;
            }
            byte[] raw = readPrefixBytes(planFile, 3072);
            String text = new String(raw, StandardCharsets.UTF_8).replace("\r\n", "\n");
            String[] lines = text.split("\n");
            boolean inFrontmatter = false;
            boolean inGoalSection = false;
            StringBuilder paragraph = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                String trimmed = lines[i].trim();
                if (i == 0 && "---".equals(trimmed)) {
                    inFrontmatter = true;
                    continue;
                }
                if (inFrontmatter) {
                    if ("---".equals(trimmed)) {
                        inFrontmatter = false;
                    }
                    continue;
                }
                if (trimmed.startsWith("## ") || trimmed.startsWith("# ")) {
                    String heading = trimmed.replaceFirst("^#+\\s*", "").toLowerCase(Locale.ROOT);
                    if (inGoalSection && paragraph.length() > 0) {
                        break;
                    }
                    inGoalSection = heading.equals("goal") || heading.equals("目标") || heading.equals("mission") || heading.equals("brief");
                    continue;
                }
                if (trimmed.isEmpty() || trimmed.startsWith("Task Contract:") || trimmed.startsWith("<!--") || "---".equals(trimmed)) {
                    if (inGoalSection && paragraph.length() > 0) {
                        break;
                    }
                    continue;
                }
                if (inGoalSection) {
                    if (paragraph.length() > 0) paragraph.append(' ');
                    paragraph.append(trimmed.replaceAll("^[-*>]+\\s*", ""));
                    if (paragraph.length() >= 180) {
                        break;
                    }
                }
            }
            String result = paragraph.toString().replaceAll("\\s+", " ").trim();
            if (result.isEmpty()) {
                return null;
            }
            return result.length() > 180 ? result.substring(0, 179) + "…" : result;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String stripTaskSlashPrefix(String ref) {
        if (ref == null) return null;
        String s = ref.trim();
        if (s.startsWith("task/")) return s.substring(5);
        return s;
    }

    static List<Map<String, Object>> parseWorks(ObjectNode receipt, Map<String, Object> workProgressOut) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode rows = receipt.path("rows");
        if (!rows.isArray()) {
            JsonNode ev = parseEvidenceJson(receipt);
            rows = ev == null ? null : ev.path("rows");
        }
        if (rows == null || !rows.isArray()) return list;
        for (JsonNode row : rows) {
            if (row == null || !row.isObject()) continue;
            String id = firstNonBlank(textOf(row, "workId"), textOf(row, "taskId"));
            if (id == null) continue;
            Map<String, Object> w = new LinkedHashMap<String, Object>();
            w.put("workId", id);
            w.put("title", firstNonBlank(textOf(row, "title"), id));
            w.put("status", normalizeHaStatus(textOf(row, "status")));
            list.add(w);

            int total = row.path("taskCount").asInt(0);
            JsonNode counts = row.path("counts");
            int done = counts.path("done").asInt(0);
            int executing = counts.path("executing").asInt(0);
            int pending = counts.path("pending").asInt(0);
            int blocked = counts.path("blocked").asInt(0);
            int planned = counts.path("planned").asInt(0);
            int cancelled = counts.path("cancelled").asInt(0);
            long lastActivityMs = parseIsoEpochMs(textOf(row, "lastActivityAt"));
            Map<String, Object> prog = new LinkedHashMap<String, Object>();
            prog.put("totalTasks", Integer.valueOf(total));
            prog.put("doneTasks", Integer.valueOf(done));
            prog.put("executingTasks", Integer.valueOf(executing));
            prog.put("pendingTasks", Integer.valueOf(pending));
            prog.put("blockedTasks", Integer.valueOf(blocked));
            prog.put("plannedTasks", Integer.valueOf(planned));
            prog.put("cancelledTasks", Integer.valueOf(cancelled));
            if (lastActivityMs > 0L) {
                prog.put("lastActivityAtEpochMs", Long.valueOf(lastActivityMs));
            }
            prog.put("completionRatio", Double.valueOf(total > 0 ? ((double) done / (double) total) : 0.0d));
            workProgressOut.put(id, prog);
        }
        return list;
    }

    static List<Map<String, Object>> parseEvents(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode ev = parseEvidenceJson(receipt);
        JsonNode rows = ev != null && ev.path("rows").isArray()
                ? ev.path("rows")
                : receipt.path("rows");
        if (rows == null || !rows.isArray()) return list;
        for (JsonNode row : rows) {
            if (row == null || !row.isObject()) continue;
            String type = textOf(row, "type");
            if (type == null) continue;
            // Skip high-frequency background schedule/heartbeat noise
            if (type.startsWith("schedule_") || "runtime_installation_observed".equals(type)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            String eventId = firstNonBlank(textOf(row, "eventId"), textOf(row, "opId"));
            if (eventId != null) {
                item.put("eventId", eventId);
            }
            long rev = row.path("revision").asLong(0L);
            if (rev > 0L) {
                item.put("seq", Long.valueOf(rev));
            }
            item.put("type", type);
            item.put("eventType", type);

            List<String> refs = new ArrayList<String>();
            String primaryType = null;
            String primaryId = null;
            JsonNode refsNode = row.path("entityRefs");
            if (refsNode.isArray()) {
                for (JsonNode r : refsNode) {
                    String refStr = r == null ? null : r.asText(null);
                    if (refStr == null || refStr.trim().isEmpty()) continue;
                    refs.add(refStr);
                    int slash = refStr.indexOf('/');
                    if (slash > 0) {
                        String kind = refStr.substring(0, slash);
                        String id = refStr.substring(slash + 1);
                        if ("task".equals(kind)) {
                            primaryType = "task";
                            primaryId = id;
                        } else if (primaryType == null) {
                            primaryType = kind;
                            primaryId = id;
                        }
                    }
                }
            }
            if (!refs.isEmpty()) {
                item.put("entityRefs", refs);
            }
            if (primaryType != null) {
                item.put("entityType", primaryType);
                item.put("entityId", primaryId);
            }

            JsonNode actorNode = row.path("actor");
            if (actorNode.isObject()) {
                String executorId = textOf(actorNode, "executorId");
                String personId = textOf(actorNode, "personId");
                String actorLabel = firstNonBlank(executorId, personId);
                if (actorLabel != null) {
                    Map<String, Object> actorMap = new LinkedHashMap<String, Object>();
                    actorMap.put("actorId", actorLabel);
                    actorMap.put("kind", executorId != null ? "agent" : "human");
                    item.put("actor", actorMap);
                    item.put("actorLabel", actorLabel);
                }
            }

            long ts = parseIsoEpochMs(textOf(row, "occurredAt"));
            if (ts > 0L) {
                item.put("timestampEpochMs", Long.valueOf(ts));
                item.put("createdAtEpochMs", Long.valueOf(ts));
            }
            list.add(item);
        }
        return list;
    }

    private static long parseIsoEpochMs(String iso) {
        if (iso == null || iso.trim().isEmpty()) {
            return 0L;
        }
        try {
            return java.time.Instant.parse(iso.trim()).toEpochMilli();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private List<Map<String, Object>> parseDecisions(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode ev = parseEvidenceJson(receipt);
        JsonNode arr = ev == null ? receipt.path("decisions") : ev.path("decisions");
        if (!arr.isArray()) return list;
        for (JsonNode d : arr) {
            if (d == null || !d.isObject()) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("decisionId", textOf(d, "decisionId"));
            item.put("question", firstNonBlank(textOf(d, "title"), textOf(d, "question"), textOf(d, "decisionId")));
            String chosenText = null;
            if (d.path("chosen").isArray() && d.path("chosen").size() > 0) {
                chosenText = textOf(d.path("chosen").get(0), "text");
            }
            item.put("chosenOption", firstNonBlank(chosenText, textOf(d, "question"), "-"));
            String st = textOf(d, "state");
            String norm = "in_effect".equalsIgnoreCase(st) || "accepted".equalsIgnoreCase(st)
                    ? "ACCEPTED"
                    : ("rejected".equalsIgnoreCase(st) || "retired".equalsIgnoreCase(st) ? "REJECTED" : "PROPOSED");
            item.put("status", norm);
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> parseTodos(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode ev = parseEvidenceJson(receipt);
        JsonNode arr = ev == null ? receipt.path("todos") : ev.path("todos");
        if (!arr.isArray()) return list;
        for (JsonNode td : arr) {
            if (td == null || !td.isObject()) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("todoId", firstNonBlank(textOf(td, "todoId"), textOf(td, "id")));
            item.put("title", firstNonBlank(textOf(td, "title"), textOf(td, "text"), "Todo"));
            item.put("notes", textOf(td, "notes"));
            item.put("status", normalizeHaStatus(textOf(td, "status")));
            item.put("promotedTaskId", textOf(td, "promotedTaskId"));
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> parseAgentsAsBlueprints(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode ev = parseEvidenceJson(receipt);
        JsonNode arr = ev == null ? receipt.path("agents") : ev.path("agents");
        if (!arr.isArray()) return list;
        for (JsonNode a : arr) {
            if (a == null || !a.isObject()) continue;
            Map<String, Object> bp = new LinkedHashMap<String, Object>();
            String id = firstNonBlank(textOf(a, "id"), textOf(a, "name"));
            bp.put("blueprintId", id);
            bp.put("name", id);
            bp.put("version", Integer.valueOf(1));
            String role = textOf(a, "role");
            String desc = textOf(a, "name");
            bp.put("description", role != null && desc != null ? (desc + " (" + role + ")") : firstNonBlank(desc, role));
            List<String> caps = new ArrayList<String>();
            if (role != null) caps.add(role);
            if (a.path("runtimes").isArray()) {
                for (JsonNode rt : a.path("runtimes")) {
                    String rtType = textOf(rt, "type");
                    if (rtType != null) caps.add("runtime:" + rtType);
                }
            }
            bp.put("capabilities", caps);
            bp.put("active", Boolean.TRUE);
            list.add(bp);
        }
        return list;
    }

    private List<Map<String, Object>> parseSquads(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode ev = parseEvidenceJson(receipt);
        JsonNode arr = ev == null ? receipt.path("squads") : ev.path("squads");
        if (!arr.isArray()) return list;
        for (JsonNode sq : arr) {
            if (sq == null || !sq.isObject()) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            String id = firstNonBlank(textOf(sq, "id"), textOf(sq, "name"));
            item.put("squadRunId", id);
            item.put("leaderId", firstNonBlank(textOf(sq, "leader"), "commander"));
            item.put("objective", firstNonBlank(textOf(sq, "name"), id));
            item.put("status", "READY");
            if (sq.has("leaderTurnBudget")) {
                item.put("leaderTurnBudget", Integer.valueOf(sq.path("leaderTurnBudget").asInt(1)));
                item.put("leaderTurnsUsed", Integer.valueOf(0));
            }
            List<String> workers = new ArrayList<String>();
            if (sq.path("workers").isArray()) {
                for (JsonNode w : sq.path("workers")) {
                    if (w.isTextual()) workers.add(w.asText());
                }
            }
            item.put("memberIds", workers);
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> parseRuntimeInstances(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode arr = receipt.path("instances");
        if (!arr.isArray()) {
            JsonNode ev = parseEvidenceJson(receipt);
            arr = ev == null ? null : ev.path("instances");
        }
        if (arr == null || !arr.isArray()) return list;
        for (JsonNode inst : arr) {
            if (inst == null || !inst.isObject()) continue;
            Map<String, Object> rt = new LinkedHashMap<String, Object>();
            String id = firstNonBlank(textOf(inst, "instanceId"), textOf(inst, "id"));
            String kindId = firstNonBlank(textOf(inst, "kindId"), "runtime");
            String providerId = textOf(inst, "providerId");
            String authMode = textOf(inst, "authMode");
            String authState = textOf(inst, "authState");
            String baseUrl = textOf(inst.path("configuration"), "baseUrl");
            String model = cleanHaModelLabel(textOf(inst, "defaultModel"));
            String permissionMode = textOf(inst, "permissionMode");
            String isolationState = textOf(inst, "isolationState");
            rt.put("id", "ha:" + id);
            rt.put("name", firstNonBlank(textOf(inst, "name"), id));
            rt.put("runtimeType", "ha:" + kindId);
            rt.put("source", "ha-cli");
            rt.put("builtin", Boolean.TRUE);
            if (providerId != null) rt.put("providerId", providerId);
            if (authMode != null) rt.put("authMode", authMode);
            if (authState != null) rt.put("authState", authState);
            if (baseUrl != null) rt.put("baseUrl", baseUrl);
            if (model != null) rt.put("model", model);
            if (permissionMode != null) rt.put("permissionMode", permissionMode);
            if (isolationState != null) rt.put("isolationState", isolationState);
            List<String> models = new ArrayList<String>();
            if (inst.path("models").isArray()) {
                for (JsonNode m : inst.path("models")) {
                    String cm = cleanHaModelLabel(m.asText(null));
                    if (cm != null && !models.contains(cm)) models.add(cm);
                }
            }
            if (!models.isEmpty()) rt.put("models", models);
            List<String> caps = new ArrayList<String>();
            JsonNode capNode = inst.path("capabilities");
            if (capNode.isObject()) {
                java.util.Iterator<Map.Entry<String, JsonNode>> fields = capNode.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    if ("supported".equalsIgnoreCase(entry.getValue().asText(""))) {
                        caps.add(entry.getKey());
                    }
                }
            }
            if (!caps.isEmpty()) rt.put("capabilities", caps);
            String authStatus = inst.path("authReadiness").path("status").asText("ready");
            boolean enabled = inst.path("enabled").asBoolean(true);
            rt.put("health", (enabled && "ready".equalsIgnoreCase(authStatus)) ? "ready" : "partial");
            StringBuilder msg = new StringBuilder();
            if (providerId != null) msg.append(providerId).append(" · ");
            if (model != null) msg.append(model);
            else msg.append(kindId);
            if (authMode != null) msg.append(" (").append(authMode).append(")");
            rt.put("probeMessage", msg.toString());
            rt.put("description", "由本机 ha CLI 托管的运行实例 (" + kindId + ")");
            list.add(rt);
        }
        return list;
    }

    private List<Map<String, Object>> parseDetectedInstallations(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode arr = receipt.path("installations");
        if (!arr.isArray()) {
            JsonNode ev = parseEvidenceJson(receipt);
            arr = ev == null ? null : ev.path("installations");
        }
        if (arr == null || !arr.isArray()) return list;
        Map<String, Map<String, Object>> dedup = new LinkedHashMap<String, Map<String, Object>>();
        for (JsonNode inst : arr) {
            if (inst == null || !inst.isObject()) continue;
            String kindId = textOf(inst, "kindId");
            if (kindId == null || dedup.containsKey(kindId)) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("kindId", kindId);
            item.put("version", firstNonBlank(textOf(inst, "version"), "installed"));
            String defaultModel = textOf(inst, "defaultModel");
            if (defaultModel != null) item.put("defaultModel", defaultModel);
            dedup.put(kindId, item);
        }
        list.addAll(dedup.values());
        return list;
    }

    private List<Map<String, Object>> parsePresets(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode arr = parseEvidenceJson(receipt);
        if (arr == null || !arr.isArray()) {
            arr = receipt.path("presets");
        }
        if (arr == null || !arr.isArray()) return list;
        for (JsonNode p : arr) {
            if (p == null || !p.isObject()) continue;
            String id = textOf(p, "id");
            if (id == null) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", id);
            item.put("title", firstNonBlank(textOf(p, "title"), id));
            item.put("description", textOf(p, "description"));
            item.put("verticalId", firstNonBlank(textOf(p, "verticalId"), "general"));
            item.put("layer", firstNonBlank(textOf(p, "layer"), "bundled"));
            item.put("version", firstNonBlank(textOf(p, "version"), "1.0.0"));
            item.put("kind", firstNonBlank(textOf(p, "kind"), "template-content"));
            item.put("defaultProfile", firstNonBlank(textOf(p, "defaultProfile"), "baseline"));
            item.put("outputShape", textOf(p, "outputShape"));
            item.put("validity", firstNonBlank(textOf(p, "validity"), "valid"));
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> parseVerticalCatalog(ObjectNode receipt) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (receipt == null) return list;
        JsonNode arr = parseEvidenceJson(receipt);
        if (arr == null || !arr.isArray()) {
            arr = receipt.path("verticals");
        }
        if (arr == null || !arr.isArray()) return list;
        for (JsonNode v : arr) {
            if (v == null || !v.isObject()) continue;
            String id = textOf(v, "id");
            if (id == null) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", id);
            item.put("title", firstNonBlank(textOf(v, "title"), id));
            item.put("version", firstNonBlank(textOf(v, "version"), "1.0.0"));
            item.put("layer", firstNonBlank(textOf(v, "layer"), "builtin"));
            item.put("isDefault", Boolean.valueOf(v.path("default").asBoolean(false)));
            item.put("valid", Boolean.valueOf(v.path("valid").asBoolean(true)));
            list.add(item);
        }
        return list;
    }

    private Future<ObjectNode> submitHa(final String... args) {
        return probePool.submit(new Callable<ObjectNode>() {
            @Override
            public ObjectNode call() {
                return runHaJson(Arrays.asList(args));
            }
        });
    }

    private static ObjectNode getQuietly(Future<ObjectNode> future) {
        if (future == null) return null;
        try {
            return future.get(CLI_TIMEOUT_SEC + 2L, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void ensureCliChecked() {
        if (cliChecked) {
            return;
        }
        synchronized (this) {
            if (cliChecked) {
                return;
            }
            try {
                String out = runHaRaw(Collections.singletonList("--version"), 4L);
                if (out != null && !out.trim().isEmpty()) {
                    cliAvailable = true;
                    cliVersion = out.trim().split("\\r?\\n")[0].trim();
                } else {
                    cliAvailable = false;
                }
            } catch (Exception ignored) {
                cliAvailable = false;
            }
            cliChecked = true;
        }
    }

    private ObjectNode runHaJson(List<String> args) {
        try {
            String raw = runHaRaw(args, CLI_TIMEOUT_SEC);
            if (raw == null || raw.trim().isEmpty()) {
                return null;
            }
            String trimmed = raw.trim();
            int idx = trimmed.indexOf('{');
            if (idx > 0) {
                trimmed = trimmed.substring(idx);
            }
            return CliJson.parseObjectOrNull(trimmed);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String runHaRaw(List<String> args, long timeoutSec) throws IOException, InterruptedException {
        List<String> cmd = CliHarnessSummarySupport.buildHaProcessCommand(isWindows, args);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workspacePath.toFile());
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (InputStream in = proc.getInputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    baos.write(buf, 0, n);
                }
            }
        }
        boolean finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            return null;
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JsonNode parseEvidenceJson(ObjectNode receipt) {
        if (receipt == null || !receipt.has("evidence")) {
            return null;
        }
        JsonNode ev = receipt.get("evidence");
        if (ev == null || ev.isNull()) {
            return null;
        }
        if (ev.isObject() || ev.isArray()) {
            return ev;
        }
        if (ev.isTextual()) {
            String s = ev.asText("").trim();
            if (s.startsWith("{")) {
                return CliJson.parseObjectOrNull(s);
            }
            if (s.startsWith("[")) {
                return CliJson.parseArrayOrNull(s);
            }
        }
        return null;
    }

    private static void assertReceiptOk(ObjectNode receipt, String fallbackMsg) {
        if (receipt == null) {
            throw new IllegalStateException(fallbackMsg + ": no response from local ha CLI");
        }
        if (!receipt.path("ok").asBoolean(false)) {
            String detail = firstNonBlank(textOf(receipt, "summary"), textOf(receipt, "error"), receipt.toString());
            throw new IllegalStateException(fallbackMsg + ": " + detail);
        }
    }

    private static String normalizeHaStatus(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "PLANNED";
        }
        String s = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if ("IN_PROGRESS".equals(s) || "EXECUTING".equals(s) || "RUNNING".equals(s)) {
            return "ACTIVE";
        }
        if ("COMPLETED".equals(s)) {
            return "DONE";
        }
        return s;
    }

    private static String stripEntityPrefix(String ref) {
        if (ref == null) return "";
        String t = ref.trim();
        int colon = t.indexOf(':');
        return colon > 0 ? t.substring(colon + 1) : t;
    }

    private static String cleanHaModelLabel(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String s = raw.trim();
        if (s.startsWith("[") && s.endsWith("]")) {
            com.fasterxml.jackson.databind.node.ArrayNode arr = CliJson.parseArrayOrNull(s);
            if (arr != null && arr.size() > 0) {
                return arr.get(arr.size() - 1).asText(s);
            }
        }
        return s;
    }

    private static String textOf(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String s = node.get(field).asText(null);
        return (s == null || s.trim().isEmpty()) ? null : s.trim();
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static Map<String, Object> deepShallowCopy(Map<String, Object> src) {
        return new LinkedHashMap<String, Object>(src);
    }

    private static byte[] readPrefixBytes(Path file, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxBytes, 4096));
        byte[] buf = new byte[4096];
        int remaining = maxBytes;
        try (InputStream in = Files.newInputStream(file)) {
            while (remaining > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) {
                    break;
                }
                if (n > 0) {
                    baos.write(buf, 0, n);
                    remaining -= n;
                }
            }
        }
        return baos.toByteArray();
    }

    private List<String> extractArtifactNamesCached(String pkgRelPath) {
        if (pkgRelPath == null || pkgRelPath.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            Path taskDir = workspacePath.resolve(pkgRelPath).normalize();
            if (!taskDir.startsWith(workspacePath) || !Files.isDirectory(taskDir)) {
                return Collections.emptyList();
            }
            Path artifactsDir = taskDir.resolve("artifacts");
            long mtime = Files.isDirectory(artifactsDir)
                    ? Files.getLastModifiedTime(artifactsDir).toMillis()
                    : Files.getLastModifiedTime(taskDir).toMillis();
            CachedArtifacts hit = artifactCache.get(pkgRelPath);
            if (hit != null && hit.mtimeMs == mtime) {
                return hit.names;
            }
            List<String> names = new ArrayList<String>();
            if (Files.isDirectory(artifactsDir)) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(artifactsDir)) {
                    for (Path p : ds) {
                        if (Files.isRegularFile(p)) {
                            String fn = p.getFileName().toString();
                            if (!fn.startsWith(".")) {
                                names.add("artifacts/" + fn);
                            }
                        }
                        if (names.size() >= 12) break;
                    }
                }
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(taskDir)) {
                for (Path p : ds) {
                    if (Files.isRegularFile(p)) {
                        String fn = p.getFileName().toString();
                        String lower = fn.toLowerCase(Locale.ROOT);
                        if (!fn.startsWith(".")
                                && !"task-contract.json".equals(lower)
                                && !"index.md".equals(lower)
                                && (lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".md"))) {
                            names.add(fn);
                        }
                    }
                    if (names.size() >= 16) break;
                }
            }
            List<String> immutable = Collections.unmodifiableList(names);
            if (artifactCache.size() > 512) {
                artifactCache.clear();
            }
            artifactCache.put(pkgRelPath, new CachedArtifacts(mtime, immutable));
            return immutable;
        } catch (IOException ignored) {
            return Collections.emptyList();
        }
    }

    static List<Map<String, Object>> parseFactsDirectory(Path workspaceRoot) {
        List<Map<String, Object>> facts = new ArrayList<Map<String, Object>>();
        if (workspaceRoot == null) {
            return facts;
        }
        Path factsDir = workspaceRoot.toAbsolutePath().normalize().resolve("harness").resolve("facts");
        if (!Files.isDirectory(factsDir)) {
            return facts;
        }
        List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(factsDir, "F-*.md")) {
            for (Path p : ds) {
                if (Files.isRegularFile(p)) {
                    files.add(p);
                }
            }
        } catch (IOException ignored) {
            return facts;
        }
        Collections.sort(files, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                try {
                    long ta = Files.getLastModifiedTime(a).toMillis();
                    long tb = Files.getLastModifiedTime(b).toMillis();
                    int cmp = Long.compare(tb, ta);
                    if (cmp != 0) return cmp;
                } catch (IOException ignored) {
                }
                return b.getFileName().toString().compareToIgnoreCase(a.getFileName().toString());
            }
        });
        int limit = Math.min(files.size(), 80);
        for (int i = 0; i < limit; i++) {
            Path f = files.get(i);
            try {
                String raw = new String(readPrefixBytes(f, 2048), StandardCharsets.UTF_8).replace("\r\n", "\n");
                String factId = f.getFileName().toString();
                if (factId.endsWith(".md")) {
                    factId = factId.substring(0, factId.length() - 3);
                }
                String statement = null;
                String source = null;
                String observedAt = null;
                String confidence = null;
                String status = null;
                String taskId = null;
                for (String line : raw.split("\n")) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("- Statement:")) {
                        statement = trimmed.substring("- Statement:".length()).trim();
                    } else if (trimmed.startsWith("- Evidence source:")) {
                        source = trimmed.substring("- Evidence source:".length()).trim();
                    } else if (trimmed.startsWith("- Observed at:")) {
                        observedAt = trimmed.substring("- Observed at:".length()).trim();
                    } else if (trimmed.startsWith("- Confidence:")) {
                        confidence = trimmed.substring("- Confidence:".length()).trim();
                    } else if (trimmed.startsWith("- State:")) {
                        status = trimmed.substring("- State:".length()).trim();
                    } else if (trimmed.startsWith("- Task:")) {
                        taskId = trimmed.substring("- Task:".length()).trim();
                    }
                }
                if (isBlank(statement) || "archived".equalsIgnoreCase(status)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("factId", factId);
                item.put("statement", statement);
                if (!isBlank(source)) item.put("source", source);
                if (!isBlank(confidence)) item.put("confidence", confidence);
                if (!isBlank(status)) item.put("status", status);
                if (!isBlank(taskId)) item.put("taskId", stripTaskSlashPrefix(taskId));
                long ts = parseIsoEpochMs(observedAt);
                if (ts > 0L) item.put("createdAtEpochMs", Long.valueOf(ts));
                facts.add(item);
            } catch (IOException ignored) {
            }
        }
        return facts;
    }

    private static final class CachedArtifacts {
        final long mtimeMs;
        final List<String> names;

        CachedArtifacts(long mtimeMs, List<String> names) {
            this.mtimeMs = mtimeMs;
            this.names = names;
        }
    }

    private static final class CachedGoal {
        final long mtimeMs;
        final String goal;

        CachedGoal(long mtimeMs, String goal) {
            this.mtimeMs = mtimeMs;
            this.goal = goal;
        }
    }

    @Override
    public void close() {
        probePool.shutdownNow();
    }
}
