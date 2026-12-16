package io.github.lnyocly.ai4j.plugin.easytier;

import org.junit.Assert;
import org.junit.Test;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class EasyTierInstallerTest {

    @Test
    public void resolvesPlatformAssetPrefixesForMajorDesktopPlatforms() {
        Assert.assertEquals("easytier-windows-x86_64", EasyTierInstaller.resolvePlatformAssetPrefix("Windows 11", "amd64"));
        Assert.assertEquals("easytier-windows-arm64", EasyTierInstaller.resolvePlatformAssetPrefix("Windows 11", "aarch64"));
        Assert.assertEquals("easytier-macos-aarch64", EasyTierInstaller.resolvePlatformAssetPrefix("Mac OS X", "aarch64"));
        Assert.assertEquals("easytier-macos-x86_64", EasyTierInstaller.resolvePlatformAssetPrefix("Mac OS X", "x86_64"));
        Assert.assertEquals("easytier-linux-x86_64", EasyTierInstaller.resolvePlatformAssetPrefix("Linux", "amd64"));
        Assert.assertEquals("easytier-linux-aarch64", EasyTierInstaller.resolvePlatformAssetPrefix("Linux", "aarch64"));
    }

    @Test
    public void parsesLatestReleaseAssetAndExtractsBinariesSafely() throws Exception {
        String sampleJson = "{\"tag_name\":\"v2.2.4\",\"assets\":["
                + "{\"browser_download_url\":\"https://github.com/EasyTier/EasyTier/releases/download/v2.2.4/easytier-gui-windows-x86_64-v2.2.4.zip\"},"
                + "{\"browser_download_url\":\"https://github.com/EasyTier/EasyTier/releases/download/v2.2.4/easytier-windows-x86_64-v2.2.4.zip\"}"
                + "]}";
        Assert.assertEquals("v2.2.4", EasyTierInstaller.extractTagName(sampleJson));
        Assert.assertEquals(
                "https://github.com/EasyTier/EasyTier/releases/download/v2.2.4/easytier-windows-x86_64-v2.2.4.zip",
                EasyTierInstaller.findAssetUrl(sampleJson, "easytier-windows-x86_64"));

        Path tempRoot = Files.createTempDirectory("ai4j-easytier-installer-test-");
        try {
            Path zipPath = tempRoot.resolve("sample.zip");
            try (OutputStream fos = Files.newOutputStream(zipPath);
                 ZipOutputStream zos = new ZipOutputStream(fos)) {
                zos.putNextEntry(new ZipEntry("easytier-windows-x86_64/easytier-core.exe"));
                zos.write("core-bin".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("easytier-windows-x86_64/easytier-cli.exe"));
                zos.write("cli-bin".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("easytier-windows-x86_64/wintun.dll"));
                zos.write("dll-bin".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("easytier-windows-x86_64/README.txt"));
                zos.write("ignore".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }

            Path installDir = tempRoot.resolve("installed");
            EasyTierInstaller.InstallResult res = EasyTierInstaller.extractArchive(
                    zipPath, installDir, "v2.2.4", "https://example.test/easytier.zip");
            Assert.assertEquals("v2.2.4", res.getVersion());
            Assert.assertTrue(Files.isRegularFile(installDir.resolve("easytier-core.exe")));
            Assert.assertTrue(Files.isRegularFile(installDir.resolve("easytier-cli.exe")));
            Assert.assertTrue(Files.isRegularFile(installDir.resolve("wintun.dll")));
            Assert.assertFalse(Files.exists(installDir.resolve("README.txt")));
        } finally {
            Files.walk(tempRoot)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> p.toFile().delete());
        }
    }
}
