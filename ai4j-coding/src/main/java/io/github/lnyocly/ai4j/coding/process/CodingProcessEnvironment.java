package io.github.lnyocly.ai4j.coding.process;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Inheritable thread-local process environment injection for coding-agent child processes
 * (shell commands and background session processes). Lets a host runtime (for example a Fleet Edge
 * isolated worktree execution) hand per-task environment variables such as
 * {@code AI4J_EXEC_PORT_BASE} to built-in SDK tool processes without mutating global JVM state.
 */
public final class CodingProcessEnvironment {

    private static final InheritableThreadLocal<Map<String, String>> CURRENT =
            new InheritableThreadLocal<Map<String, String>>();

    private CodingProcessEnvironment() {
    }

    /** Returns the currently bound extra environment (never null). */
    public static Map<String, String> current() {
        Map<String, String> env = CURRENT.get();
        return env == null ? Collections.<String, String>emptyMap() : env;
    }

    /**
     * Binds a new extra environment on the current thread and returns the previous binding so the
     * caller can restore it in a {@code finally} block via {@link #end(Map)}.
     */
    public static Map<String, String> begin(Map<String, String> env) {
        Map<String, String> previous = CURRENT.get();
        if (env == null || env.isEmpty()) {
            CURRENT.remove();
        } else {
            CURRENT.set(Collections.unmodifiableMap(new LinkedHashMap<String, String>(env)));
        }
        return previous;
    }

    /** Restores the previous binding returned by {@link #begin(Map)}. */
    public static void end(Map<String, String> previous) {
        if (previous == null || previous.isEmpty()) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    /** Applies the currently bound extra environment entries onto a child {@link ProcessBuilder}. */
    public static void apply(ProcessBuilder processBuilder) {
        if (processBuilder == null) {
            return;
        }
        Map<String, String> extra = current();
        if (extra.isEmpty()) {
            return;
        }
        Map<String, String> target = processBuilder.environment();
        if (target == null) {
            return;
        }
        for (Map.Entry<String, String> entry : extra.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                target.put(entry.getKey(), entry.getValue());
            }
        }
    }
}
