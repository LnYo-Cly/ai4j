package io.github.lnyocly.ai4j.cli.command;

import io.github.lnyocly.ai4j.harness.FileToJdbcHarnessMigrator;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * CLI surface for Harness ledger operations, starting with lossless standalone
 * {@code .ai4j/harness/} migration to a central incremental JDBC ledger:
 *
 * <pre>
 *   ai4j-cli harness migrate --from &lt;dir&gt; --to-jdbc &lt;jdbc-url&gt;
 *       [--tenant &lt;tenant-id&gt;] [--harness-id &lt;harness-id&gt;]
 *       [--user &lt;user&gt;] [--password &lt;password&gt; | --password-env &lt;ENV_VAR&gt;]
 *       [--dry-run] [--no-verify] [--json]
 * </pre>
 */
public final class HarnessCommand {

    private final Map<String, String> env;
    private final Path currentDirectory;

    public HarnessCommand(Map<String, String> env, Path currentDirectory) {
        this.env = env == null ? Collections.<String, String>emptyMap() : env;
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
    }

    public int run(List<String> args, TerminalIO terminal) {
        if (args == null || args.isEmpty()) {
            printHelp(terminal);
            return 2;
        }
        String sub = args.get(0);
        if ("help".equalsIgnoreCase(sub) || "-h".equals(sub) || "--help".equals(sub)) {
            printHelp(terminal);
            return 0;
        }
        if ("migrate".equalsIgnoreCase(sub)) {
            return runMigrate(args.subList(1, args.size()), terminal);
        }
        if ("distill".equalsIgnoreCase(sub)) {
            return new HarnessArchiveCliSupport(env, currentDirectory)
                    .runDistill(args.subList(1, args.size()), terminal);
        }
        if ("archive".equalsIgnoreCase(sub)) {
            return new HarnessArchiveCliSupport(env, currentDirectory)
                    .runArchive(args.subList(1, args.size()), terminal);
        }
        if ("restore".equalsIgnoreCase(sub)) {
            return new HarnessArchiveCliSupport(env, currentDirectory)
                    .runRestore(args.subList(1, args.size()), terminal);
        }
        if ("agent".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory)
                    .runAgent(args.subList(1, args.size()), terminal);
        }
        if ("squad".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory)
                    .runSquad(args.subList(1, args.size()), terminal);
        }
        if ("dispatch".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory)
                    .runDispatch(args.subList(1, args.size()), terminal);
        }
        if ("dispatch-review".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory)
                    .runDispatchReview(args.subList(1, args.size()), terminal);
        }
        if ("recover-dispatch".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory)
                    .runRecoverDispatch(args.subList(1, args.size()), terminal);
        }
        terminal.errorln("Unknown harness subcommand: " + sub);
        printHelp(terminal);
        return 2;
    }

    private int runMigrate(List<String> args, TerminalIO terminal) {
        String from = null;
        String toJdbc = null;
        String tenant = TenantContext.DEFAULT_TENANT_ID;
        String harnessId = null;
        String user = null;
        String password = null;
        String passwordEnv = null;
        boolean dryRun = false;
        boolean verify = true;
        boolean json = false;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printMigrateHelp(terminal);
                return 0;
            }
            if ("--dry-run".equals(arg)) {
                dryRun = true;
                continue;
            }
            if ("--no-verify".equals(arg)) {
                verify = false;
                continue;
            }
            if ("--json".equals(arg)) {
                json = true;
                continue;
            }
            if (arg.startsWith("--from=")) {
                from = arg.substring("--from=".length());
                continue;
            }
            if ("--from".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--from requires a directory path");
                }
                from = args.get(++i);
                continue;
            }
            if (arg.startsWith("--to-jdbc=")) {
                toJdbc = arg.substring("--to-jdbc=".length());
                continue;
            }
            if ("--to-jdbc".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--to-jdbc requires a JDBC URL");
                }
                toJdbc = args.get(++i);
                continue;
            }
            if (arg.startsWith("--tenant=")) {
                tenant = arg.substring("--tenant=".length());
                continue;
            }
            if ("--tenant".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--tenant requires a tenant id");
                }
                tenant = args.get(++i);
                continue;
            }
            if (arg.startsWith("--harness-id=")) {
                harnessId = arg.substring("--harness-id=".length());
                continue;
            }
            if ("--harness-id".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--harness-id requires a harness id");
                }
                harnessId = args.get(++i);
                continue;
            }
            if (arg.startsWith("--user=")) {
                user = arg.substring("--user=".length());
                continue;
            }
            if ("--user".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--user requires a database username");
                }
                user = args.get(++i);
                continue;
            }
            if (arg.startsWith("--password=")) {
                password = arg.substring("--password=".length());
                continue;
            }
            if ("--password".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--password requires a value");
                }
                password = args.get(++i);
                continue;
            }
            if (arg.startsWith("--password-env=")) {
                passwordEnv = arg.substring("--password-env=".length());
                continue;
            }
            if ("--password-env".equals(arg)) {
                if (i + 1 >= args.size()) {
                    return usageError(terminal, "--password-env requires an environment variable name");
                }
                passwordEnv = args.get(++i);
                continue;
            }
            return usageError(terminal, "Unknown option: " + arg);
        }

        if (isBlank(from)) {
            return usageError(terminal, "--from is required");
        }
        if (!dryRun && isBlank(toJdbc)) {
            return usageError(terminal, "--to-jdbc is required unless --dry-run is specified");
        }

        Path sourcePath = resolvePath(from.trim());
        String resolvedPassword = resolvePassword(password, passwordEnv);
        DataSource dataSource = isBlank(toJdbc) ? null
                : new DriverManagerDataSource(toJdbc.trim(), trimToNull(user), resolvedPassword);

        try {
            FileToJdbcHarnessMigrator.MigrationReport report = FileToJdbcHarnessMigrator.migrate(
                    sourcePath, dataSource, null, tenant, trimToNull(harnessId), dryRun, verify);
            if (json) {
                terminal.println(HarnessJson.toJson(report));
            } else {
                printReport(terminal, report, sanitizeJdbcUrl(toJdbc));
            }
            return report.isVerified() ? 0 : 1;
        } catch (RuntimeException error) {
            terminal.errorln("Harness migration failed: " + sanitizeErrorMessage(error.getMessage(), resolvedPassword));
            return 1;
        }
    }

    private Path resolvePath(String raw) {
        Path path = Paths.get(raw);
        if (!path.isAbsolute()) {
            path = currentDirectory.resolve(path);
        }
        return path.toAbsolutePath().normalize();
    }

    private String resolvePassword(String explicitPassword, String passwordEnvVar) {
        if (explicitPassword != null) {
            return explicitPassword;
        }
        if (!isBlank(passwordEnvVar)) {
            return env.get(passwordEnvVar.trim());
        }
        String fromHarnessEnv = env.get("AI4J_HARNESS_DB_PASSWORD");
        if (fromHarnessEnv != null) {
            return fromHarnessEnv;
        }
        return env.get("PGPASSWORD");
    }

    private void printReport(TerminalIO terminal,
                             FileToJdbcHarnessMigrator.MigrationReport report,
                             String safeTargetUrl) {
        terminal.println(report.isDryRun()
                ? "Harness Migration Dry-Run (0 writes performed)"
                : "Harness Migration Complete");
        terminal.println("  source:      " + report.getSourceDirectory());
        if (safeTargetUrl != null) {
            terminal.println("  target:      " + safeTargetUrl + " (" + report.getDialect() + ")");
        }
        terminal.println("  tenant:      " + report.getTenantId());
        terminal.println("  harnessId:   " + report.getHarnessId()
                + (report.getSourceHarnessId() != null
                && !report.getSourceHarnessId().equals(report.getHarnessId())
                ? " (from " + report.getSourceHarnessId() + ")" : ""));
        terminal.println("  version:     " + report.getSourceVersion()
                + " (writerEpoch=" + report.getSourceWriterEpoch() + ")");
        terminal.println("  summary:     tasks=" + report.getSourceTasks()
                + ", works=" + report.getSourceWorks()
                + ", executions=" + report.getSourceExecutions()
                + ", decisions=" + report.getSourceDecisions()
                + ", facts=" + report.getSourceFacts()
                + ", relations=" + report.getSourceRelations()
                + ", leases=" + report.getSourceLeases()
                + ", nodes=" + report.getSourceNodes()
                + ", events=" + report.getSourceEvents());
        if (!report.isDryRun()) {
            terminal.println("  inserted:    entities=" + report.getInsertedEntities()
                    + " (skipped=" + report.getSkippedEntities() + ")"
                    + ", relations=" + report.getInsertedRelations()
                    + ", leases=" + report.getInsertedLeases()
                    + ", readySlots=" + report.getEnqueuedReadySlots()
                    + ", nodes=" + report.getInsertedNodes()
                    + ", events=" + report.getInsertedEvents()
                    + " (skipped=" + report.getSkippedEvents() + ")");
            terminal.println("  verified:    " + report.isVerified()
                    + (report.isAlreadyMigrated() ? " (idempotent no-op: already migrated)" : ""));
            if (report.getVerificationErrors() != null && !report.getVerificationErrors().isEmpty()) {
                for (String err : report.getVerificationErrors()) {
                    terminal.errorln("  mismatch:    " + err);
                }
            }
        }
    }

    private int usageError(TerminalIO terminal, String message) {
        terminal.errorln("Error: " + message);
        printMigrateHelp(terminal);
        return 2;
    }

    private void printHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness migrate --from <dir> --to-jdbc <jdbc-url> [options]");
        terminal.println("  ai4j-cli harness distill --jdbc <jdbc-url> [options]");
        terminal.println("  ai4j-cli harness archive --jdbc <jdbc-url> [--older-than-days N] [--purge] [options]");
        terminal.println("  ai4j-cli harness restore --jdbc <jdbc-url> --manifest <sha256> [options]");
        terminal.println("  ai4j-cli harness agent <validate|install|list|inspect> [options]");
        terminal.println("  ai4j-cli harness squad <validate|install|list|inspect> [options]");
        terminal.println("  ai4j-cli harness dispatch --task <taskId> [options]");
        terminal.println("  ai4j-cli harness dispatch-review <taskId> [options]");
        terminal.println("  ai4j-cli harness recover-dispatch [<executionId>] [options]");
        terminal.println("");
        terminal.println("Subcommands:");
        terminal.println("  migrate          Migrate a standalone .ai4j/harness/ ledger into a central JDBC store");
        terminal.println("  distill          Incrementally distill terminal Works/Tasks into verified Facts");
        terminal.println("  archive          Export cold terminal records to BlobStore (soft-mark or --purge)");
        terminal.println("  restore          Restore cold-archived records idempotently by manifest SHA-256");
        terminal.println("  agent            Validate, install, list, or inspect declarative Agent identity packages");
        terminal.println("  squad            Validate, install, list, or inspect declarative Squad identity packages");
        terminal.println("  dispatch         Dispatch an execution by capability tags / identity package");
        terminal.println("  dispatch-review  Dispatch an independent REVIEW execution for an IN_REVIEW task");
        terminal.println("  recover-dispatch Atomically recover one execution or stale tenant dispatches");
    }

    private void printMigrateHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness migrate --from <dir> --to-jdbc <jdbc-url> [options]");
        terminal.println("");
        terminal.println("Options:");
        terminal.println("  --from <dir>             Source .ai4j/harness/ directory or workspace root (read-only)");
        terminal.println("  --to-jdbc <url>          Target JDBC URL (PostgreSQL or H2)");
        terminal.println("  --tenant <id>            Target tenant id (default: default)");
        terminal.println("  --harness-id <id>        Target harness id (defaults to detected source harnessId)");
        terminal.println("  --user <username>        Target database username");
        terminal.println("  --password <password>    Target database password (or use --password-env / PGPASSWORD)");
        terminal.println("  --password-env <var>     Read database password from named environment variable");
        terminal.println("  --dry-run                Inspect source and validate target without writing");
        terminal.println("  --no-verify              Skip post-migration round-trip verification");
        terminal.println("  --json                   Output structured JSON migration report");
    }

    static String sanitizeJdbcUrl(String url) {
        if (isBlank(url)) {
            return null;
        }
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf("password=");
        if (idx < 0) {
            return trimmed;
        }
        int end = trimmed.length();
        for (int i = idx + "password=".length(); i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '&' || c == ';') {
                end = i;
                break;
            }
        }
        return trimmed.substring(0, idx + "password=".length()) + "***" + trimmed.substring(end);
    }

    private static String sanitizeErrorMessage(String message, String secret) {
        if (message == null) {
            return "unknown error";
        }
        String sanitized = message;
        if (secret != null && !secret.isEmpty()) {
            sanitized = sanitized.replace(secret, "***");
        }
        return sanitized;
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
}
