package io.github.lnyocly.ai4j.plugin.easytier;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure Java 8 one-click installer for EasyTier binaries ({@code easytier-core}, {@code easytier-cli},
 * and companion runtime libraries such as {@code wintun.dll}).
 */
public final class EasyTierInstaller {

    public static final String DEFAULT_RELEASES_API = "https://api.github.com/repos/EasyTier/EasyTier/releases/latest";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 90_000;
    private static final int MAX_REDIRECTS = 6;
    private static final Pattern TAG_NAME_PATTERN = Pattern.compile("\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern BROWSER_URL_PATTERN = Pattern.compile("\"browser_download_url\"\\s*:\\s*\"([^\"]+)\"");

    public static final class InstallResult {
        private final String version;
        private final String assetUrl;
        private final Path installDir;
        private final Path coreBinaryPath;
        private final Path cliBinaryPath;

        public InstallResult(String version, String assetUrl, Path installDir, Path coreBinaryPath, Path cliBinaryPath) {
            this.version = version;
            this.assetUrl = assetUrl;
            this.installDir = installDir;
            this.coreBinaryPath = coreBinaryPath;
            this.cliBinaryPath = cliBinaryPath;
        }

        public String getVersion() {
            return version;
        }

        public String getAssetUrl() {
            return assetUrl;
        }

        public Path getInstallDir() {
            return installDir;
        }

        public Path getCoreBinaryPath() {
            return coreBinaryPath;
        }

        public Path getCliBinaryPath() {
            return cliBinaryPath;
        }
    }

    private EasyTierInstaller() {
    }

    public static Path defaultInstallDir() {
        String userHome = System.getProperty("user.home", ".");
        return Paths.get(userHome, ".ai4j", "bin", "easytier").toAbsolutePath().normalize();
    }

