package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsCredentialStore;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSecretSupport;
import io.github.lnyocly.ai4j.harness.decisions.InMemoryDecisionsCredentialStore;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

/**
 * Local file-backed {@link DecisionsCredentialStore} persisting {@code credential:v1:<id>}
 * secrets under {@code ~/.ai4j/credentials/decisions-providers.json} with owner-only
 * file permissions, while resolving {@code env:<VAR>} references from the environment.
 *
 * <p>When bound to a workspace {@code scopeKey}, secrets are partitioned per deterministic
 * workspace scope hash inside the credential file so multiple workspaces hosted by one
 * Daemon never overwrite or delete each other's secrets even when sharing a {@code providerId}.</p>
 */
final class FileDecisionsCredentialStore implements DecisionsCredentialStore {

    static final String CREDENTIALS_FILE_PROPERTY = "ai4j.decisions.credentials.file";

    private static final ConcurrentMap<String, Object> FILE_LOCKS = new ConcurrentHashMap<String, Object>();

    private final Path credentialsFile;
    private final String scopePartitionId;
    private final Function<String, String> envLookup;
    private final Object fileLock;

    FileDecisionsCredentialStore() {
        this(resolveDefaultCredentialsFile(), null, System::getenv);
    }

    FileDecisionsCredentialStore(Path credentialsFile) {
        this(credentialsFile, null, System::getenv);
    }

    FileDecisionsCredentialStore(Path credentialsFile, String scopeKey) {
        this(credentialsFile, scopeKey, System::getenv);
    }

    FileDecisionsCredentialStore(Path credentialsFile, String scopeKey, Function<String, String> envLookup) {
        Path target = credentialsFile == null ? resolveDefaultCredentialsFile() : credentialsFile;
        this.credentialsFile = target.toAbsolutePath().normalize();
        String trimmedScope = HarnessSupport.trimToNull(scopeKey);
        this.scopePartitionId = trimmedScope == null
                ? null
                : HarnessDigests.sha256Hex(trimmedScope).substring(0, 16);
        this.envLookup = envLookup == null ? System::getenv : envLookup;
        this.fileLock = FILE_LOCKS.computeIfAbsent(this.credentialsFile.toString(), key -> new Object());
    }

    static Path resolveDefaultCredentialsFile() {
        String override = HarnessSupport.trimToNull(System.getProperty(CREDENTIALS_FILE_PROPERTY));
        if (override != null) {
            return Paths.get(override).toAbsolutePath().normalize();
        }
        String userHome = System.getProperty("user.home", ".");
        return Paths.get(userHome, ".ai4j", "credentials", "decisions-providers.json")
                .toAbsolutePath()
                .normalize();
    }

    Path getCredentialsFile() {
        return credentialsFile;
    }

    @Override
    public String resolve(String credentialRef) {
        String ref = DecisionsSecretSupport.validateCredentialRef(credentialRef);
        if (ref == null) {
            return null;
        }
        if (ref.startsWith(InMemoryDecisionsCredentialStore.ENV_PREFIX)) {
            String varName = ref.substring(InMemoryDecisionsCredentialStore.ENV_PREFIX.length());
            return HarnessSupport.trimToNull(envLookup.apply(varName));
        }
        synchronized (fileLock) {
            StoreSnapshot snap = readSnapshotLocked();
            if (scopePartitionId != null) {
                Map<String, String> scoped = snap.scopedCredentials.get(scopePartitionId);
                if (scoped != null) {
                    String found = HarnessSupport.trimToNull(scoped.get(ref));
                    if (found != null) {
                        return found;
                    }
                }
            }
            return HarnessSupport.trimToNull(snap.globalCredentials.get(ref));
        }
    }

    @Override
    public void store(String credentialRef, String secret) {
        String ref = DecisionsSecretSupport.validateCredentialRef(credentialRef);
        if (ref == null || !ref.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
            throw new HarnessValidationException(
                    "FileDecisionsCredentialStore only stores 'credential:v1:<id>' references");
        }
        String value = HarnessSupport.trimToNull(secret);
        if (value == null) {
            throw new HarnessValidationException("secret value is required for " + ref);
        }
        synchronized (fileLock) {
            StoreSnapshot snap = readSnapshotLocked();
            if (scopePartitionId != null) {
                Map<String, String> scoped = snap.scopedCredentials.get(scopePartitionId);
                if (scoped == null) {
                    scoped = new LinkedHashMap<String, String>();
                    snap.scopedCredentials.put(scopePartitionId, scoped);
                }
                scoped.put(ref, value);
            } else {
                snap.globalCredentials.put(ref, value);
            }
            writeSnapshotLocked(snap);
        }
    }

    @Override
    public void delete(String credentialRef) {
        String ref = HarnessSupport.trimToNull(credentialRef);
        if (ref == null || !ref.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
            return;
        }
        synchronized (fileLock) {
            if (!Files.isRegularFile(credentialsFile)) {
                return;
            }
            StoreSnapshot snap = readSnapshotLocked();
            boolean changed = false;
            if (scopePartitionId != null) {
                Map<String, String> scoped = snap.scopedCredentials.get(scopePartitionId);
                if (scoped != null && scoped.remove(ref) != null) {
                    changed = true;
                    if (scoped.isEmpty()) {
                        snap.scopedCredentials.remove(scopePartitionId);
                    }
                }
            } else if (snap.globalCredentials.remove(ref) != null) {
                changed = true;
            }
            if (changed) {
                writeSnapshotLocked(snap);
            }
        }
    }

