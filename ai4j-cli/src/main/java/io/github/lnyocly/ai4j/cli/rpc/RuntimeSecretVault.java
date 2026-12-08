package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessJson;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Local encrypted secret vault for runtime credentials ({@code apiKey}, {@code token}).
 *
 * <p>Persists secrets encrypted with AES-256-GCM in {@code runtime-secrets.vault}, keyed by an
 * owner-only random 256-bit master key in {@code .runtime-vault.key}. Runtime metadata files
 * store only opaque {@code credential:v1:rt:<runtimeId>:<field>} references and never plaintext.</p>
 */
final class RuntimeSecretVault {

    static final String REF_PREFIX = "credential:v1:rt:";
    private static final String CIPHER_ALGO = "AES/GCM/NoPadding";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    private final Path vaultFile;
    private final Path keyFile;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Object lock = new Object();

    RuntimeSecretVault(Path baseDir) {
        Path normalized = baseDir.toAbsolutePath().normalize();
        this.vaultFile = normalized.resolve("runtime-secrets.vault");
        this.keyFile = normalized.resolve(".runtime-vault.key");
    }

    static String referenceFor(String runtimeId, String field) {
        return REF_PREFIX + runtimeId + ":" + field;
    }

    static boolean isReference(String value) {
        return value != null && value.startsWith(REF_PREFIX);
    }

    String putSecret(String runtimeId, String field, String plaintext) {
        if (runtimeId == null || runtimeId.trim().isEmpty() || field == null || field.trim().isEmpty()) {
            return null;
        }
        String ref = referenceFor(runtimeId.trim(), field.trim());
        synchronized (lock) {
            Map<String, String> entries = loadMapStrictLocked();
            if (plaintext == null || plaintext.trim().isEmpty()) {
                entries.remove(ref);
            } else {
                entries.put(ref, plaintext);
            }
            saveMapStrictLocked(entries);
            return plaintext == null || plaintext.trim().isEmpty() ? null : ref;
        }
    }

    String getSecret(String ref) {
        if (!isReference(ref)) {
            return null;
        }
        synchronized (lock) {
            try {
                return loadMapStrictLocked().get(ref);
            } catch (IllegalStateException ignored) {
                return null;
            }
        }
    }

    void removeRuntimeSecrets(String runtimeId) {
        if (runtimeId == null || runtimeId.trim().isEmpty()) {
            return;
        }
        String prefix = REF_PREFIX + runtimeId.trim() + ":";
        synchronized (lock) {
            Map<String, String> entries = loadMapStrictLocked();
            boolean changed = false;
            java.util.Iterator<String> it = entries.keySet().iterator();
            while (it.hasNext()) {
                if (it.next().startsWith(prefix)) {
                    it.remove();
                    changed = true;
                }
            }
            if (changed) {
                saveMapStrictLocked(entries);
            }
        }
    }

    void storeRuntimeEntrySecrets(String id, Map<String, Object> entry, String tokenPlain, String apiKeyPlain) {
        if (tokenPlain != null) {
            String tokRef = putSecret(id, "token", tokenPlain);
            if (tokRef != null) {
                entry.put("tokenRef", tokRef);
            }
        }
        if (apiKeyPlain != null) {
            String keyRef = putSecret(id, "apiKey", apiKeyPlain);
            if (keyRef != null) {
                entry.put("apiKeyRef", keyRef);
            }
        }
    }