    public static String resolvePlatformAssetPrefix(String osName, String osArch) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);

        String normArch;
        if (arch.contains("aarch64") || arch.contains("arm64")) {
            normArch = "aarch64";
        } else if (arch.contains("amd64") || arch.contains("x86_64") || arch.equals("x64")) {
            normArch = "x86_64";
        } else {
            throw new IllegalStateException("Unsupported CPU architecture for automatic EasyTier install: " + osArch);
        }

        if (os.contains("win")) {
            return "easytier-windows-" + ("aarch64".equals(normArch) ? "arm64" : "x86_64");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "easytier-macos-" + normArch;
        }
        if (os.contains("linux")) {
            return "easytier-linux-" + normArch;
        }
        throw new IllegalStateException("Unsupported OS for automatic EasyTier install: " + osName);
    }

    public static InstallResult installLatest(Path targetDir, String explicitDownloadUrl, String mirrorPrefix) throws IOException {
        Path installDir = targetDir == null ? defaultInstallDir() : targetDir.toAbsolutePath().normalize();
        Files.createDirectories(installDir);

        String assetPrefix = resolvePlatformAssetPrefix(
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""));

        String downloadUrl;
        String version = "latest";
        if (explicitDownloadUrl != null && !explicitDownloadUrl.trim().isEmpty()) {
            downloadUrl = explicitDownloadUrl.trim();
        } else {
            String apiJson = fetchText(DEFAULT_RELEASES_API);
            version = extractTagName(apiJson);
            downloadUrl = findAssetUrl(apiJson, assetPrefix);
            if (downloadUrl == null) {
                throw new IOException("No EasyTier release archive matched platform prefix: " + assetPrefix);
            }
            if (mirrorPrefix != null && !mirrorPrefix.trim().isEmpty()) {
                String cleanMirror = mirrorPrefix.trim();
                if (!cleanMirror.endsWith("/")) {
                    cleanMirror = cleanMirror + "/";
                }
                downloadUrl = cleanMirror + downloadUrl;
            }
        }

        Path tempZip = Files.createTempFile("ai4j-easytier-", ".zip");
        try {
            downloadToFile(downloadUrl, tempZip);
            return extractArchive(tempZip, installDir, version, downloadUrl);
        } finally {
            try {
                Files.deleteIfExists(tempZip);
            } catch (IOException ignored) {
                // best-effort cleanup
            }
        }
    }

    static String extractTagName(String releaseJson) {
        if (releaseJson == null) {
            return "latest";
        }
        Matcher m = TAG_NAME_PATTERN.matcher(releaseJson);
        return m.find() ? m.group(1) : "latest";
    }

    static String findAssetUrl(String releaseJson, String assetPrefix) {
        if (releaseJson == null || assetPrefix == null) {
            return null;
        }
        String lowerPrefix = assetPrefix.toLowerCase(Locale.ROOT);
        Matcher m = BROWSER_URL_PATTERN.matcher(releaseJson);
        while (m.find()) {
            String candidate = m.group(1);
            String fileName = candidate.substring(candidate.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (fileName.startsWith(lowerPrefix) && fileName.endsWith(".zip") && !fileName.contains("gui")) {
                return candidate;
            }
        }
        return null;
    }

    static InstallResult extractArchive(Path zipFile, Path installDir, String version, String assetUrl) throws IOException {
        Files.createDirectories(installDir);
        Path corePath = null;
        Path cliPath = null;

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String entryName = entry.getName().replace('\\', '/');
                String baseName = entryName.substring(entryName.lastIndexOf('/') + 1).trim();
                if (baseName.isEmpty() || baseName.contains("..")) {
                    zis.closeEntry();
                    continue;
                }
                if (!shouldExtractFile(baseName)) {
                    zis.closeEntry();
                    continue;
                }
                Path dest = installDir.resolve(baseName).normalize();
                if (!dest.startsWith(installDir)) {
                    throw new IOException("Blocked unsafe zip entry: " + entryName);
                }
                Path tmpDest = installDir.resolve(baseName + ".tmp");
                try (OutputStream out = Files.newOutputStream(tmpDest)) {
                    copyStream(zis, out);
                }
                Files.move(tmpDest, dest, StandardCopyOption.REPLACE_EXISTING);
                File destFile = dest.toFile();
                if (isCoreBinary(baseName)) {
                    destFile.setExecutable(true, false);
                    corePath = dest;
                } else if (isCliBinary(baseName)) {
                    destFile.setExecutable(true, false);
                    cliPath = dest;
                }
                zis.closeEntry();
            }
        }

        if (corePath == null) {
            throw new IOException("EasyTier archive did not contain easytier-core executable");
        }
        return new InstallResult(version, assetUrl, installDir, corePath, cliPath);
    }

    private static boolean shouldExtractFile(String baseName) {
        String lower = baseName.toLowerCase(Locale.ROOT);
        return isCoreBinary(lower)
                || isCliBinary(lower)
                || lower.endsWith(".dll")
                || lower.endsWith(".so")
                || lower.endsWith(".dylib");
    }

    private static boolean isCoreBinary(String baseName) {
        String lower = baseName.toLowerCase(Locale.ROOT);
        return "easytier-core".equals(lower) || "easytier-core.exe".equals(lower);
    }

    private static boolean isCliBinary(String baseName) {
        String lower = baseName.toLowerCase(Locale.ROOT);
        return "easytier-cli".equals(lower) || "easytier-cli.exe".equals(lower);
    }

    private static String fetchText(String urlStr) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr, "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " fetching " + urlStr);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                copyStream(in, out);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadToFile(String urlStr, Path dest) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr, "application/octet-stream");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " downloading " + urlStr);
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream out = Files.newOutputStream(dest)) {
                copyStream(in, out);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openWithRedirects(String initialUrl, String accept) throws IOException {
        String current = initialUrl;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "ai4j-studio-easytier-installer/1.0");
            if (accept != null) {
                conn.setRequestProperty("Accept", accept);
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("Redirect without Location header from " + current);
                }
                current = new URL(new URL(current), location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects downloading " + initialUrl);
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        int read;
        while ((read = in.read(buf)) != -1) {
            out.write(buf, 0, read);
        }
    }
}
