package io.github.lnyocly.ai4j.cli.rpc;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Thread-local execution environment injection for Fleet Edge executions so each isolated
 * worktree receives its own deterministic {@code AI4J_EXEC_PORT_BASE} and related env vars
 * without mutating global JVM or host environment state.
 */
final class EdgeExecutionEnvironment {

    private static final ThreadLocal<Map<String, String>> CURRENT = new ThreadLocal<Map<String, String>>();

    private EdgeExecutionEnvironment() {
    }

    static Map<String, String> current() {
        Map<String, String> env = CURRENT.get();
        return env == null ? Collections.<String, String>emptyMap() : env;
    }

    static Map<String, String> begin(Map<String, String> env) {
        Map<String, String> previous = CURRENT.get();
        if (env == null || env.isEmpty()) {
            CURRENT.remove();
        } else {
            CURRENT.set(Collections.unmodifiableMap(new LinkedHashMap<String, String>(env)));
        }
        return previous;
    }

    static void end(Map<String, String> previous) {
        if (previous == null || previous.isEmpty()) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
