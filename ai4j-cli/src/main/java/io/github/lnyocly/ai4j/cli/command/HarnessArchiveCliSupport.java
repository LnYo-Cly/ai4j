package io.github.lnyocly.ai4j.cli.command;

import io.github.lnyocly.ai4j.harness.ArchiveRestoreResult;
import io.github.lnyocly.ai4j.harness.ColdArchiveOptions;
import io.github.lnyocly.ai4j.harness.ColdArchiveResult;
import io.github.lnyocly.ai4j.harness.DistillationOptions;
import io.github.lnyocly.ai4j.harness.DistillationResult;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * CLI execution support for {@code ai4j-cli harness distill},
 * {@code ai4j-cli harness archive}, and {@code ai4j-cli harness restore}.
 */
final class HarnessArchiveCliSupport {

    private static final long MILLIS_PER_DAY = 86_400_000L;

    private final Map<String, String> env;
    private final Path currentDirectory;

    HarnessArchiveCliSupport(Map<String, String> env, Path currentDirectory) {
        this.env = env == null ? Collections.<String, String>emptyMap() : env;
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
    }

    int runDistill(List<String> args, TerminalIO terminal) {
        CommonArgs common = new CommonArgs();
        String pipeline = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION;
        String scope = null;
        int maxItems = 100;
        boolean dryRun = false;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printDistillHelp(terminal);
                return 0;
            }
            if ("--dry-run".equals(arg)) {
                dryRun = true;
                continue;
            }
            int consumed = parseCommonOption(common, args, i, terminal, "distill");
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            if (arg.startsWith("--pipeline=")) {
                pipeline = arg.substring("--pipeline=".length());
                continue;
            }
            if ("--pipeline".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--pipeline requires a value", "distill");
                }
                pipeline = args.get(++i);
                continue;
            }
            if (arg.startsWith("--scope=")) {
                scope = arg.substring("--scope=".length());
                continue;
            }
            if ("--scope".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--scope requires a value", "distill");
                }
                scope = args.get(++i);
                continue;
            }
            if (arg.startsWith("--max-items=")) {
                Integer parsed = parsePositiveInt(arg.substring("--max-items=".length()));
                if (parsed == null) {
                    return usageError(terminal, "--max-items must be a positive integer", "distill");
                }
                maxItems = parsed.intValue();
                continue;
            }
            if ("--max-items".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--max-items requires a positive integer", "distill");
                }
                Integer parsed = parsePositiveInt(args.get(++i));
                if (parsed == null) {
                    return usageError(terminal, "--max-items must be a positive integer", "distill");
                }
                maxItems = parsed.intValue();
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, "distill");
        }

        String jdbcUrl = resolveJdbcUrl(common.jdbcUrl);
        if (isBlank(jdbcUrl)) {
            return usageError(terminal, "--jdbc is required (or set AI4J_HARNESS_DB_URL)", "distill");
        }
        String password = resolvePassword(common.password, common.passwordEnv);
        DataSource dataSource = new DriverManagerDataSource(jdbcUrl, resolveUser(common.user), password);
        String tenantId = TenantContext.normalizeTenantId(isBlank(common.tenant)
                ? TenantContext.DEFAULT_TENANT_ID : common.tenant);
        String harnessId = isBlank(common.harnessId) ? "default" : common.harnessId.trim();

        try (JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(false)
                .build()) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            final HarnessDistillationService service = new HarnessDistillationService(store, wmStore);
            final DistillationOptions options = DistillationOptions.builder()
                    .pipelineName(pipeline)
                    .scopeKey(trimToNull(scope))
                    .maxItems(maxItems)
                    .dryRun(dryRun)
                    .actor(HarnessActor.human("cli-operator"))
                    .build();
            DistillationResult result = TenantContext.callWithTenant(tenantId,
                    new TenantContext.TenantAction<DistillationResult>() {
                        @Override
                        public DistillationResult run() {
                            return service.distill(options);
                        }
                    });
            if (common.json) {
                terminal.println(HarnessJson.toJson(result));
            } else {
                terminal.println(result.isDryRun()
                        ? "Harness Distillation Dry-Run (0 writes performed)"
                        : "Harness Distillation Complete");
                terminal.println("  tenant:      " + result.getTenantId());
                terminal.println("  harnessId:   " + result.getHarnessId());
                terminal.println("  pipeline:    " + result.getPipelineName());
                terminal.println("  watermark:   " + result.getPreviousWatermarkSeq()
                        + " -> " + result.getNewWatermarkSeq());
                terminal.println("  distilled:   works=" + result.getDistilledWorks()
                        + ", tasks=" + result.getDistilledTasks()
                        + ", skipped=" + result.getSkippedAlreadyDistilled());
                terminal.println("  facts:       " + result.getCreatedFactIds().size());
            }
            return 0;
        } catch (RuntimeException error) {
            terminal.errorln("Harness distillation failed: " + sanitizeErrorMessage(error.getMessage(), password));
            return 1;
        }
    }

    int runArchive(List<String> args, TerminalIO terminal) {
        CommonArgs common = new CommonArgs();
        Long olderThanMs = null;
        String scope = null;
        String manifest = null;
        List<String> entityIds = new ArrayList<String>();
        boolean purge = false;
        boolean dryRun = false;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printArchiveHelp(terminal);
                return 0;
            }
            if ("--purge".equals(arg)) {
                purge = true;
                continue;
            }
            if ("--dry-run".equals(arg)) {
                dryRun = true;
                continue;
            }
            int consumed = parseCommonOption(common, args, i, terminal, "archive");
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            if (arg.startsWith("--older-than-days=")) {
                Long days = parseNonNegativeLong(arg.substring("--older-than-days=".length()));
                if (days == null) {
                    return usageError(terminal, "--older-than-days must be a non-negative integer", "archive");
                }
                olderThanMs = Long.valueOf(days.longValue() * MILLIS_PER_DAY);
                continue;
            }
            if ("--older-than-days".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--older-than-days requires a non-negative integer", "archive");
                }
                Long days = parseNonNegativeLong(args.get(++i));
                if (days == null) {
                    return usageError(terminal, "--older-than-days must be a non-negative integer", "archive");
                }
                olderThanMs = Long.valueOf(days.longValue() * MILLIS_PER_DAY);
                continue;
            }
            if (arg.startsWith("--older-than-ms=")) {
                Long ms = parseNonNegativeLong(arg.substring("--older-than-ms=".length()));
                if (ms == null) {
                    return usageError(terminal, "--older-than-ms must be a non-negative integer", "archive");
                }
                olderThanMs = ms;
                continue;
            }
            if ("--older-than-ms".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--older-than-ms requires a non-negative integer", "archive");
                }
                Long ms = parseNonNegativeLong(args.get(++i));
                if (ms == null) {
                    return usageError(terminal, "--older-than-ms must be a non-negative integer", "archive");
                }
                olderThanMs = ms;
                continue;
            }
            if (arg.startsWith("--entity-id=")) {
                addSplitIds(entityIds, arg.substring("--entity-id=".length()));
                continue;
            }
            if ("--entity-id".equals(arg) || "--entity-ids".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, arg + " requires an entity id", "archive");
                }
                addSplitIds(entityIds, args.get(++i));
                continue;
            }
            if (arg.startsWith("--entity-ids=")) {
                addSplitIds(entityIds, arg.substring("--entity-ids=".length()));
                continue;
            }
            if (arg.startsWith("--manifest=")) {
                manifest = arg.substring("--manifest=".length());
                continue;
            }
            if ("--manifest".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--manifest requires a SHA-256 digest", "archive");
                }
                manifest = args.get(++i);
                continue;
            }
            if (arg.startsWith("--scope=")) {
                scope = arg.substring("--scope=".length());
                continue;
            }
            if ("--scope".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--scope requires a value", "archive");
                }
                scope = args.get(++i);
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, "archive");
        }

        String jdbcUrl = resolveJdbcUrl(common.jdbcUrl);
        if (isBlank(jdbcUrl)) {
            return usageError(terminal, "--jdbc is required (or set AI4J_HARNESS_DB_URL)", "archive");
        }
        String password = resolvePassword(common.password, common.passwordEnv);
        DataSource dataSource = new DriverManagerDataSource(jdbcUrl, resolveUser(common.user), password);
        String tenantId = TenantContext.normalizeTenantId(isBlank(common.tenant)
                ? TenantContext.DEFAULT_TENANT_ID : common.tenant);
        String harnessId = isBlank(common.harnessId) ? "default" : common.harnessId.trim();
        Path blobRoot = resolveBlobDir(common.blobDir);

        try (JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(false)
                .build();
             HarnessBlobStore blobStore = new LocalHarnessBlobStore(blobRoot)) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            final HarnessColdArchiveService service = new HarnessColdArchiveService(store, wmStore, blobStore, null);
            final ColdArchiveOptions options = ColdArchiveOptions.builder()
                    .olderThanMs(olderThanMs)
                    .entityIds(entityIds)
                    .scopeKey(trimToNull(scope))
                    .manifestSha256(trimToNull(manifest))
                    .purge(purge)
                    .dryRun(dryRun)
                    .actor(HarnessActor.human("cli-operator"))
                    .build();
            ColdArchiveResult result = TenantContext.callWithTenant(tenantId,
                    new TenantContext.TenantAction<ColdArchiveResult>() {
                        @Override
                        public ColdArchiveResult run() {
                            return service.archive(options);
                        }
                    });
            if (common.json) {
                terminal.println(HarnessJson.toJson(result));
            } else {
                terminal.println(result.isDryRun()
                        ? "Harness Cold Archive Dry-Run (0 writes performed)"
                        : (result.isPurged()
                        ? "Harness Cold Archive + Physical Purge Complete"
                        : "Harness Cold Archive Soft-Mark Complete (Phase 1)"));
                terminal.println("  tenant:      " + result.getTenantId());
                terminal.println("  harnessId:   " + result.getHarnessId());
                if (result.getManifestSha256() != null) {
                    terminal.println("  manifest:    " + result.getManifestSha256());
                }
                if (result.getBundleSha256() != null) {
                    terminal.println("  bundle:      " + result.getBundleSha256()
                            + " (" + result.getBundleSizeBytes() + " bytes)");
                }
                terminal.println("  archived:    entities=" + result.getArchivedEntities()
                        + ", events=" + result.getArchivedEvents()
                        + ", relations=" + result.getArchivedRelations());
                if (result.isPurged()) {
                    terminal.println("  purged:      entities=" + result.getPurgedEntities()
                            + ", events=" + result.getPurgedEvents()
                            + ", relations=" + result.getPurgedRelations());
                }
            }
            return 0;
        } catch (RuntimeException error) {
            terminal.errorln("Harness cold archive failed: " + sanitizeErrorMessage(error.getMessage(), password));
            return 1;
        }
    }

    int runRestore(List<String> args, TerminalIO terminal) {
        CommonArgs common = new CommonArgs();
        String manifest = null;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printRestoreHelp(terminal);
                return 0;
            }
            int consumed = parseCommonOption(common, args, i, terminal, "restore");
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            if (arg.startsWith("--manifest=")) {
                manifest = arg.substring("--manifest=".length());
                continue;
            }
            if ("--manifest".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--manifest requires a SHA-256 digest", "restore");
                }
                manifest = args.get(++i);
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg, "restore");
        }

        if (isBlank(manifest)) {
            return usageError(terminal, "--manifest <sha256> is required", "restore");
        }
        String jdbcUrl = resolveJdbcUrl(common.jdbcUrl);
        if (isBlank(jdbcUrl)) {
            return usageError(terminal, "--jdbc is required (or set AI4J_HARNESS_DB_URL)", "restore");
        }
        String password = resolvePassword(common.password, common.passwordEnv);
        DataSource dataSource = new DriverManagerDataSource(jdbcUrl, resolveUser(common.user), password);
        String tenantId = TenantContext.normalizeTenantId(isBlank(common.tenant)
                ? TenantContext.DEFAULT_TENANT_ID : common.tenant);
        String harnessId = isBlank(common.harnessId) ? "default" : common.harnessId.trim();
        Path blobRoot = resolveBlobDir(common.blobDir);
        final String manifestSha = manifest.trim();

        try (JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(false)
                .build();
             HarnessBlobStore blobStore = new LocalHarnessBlobStore(blobRoot)) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            final HarnessColdArchiveService service = new HarnessColdArchiveService(store, wmStore, blobStore, null);
            ArchiveRestoreResult result = TenantContext.callWithTenant(tenantId,
                    new TenantContext.TenantAction<ArchiveRestoreResult>() {
                        @Override
                        public ArchiveRestoreResult run() {
                            return service.restore(manifestSha, HarnessActor.human("cli-operator"));
                        }
                    });
            if (common.json) {
                terminal.println(HarnessJson.toJson(result));
            } else {
                terminal.println("Harness Archive Restore Complete");
                terminal.println("  tenant:      " + result.getTenantId());
                terminal.println("  harnessId:   " + result.getHarnessId());
                terminal.println("  manifest:    " + result.getManifestSha256());
                terminal.println("  restored:    entities=" + result.getRestoredEntities()
                        + ", events=" + result.getRestoredEvents()
                        + ", relations=" + result.getRestoredRelations()
                        + ", unarchived=" + result.getUnarchivedIndexRows());
            }
            return 0;
        } catch (RuntimeException error) {
            terminal.errorln("Harness archive restore failed: " + sanitizeErrorMessage(error.getMessage(), password));
            return 1;
        }
    }

    private int parseCommonOption(CommonArgs common,
                                  List<String> args,
                                  int idx,
                                  TerminalIO terminal,
                                  String sub) {
        String arg = args.get(idx);
        if ("--json".equals(arg)) {
            common.json = true;
            return 1;
        }
        if (arg.startsWith("--jdbc=")) {
            common.jdbcUrl = arg.substring("--jdbc=".length());
            return 1;
        }
        if (arg.startsWith("--to-jdbc=")) {
            common.jdbcUrl = arg.substring("--to-jdbc=".length());
            return 1;
        }
        if ("--jdbc".equals(arg) || "--to-jdbc".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, arg + " requires a JDBC URL", sub);
                return -1;
            }
            common.jdbcUrl = args.get(idx + 1);
            return 2;
        }
        if (arg.startsWith("--tenant=")) {
            common.tenant = arg.substring("--tenant=".length());
            return 1;
        }
        if ("--tenant".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, "--tenant requires a tenant id", sub);
                return -1;
            }
            common.tenant = args.get(idx + 1);
            return 2;
        }
        if (arg.startsWith("--harness-id=")) {
            common.harnessId = arg.substring("--harness-id=".length());
            return 1;
        }
        if ("--harness-id".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, "--harness-id requires a harness id", sub);
                return -1;
            }
            common.harnessId = args.get(idx + 1);
            return 2;
        }
        if (arg.startsWith("--user=")) {
            common.user = arg.substring("--user=".length());
            return 1;
        }
        if ("--user".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, "--user requires a database username", sub);
                return -1;
            }
            common.user = args.get(idx + 1);
            return 2;
        }
        if (arg.startsWith("--password=")) {
            common.password = arg.substring("--password=".length());
            return 1;
        }
        if ("--password".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, "--password requires a value", sub);
                return -1;
            }
            common.password = args.get(idx + 1);
            return 2;
        }
        if (arg.startsWith("--password-env=")) {
            common.passwordEnv = arg.substring("--password-env=".length());
            return 1;
        }
        if ("--password-env".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, "--password-env requires an env var name", sub);
                return -1;
            }
            common.passwordEnv = args.get(idx + 1);
            return 2;
        }
        if (arg.startsWith("--blob-dir=")) {
            common.blobDir = arg.substring("--blob-dir=".length());
            return 1;
        }
        if ("--blob-dir".equals(arg)) {
            if (idx + 1 >= args.size()) {
                usageError(terminal, "--blob-dir requires a directory path", sub);
                return -1;
            }
            common.blobDir = args.get(idx + 1);
            return 2;
        }
        return 0;
    }

    private String resolveJdbcUrl(String explicit) {
        if (!isBlank(explicit)) {
            return explicit.trim();
        }
        String fromEnv = env.get("AI4J_HARNESS_DB_URL");
        return isBlank(fromEnv) ? trimToNull(env.get("AI4J_HARNESS_JDBC_URL")) : fromEnv.trim();
    }

    private String resolveUser(String explicit) {
        if (!isBlank(explicit)) {
            return explicit.trim();
        }
        String fromEnv = env.get("AI4J_HARNESS_DB_USER");
        return isBlank(fromEnv) ? trimToNull(env.get("PGUSER")) : fromEnv.trim();
    }

    private String resolvePassword(String explicit, String passwordEnvVar) {
        if (explicit != null) {
            return explicit;
        }
        if (!isBlank(passwordEnvVar)) {
            return env.get(passwordEnvVar.trim());
        }
        String fromHarness = env.get("AI4J_HARNESS_DB_PASSWORD");
        return fromHarness != null ? fromHarness : env.get("PGPASSWORD");
    }

    private Path resolveBlobDir(String raw) {
        String value = isBlank(raw) ? ".ai4j/harness-blobs" : raw.trim();
        Path p = Paths.get(value);
        if (!p.isAbsolute()) {
            p = currentDirectory.resolve(p);
        }
        return p.toAbsolutePath().normalize();
    }

    private int usageError(TerminalIO terminal, String message, String sub) {
        terminal.errorln("Error: " + message);
        if ("distill".equals(sub)) {
            printDistillHelp(terminal);
        } else if ("archive".equals(sub)) {
            printArchiveHelp(terminal);
        } else {
            printRestoreHelp(terminal);
        }
        return 2;
    }

    private static void printDistillHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness distill --jdbc <jdbc-url> [--tenant <id>] [--harness-id <id>] [options]");
        terminal.println("Options:");
        terminal.println("  --pipeline <name>   Watermark pipeline name (default: distillation)");
        terminal.println("  --scope <scopeKey>  Optional scope filter");
        terminal.println("  --max-items <n>     Max terminal items per run (default: 100)");
        terminal.println("  --dry-run           Preview distilled facts without writing");
        terminal.println("  --json              Output structured JSON result");
    }

    private static void printArchiveHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness archive --jdbc <jdbc-url> [--older-than-days N] [--purge] [options]");
        terminal.println("Options:");
        terminal.println("  --older-than-days <N>  Archive terminal items older than N days");
        terminal.println("  --older-than-ms <ms>   Archive terminal items older than N ms");
        terminal.println("  --entity-id <id>       Archive specific terminal entity id (repeatable)");
        terminal.println("  --manifest <sha256>    Target manifest SHA-256 for --purge");
        terminal.println("  --blob-dir <dir>       Local HarnessBlobStore directory");
        terminal.println("  --purge                Verify SHA-256 in BlobStore and physically purge rows");
        terminal.println("  --dry-run              Preview archive candidates without writing");
        terminal.println("  --json                 Output structured JSON result");
    }

    private static void printRestoreHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness restore --jdbc <jdbc-url> --manifest <sha256> [options]");
        terminal.println("Options:");
        terminal.println("  --manifest <sha256>  Manifest SHA-256 stored in HarnessBlobStore (required)");
        terminal.println("  --blob-dir <dir>     Local HarnessBlobStore directory");
        terminal.println("  --json               Output structured JSON result");
    }

    private static void addSplitIds(List<String> out, String raw) {
        if (isBlank(raw)) {
            return;
        }
        for (String part : raw.split(",")) {
            String trimmed = trimToNull(part);
            if (trimmed != null) {
                out.add(trimmed);
            }
        }
    }

    private static Integer parsePositiveInt(String raw) {
        try {
            int v = Integer.parseInt(raw.trim());
            return v > 0 ? Integer.valueOf(v) : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Long parseNonNegativeLong(String raw) {
        try {
            long v = Long.parseLong(raw.trim());
            return v >= 0L ? Long.valueOf(v) : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String sanitizeErrorMessage(String message, String secret) {
        if (message == null) {
            return "unknown error";
        }
        return (secret != null && !secret.isEmpty()) ? message.replace(secret, "***") : message;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final class CommonArgs {
        String jdbcUrl;
        String tenant;
        String harnessId;
        String user;
        String password;
        String passwordEnv;
        String blobDir;
        boolean json;
    }
}
