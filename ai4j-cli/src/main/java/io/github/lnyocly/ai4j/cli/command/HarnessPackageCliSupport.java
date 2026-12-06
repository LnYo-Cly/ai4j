package io.github.lnyocly.ai4j.cli.command;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.dispatch.AgentPackageManifest;
import io.github.lnyocly.ai4j.harness.dispatch.IdentityPackageService;
import io.github.lnyocly.ai4j.harness.dispatch.PackageValidationResult;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageManifest;
import io.github.lnyocly.ai4j.tui.TerminalIO;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * CLI execution support for M2 declarative Agent/Squad identity packages and Hub dispatch,
 * independent review dispatch, and stale execution recovery REST operations.
 */
public final class HarnessPackageCliSupport {

    static final String DEFAULT_CENTER_URL = "http://127.0.0.1:8080";
    static final String DEFAULT_BASE_PATH = "/api/harness";
    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    private final Map<String, String> env;
    private final Path currentDirectory;
    private final String defaultCenterUrl;
    private final OkHttpClient injectedHttpClient;

    public HarnessPackageCliSupport(Map<String, String> env, Path currentDirectory) {
        this(env, currentDirectory, null, null);
    }

    HarnessPackageCliSupport(Map<String, String> env,
                             Path currentDirectory,
                             String defaultCenterUrl,
                             OkHttpClient httpClient) {
        this.env = env == null
                ? Collections.<String, String>emptyMap()
                : new LinkedHashMap<String, String>(env);
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
        this.defaultCenterUrl = trimToNull(defaultCenterUrl);
        this.injectedHttpClient = httpClient;
    }

    public int runAgent(List<String> args, TerminalIO terminal) {
        return runPackageGroup("agent", "agent.json", "/packages/agents", args, terminal);
    }

    public int runSquad(List<String> args, TerminalIO terminal) {
        return runPackageGroup("squad", "squad.json", "/packages/squads", args, terminal);
    }

    public int runDispatch(List<String> args, TerminalIO terminal) {
        return new HarnessDispatchCliSupport(this).runDispatch(args, terminal);
    }

    public int runDispatchReview(List<String> args, TerminalIO terminal) {
        return new HarnessDispatchCliSupport(this).runDispatchReview(args, terminal);
    }

    public int runRecoverDispatch(List<String> args, TerminalIO terminal) {
        return new HarnessDispatchCliSupport(this).runRecoverDispatch(args, terminal);
    }

    private int runPackageGroup(String kind,
                                String defaultFileName,
                                String endpointPrefix,
                                List<String> args,
                                TerminalIO terminal) {
        if (args == null || args.isEmpty()) {
            printPackageHelp(kind, terminal);
            return 2;
        }
        String action = args.get(0);
        if ("-h".equals(action) || "--help".equals(action) || "help".equalsIgnoreCase(action)) {
            printPackageHelp(kind, terminal);
            return 0;
        }
        List<String> rest = args.subList(1, args.size());
        if ("validate".equalsIgnoreCase(action)) {
            return runPackageValidate(kind, defaultFileName, endpointPrefix, rest, terminal);
        }
        if ("install".equalsIgnoreCase(action)) {
            return runPackageInstall(kind, defaultFileName, endpointPrefix, rest, terminal);
        }
        if ("list".equalsIgnoreCase(action)) {
            return runPackageList(kind, endpointPrefix, rest, terminal);
        }
        if ("inspect".equalsIgnoreCase(action)) {
            return runPackageInspect(kind, endpointPrefix, rest, terminal);
        }
        terminal.errorln("Unknown " + kind + " subcommand: " + action);
        printPackageHelp(kind, terminal);
        return 2;
    }

