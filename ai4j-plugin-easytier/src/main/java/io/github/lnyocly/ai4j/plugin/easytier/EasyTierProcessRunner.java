package io.github.lnyocly.ai4j.plugin.easytier;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Injectable process execution SPI for externally-hosted {@code easytier-core} and {@code easytier-cli}.
 *
 * <p>Allows deterministic, 100% offline unit testing without requiring EasyTier binaries on the host.</p>
 */
public interface EasyTierProcessRunner {

    /**
     * Checks whether a binary is installed and executable, and attempts to read its version string.
     */
    BinaryProbeResult probeBinary(String configuredPath, String defaultExecutableName, long timeoutMs);

    /**
     * Spawns a managed {@code easytier-core} child process.
     *
     * <p>Sensitive values such as {@code ET_NETWORK_SECRET} are passed via {@code extraEnv} and must never
     * be echoed to logs.</p>
     */
    ManagedProcess startCore(String coreBinaryPath,
                             List<String> commandArgs,
                             Map<String, String> extraEnv) throws IOException;

    /**
     * Runs a short-lived {@code easytier-cli} command with a bounded timeout.
     */
    CommandOutput runCli(String cliBinaryPath, List<String> args, long timeoutMs);

    /**
     * Handle for a managed {@code easytier-core} child process.
     */
    interface ManagedProcess {

        boolean isAlive();

        Long pid();

        Integer exitCode();

        void stopGracefully(long timeoutMs);
    }

    /**
     * Result of probing an external binary on the host.
     */
    final class BinaryProbeResult {
        private final boolean found;
        private final String resolvedPath;
        private final String version;
        private final String error;

        public BinaryProbeResult(boolean found, String resolvedPath, String version, String error) {
            this.found = found;
            this.resolvedPath = resolvedPath;
            this.version = version;
            this.error = error;
        }

        public static BinaryProbeResult found(String resolvedPath, String version) {
            return new BinaryProbeResult(true, resolvedPath, version, null);
        }

        public static BinaryProbeResult notFound(String error) {
            return new BinaryProbeResult(false, null, null, error);
        }

        public boolean isFound() {
            return found;
        }

        public String getResolvedPath() {
            return resolvedPath;
        }

        public String getVersion() {
            return version;
        }

        public String getError() {
            return error;
        }
    }

    /**
     * Bounded stdout/stderr output from an {@code easytier-cli} invocation.
     */
    final class CommandOutput {
        private final int exitCode;
        private final String stdout;
        private final String stderr;
        private final boolean timedOut;

        public CommandOutput(int exitCode, String stdout, String stderr, boolean timedOut) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
            this.timedOut = timedOut;
        }

        public int getExitCode() {
            return exitCode;
        }

        public String getStdout() {
            return stdout;
        }

        public String getStderr() {
            return stderr;
        }

        public boolean isTimedOut() {
            return timedOut;
        }

        public boolean isSuccess() {
            return !timedOut && exitCode == 0;
        }
    }
}