    private StoreSnapshot readSnapshotLocked() {
        StoreSnapshot snap = new StoreSnapshot();
        if (!Files.isRegularFile(credentialsFile)) {
            return snap;
        }
        try {
            String raw = new String(Files.readAllBytes(credentialsFile), StandardCharsets.UTF_8);
            ObjectNode root = CliJson.parseObject(raw);
            if (root == null) {
                return snap;
            }
            if (root.has("credentials") && root.get("credentials").isObject()) {
                readCredentialEntries(root.get("credentials"), snap.globalCredentials);
            } else if (!root.has("scopedCredentials")) {
                readCredentialEntries(root, snap.globalCredentials);
            }
            if (root.has("scopedCredentials") && root.get("scopedCredentials").isObject()) {
                Iterator<Map.Entry<String, JsonNode>> scopeFields = root.get("scopedCredentials").fields();
                while (scopeFields.hasNext()) {
                    Map.Entry<String, JsonNode> scopeEntry = scopeFields.next();
                    String scopeId = HarnessSupport.trimToNull(scopeEntry.getKey());
                    if (scopeId == null || scopeEntry.getValue() == null || !scopeEntry.getValue().isObject()) {
                        continue;
                    }
                    Map<String, String> scopedMap = new LinkedHashMap<String, String>();
                    readCredentialEntries(scopeEntry.getValue(), scopedMap);
                    if (!scopedMap.isEmpty()) {
                        snap.scopedCredentials.put(scopeId, scopedMap);
                    }
                }
            }
            return snap;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read local decisions credential store", ex);
        }
    }

    private static void readCredentialEntries(JsonNode objectNode, Map<String, String> target) {
        Iterator<Map.Entry<String, JsonNode>> fields = objectNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = HarnessSupport.trimToNull(entry.getKey());
            if (key == null || !key.startsWith(InMemoryDecisionsCredentialStore.CREDENTIAL_V1_PREFIX)) {
                continue;
            }
            if (entry.getValue() != null && entry.getValue().isTextual()) {
                String secret = HarnessSupport.trimToNull(entry.getValue().asText(null));
                if (secret != null) {
                    target.put(key, secret);
                }
            }
        }
    }

    private void writeSnapshotLocked(StoreSnapshot snap) {
        try {
            Path parent = credentialsFile.getParent();
            Path targetDir = parent == null ? Paths.get(".").toAbsolutePath().normalize() : parent;
            Files.createDirectories(targetDir);
            applyDirectoryPermissionsBestEffort(targetDir);

            Map<String, Object> envelope = new LinkedHashMap<String, Object>();
            envelope.put("schema", "ai4j-decisions-credentials/v1");
            envelope.put("updatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
            envelope.put("credentials", snap.globalCredentials);
            envelope.put("scopedCredentials", snap.scopedCredentials);
            byte[] bytes = CliJson.toPrettyJson(envelope).getBytes(StandardCharsets.UTF_8);

            Path tmpFile = Files.createTempFile(targetDir, "decisions-creds-", ".tmp");
            try {
                Files.write(tmpFile, bytes);
                applyOwnerOnlyFilePermissionsBestEffort(tmpFile);
                try {
                    Files.move(tmpFile, credentialsFile,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmpFile, credentialsFile, StandardCopyOption.REPLACE_EXISTING);
                }
                applyOwnerOnlyFilePermissionsBestEffort(credentialsFile);
            } finally {
                try {
                    Files.deleteIfExists(tmpFile);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write local decisions credential store", ex);
        }
    }

    private static void applyDirectoryPermissionsBestEffort(Path dir) {
        try {
            Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rwx------");
            Files.setPosixFilePermissions(dir, perms);
        } catch (UnsupportedOperationException ignored) {
            File file = dir.toFile();
            boolean rCleared = file.setReadable(false, false);
            boolean rOwner = file.setReadable(true, true);
            boolean wCleared = file.setWritable(false, false);
            boolean wOwner = file.setWritable(true, true);
            if (!rCleared && !rOwner && !wCleared && !wOwner) {
                // Non-POSIX ACL filesystem (e.g. Windows): permissions governed by user profile ACL.
            }
        } catch (IOException ignored) {
        }
    }

    private static void applyOwnerOnlyFilePermissionsBestEffort(Path path) {
        try {
            Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException ignored) {
            File file = path.toFile();
            boolean rCleared = file.setReadable(false, false);
            boolean rOwner = file.setReadable(true, true);
            boolean wCleared = file.setWritable(false, false);
            boolean wOwner = file.setWritable(true, true);
            if (!rCleared && !rOwner && !wCleared && !wOwner) {
                // Non-POSIX ACL filesystem (e.g. Windows): permissions governed by user profile ACL.
            }
        } catch (IOException ignored) {
        }
    }

    private static final class StoreSnapshot {
        final Map<String, String> globalCredentials = new LinkedHashMap<String, String>();
        final Map<String, Map<String, String>> scopedCredentials =
                new LinkedHashMap<String, Map<String, String>>();
    }
}
