package io.github.lnyocly.ai4j.cli.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Live OS system proxy prober supporting macOS ({@code scutil --proxy}),
 * Windows Internet Settings registry, and Unix proxy environment variables.
 */
final class SystemProxyProber {

    private SystemProxyProber() {
    }

    static DynamicProxyManager.SystemProxySnapshot probeLiveOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            DynamicProxyManager.SystemProxySnapshot mac = probeMacOsScutil();
            if (mac.hasProxy()) {
                return mac;
            }
        } else if (os.contains("win")) {
            DynamicProxyManager.SystemProxySnapshot win = probeWindowsRegistry();
            if (win.hasProxy()) {
                return win;
            }
        }
        return probeEnvironmentVariables();
    }

    static DynamicProxyManager.SystemProxySnapshot probeMacOsScutil() {
        List<String> lines = runQuickCommand("scutil", "--proxy");
        if (lines.isEmpty()) {
            return DynamicProxyManager.SystemProxySnapshot.EMPTY;
        }
        return parseMacScutilOutput(lines);
    }

    static DynamicProxyManager.SystemProxySnapshot parseMacScutilOutput(List<String> lines) {
        Map<String, String> kv = new LinkedHashMap<String, String>();
        StringBuilder exceptions = new StringBuilder();
        boolean inExceptions = false;
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String line = raw.trim();
            if (line.startsWith("ExceptionsList")) {
                inExceptions = true;
                continue;
            }
            if (inExceptions) {
                if (line.startsWith("}")) {
                    inExceptions = false;
                    continue;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String val = line.substring(colon + 1).trim();
                    if (!val.isEmpty()) {
                        if (exceptions.length() > 0) {
                            exceptions.append(',');
                        }
                        exceptions.append(val);
                    }
                }
                continue;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                kv.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
            }
        }
        DynamicProxyManager.ParsedProxyEndpoint http = null;
        if ("1".equals(kv.get("HTTPEnable")) && !DynamicProxyManager.isBlank(kv.get("HTTPProxy"))) {
            http = DynamicProxyManager.ParsedProxyEndpoint.of("http", kv.get("HTTPProxy"), parsePort(kv.get("HTTPPort"), 80));
        }
        DynamicProxyManager.ParsedProxyEndpoint https = null;
        if ("1".equals(kv.get("HTTPSEnable")) && !DynamicProxyManager.isBlank(kv.get("HTTPSProxy"))) {
            https = DynamicProxyManager.ParsedProxyEndpoint.of("http", kv.get("HTTPSProxy"), parsePort(kv.get("HTTPSPort"), 443));
        }
        DynamicProxyManager.ParsedProxyEndpoint socks = null;
        if ("1".equals(kv.get("SOCKSEnable")) && !DynamicProxyManager.isBlank(kv.get("SOCKSProxy"))) {
            socks = DynamicProxyManager.ParsedProxyEndpoint.of("socks5", kv.get("SOCKSProxy"), parsePort(kv.get("SOCKSPort"), 1080));
        }
        if (http == null && https == null && socks == null) {
            return DynamicProxyManager.SystemProxySnapshot.EMPTY;
        }
        return new DynamicProxyManager.SystemProxySnapshot("macos-scutil", http, https, socks, exceptions.toString());
    }

    static DynamicProxyManager.SystemProxySnapshot probeWindowsRegistry() {
        List<String> lines = runQuickCommand("reg", "query",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings");
        if (lines.isEmpty()) {
            return DynamicProxyManager.SystemProxySnapshot.EMPTY;
        }
        return parseWindowsRegistryOutput(lines);
    }

    static DynamicProxyManager.SystemProxySnapshot parseWindowsRegistryOutput(List<String> lines) {
        boolean enabled = false;
        String server = null;
        String override = null;
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String line = raw.trim();
            if (line.startsWith("ProxyEnable")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 3) {
                    String val = parts[parts.length - 1].trim().toLowerCase(Locale.ROOT);
                    enabled = "0x1".equals(val) || "1".equals(val);
                }
            } else if (line.startsWith("ProxyServer")) {
                int idx = line.indexOf("REG_SZ");
                if (idx > 0) {
                    server = line.substring(idx + "REG_SZ".length()).trim();
                }
            } else if (line.startsWith("ProxyOverride")) {
                int idx = line.indexOf("REG_SZ");
                if (idx > 0) {
                    override = line.substring(idx + "REG_SZ".length()).trim();
                }
            }
        }
        if (!enabled || DynamicProxyManager.isBlank(server)) {
            return DynamicProxyManager.SystemProxySnapshot.EMPTY;
        }
        DynamicProxyManager.ParsedProxyEndpoint http = null;
        DynamicProxyManager.ParsedProxyEndpoint https = null;
        DynamicProxyManager.ParsedProxyEndpoint socks = null;
        if (server.contains("=")) {
            for (String seg : server.split(";")) {
                int eq = seg.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = seg.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String v = seg.substring(eq + 1).trim();
                if ("http".equals(k)) {
                    http = DynamicProxyManager.ParsedProxyEndpoint.parse(v.contains("://") ? v : "http://" + v);
                } else if ("https".equals(k)) {
                    https = DynamicProxyManager.ParsedProxyEndpoint.parse(v.contains("://") ? v : "http://" + v);
                } else if (k.startsWith("socks")) {
                    socks = DynamicProxyManager.ParsedProxyEndpoint.parse(v.contains("://") ? v : "socks5://" + v);
                }
            }
        } else {
            DynamicProxyManager.ParsedProxyEndpoint ep = DynamicProxyManager.ParsedProxyEndpoint.parse(
                    server.contains("://") ? server : "http://" + server);
            http = ep;
            https = ep;
        }
        if (http == null && https == null && socks == null) {
            return DynamicProxyManager.SystemProxySnapshot.EMPTY;
        }
        String bypass = override == null ? "" : override.replace("<local>", "localhost,127.0.0.1");
        return new DynamicProxyManager.SystemProxySnapshot("windows-registry", http, https, socks, bypass);
    }

    static DynamicProxyManager.SystemProxySnapshot probeEnvironmentVariables() {
        String httpsRaw = firstEnv("HTTPS_PROXY", "https_proxy");
        String httpRaw = firstEnv("HTTP_PROXY", "http_proxy");
        String allRaw = firstEnv("ALL_PROXY", "all_proxy");
        String noProxy = firstEnv("NO_PROXY", "no_proxy");
        DynamicProxyManager.ParsedProxyEndpoint http = DynamicProxyManager.isBlank(httpRaw) ? null : DynamicProxyManager.ParsedProxyEndpoint.parse(httpRaw);
        DynamicProxyManager.ParsedProxyEndpoint https = DynamicProxyManager.isBlank(httpsRaw) ? null : DynamicProxyManager.ParsedProxyEndpoint.parse(httpsRaw);
        DynamicProxyManager.ParsedProxyEndpoint all = DynamicProxyManager.isBlank(allRaw) ? null : DynamicProxyManager.ParsedProxyEndpoint.parse(allRaw);
        if (http == null && https == null && all == null) {
            return DynamicProxyManager.SystemProxySnapshot.EMPTY;
        }
        return new DynamicProxyManager.SystemProxySnapshot("env", http, https, all, noProxy == null ? "" : noProxy);
    }

    private static String firstEnv(String... names) {
        for (String name : names) {
            String val = System.getenv(name);
            if (!DynamicProxyManager.isBlank(val)) {
                return val.trim();
            }
        }
        return null;
    }

    private static List<String> runQuickCommand(String... command) {
        List<String> lines = new ArrayList<String>();
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            proc = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            }
            proc.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Collections.emptyList();
        } catch (IOException | RuntimeException ignored) {
            return Collections.emptyList();
        } finally {
            if (proc != null) {
                proc.destroyForcibly();
            }
        }
        return lines;
    }

    private static int parsePort(String raw, int fallback) {
        if (DynamicProxyManager.isBlank(raw)) {
            return fallback;
        }
        try {
            int p = Integer.parseInt(raw.trim());
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
