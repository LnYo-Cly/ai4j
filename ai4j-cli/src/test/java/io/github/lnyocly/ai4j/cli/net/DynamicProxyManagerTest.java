package io.github.lnyocly.ai4j.cli.net;

import okhttp3.OkHttpClient;
import org.junit.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DynamicProxyManagerTest {

    @Test
    public void shouldSwitchFromSystemProxyToDirectImmediatelyAfterRefreshOnRetry() {
        DynamicProxyManager mgr = new DynamicProxyManager();
        final AtomicReference<DynamicProxyManager.SystemProxySnapshot> liveSystem =
                new AtomicReference<DynamicProxyManager.SystemProxySnapshot>(
                        new DynamicProxyManager.SystemProxySnapshot(
                                "test",
                                DynamicProxyManager.ParsedProxyEndpoint.of("http", "127.0.0.1", 10809),
                                DynamicProxyManager.ParsedProxyEndpoint.of("http", "127.0.0.1", 10809),
                                null,
                                "localhost,127.0.0.1"
                        )
                );
        final AtomicInteger probeCount = new AtomicInteger(0);
        mgr.setSystemProxyProbeForTests(new DynamicProxyManager.SystemProxyProbe() {
            @Override
            public DynamicProxyManager.SystemProxySnapshot probe() {
                probeCount.incrementAndGet();
                return liveSystem.get();
            }
        }, 60_000L);

        URI apiUri = URI.create("https://api.openai.com/v1/responses");
        Proxy initial = mgr.resolveJavaProxy(DynamicProxyManager.Scope.MODEL, apiUri);
        assertEquals(Proxy.Type.HTTP, initial.type());
        assertEquals(10809, ((InetSocketAddress) initial.address()).getPort());

        // Loopback must always bypass proxy even when proxy is enabled
        assertEquals(Proxy.NO_PROXY, mgr.resolveJavaProxy(DynamicProxyManager.Scope.MODEL, URI.create("http://127.0.0.1:11434/api/chat")));

        // User turns off system proxy while daemon is running; cache TTL has not expired yet,
        // but retry triggers refreshNetworkEnvironment() which invalidates cache and evicts pools.
        OkHttpClient client = mgr.applyTo(new OkHttpClient.Builder(), DynamicProxyManager.Scope.MODEL).build();
        mgr.registerClient(client);
        liveSystem.set(DynamicProxyManager.SystemProxySnapshot.EMPTY);

        mgr.refreshNetworkEnvironment();
        Proxy afterRetryRefresh = mgr.resolveJavaProxy(DynamicProxyManager.Scope.MODEL, apiUri);
        assertEquals(Proxy.NO_PROXY, afterRetryRefresh);
        assertTrue(probeCount.get() >= 2);
    }

    @Test
    public void shouldSupportGlobalAndPerScopeCustomOrDirectOverrides() {
        DynamicProxyManager mgr = new DynamicProxyManager();
        mgr.setSystemProxyProbeForTests(new DynamicProxyManager.SystemProxyProbe() {
            @Override
            public DynamicProxyManager.SystemProxySnapshot probe() {
                return new DynamicProxyManager.SystemProxySnapshot(
                        "test",
                        DynamicProxyManager.ParsedProxyEndpoint.of("http", "127.0.0.1", 7890),
                        DynamicProxyManager.ParsedProxyEndpoint.of("http", "127.0.0.1", 7890),
                        null,
                        ""
                );
            }
        }, 3000L);

        Map<String, Object> saved = new LinkedHashMap<String, Object>();
        saved.put("id", "clash-socks");
        saved.put("name", "Clash SOCKS");
        saved.put("url", "socks5://127.0.0.1:7891");

        Map<String, Object> cfg = new LinkedHashMap<String, Object>();
        cfg.put("mode", "auto");
        cfg.put("pluginDownloadMode", "direct");
        cfg.put("appUpdateMode", "custom");
        cfg.put("appUpdateProxyId", "clash-socks");
        cfg.put("savedProxies", Collections.singletonList(saved));
        mgr.configureFromSection(cfg);

        URI gh = URI.create("https://github.com/LnYo-Cly/ai4j/releases");
        Proxy modelProxy = mgr.resolveJavaProxy(DynamicProxyManager.Scope.MODEL, gh);
        assertEquals(Proxy.Type.HTTP, modelProxy.type());
        assertEquals(7890, ((InetSocketAddress) modelProxy.address()).getPort());

        // Plugin download explicitly forced direct
        assertEquals(Proxy.NO_PROXY, mgr.resolveJavaProxy(DynamicProxyManager.Scope.PLUGIN_DOWNLOAD, gh));

        // App update uses saved SOCKS5 proxy
        Proxy updateProxy = mgr.resolveJavaProxy(DynamicProxyManager.Scope.APP_UPDATE, gh);
        assertEquals(Proxy.Type.SOCKS, updateProxy.type());
        assertEquals(7891, ((InetSocketAddress) updateProxy.address()).getPort());
    }

    @Test
    public void shouldParseMacScutilAndWindowsRegistryProxyOutputs() {
        List<String> macLines = Arrays.asList(
                "<dictionary> {",
                "  ExceptionsList : <array> {",
                "    0 : *.local",
                "    1 : 169.254/16",
                "  }",
                "  HTTPEnable : 1",
                "  HTTPPort : 10809",
                "  HTTPProxy : 127.0.0.1",
                "  HTTPSEnable : 1",
                "  HTTPSPort : 10809",
                "  HTTPSProxy : 127.0.0.1",
                "}"
        );
        DynamicProxyManager.SystemProxySnapshot mac = DynamicProxyManager.parseMacScutilOutput(macLines);
        assertTrue(mac.hasProxy());
        assertEquals("http://127.0.0.1:10809", mac.displayUrl());

        List<String> winEnabled = Arrays.asList(
                "HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings",
                "    ProxyEnable    REG_DWORD    0x1",
                "    ProxyServer    REG_SZ    127.0.0.1:10809",
                "    ProxyOverride    REG_SZ    localhost;127.*;<local>"
        );
        DynamicProxyManager.SystemProxySnapshot win = DynamicProxyManager.parseWindowsRegistryOutput(winEnabled);
        assertTrue(win.hasProxy());
        assertEquals("http://127.0.0.1:10809", win.displayUrl());
        assertNotNull(win.resolveForUri(URI.create("https://api.openai.com")));

        List<String> winDisabled = Arrays.asList(
                "    ProxyEnable    REG_DWORD    0x0",
                "    ProxyServer    REG_SZ    127.0.0.1:10809"
        );
        DynamicProxyManager.SystemProxySnapshot winOff = DynamicProxyManager.parseWindowsRegistryOutput(winDisabled);
        assertFalse(winOff.hasProxy());
        assertNull(winOff.displayUrl());
    }
}
