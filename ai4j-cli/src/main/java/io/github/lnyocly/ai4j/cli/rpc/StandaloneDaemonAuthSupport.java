package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Security and lockfile lifecycle support for {@code ai4j-cli serve} standalone local service mode (W15 / T25).
 *
 * <p>Enforces fail-closed authentication ({@code --no-auth} is forbidden when {@code --standalone-service} is active),
 * persists a cryptographically random 256-bit token with owner-only permissions, writes atomic
 * {@code daemon.lock.json} descriptors, and performs constant-time token comparison via {@link MessageDigest#isEqual}.
 */
public final class StandaloneDaemonAuthSupport {

    public static final String MODE_DESKTOP_MANAGED = "desktop_managed";
    public static final String MODE_STANDALONE_LOCAL_SERVICE = "standalone_local_service";
    public static final String DEFAULT_TOKEN_FILE_NAME = "daemon.token";
    public static final String DEFAULT_LOCK_FILE_NAME = "daemon.lock.json";
    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private StandaloneDaemonAuthSupport() {
    }

    /**
     * Resolve the daemon authentication token while enforcing the W15/T25 security mandate:
     * {@code --no-auth} is strictly forbidden when {@code --standalone-service} is enabled.
     */
    public static String resolveDaemonToken(boolean standaloneService,
                                            boolean noAuth,
                                            String explicitToken,
                                            String envToken,
                                            Path tokenFile) throws IOException {
        if (standaloneService && noAuth) {
            throw new IllegalArgumentException(
                    "--no-auth is forbidden when --standalone-service is active; standalone services require token authentication");
        }
        if (standaloneService) {
            Path targetTokenFile = tokenFile != null ? tokenFile : defaultTokenFilePath();
            if (targetTokenFile == null) {
                throw new IllegalStateException("Unable to resolve persistent token file path for standalone service");
            }
            return ensurePersistentTokenFile(targetTokenFile, firstNonBlank(explicitToken, envToken));
        }
        if (noAuth) {
            return null;
        }
        if (tokenFile != null) {
            return ensurePersistentTokenFile(tokenFile, firstNonBlank(explicitToken, envToken));
        }
        return firstNonBlank(explicitToken, envToken, generateSecureToken());
    }

    /**
     * Constant-time token verification to prevent timing side-channel leaks.
     */
    public static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        String e = expected.trim();
        String p = provided.trim();
        if (e.isEmpty() || p.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                e.getBytes(StandardCharsets.UTF_8),
                p.getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * Generate a 256-bit cryptographically random lowercase hex token.
     */
    public static String generateSecureToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            chars[i * 2] = HEX[v >>> 4];
            chars[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(chars);
    }

    /**
     * Read an existing persistent token or create and persist a new cryptographically random token
     * with owner-only filesystem permissions.
     */
    public static String ensurePersistentTokenFile(Path tokenFile, String overrideToken) throws IOException {
        if (tokenFile == null) {
            throw new IllegalArgumentException("tokenFile is required");
        }
        Path normalized = tokenFile.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String override = trimToNull(overrideToken);
        if (override == null && Files.isRegularFile(normalized)) {
            String existing = new String(Files.readAllBytes(normalized), StandardCharsets.UTF_8).trim();
            if (existing.length() >= 32) {
                applyOwnerOnlyPermissions(normalized);
                return existing;
            }
        }
        String token = override != null ? override : generateSecureToken();
        writeFileAtomically(normalized, token.getBytes(StandardCharsets.UTF_8));
        applyOwnerOnlyPermissions(normalized);
        return token;
    }

    public static void applyOwnerOnlyPermissions(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rw-------");
                Files.setPosixFilePermissions(path, perms);
                return;
            }
        } catch (Exception ignored) {
            // Fall through to File API permissions on non-POSIX filesystems
        }
        File file = path.toFile();
        file.setReadable(false, false);
        file.setReadable(true, true);
        file.setWritable(false, false);
        file.setWritable(true, true);
        file.setExecutable(false, false);
    }

    /**
     * Atomically write {@code daemon.lock.json} containing the active daemon metadata.
     */
    public static Map<String, Object> writeDaemonLockFileAtomic(Path lockFile,
                                                                String url,
                                                                int port,
                                                                String mode,
                                                                Path tokenFile,
                                                                String version) throws IOException {
        if (lockFile == null) {
            return null;
        }
        Path normalized = lockFile.toAbsolutePath().normalize();
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("url", url);
        payload.put("port", Integer.valueOf(port));
        payload.put("pid", Long.valueOf(currentPid()));
        payload.put("mode", trimToNull(mode) == null ? MODE_DESKTOP_MANAGED : mode.trim());
        payload.put("tokenPath", tokenFile == null ? "" : tokenFile.toAbsolutePath().normalize().toString());
        payload.put("startedAt", Long.valueOf(System.currentTimeMillis()));
        payload.put("version", trimToNull(version) == null ? "0.1.1" : version.trim());
        writeFileAtomically(normalized, CliJson.toPrettyJsonBytes(payload));
        applyOwnerOnlyPermissions(normalized);
        return payload;
    }

    public static ObjectNode readDaemonLockFile(Path lockFile) {
        if (lockFile == null || !Files.isRegularFile(lockFile)) {
            return null;
        }
        try {
            return CliJson.parseObject(Files.readAllBytes(lockFile));
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void deleteOwnLockFile(Path lockFile, int boundPort) {
        if (lockFile == null || !Files.exists(lockFile)) {
            return;
        }
        try {
            ObjectNode current = readDaemonLockFile(lockFile);
            if (current == null) {
                return;
            }
            int filePort = CliJson.getIntValue(current, "port");
            long filePid = current.path("pid").asLong(-1L);
            if (filePort == boundPort && (filePid <= 0L || filePid == currentPid())) {
                Files.deleteIfExists(lockFile);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    public static Path defaultAi4jHome() {
        String home = System.getProperty("user.home");
        if (home == null || home.trim().isEmpty()) {
            return Paths.get(".").toAbsolutePath().normalize().resolve(".ai4j");
        }
        return Paths.get(home).resolve(".ai4j").toAbsolutePath().normalize();
    }

    public static Path defaultTokenFilePath() {
        return defaultAi4jHome().resolve(DEFAULT_TOKEN_FILE_NAME);
    }

    public static Path defaultLockFilePath() {
        return defaultAi4jHome().resolve(DEFAULT_LOCK_FILE_NAME);
    }

    public static long currentPid() {
        try {
            String runtimeName = ManagementFactory.getRuntimeMXBean().getName();
            if (runtimeName != null) {
                int at = runtimeName.indexOf('@');
                if (at > 0) {
                    return Long.parseLong(runtimeName.substring(0, at).trim());
                }
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    static void writeFileAtomically(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String fileName = target.getFileName() == null ? "ai4j" : target.getFileName().toString();
        Path tmp = (parent != null ? parent : Paths.get("."))
                .resolve(fileName + "." + currentPid() + "." + System.nanoTime() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicUnsupported) {
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String trimmed = trimToNull(v);
            if (trimmed != null) {
                return trimmed;
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
