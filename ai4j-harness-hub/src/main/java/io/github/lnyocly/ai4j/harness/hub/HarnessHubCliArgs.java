package io.github.lnyocly.ai4j.harness.hub;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure CLI argument parser for {@link HarnessHubApplication}.
 *
 * <p>Supports:
 * <ul>
 *   <li>Server mode: {@code [--server.port=<port>] [--ai4j.harness.hub.data-dir=<dir>] [--no-ui]}</li>
 *   <li>Migration subcommand: {@code migrate --from-h2 <url-or-path> --to-pg <jdbc-url> [--pg-user <u1>] [--pg-password <p1>] [--h2-user <u2>] [--h2-password <p2>] [--dry-run] [--no-auto-init]}</li>
 *   <li>Property-driven migration mode: {@code --ai4j.harness.hub.migrate.enabled=true ...}</li>
 * </ul>
 * </p>
 */
public final class HarnessHubCliArgs {

    private final boolean migrateMode;
    private final List<String> springArgs;
    private final H2ToPostgresMigrationOptions migrationOptions;

    private HarnessHubCliArgs(boolean migrateMode,
                              List<String> springArgs,
                              H2ToPostgresMigrationOptions migrationOptions) {
        this.migrateMode = migrateMode;
        this.springArgs = Collections.unmodifiableList(springArgs);
        this.migrationOptions = migrationOptions;
    }

    public boolean isMigrateMode() {
        return migrateMode;
    }

    public String[] toSpringArgsArray() {
        return springArgs.toArray(new String[springArgs.size()]);
    }

    public List<String> getSpringArgs() {
        return springArgs;
    }

    public H2ToPostgresMigrationOptions getMigrationOptions() {
        return migrationOptions;
    }

    public static HarnessHubCliArgs parse(String[] rawArgs) {
        if (rawArgs == null || rawArgs.length == 0) {
            return new HarnessHubCliArgs(false, Collections.<String>emptyList(), null);
        }

        if ("migrate".equalsIgnoreCase(trimToEmpty(rawArgs[0])) || hasMigrateEnabledProperty(rawArgs)) {
            int startIndex = "migrate".equalsIgnoreCase(trimToEmpty(rawArgs[0])) ? 1 : 0;
            H2ToPostgresMigrationOptions opts = parseMigrationOptions(rawArgs, startIndex);
            return new HarnessHubCliArgs(true, Collections.<String>emptyList(), opts);
        }

        List<String> translated = new ArrayList<String>(rawArgs.length);
        for (int i = 0; i < rawArgs.length; i++) {
            String arg = rawArgs[i];
            if (arg == null) {
                continue;
            }
            if ("--no-ui".equals(arg)) {
                translated.add("--ai4j.harness.hub.ui.enabled=false");
            } else if ("--data-dir".equals(arg) && i + 1 < rawArgs.length) {
                translated.add("--ai4j.harness.hub.data-dir=" + rawArgs[++i]);
            } else if (arg.startsWith("--data-dir=")) {
                translated.add("--ai4j.harness.hub.data-dir=" + arg.substring("--data-dir=".length()));
            } else if ("--ui-dir".equals(arg) && i + 1 < rawArgs.length) {
                translated.add("--ai4j.harness.hub.ui.static-dir=" + rawArgs[++i]);
            } else if (arg.startsWith("--ui-dir=")) {
                translated.add("--ai4j.harness.hub.ui.static-dir=" + arg.substring("--ui-dir=".length()));
            } else if ("--port".equals(arg) && i + 1 < rawArgs.length) {
                translated.add("--server.port=" + rawArgs[++i]);
            } else if (arg.startsWith("--port=")) {
                translated.add("--server.port=" + arg.substring("--port=".length()));
            } else {
                translated.add(arg);
            }
        }
        return new HarnessHubCliArgs(false, translated, null);
    }

    private static boolean hasMigrateEnabledProperty(String[] args) {
        for (String arg : args) {
            if ("--ai4j.harness.hub.migrate.enabled=true".equalsIgnoreCase(trimToEmpty(arg))) {
                return true;
            }
        }
        return false;
    }

    private static H2ToPostgresMigrationOptions parseMigrationOptions(String[] args, int startIndex) {
        String fromH2 = null;
        String fromSqlite = null;
        String toPg = firstNonBlank(System.getenv("AI4J_HARNESS_DB_URL"), null);
        String h2User = "sa";
        String h2Password = "";
        String pgUser = firstNonBlank(System.getenv("AI4J_HARNESS_PG_USER"),
                firstNonBlank(System.getenv("AI4J_HARNESS_DB_USERNAME"), "postgres"));
        String pgPassword = firstNonBlank(System.getenv("AI4J_HARNESS_PG_PASSWORD"),
                firstNonBlank(System.getenv("AI4J_HARNESS_DB_PASSWORD"), ""));
        boolean dryRun = false;
        boolean autoInit = true;

        for (int i = startIndex; i < args.length; i++) {
            String arg = trimToEmpty(args[i]);
            if (arg.isEmpty() || "--ai4j.harness.hub.migrate.enabled=true".equalsIgnoreCase(arg)) {
                continue;
            }
            if ("--dry-run".equals(arg) || "--ai4j.harness.hub.migrate.dry-run=true".equalsIgnoreCase(arg)) {
                dryRun = true;
            } else if ("--no-auto-init".equals(arg)
                    || "--ai4j.harness.hub.migrate.auto-initialize-target-schema=false".equalsIgnoreCase(arg)) {
                autoInit = false;
            } else if (matchesKey(arg, "--from-h2", "--ai4j.harness.hub.migrate.from-h2")) {
                fromH2 = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            } else if (matchesKey(arg, "--from-sqlite", "--ai4j.harness.hub.migrate.from-sqlite")) {
                fromSqlite = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            } else if (matchesKey(arg, "--to-pg", "--ai4j.harness.hub.migrate.to-pg")) {
                toPg = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            } else if (matchesKey(arg, "--h2-user", "--ai4j.harness.hub.migrate.h2-user")) {
                h2User = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            } else if (matchesKey(arg, "--h2-password", "--ai4j.harness.hub.migrate.h2-password")) {
                h2Password = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            } else if (matchesKey(arg, "--pg-user", "--ai4j.harness.hub.migrate.pg-user")) {
                pgUser = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            } else if (matchesKey(arg, "--pg-password", "--ai4j.harness.hub.migrate.pg-password")) {
                pgPassword = readValue(args, i, arg);
                if (!arg.contains("=")) {
                    i++;
                }
            }
        }

        return H2ToPostgresMigrationOptions.builder()
                .fromH2(fromH2)
                .fromSqlite(fromSqlite)
                .toPostgres(toPg)
                .h2Username(h2User)
                .h2Password(h2Password)
                .postgresUsername(pgUser)
                .postgresPassword(pgPassword)
                .dryRun(dryRun)
                .autoInitializeTargetSchema(autoInit)
                .build();
    }

    private static boolean matchesKey(String arg, String shortKey, String propKey) {
        return arg.equals(shortKey) || arg.startsWith(shortKey + "=")
                || arg.equals(propKey) || arg.startsWith(propKey + "=");
    }

    private static String readValue(String[] args, int index, String arg) {
        int eq = arg.indexOf('=');
        if (eq >= 0) {
            return arg.substring(eq + 1);
        }
        if (index + 1 >= args.length) {
            throw new IllegalArgumentException("Missing value for option: " + arg);
        }
        return args[index + 1];
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.trim().isEmpty()) {
            return primary.trim();
        }
        return fallback;
    }
}
