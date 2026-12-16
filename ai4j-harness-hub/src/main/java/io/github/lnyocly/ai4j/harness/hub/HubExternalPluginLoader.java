package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.extension.DiscoveredExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.extension.IsolatedExtensionLoader;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Loads external enterprise auth/directory plugin JARs dropped into the Hub plugins directory
 * (default {@code /opt/ai4j/plugins} in Docker or {@code <data-dir>/plugins} locally) via
 * {@link IsolatedExtensionLoader}.
 */
final class HubExternalPluginLoader implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(HubExternalPluginLoader.class);

    private final Path pluginsDir;
    private final List<IsolatedExtensionLoader> activeLoaders = new ArrayList<IsolatedExtensionLoader>();
    private final List<IdentityProvider> identityProviders = new ArrayList<IdentityProvider>();
    private final List<DirectoryResolver> directoryResolvers = new ArrayList<DirectoryResolver>();
    private final List<Map<String, Object>> pluginSummaries = new ArrayList<Map<String, Object>>();

    HubExternalPluginLoader(Path pluginsDir) {
        this.pluginsDir = pluginsDir == null ? null : pluginsDir.toAbsolutePath().normalize();
        loadFromDirectory();
    }

    static Path resolvePluginsDir(HarnessHubProperties properties) {
        String explicit = properties == null ? null : trimToNull(properties.getPluginsDir());
        if (explicit != null) {
            return Paths.get(explicit).toAbsolutePath().normalize();
        }
        String fromEnv = trimToNull(System.getenv("AI4J_HARNESS_HUB_PLUGINS_DIR"));
        if (fromEnv != null) {
            return Paths.get(fromEnv).toAbsolutePath().normalize();
        }
        return HarnessHubDataSourceConfiguration.resolveDataDir(properties).resolve("plugins");
    }

    Path getPluginsDir() {
        return pluginsDir;
    }

    List<IdentityProvider> getIdentityProviders() {
        return Collections.unmodifiableList(identityProviders);
    }

    List<DirectoryResolver> getDirectoryResolvers() {
        return Collections.unmodifiableList(directoryResolvers);
    }

    List<Map<String, Object>> getPluginSummaries() {
        return Collections.unmodifiableList(pluginSummaries);
    }

    private void loadFromDirectory() {
        if (pluginsDir == null || !Files.isDirectory(pluginsDir)) {
            return;
        }
        List<Path> jars = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(pluginsDir, "*.jar")) {
            for (Path jar : stream) {
                if (Files.isRegularFile(jar)) {
                    jars.add(jar);
                }
            }
        } catch (IOException ex) {
            log.warn("Failed to scan Hub plugins directory '{}': {}", pluginsDir, ex.getMessage());
            return;
        }
        if (jars.isEmpty()) {
            return;
        }
        Collections.sort(jars);
        for (Path jar : jars) {
            loadSingleJar(jar);
        }
    }

    private void loadSingleJar(Path jar) {
        IsolatedExtensionLoader loader = null;
        try {
            loader = new IsolatedExtensionLoader(Collections.singletonList(jar));
            ExtensionRegistry registry = ExtensionRegistry.discover(loader);
            List<DiscoveredExtension> discovered = registry.list();
            if (discovered.isEmpty()) {
                loader.close();
                return;
            }
            for (DiscoveredExtension ext : discovered) {
                ExtensionManifest m = ext.getManifest();
                if (m.hasCapability(ExtensionCapability.AUTH) || m.hasCapability(ExtensionCapability.DIRECTORY)) {
                    registry.enable(m.getId());
                }
            }
            Optional<IdentityProvider> idp = registry.findService(HarnessAuthServiceKeys.IDENTITY_PROVIDER);
            if (idp.isPresent()) {
                identityProviders.add(idp.get());
            }
            Optional<DirectoryResolver> dir = registry.findService(HarnessAuthServiceKeys.DIRECTORY_RESOLVER);
            if (dir.isPresent()) {
                directoryResolvers.add(dir.get());
            }
            for (DiscoveredExtension ext : discovered) {
                ExtensionManifest m = ext.getManifest();
                Map<String, Object> summary = new LinkedHashMap<String, Object>();
                summary.put("id", m.getId());
                summary.put("name", m.getName());
                summary.put("version", m.getVersion());
                summary.put("vendor", m.getVendor());
                Path jarName = jar.getFileName();
                summary.put("jar", jarName == null ? jar.toString() : jarName.toString());
                summary.put("providesAuth", Boolean.valueOf(m.hasCapability(ExtensionCapability.AUTH)));
                summary.put("providesDirectory", Boolean.valueOf(m.hasCapability(ExtensionCapability.DIRECTORY)));
                pluginSummaries.add(Collections.unmodifiableMap(summary));
            }
            activeLoaders.add(loader);
            log.info("[AI4J Harness Hub] Loaded external auth/directory plugin JAR '{}'", jar.getFileName());
        } catch (RuntimeException ex) {
            if (loader != null) {
                loader.close();
            }
            log.warn("Failed to load external plugin JAR '{}': {}", jar, ex.getMessage());
        }
    }

    @Override
    public void destroy() {
        for (IsolatedExtensionLoader loader : activeLoaders) {
            try {
                loader.close();
            } catch (RuntimeException ignored) {
                // Best-effort shutdown cleanup.
            }
        }
        activeLoaders.clear();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