    void storeRuntimeSecretEnv(String runtimeId, Map<String, Object> entry, Map<String, String> secretEnvPlain) {
        if (runtimeId == null || runtimeId.trim().isEmpty() || entry == null || secretEnvPlain == null) {
            return;
        }
        Map<String, String> refs = new LinkedHashMap<String, String>();
        Object existing = entry.get("secretEnvRefs");
        if (existing instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) existing).entrySet()) {
                if (e.getKey() != null && hasNonBlank(e.getValue())) {
                    String k = String.valueOf(e.getKey()).trim();
                    if (!k.isEmpty()) {
                        refs.put(k, String.valueOf(e.getValue()).trim());
                    }
                }
            }
        }
        for (Map.Entry<String, String> e : secretEnvPlain.entrySet()) {
            String key = e.getKey() == null ? null : e.getKey().trim();
            String val = e.getValue();
            if (key == null || key.isEmpty() || val == null || val.trim().isEmpty()) {
                continue;
            }
            String ref = putSecret(runtimeId, "env:" + key, val);
            if (ref != null) {
                refs.put(key, ref);
            }
        }
        if (!refs.isEmpty()) {
            entry.put("secretEnvRefs", refs);
        }
    }

    boolean migrateLegacyPlaintextSecrets(String id, Map<String, Object> entry) {
        boolean migrated = false;
        Object legacyTok = entry.get("token");
        if (hasNonBlank(legacyTok)) {
            String ref = putSecret(id, "token", String.valueOf(legacyTok));
            if (ref != null) {
                entry.put("tokenRef", ref);
                entry.remove("token");
                migrated = true;
            }
        }
        Object legacyKey = entry.get("apiKey");
        if (hasNonBlank(legacyKey)) {
            String ref = putSecret(id, "apiKey", String.valueOf(legacyKey));
            if (ref != null) {
                entry.put("apiKeyRef", ref);
                entry.remove("apiKey");
                migrated = true;
            }
        }
        Object legacySecretEnv = entry.get("secretEnv");
        if (legacySecretEnv instanceof Map && !((Map<?, ?>) legacySecretEnv).isEmpty()) {
            Map<String, String> plain = new LinkedHashMap<String, String>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) legacySecretEnv).entrySet()) {
                if (e.getKey() != null && hasNonBlank(e.getValue())) {
                    String k = String.valueOf(e.getKey()).trim();
                    if (!k.isEmpty()) {
                        plain.put(k, String.valueOf(e.getValue()));
                    }
                }
            }
            if (!plain.isEmpty()) {
                storeRuntimeSecretEnv(id, entry, plain);
                entry.remove("secretEnv");
                migrated = true;
            }
        }
        return migrated;
    }

    Map<String, Object> hydrateSecretsForInternalUse(Map<String, Object> entry,
                                                     List<Map<String, Object>> storedInstances) {
        if (entry == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> hydrated = new LinkedHashMap<String, Object>(entry);
        String id = entry.get("id") == null ? null : String.valueOf(entry.get("id")).trim();
        Map<String, Object> matchedStored = null;
        if (id != null && !id.isEmpty() && !"sdk-default".equals(id) && storedInstances != null) {
            for (Map<String, Object> stored : storedInstances) {
                if (id.equals(stored.get("id"))) {
                    matchedStored = stored;
                    break;
                }
            }
        }
        if (matchedStored != null) {
            if (!hasNonBlank(hydrated.get("token")) && hasNonBlank(matchedStored.get("tokenRef"))) {
                String tok = getSecret(String.valueOf(matchedStored.get("tokenRef")));
                if (tok != null) {
                    hydrated.put("token", tok);
                }
            }
            if (!hasNonBlank(hydrated.get("apiKey")) && hasNonBlank(matchedStored.get("apiKeyRef"))) {
                String key = getSecret(String.valueOf(matchedStored.get("apiKeyRef")));
                if (key != null) {
                    hydrated.put("apiKey", key);
                }
            }
        }
        if (!hasNonBlank(hydrated.get("token")) && hasNonBlank(hydrated.get("tokenRef"))) {
            String tok = getSecret(String.valueOf(hydrated.get("tokenRef")));
            if (tok != null) {
                hydrated.put("token", tok);
            }
        }
        if (!hasNonBlank(hydrated.get("apiKey")) && hasNonBlank(hydrated.get("apiKeyRef"))) {
            String key = getSecret(String.valueOf(hydrated.get("apiKeyRef")));
            if (key != null) {
                hydrated.put("apiKey", key);
            }
        }
        Map<String, String> resolvedEnv = new LinkedHashMap<String, String>();
        resolveSecretEnvRefsInto(matchedStored == null ? null : matchedStored.get("secretEnvRefs"), resolvedEnv);
        resolveSecretEnvRefsInto(hydrated.get("secretEnvRefs"), resolvedEnv);
        Object existingPlainEnv = hydrated.get("secretEnv");
        if (existingPlainEnv instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) existingPlainEnv).entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    String k = String.valueOf(e.getKey()).trim();
                    if (!k.isEmpty()) {
                        resolvedEnv.put(k, String.valueOf(e.getValue()));
                    }
                }
            }
        }
        if (!resolvedEnv.isEmpty()) {
            hydrated.put("secretEnv", resolvedEnv);
        }
        return hydrated;
    }

    private void resolveSecretEnvRefsInto(Object rawRefs, Map<String, String> target) {
        if (!(rawRefs instanceof Map)) {
            return;
        }
        for (Map.Entry<?, ?> e : ((Map<?, ?>) rawRefs).entrySet()) {
            if (e.getKey() == null || !hasNonBlank(e.getValue())) {
                continue;
            }
            String key = String.valueOf(e.getKey()).trim();
            String ref = String.valueOf(e.getValue()).trim();
            if (!key.isEmpty()) {
                String secretVal = getSecret(ref);
                if (secretVal != null) {
                    target.put(key, secretVal);
                }
            }
        }
    }

    static Map<String, Object> sanitizeForClient(Map<String, Object> raw) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>(raw);
        Object rawTok = copy.remove("token");
        Object rawKey = copy.remove("apiKey");
        Object rawTokRef = copy.remove("tokenRef");
        Object rawKeyRef = copy.remove("apiKeyRef");
        Object rawSecretEnv = copy.remove("secretEnv");
        Object rawSecretEnvRefs = copy.remove("secretEnvRefs");
        copy.remove("secret");
        copy.remove("password");
        Set<String> secretEnvKeys = new TreeSet<String>();
        collectMapKeys(rawSecretEnv, secretEnvKeys);
        collectMapKeys(rawSecretEnvRefs, secretEnvKeys);
        if (!secretEnvKeys.isEmpty()) {
            copy.put("secretEnvKeys", new ArrayList<String>(secretEnvKeys));
        }
        if (hasNonBlank(rawTok) || hasNonBlank(rawKey) || hasNonBlank(rawTokRef)
                || hasNonBlank(rawKeyRef) || !secretEnvKeys.isEmpty()) {
            copy.put("apiKeyConfigured", Boolean.TRUE);
        }
        return copy;
    }

    private static void collectMapKeys(Object rawMap, Set<String> out) {
        if (!(rawMap instanceof Map)) {
            return;
        }
        for (Map.Entry<?, ?> e : ((Map<?, ?>) rawMap).entrySet()) {
            if (e.getKey() != null && hasNonBlank(e.getValue())) {
                String k = String.valueOf(e.getKey()).trim();
                if (!k.isEmpty()) {
                    out.add(k);
                }
            }
        }
    }

    static List<Map<String, Object>> stripSecretsForDisk(List<Map<String, Object>> instances) {
        List<Map<String, Object>> persisted = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> r : instances) {
            Map<String, Object> copy = new LinkedHashMap<String, Object>(r);
            copy.remove("token");
            copy.remove("apiKey");
            copy.remove("secretEnv");
            copy.remove("secret");
            copy.remove("password");
            persisted.add(copy);
        }
        return persisted;
    }

    static boolean hasNonBlank(Object value) {
        return value != null && !String.valueOf(value).trim().isEmpty();
    }

    void loadRuntimeInstancesFile(Path instancesFile, java.util.List<Map<String, Object>> target) {
        target.clear();
        if (!Files.exists(instancesFile)) {
            return;
        }
        boolean migratedPlaintext = false;
        boolean anyMigrationFailed = false;
        try {
            String json = new String(Files.readAllBytes(instancesFile), StandardCharsets.UTF_8);
            java.util.List<Object> parsed = HarnessJson.parseList(json);
            if (parsed != null) {
                for (Object item : parsed) {
                    if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = new LinkedHashMap<String, Object>((Map<String, Object>) item);
                        String id = m.get("id") == null ? null : String.valueOf(m.get("id"));
                        if (id != null && !"sdk-default".equals(id)) {
                            try {
                                if (migrateLegacyPlaintextSecrets(id, m)) {
                                    migratedPlaintext = true;
                                }
                            } catch (RuntimeException ignored) {
                                anyMigrationFailed = true;
                            }
                            target.add(m);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            return;
        }
        if (migratedPlaintext && !anyMigrationFailed) {
            saveRuntimeInstancesFile(instancesFile, target);
        }
    }

    void saveRuntimeInstancesFile(Path instancesFile, java.util.List<Map<String, Object>> instances) {
        try {
            byte[] payload = HarnessJson.toJson(stripSecretsForDisk(instances)).getBytes(StandardCharsets.UTF_8);
            writeAtomic(instancesFile, payload, false);
        } catch (IOException ignored) {
        }
    }

    private Map<String, String> loadMapStrictLocked() {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (!Files.exists(vaultFile)) {
            return out;
        }
        try {
            if (!Files.isRegularFile(vaultFile)) {
                throw new IOException("Runtime secret vault path is not a regular file: " + vaultFile);
            }
            String raw = new String(Files.readAllBytes(vaultFile), StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) {
                throw new IOException("Runtime secret vault file is empty/corrupted: " + vaultFile);
            }
            String json = decrypt(raw, loadExistingKeyStrictLocked());
            Map<String, Object> parsed = HarnessJson.parseMap(json);
            if (parsed == null) {
                throw new IOException("Runtime secret vault JSON payload is null/invalid: " + vaultFile);
            }
            for (Map.Entry<String, Object> e : parsed.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    out.put(e.getKey(), String.valueOf(e.getValue()));
                }
            }
            return out;
        } catch (IOException | GeneralSecurityException | RuntimeException ex) {
            throw new IllegalStateException("Failed to read/decrypt runtime secret vault: " + ex.getMessage(), ex);
        }
    }

    private void saveMapStrictLocked(Map<String, String> entries) {
        try {
            SecretKey key = loadOrCreateKeyStrictLocked();
            String encrypted = encrypt(HarnessJson.toJson(entries), key);
            writeAtomic(vaultFile, encrypted.getBytes(StandardCharsets.UTF_8), true);
        } catch (IOException | GeneralSecurityException | RuntimeException ex) {
            throw new IllegalStateException("Failed to persist runtime secret vault: " + ex.getMessage(), ex);
        }
    }

    private SecretKey loadExistingKeyStrictLocked() throws IOException {
        if (!Files.exists(keyFile)) {
            throw new IOException("Runtime vault master key missing while vault exists: " + keyFile);
        }
        return readAndValidateKeyFileLocked();
    }

    private SecretKey loadOrCreateKeyStrictLocked() throws IOException {
        if (Files.exists(keyFile)) {
            return readAndValidateKeyFileLocked();
        }
        if (Files.exists(vaultFile)) {
            throw new IOException("Runtime secret vault exists without master key; refusing to create a new key");
        }
        byte[] raw = new byte[32];
        secureRandom.nextBytes(raw);
        byte[] encoded = Base64.getEncoder().encodeToString(raw).getBytes(StandardCharsets.UTF_8);
        writeAtomic(keyFile, encoded, true);
        return new SecretKeySpec(raw, "AES");
    }

    private SecretKey readAndValidateKeyFileLocked() throws IOException {
        if (!Files.isRegularFile(keyFile)) {
            throw new IOException("Runtime vault key path is not a regular file: " + keyFile);
        }
        String b64 = new String(Files.readAllBytes(keyFile), StandardCharsets.UTF_8).trim();
        final byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Corrupted runtime vault key file (invalid base64); refusing to overwrite", ex);
        }
        if (decoded.length != 32) {
            throw new IOException("Corrupted runtime vault key file (expected 32 bytes, got "
                    + decoded.length + "); refusing to overwrite");
        }
        return new SecretKeySpec(decoded, "AES");
    }

    private static void writeAtomic(Path target, byte[] bytes, boolean restrictOwner) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path fileName = normalized.getFileName();
        String prefix = "." + (fileName != null ? fileName.toString() : "vault") + ".";
        Path tmp = parent != null
                ? Files.createTempFile(parent, prefix, ".tmp")
                : Files.createTempFile(prefix, ".tmp");
        try {
            if (restrictOwner) {
                restrictFileToOwner(tmp);
            }
            Files.write(tmp, bytes);
            if (restrictOwner) {
                restrictFileToOwner(tmp);
            }
            try {
                Files.move(tmp, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            if (restrictOwner) {
                restrictFileToOwner(normalized);
            }
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException deleteEx) {
                ex.addSuppressed(deleteEx);
            }
            throw ex;
        }
    }

    private String encrypt(String plaintext, SecretKey key) throws GeneralSecurityException {
        byte[] iv = new byte[GCM_IV_BYTES];
        secureRandom.nextBytes(iv);
        Cipher cipher = Cipher.getInstance(CIPHER_ALGO);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + ciphertext.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
        return "v1:" + Base64.getEncoder().encodeToString(combined);
    }

    private String decrypt(String envelope, SecretKey key) throws GeneralSecurityException {
        if (!envelope.startsWith("v1:")) {
            throw new GeneralSecurityException("Unsupported secret vault envelope version");
        }
        byte[] combined = Base64.getDecoder().decode(envelope.substring(3));
        if (combined.length <= GCM_IV_BYTES) {
            throw new GeneralSecurityException("Truncated secret vault payload");
        }
        byte[] iv = new byte[GCM_IV_BYTES];
        byte[] ciphertext = new byte[combined.length - GCM_IV_BYTES];
        System.arraycopy(combined, 0, iv, 0, GCM_IV_BYTES);
        System.arraycopy(combined, GCM_IV_BYTES, ciphertext, 0, ciphertext.length);
        Cipher cipher = Cipher.getInstance(CIPHER_ALGO);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] plain = cipher.doFinal(ciphertext);
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static void restrictFileToOwner(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            return;
        } catch (UnsupportedOperationException | IOException ignored) {
            // Fall through to Windows ACL view
        }
        try {
            AclFileAttributeView aclView = Files.getFileAttributeView(file, AclFileAttributeView.class);
            if (aclView != null) {
                UserPrincipal owner = Files.getOwner(file);
                if (owner != null) {
                    AclEntry ownerEntry = AclEntry.newBuilder()
                            .setType(AclEntryType.ALLOW)
                            .setPrincipal(owner)
                            .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                            .build();
                    aclView.setAcl(Collections.singletonList(ownerEntry));
                }
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort on filesystems without ACL support.
        }
    }
}
