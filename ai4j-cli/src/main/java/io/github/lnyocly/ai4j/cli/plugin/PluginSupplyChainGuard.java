package io.github.lnyocly.ai4j.cli.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.net.DynamicProxyManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fail-closed supply-chain guard for backend Java plugins: bans plaintext {@code http://}
 * and HTTPS-&gt;HTTP redirect downgrades, enforces SHA-256 pinning and pre-{@code URLClassLoader}
 * verification, records declared permissions, and gates third-party Java/script plugins on {@code trustConfirmed=true}.
 */
public final class PluginSupplyChainGuard {

    public static final String PERM_JVM_CLASSLOAD = "jvm.classload";
    public static final String PERM_PROCESS_EXEC = "process.exec";
    public static final String PERM_TOOL_REGISTER = "tool.register";
    public static final String PERM_COMMAND_REGISTER = "command.register";
    public static final String PERM_SKILL_INJECT = "skill.inject";
    public static final String PERM_UI_TUI_SLOT = "ui.tui_slot";
    public static final String PERM_UI_GUI_SLOT = "ui.gui_slot";

    static final long MAX_DOWNLOAD_BYTES = 50L * 1024L * 1024L;
    static final long MAX_REGISTRY_JSON_BYTES = 5L * 1024L * 1024L;
    private static final int MAX_REDIRECTS = 5;
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern URI_SCHEME = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*)://.*");

    interface ConnectionOpener {
        HttpURLConnection open(URL url) throws IOException;
    }

    static final ConnectionOpener DEFAULT_OPENER = new ConnectionOpener() {
        @Override
        public HttpURLConnection open(URL url) throws IOException {
            return DynamicProxyManager.getInstance()
                    .openConnection(url, DynamicProxyManager.Scope.PLUGIN_DOWNLOAD);
        }
    };

    public static final class InstallOptions {
        private final String expectedSha256;
        private final boolean trustConfirmed;

        private InstallOptions(String expectedSha256, boolean trustConfirmed) {
            this.expectedSha256 = trimToNull(expectedSha256);
            this.trustConfirmed = trustConfirmed;
        }

        public static InstallOptions defaults() { return new InstallOptions(null, false); }
        public static InstallOptions confirmed() { return new InstallOptions(null, true); }
        public static InstallOptions confirmed(String expectedSha256) { return new InstallOptions(expectedSha256, true); }
        public static Builder builder() { return new Builder(); }
        public String getExpectedSha256() { return expectedSha256; }
        public boolean isTrustConfirmed() { return trustConfirmed; }

        public static final class Builder {
            private String expectedSha256;
            private boolean trustConfirmed;
            public Builder expectedSha256(String expectedSha256) { this.expectedSha256 = expectedSha256; return this; }
            public Builder trustConfirmed(boolean trustConfirmed) { this.trustConfirmed = trustConfirmed; return this; }
            public InstallOptions build() { return new InstallOptions(expectedSha256, trustConfirmed); }
        }
    }

    private PluginSupplyChainGuard() {
    }

    public static void rejectPlaintextHttp(String rawInput) {
        if (isBlank(rawInput)) return;
        String trimmed = rawInput.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("jar:http://")) {
            throw new SecurityException("Plaintext http:// plugin URLs are forbidden; use https:// (got: " + trimmed + ")");
        }
        if (lower.startsWith("jar:")) {
            throw new SecurityException("Nested jar: plugin URLs are forbidden; use https:// or local path (got: " + trimmed + ")");
        }
        Matcher m = URI_SCHEME.matcher(trimmed);
        if (m.matches()) {
            String scheme = m.group(1).toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) && !"file".equals(scheme)) {
                throw new SecurityException("Insecure plugin URL scheme '" + scheme
                        + "://'; only https:// or local file:// paths are allowed (got: " + trimmed + ")");
            }
        }
    }

    public static String requireHttpsUrl(String rawUrl) {
        if (isBlank(rawUrl)) throw new IllegalArgumentException("Download URL is required");
        String trimmed = rawUrl.trim();
        URL parsed;
        try { parsed = new URL(trimmed); }
        catch (MalformedURLException ex) { throw new IllegalArgumentException("Malformed plugin URL: " + trimmed, ex); }
        String protocol = parsed.getProtocol();
        if ("http".equalsIgnoreCase(protocol)) {
            throw new SecurityException("Plaintext http:// URLs are forbidden for plugin downloads; use https:// (" + trimmed + ")");
        }
        if (!"https".equalsIgnoreCase(protocol)) {
            throw new SecurityException("Only https:// URLs are allowed for remote plugin downloads (got '" + protocol + "': " + trimmed + ")");
        }
        if (isBlank(parsed.getHost())) throw new IllegalArgumentException("Plugin HTTPS URL must specify a host: " + trimmed);
        return trimmed;
    }

    public static String validateRegistryUrl(String rawUrl) {
        if (isBlank(rawUrl)) throw new IllegalArgumentException("Registry URL is required");
        String trimmed = rawUrl.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) {
            throw new SecurityException("Plaintext http:// registry URLs are forbidden; use https:// or file:// (" + trimmed + ")");
        }
        if (lower.startsWith("file://")) return trimmed;
        if (lower.startsWith("https://")) return requireHttpsUrl(trimmed);
        throw new SecurityException("Registry URL must start with https:// or file:// (got: " + trimmed + ")");
    }

    public static Path resolveFileUrlToPath(String fileUrl) throws IOException {
        try { return Paths.get(URI.create(fileUrl)).toAbsolutePath().normalize(); }
        catch (Exception ex) {
            String stripped = fileUrl.substring("file:".length());
            while (stripped.startsWith("/") && stripped.length() > 3 && stripped.charAt(2) == ':') stripped = stripped.substring(1);
            try { return Paths.get(stripped).toAbsolutePath().normalize(); }
            catch (Exception ex2) { throw new IOException("Invalid file:// URL: " + fileUrl, ex); }
        }
    }

    public static String downloadHttpsToFile(String urlString, Path dest, String expectedSha256) throws IOException {
        return downloadHttpsToFile(urlString, dest, expectedSha256, DEFAULT_OPENER);
    }

    static String downloadHttpsToFile(String urlString, Path dest, String expectedSha256, ConnectionOpener opener) throws IOException {
        String normalizedExpected = isBlank(expectedSha256) ? null : normalizeSha256(expectedSha256);
        HttpURLConnection conn = openHttpsFollowingRedirects(urlString, opener, 10000, 25000, "ai4j-cli-plugin-manager/2.8", null);
        boolean verified = false;
        try {
            MessageDigest digest = newSha256Digest();
            try (InputStream in = new BufferedInputStream(conn.getInputStream()); OutputStream out = Files.newOutputStream(dest)) {
                byte[] buf = new byte[8192];
                long totalBytes = 0L;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if ((totalBytes += n) > MAX_DOWNLOAD_BYTES) {
                        throw new IOException("Download exceeded safety limit (" + MAX_DOWNLOAD_BYTES + " bytes): " + urlString);
                    }
                    digest.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }
            String actualSha256 = toLowerHex(digest.digest());
            if (normalizedExpected != null) assertSha256Matches(actualSha256, normalizedExpected, String.valueOf(dest.getFileName()));
            verified = true;
            return actualSha256;
        } finally {
            conn.disconnect();
            if (!verified) deleteQuietly(dest);
        }
    }

    public static byte[] readRegistryBytes(String urlString) throws IOException {
        return readRegistryBytes(urlString, DEFAULT_OPENER);
    }

    static byte[] readRegistryBytes(String urlString, ConnectionOpener opener) throws IOException {
        String trimmed = validateRegistryUrl(urlString);
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("file:")) {
            Path filePath = resolveFileUrlToPath(trimmed);
            if (!Files.isRegularFile(filePath)) throw new IOException("Local registry file not found: " + filePath);
            if (Files.size(filePath) > MAX_REGISTRY_JSON_BYTES) throw new IOException("Registry file exceeds safety limit (" + MAX_REGISTRY_JSON_BYTES + " bytes)");
            return Files.readAllBytes(filePath);
        }
        HttpURLConnection conn = openHttpsFollowingRedirects(trimmed, opener, 8000, 15000, "ai4j-cli-plugin-registry/2.8", "application/json");
        try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0L;
            int n;
            while ((n = in.read(buf)) >= 0) {
                if ((total += n) > MAX_REGISTRY_JSON_BYTES) throw new IOException("Registry JSON exceeded safety limit (" + MAX_REGISTRY_JSON_BYTES + " bytes)");
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openHttpsFollowingRedirects(String urlString, ConnectionOpener opener,
                                                                 int connectTimeoutMs, int readTimeoutMs,
                                                                 String userAgent, String accept) throws IOException {
        ConnectionOpener effectiveOpener = opener == null ? DEFAULT_OPENER : opener;
        String current = requireHttpsUrl(urlString);
        for (int redirect = 0; redirect < MAX_REDIRECTS; redirect++) {
            URL url = new URL(requireHttpsUrl(current));
            HttpURLConnection conn = effectiveOpener.open(url);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", userAgent);
            if (accept != null) conn.setRequestProperty("Accept", accept);
            int status = conn.getResponseCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (isBlank(loc)) throw new IOException("Redirect without Location header from " + current);
                URL nextUrl = new URL(url, loc.trim());
                if (!"https".equalsIgnoreCase(nextUrl.getProtocol())) {
                    throw new SecurityException("Blocked insecure redirect downgrade from https:// to "
                            + nextUrl.getProtocol() + ":// (" + nextUrl + ")");
                }
                current = nextUrl.toString();
                continue;
            }
            if (status < 200 || status >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + status + " fetching " + current);
            }
            return conn;
        }
        throw new IOException("Too many redirects fetching " + urlString);
    }

    public static String normalizeSha256(String rawSha256) {
        if (isBlank(rawSha256)) throw new IllegalArgumentException("SHA-256 digest is required");
        String normalized = rawSha256.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256:")) normalized = normalized.substring("sha256:".length()).trim();
        if (!SHA256_HEX.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Invalid SHA-256 digest (expected 64 hex chars): " + rawSha256);
        }
        return normalized;
    }

    public static String computeSha256(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) throw new IOException("Plugin artifact file does not exist: " + file);
        MessageDigest digest = newSha256Digest();
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) digest.update(buf, 0, n);
        }
        return toLowerHex(digest.digest());
    }

    public static String computeDirectorySha256(final Path rootDir) throws IOException {
        if (rootDir == null || !Files.isDirectory(rootDir)) throw new IOException("Plugin directory does not exist: " + rootDir);
        List<Path> files = new ArrayList<Path>();
        collectRegularFiles(rootDir, files);
        Collections.sort(files, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                return relPath(rootDir, a).compareTo(relPath(rootDir, b));
            }
        });
        MessageDigest digest = newSha256Digest();
        byte[] buf = new byte[8192];
        for (Path file : files) {
            digest.update(relPath(rootDir, file).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                int n;
                while ((n = in.read(buf)) >= 0) digest.update(buf, 0, n);
            }
            digest.update((byte) 0);
        }
        return toLowerHex(digest.digest());
    }

    private static void collectRegularFiles(Path dir, List<Path> out) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                if (Files.isDirectory(entry)) collectRegularFiles(entry, out);
                else if (Files.isRegularFile(entry)) out.add(entry);
            }
        }
    }

    private static String relPath(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    public static String verifySha256(Path file, String expectedSha256) throws IOException {
        String actual = computeSha256(file);
        assertSha256Matches(actual, normalizeSha256(expectedSha256), file == null ? "artifact" : String.valueOf(file.getFileName()));
        return actual;
    }

    public static String verifyDirectorySha256(Path rootDir, String expectedSha256) throws IOException {
        String actual = computeDirectorySha256(rootDir);
        assertSha256Matches(actual, normalizeSha256(expectedSha256), rootDir == null ? "classes" : String.valueOf(rootDir.getFileName()));
        return actual;
    }

    public static List<String> resolveDeclaredPermissions(PluginPackageSpec spec, boolean hasJavaCode, boolean hasScript) {
        Set<String> perms = new LinkedHashSet<String>();
        if (spec != null) {
            for (String p : spec.getPermissions()) {
                if (!isBlank(p)) perms.add(p.trim());
            }
            if (hasJavaCode || !isBlank(spec.getJavaSource()) || !isBlank(spec.getJar())) perms.add(PERM_JVM_CLASSLOAD);
            if (hasScript || !isBlank(spec.getScript())) perms.add(PERM_PROCESS_EXEC);
            for (String cap : spec.getCapabilities()) {
                if ("TOOL".equalsIgnoreCase(cap)) perms.add(PERM_TOOL_REGISTER);
                else if ("COMMAND".equalsIgnoreCase(cap)) perms.add(PERM_COMMAND_REGISTER);
                else if ("SKILL".equalsIgnoreCase(cap)) perms.add(PERM_SKILL_INJECT);
                else if ("UI_SLOT".equalsIgnoreCase(cap)) perms.add(PERM_UI_TUI_SLOT);
                else if ("GUI_SLOT".equalsIgnoreCase(cap)) perms.add(PERM_UI_GUI_SLOT);
            }
            if (!isBlank(spec.getTuiSlot())) perms.add(PERM_UI_TUI_SLOT);
            if (!isBlank(spec.getGuiEntry()) || !spec.getGuiSlots().isEmpty()) perms.add(PERM_UI_GUI_SLOT);
            if (!spec.getSkills().isEmpty()) perms.add(PERM_SKILL_INJECT);
            if (!spec.getCommands().isEmpty()) perms.add(PERM_COMMAND_REGISTER);
        }
        return new ArrayList<String>(perms);
    }

    public static boolean isFirstPartyTrusted(PluginPackageSpec spec) {
        if (spec == null) return false;
        String sourceType = trimToNull(spec.getSourceType());
        String source = trimToNull(spec.getSource());
        String tier = trimToNull(spec.getTrustTier());
        if ("marketplace".equals(sourceType) && source != null && source.startsWith("marketplace:")) {
            return tier == null || "official".equals(tier);
        }
        return "creator".equals(sourceType) && source != null && source.startsWith("creator:")
                && (tier == null || "creator".equals(tier));
    }

    static void prepareAndVerifyStagedInstall(PluginPackageSpec spec, Path payloadDir, Path stagedJarPath,
                                              String source, String sourceType, String expectedSha256,
                                              boolean pinAlreadyVerified, boolean hasJavaCode, boolean hasScript,
                                              boolean trustConfirmed) throws IOException {
        String manifestDeclaredSha256 = trimToNull(spec.getSha256());
        if (!isBlank(expectedSha256) && !pinAlreadyVerified) {
            if (stagedJarPath != null) verifySha256(stagedJarPath, expectedSha256);
            else verifyDirectorySha256(payloadDir, expectedSha256);
        }
        if (manifestDeclaredSha256 != null && stagedJarPath != null) {
            verifySha256(stagedJarPath, manifestDeclaredSha256);
        }
        spec.setSource(source);
        spec.setSourceType(sourceType);
        spec.setTrustTier("local".equals(sourceType) ? "local" : "third-party");
        spec.setTrustConfirmed(trustConfirmed);
        spec.setPermissions(resolveDeclaredPermissions(spec, hasJavaCode, hasScript));
        requireInstallTrustConfirmation(spec, hasJavaCode, hasScript, trustConfirmed);
    }

    static void populateInstalledMetadata(Path targetDir, PluginPackageSpec spec, Path jarPath,
                                          Path classesDir, boolean hasJava, boolean hasScript) throws IOException {
        if (jarPath != null && Files.isRegularFile(jarPath)) spec.setSha256(computeSha256(jarPath));
        else if (classesDir != null && Files.isDirectory(classesDir)) spec.setSha256(computeDirectorySha256(classesDir));
        else if (hasScript) {
            Path scriptFile = targetDir.resolve(spec.getScript()).normalize();
            if (scriptFile.startsWith(targetDir) && Files.isRegularFile(scriptFile)) spec.setSha256(computeSha256(scriptFile));
        }
        spec.setPermissions(resolveDeclaredPermissions(spec, hasJava, hasScript));
    }

    public static void requireInstallTrustConfirmation(PluginPackageSpec spec, boolean hasJavaCode,
                                                       boolean hasScript, boolean trustConfirmed) {
        if ((!hasJavaCode && !hasScript) || trustConfirmed || isFirstPartyTrusted(spec)) return;
        throw new SecurityException(unconfirmedTrustMessage(spec));
    }

    public static void requireLoadTrustConfirmation(PluginPackageSpec spec) {
        if (spec == null) throw new SecurityException("Plugin manifest is required before loading into URLClassLoader.");
        if (!isFirstPartyTrusted(spec) && !spec.isTrustConfirmed()) throw new SecurityException(unconfirmedTrustMessage(spec));
    }

    public static void verifyBeforeClassLoad(PluginPackageSpec spec, Path jarPath, Path classesDir) throws IOException {
        requireLoadTrustConfirmation(spec);
        if (jarPath != null && Files.isRegularFile(jarPath)) {
            if (classesDir != null && Files.isDirectory(classesDir)) {
                throw new SecurityException("Unexpected unverified classes/ directory alongside JAR for plugin '" + spec.getId() + "'; refusing to load into URLClassLoader.");
            }
            if (isBlank(spec.getSha256())) {
                throw new SecurityException("Missing SHA-256 digest in manifest for plugin JAR '" + spec.getId() + "'; refusing to load unverified JAR into URLClassLoader.");
            }
            verifySha256(jarPath, spec.getSha256());
        } else if (classesDir != null && Files.isDirectory(classesDir)) {
            if (isBlank(spec.getSha256())) {
                throw new SecurityException("Missing SHA-256 digest in manifest for compiled plugin '" + spec.getId() + "'; refusing to load unverified classes into URLClassLoader.");
            }
            verifyDirectorySha256(classesDir, spec.getSha256());
        }
    }

    public static void verifyScriptBeforeLoad(Path scriptFile, PluginPackageSpec spec) throws IOException {
        requireLoadTrustConfirmation(spec);
        if (scriptFile != null && Files.isRegularFile(scriptFile) && !isBlank(spec.getSha256())
                && isBlank(spec.getJar()) && isBlank(spec.getJavaSource())) {
            verifySha256(scriptFile, spec.getSha256());
        }
    }

    static String unconfirmedTrustMessage(PluginPackageSpec spec) {
        String id = spec == null ? "unknown" : spec.getId();
        String source = spec == null ? "unknown" : spec.getSource();
        List<String> perms = spec == null ? Collections.<String>emptyList() : spec.getPermissions();
        return "Refusing to compile or load unconfirmed third-party Java/executable plugin '" + id + "' (source=" + source
                + ", permissions=" + perms + "). Re-run with trustConfirmed=true after verifying the plugin source and SHA-256 digest.";
    }

    static void applySecurityMetadataFromJson(PluginPackageSpec spec, ObjectNode obj) {
        if (spec == null || obj == null) return;
        ObjectNode sec = CliJson.getObject(obj, "security");
        String sha = trimToNull(CliJson.getString(obj, "sha256"));
        if (sha == null && sec != null) sha = trimToNull(CliJson.getString(sec, "sha256"));
        spec.setSha256(sha);
        Set<String> perms = new LinkedHashSet<String>();
        readStringsInto(CliJson.getArray(obj, "permissions"), perms);
        if (sec != null) readStringsInto(CliJson.getArray(sec, "permissions"), perms);
        spec.setPermissions(new ArrayList<String>(perms));
        JsonNode trustNode = obj.get("trustConfirmed");
        if (trustNode == null && sec != null) trustNode = sec.get("trustConfirmed");
        spec.setTrustConfirmed(trustNode != null && trustNode.asBoolean(false));
        String tier = trimToNull(CliJson.getString(obj, "trustTier"));
        if (tier == null && sec != null) tier = trimToNull(CliJson.getString(sec, "trustTier"));
        spec.setTrustTier(tier);
    }

    static void writeSecurityMetadataToMap(PluginPackageSpec spec, Map<String, Object> map) {
        if (spec == null || map == null) return;
        if (!isBlank(spec.getSha256())) map.put("sha256", spec.getSha256());
        map.put("permissions", new ArrayList<String>(spec.getPermissions()));
        map.put("trustConfirmed", Boolean.valueOf(spec.isTrustConfirmed()));
        if (!isBlank(spec.getTrustTier())) map.put("trustTier", spec.getTrustTier());
    }

    private static void assertSha256Matches(String actualLowerHex, String expectedLowerHex, String label) {
        if (!MessageDigest.isEqual(actualLowerHex.getBytes(StandardCharsets.US_ASCII), expectedLowerHex.getBytes(StandardCharsets.US_ASCII))) {
            throw new SecurityException("SHA-256 integrity verification failed for " + label
                    + ": expected=" + expectedLowerHex + ", actual=" + actualLowerHex);
        }
    }

    private static MessageDigest newSha256Digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("JVM is missing SHA-256 MessageDigest", ex); }
    }

    private static String toLowerHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xff;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private static void readStringsInto(ArrayNode arr, Set<String> target) {
        if (arr == null) return;
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            if (n != null && n.isTextual() && !isBlank(n.asText())) target.add(n.asText().trim());
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) { try { Files.deleteIfExists(path); } catch (IOException ignored) {} }
    }

    private static boolean isBlank(String value) { return value == null || value.trim().isEmpty(); }
    private static String trimToNull(String value) { return value == null || value.trim().isEmpty() ? null : value.trim(); }
}