    private int runPackageValidate(String kind,
                                   String defaultFileName,
                                   String endpointPrefix,
                                   List<String> args,
                                   TerminalIO terminal) {
        CommonOpts common = new CommonOpts();
        String source = null;
        boolean localOnly = false;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printPackageHelp(kind, terminal);
                return 0;
            }
            if ("--local".equals(arg)) {
                localOnly = true;
                continue;
            }
            int consumed = parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String optVal = readOptionValue(args, i, "--source");
            if (optVal != null) {
                source = optVal;
                if ("--source".equals(arg)) {
                    i++;
                }
                continue;
            }
            if (!arg.startsWith("-") && source == null) {
                source = arg;
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, kind);
        }
        if (isBlank(source)) {
            return usageError(terminal, "--source <file-or-dir> is required", kind);
        }
        try {
            Map<String, Object> manifestMap = readManifestJson(source, defaultFileName);
            if (localOnly) {
                PackageValidationResult result = "agent".equals(kind)
                        ? validateAgentManifestLocally(manifestMap)
                        : validateSquadManifestLocally(manifestMap);
                if (common.json) {
                    terminal.println(HarnessJson.toJson(result));
                } else {
                    renderValidationSummary(terminal, kind, CliJson.valueToTree(result));
                }
                return result.isValid() ? 0 : 1;
            }
            JsonNode resp = sendRequest(common, "POST", endpointPrefix + "/validate", manifestMap, null);
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else {
                renderValidationSummary(terminal, kind, resp);
            }
            return CliJson.getBooleanValue(resp, "valid") ? 0 : 1;
        } catch (Exception ex) {
            return fail(terminal, kind + " validate", ex, resolveToken(common.token));
        }
    }

    private int runPackageInstall(String kind,
                                  String defaultFileName,
                                  String endpointPrefix,
                                  List<String> args,
                                  TerminalIO terminal) {
        CommonOpts common = new CommonOpts();
        String source = null;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printPackageHelp(kind, terminal);
                return 0;
            }
            int consumed = parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String optVal = readOptionValue(args, i, "--source");
            if (optVal != null) {
                source = optVal;
                if ("--source".equals(arg)) {
                    i++;
                }
                continue;
            }
            if (!arg.startsWith("-") && source == null) {
                source = arg;
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, kind);
        }
        if (isBlank(source)) {
            return usageError(terminal, "--source <file-or-dir> is required", kind);
        }
        try {
            Map<String, Object> manifestMap = readManifestJson(source, defaultFileName);
            String idemKey = ensureIdempotencyKey(common.idempotencyKey, kind + "-install");
            JsonNode resp = sendRequest(common, "POST", endpointPrefix + "/install", manifestMap, idemKey);
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else {
                JsonNode pkg = resp == null ? null : resp.get("package");
                terminal.println("Installed " + kind + " identity package");
                if (pkg != null && pkg.isObject()) {
                    terminal.println("  name:     " + safeText(CliJson.getString(pkg, "name")));
                    terminal.println("  version:  " + CliJson.getIntValue(pkg, "version"));
                    String id = "agent".equals(kind)
                            ? CliJson.getString(pkg, "blueprintId")
                            : CliJson.getString(pkg, "squadPackageId");
                    if (!isBlank(id)) {
                        terminal.println("  id:       " + id);
                    }
                }
            }
            return 0;
        } catch (Exception ex) {
            return fail(terminal, kind + " install", ex, resolveToken(common.token));
        }
    }

    private int runPackageList(String kind, String endpointPrefix, List<String> args, TerminalIO terminal) {
        CommonOpts common = new CommonOpts();
        String scope = null;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printPackageHelp(kind, terminal);
                return 0;
            }
            int consumed = parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String optVal = readOptionValue(args, i, "--scope");
            if (optVal != null) {
                scope = optVal;
                if ("--scope".equals(arg)) {
                    i++;
                }
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, kind);
        }
        try {
            String query = isBlank(scope) ? "" : ("?scope=" + urlEncode(scope.trim()));
            JsonNode resp = sendRequest(common, "GET", endpointPrefix + query, null, null);
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else {
                int count = CliJson.getIntValue(resp, "count");
                terminal.println(kind.toUpperCase(Locale.ROOT) + " packages (" + count + ")");
                JsonNode list = resp == null ? null : resp.get("packages");
                if (list != null && list.isArray()) {
                    for (JsonNode item : list) {
                        terminal.println("  - " + safeText(CliJson.getString(item, "name"))
                                + " v" + CliJson.getIntValue(item, "version")
                                + (isBlank(CliJson.getString(item, "scopeKey"))
                                ? "" : " [" + CliJson.getString(item, "scopeKey") + "]"));
                    }
                }
            }
            return 0;
        } catch (Exception ex) {
            return fail(terminal, kind + " list", ex, resolveToken(common.token));
        }
    }

    private int runPackageInspect(String kind, String endpointPrefix, List<String> args, TerminalIO terminal) {
        CommonOpts common = new CommonOpts();
        String name = null;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printPackageHelp(kind, terminal);
                return 0;
            }
            int consumed = parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String optVal = readOptionValue(args, i, "--name");
            if (optVal != null) {
                name = optVal;
                if ("--name".equals(arg)) {
                    i++;
                }
                continue;
            }
            if (!arg.startsWith("-") && name == null) {
                name = arg;
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, kind);
        }
        if (isBlank(name)) {
            return usageError(terminal, "<name> is required for " + kind + " inspect", kind);
        }
        try {
            JsonNode resp = sendRequest(common, "GET", endpointPrefix + "/" + urlEncode(name.trim()), null, null);
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else {
                JsonNode active = resp == null ? null : resp.get("active");
                JsonNode versions = resp == null ? null : resp.get("versions");
                terminal.println(kind.toUpperCase(Locale.ROOT) + " package: " + safeText(CliJson.getString(resp, "name")));
                if (active != null && active.isObject()) {
                    terminal.println("  activeVersion: " + CliJson.getIntValue(active, "version"));
                    if (!isBlank(CliJson.getString(active, "model"))) {
                        terminal.println("  model:         " + CliJson.getString(active, "model"));
                    }
                    if (!isBlank(CliJson.getString(active, "leaderAgentId"))) {
                        terminal.println("  leaderAgent:   " + CliJson.getString(active, "leaderAgentId"));
                    }
                }
                terminal.println("  versions:      " + (versions != null && versions.isArray() ? versions.size() : 0));
            }
            return 0;
        } catch (Exception ex) {
            return fail(terminal, kind + " inspect", ex, resolveToken(common.token));
        }
    }

    private Map<String, Object> readManifestJson(String sourceRaw, String defaultFileName) throws IOException {
        Path p = Paths.get(sourceRaw.trim());
        if (!p.isAbsolute()) {
            p = currentDirectory.resolve(p);
        }
        p = p.toAbsolutePath().normalize();
        if (Files.isDirectory(p)) {
            p = p.resolve(defaultFileName);
        }
        if (!Files.exists(p) || !Files.isRegularFile(p)) {
            throw new IOException("Package manifest file not found: " + p);
        }
        byte[] bytes = Files.readAllBytes(p);
        String raw = new String(bytes, StandardCharsets.UTF_8);
        Map<String, Object> parsed = CliJson.parseMap(raw);
        if (parsed == null) {
            throw new IllegalArgumentException("Empty or invalid JSON manifest: " + p);
        }
        return parsed;
    }

    JsonNode sendRequest(CommonOpts common,
                         String method,
                         String suffix,
                         Map<String, Object> body,
                         String idempotencyKey) throws IOException {
        String baseUrl = resolveCenterUrl(common.centerUrl);
        String basePath = normalizeBasePath(common.basePath);
        String apiBase = baseUrl.endsWith(basePath) ? baseUrl : baseUrl + basePath;
        String url = apiBase + suffix;
        String token = resolveToken(common.token);
        String tenant = resolveTenant(common.tenant);

        Request.Builder req = new Request.Builder()
                .url(url)
                .header("Accept", "application/json");
        if (!isBlank(token)) {
            req.header("Authorization", "Bearer " + token.trim());
        }
        if (!isBlank(tenant)) {
            req.header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, tenant.trim());
        }
        if (!isBlank(idempotencyKey)) {
            req.header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, idempotencyKey.trim());
        }
        if ("POST".equals(method)) {
            String json = CliJson.toJson(body == null ? Collections.<String, Object>emptyMap() : body);
            req.post(RequestBody.create(JSON_MEDIA, json));
        } else {
            req.get();
        }

        boolean ownsClient = injectedHttpClient == null;
        OkHttpClient client = ownsClient ? buildDefaultHttpClient() : injectedHttpClient;
        try (Response resp = client.newCall(req.build()).execute()) {
            ResponseBody respBody = resp.body();
            String raw = respBody == null ? "" : respBody.string();
            JsonNode parsed = CliJson.parseObjectOrNull(raw);
            if (!resp.isSuccessful()) {
                String code = CliJson.getString(parsed, "errorCode");
                String msg = CliJson.getString(parsed, "message");
                String detail = !isBlank(msg) ? msg : (!isBlank(raw) ? raw : "HTTP " + resp.code());
                throw new IOException("HTTP " + resp.code() + (isBlank(code) ? "" : " [" + code + "]") + ": " + detail);
            }
            return parsed == null ? CliJson.newObject() : parsed;
        } finally {
            if (ownsClient) {
                try {
                    client.dispatcher().executorService().shutdown();
                    client.connectionPool().evictAll();
                } catch (Exception ignored) {
                }
            }
        }
    }

    int parseCommonOption(CommonOpts common, List<String> args, int idx, TerminalIO terminal) {
        String arg = args.get(idx);
        if ("--json".equals(arg)) {
            common.json = true;
            return 1;
        }
        String v;
        if ((v = readOptionValue(args, idx, "--center")) != null || (v = readOptionValue(args, idx, "--hub-url")) != null) {
            common.centerUrl = v;
            return ("--center".equals(arg) || "--hub-url".equals(arg)) ? 2 : 1;
        }
        if ((v = readOptionValue(args, idx, "--base-path")) != null) {
            common.basePath = v;
            return "--base-path".equals(arg) ? 2 : 1;
        }
        if ((v = readOptionValue(args, idx, "--tenant")) != null) {
            common.tenant = v;
            return "--tenant".equals(arg) ? 2 : 1;
        }
        if ((v = readOptionValue(args, idx, "--token")) != null) {
            common.token = v;
            return "--token".equals(arg) ? 2 : 1;
        }
        if ((v = readOptionValue(args, idx, "--idempotency-key")) != null) {
            common.idempotencyKey = v;
            return "--idempotency-key".equals(arg) ? 2 : 1;
        }
        if ("--center".equals(arg) || "--hub-url".equals(arg) || "--base-path".equals(arg)
                || "--tenant".equals(arg) || "--token".equals(arg) || "--idempotency-key".equals(arg)) {
            terminal.errorln("Error: " + arg + " requires a value");
            return -1;
        }
        return 0;
    }

    private String resolveCenterUrl(String explicit) {
        String chosen = firstNonBlank(explicit, env.get("AI4J_HARNESS_CENTER_URL"),
                env.get("AI4J_HARNESS_HUB_URL"), defaultCenterUrl, DEFAULT_CENTER_URL);
        while (chosen.endsWith("/") && chosen.length() > 1) {
            chosen = chosen.substring(0, chosen.length() - 1);
        }
        return chosen;
    }

    private String resolveToken(String explicit) {
        return firstNonBlank(explicit, env.get("AI4J_HARNESS_TOKEN"), env.get("AI4J_HARNESS_CENTER_TOKEN"));
    }

    private String resolveTenant(String explicit) {
        return firstNonBlank(explicit, env.get("AI4J_HARNESS_TENANT_ID"));
    }

    private static OkHttpClient buildDefaultHttpClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    private static void renderValidationSummary(TerminalIO terminal, String kind, JsonNode resp) {
        boolean valid = CliJson.getBooleanValue(resp, "valid");
        terminal.println((valid ? "VALID " : "INVALID ") + kind + " package: " + safeText(CliJson.getString(resp, "name")));
        if (!isBlank(CliJson.getString(resp, "digest"))) {
            terminal.println("  digest: " + CliJson.getString(resp, "digest"));
        }
        JsonNode errors = resp == null ? null : resp.get("errors");
        if (errors != null && errors.isArray()) {
            for (JsonNode err : errors) {
                terminal.errorln("  error:  " + err.asText());
            }
        }
        JsonNode warnings = resp == null ? null : resp.get("warnings");
        if (warnings != null && warnings.isArray()) {
            for (JsonNode warn : warnings) {
                terminal.println("  warning: " + warn.asText());
            }
        }
    }

    static int fail(TerminalIO terminal, String op, Exception ex, String secret) {
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (!isBlank(secret)) {
            msg = msg.replace(secret, "***");
        }
        terminal.errorln("Harness " + op + " failed: " + msg);
        return 1;
    }

    private int usageError(TerminalIO terminal, String message, String kind) {
        terminal.errorln("Error: " + message);
        printPackageHelp(kind, terminal);
        return 2;
    }

    private static void printPackageHelp(String kind, TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness " + kind + " validate --source <file-or-dir> [--local] [--center <url>] [--tenant <id>] [--token <tok>] [--json]");
        terminal.println("  ai4j-cli harness " + kind + " install  --source <file-or-dir> [--center <url>] [--tenant <id>] [--token <tok>] [--idempotency-key <key>] [--json]");
        terminal.println("  ai4j-cli harness " + kind + " list     [--scope <scope>] [--center <url>] [--tenant <id>] [--token <tok>] [--json]");
        terminal.println("  ai4j-cli harness " + kind + " inspect  <name> [--center <url>] [--tenant <id>] [--token <tok>] [--json]");
    }

    static String readOptionValue(List<String> args, int idx, String flag) {
        String arg = args.get(idx);
        String prefix = flag + "=";
        if (arg.startsWith(prefix)) {
            return arg.substring(prefix.length());
        }
        if (flag.equals(arg) && idx + 1 < args.size()) {
            return args.get(idx + 1);
        }
        return null;
    }

    static void addCsvValues(List<String> out, String raw) {
        if (isBlank(raw)) {
            return;
        }
        for (String part : raw.split(",")) {
            String t = trimToNull(part);
            if (t != null && !out.contains(t)) {
                out.add(t);
            }
        }
    }

    static String joinCsv(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(values.get(i));
        }
        return sb.toString();
    }

    static void appendQuery(StringBuilder qs, String key, String value) {
        if (isBlank(value)) {
            return;
        }
        qs.append(qs.length() == 0 ? '?' : '&');
        qs.append(urlEncode(key)).append('=').append(urlEncode(value.trim()));
    }

    static String urlEncode(String raw) {
        try {
            return URLEncoder.encode(raw, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static void putIfNotBlank(Map<String, Object> map, String key, String value) {
        String t = trimToNull(value);
        if (t != null) {
            map.put(key, t);
        }
    }

    static String normalizeBasePath(String raw) {
        String p = isBlank(raw) ? DEFAULT_BASE_PATH : raw.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.endsWith("/") && p.length() > 1) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    static String ensureIdempotencyKey(String explicit, String prefix) {
        if (!isBlank(explicit)) {
            return explicit.trim();
        }
        return "cli_" + prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    static Integer parseInt(String raw) {
        try {
            return Integer.valueOf(Integer.parseInt(raw.trim()));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static Long parseLong(String raw) {
        try {
            return Long.valueOf(Long.parseLong(raw.trim()));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String t = trimToNull(v);
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    static String safeText(String v) {
        return v == null ? "" : v;
    }

    static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    static String trimToNull(String v) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private static PackageValidationResult validateAgentManifestLocally(Map<String, Object> manifestMap) {
        IdentityPackageService svc = new IdentityPackageService(new HarnessCommandGateway(createReadOnlyValidationStore(null)));
        PackageValidationResult result = svc.validateAgentPackage(
                HarnessJson.fromJson(CliJson.toJson(unwrapManifestMap(manifestMap)), AgentPackageManifest.class));
        enforceRawPayloadSecretHygiene(svc, manifestMap, result);
        return result;
    }

    private static PackageValidationResult validateSquadManifestLocally(Map<String, Object> manifestMap) {
        Map<String, Object> normalized = new LinkedHashMap<String, Object>(unwrapManifestMap(manifestMap));
        Object rawReviewPolicy = normalized.get("reviewPolicy");
        if (rawReviewPolicy instanceof Map) {
            normalized.put("reviewPolicy", HarnessJson.toJson(rawReviewPolicy));
        }
        if (normalized.containsKey("defaultLeaderTurnBudget")) {
            Object raw = normalized.get("defaultLeaderTurnBudget");
            Integer parsed = raw instanceof Number ? Integer.valueOf(((Number) raw).intValue())
                    : (raw == null ? null : parseInt(String.valueOf(raw)));
            normalized.put("defaultLeaderTurnBudget", parsed == null ? Integer.valueOf(0) : parsed);
        } else {
            normalized.put("defaultLeaderTurnBudget", Integer.valueOf(4));
        }
        SquadPackageManifest manifest = HarnessJson.fromJson(CliJson.toJson(normalized), SquadPackageManifest.class);
        List<String> referencedAgentIds = collectReferencedAgentIds(manifest);
        HarnessState state = HarnessState.builder().build();
        for (String agentId : referencedAgentIds) {
            state.getAgentBlueprints().put(agentId + "@v1", AgentBlueprintRecord.builder()
                    .blueprintId(agentId + "@v1").name(agentId).version(1L).active(true).build());
        }
        IdentityPackageService svc = new IdentityPackageService(new HarnessCommandGateway(createReadOnlyValidationStore(state)));
        PackageValidationResult result = svc.validateSquadPackage(manifest);
        enforceRawPayloadSecretHygiene(svc, manifestMap, result);
        if (!referencedAgentIds.isEmpty()) {
            List<String> warnings = result.getWarnings() == null
                    ? new ArrayList<String>() : new ArrayList<String>(result.getWarnings());
            warnings.add("offline --local validation skipped active Hub agent existence check for: "
                    + joinCsv(referencedAgentIds));
            result.setWarnings(warnings);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> unwrapManifestMap(Map<String, Object> body) {
        if (body == null) {
            return Collections.emptyMap();
        }
        Object nested = body.get("manifest");
        return nested instanceof Map ? (Map<String, Object>) nested : body;
    }

    private static List<String> collectReferencedAgentIds(SquadPackageManifest manifest) {
        Set<String> ids = new LinkedHashSet<String>();
        if (manifest != null) {
            String leaderId = trimToNull(manifest.getLeaderAgentId());
            if (leaderId != null) {
                ids.add(leaderId);
            }
            if (manifest.getMemberAgentIds() != null) {
                for (String m : manifest.getMemberAgentIds()) {
                    String trimmed = trimToNull(m);
                    if (trimmed != null) {
                        ids.add(trimmed);
                    }
                }
            }
        }
        return new ArrayList<String>(ids);
    }

    private static void enforceRawPayloadSecretHygiene(IdentityPackageService svc,
                                                       Map<String, Object> rawPayload,
                                                       PackageValidationResult result) {
        if (result == null || result.isZeroCredentialViolation() || rawPayload == null || rawPayload.isEmpty()) {
            return;
        }
        PackageValidationResult probe = svc.validateAgentPackage(AgentPackageManifest.builder()
                .schema(AgentPackageManifest.SCHEMA_V1).name("local-secret-probe").metadata(rawPayload).build());
        if (probe.isZeroCredentialViolation()) {
            result.setValid(false);
            result.setZeroCredentialViolation(true);
            List<String> errors = result.getErrors() == null
                    ? new ArrayList<String>() : new ArrayList<String>(result.getErrors());
            if (probe.getErrors() != null) {
                for (String err : probe.getErrors()) {
                    if (err != null && !errors.contains(err)) {
                        errors.add(err);
                    }
                }
            }
            result.setErrors(errors);
        }
    }

    private static HarnessStore createReadOnlyValidationStore(final HarnessState initialState) {
        final HarnessState state = initialState == null ? HarnessState.builder().build() : initialState;
        return new HarnessStore() {
            @Override
            public HarnessState load() {
                return state;
            }

            @Override
            public HarnessState update(HarnessStateMutation mutation) {
                throw new UnsupportedOperationException("Local validation store is read-only");
            }
        };
    }

    static final class CommonOpts {
        String centerUrl;
        String basePath;
        String tenant;
        String token;
        String idempotencyKey;
        boolean json;
    }
}
