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
            io.github.lnyocly.ai4j.coding.process.CodingProcessEnvironment.begin(null);
        } else {
            Map<String, String> copy = Collections.unmodifiableMap(new LinkedHashMap<String, String>(env));
            CURRENT.set(copy);
            // Also propagate to built-in ai4j-coding SDK child processes (shell / background bash)
            // so they inherit AI4J_EXEC_PORT_BASE and other worktree env vars like ACP does.
            io.github.lnyocly.ai4j.coding.process.CodingProcessEnvironment.begin(copy);
        }
        return previous;
    }

    static void end(Map<String, String> previous) {
        io.github.lnyocly.ai4j.coding.process.CodingProcessEnvironment.end(previous);
        if (previous == null || previous.isEmpty()) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
