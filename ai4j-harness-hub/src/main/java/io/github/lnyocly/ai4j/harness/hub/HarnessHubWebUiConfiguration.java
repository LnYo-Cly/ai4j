package io.github.lnyocly.ai4j.harness.hub;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Same-origin Web GUI static hosting and SPA History fallback for compiled {@code ai4j-desktop/dist}.
 *
 * <p>Boot 2/3/4 compatible with zero {@code javax.servlet} or {@code jakarta.servlet} references.
 * Disabled cleanly when {@code --no-ui} or {@code ai4j.harness.hub.ui.enabled=false} is set.</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ai4j.harness.hub.ui", name = "enabled", havingValue = "true", matchIfMissing = true)
public class HarnessHubWebUiConfiguration implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(HarnessHubWebUiConfiguration.class);

    private static final Set<String> STATIC_ASSET_EXTENSIONS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    ".js", ".mjs", ".cjs", ".css", ".map", ".html", ".htm", ".json",
                    ".svg", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".avif", ".ico",
                    ".woff", ".woff2", ".ttf", ".eot", ".otf",
                    ".txt", ".xml", ".wasm", ".pdf", ".webmanifest"
            )));

    private final HarnessHubProperties properties;

    public HarnessHubWebUiConfiguration(HarnessHubProperties properties) {
        this.properties = properties == null ? new HarnessHubProperties() : properties;
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("forward:/index.html");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        List<String> locations = resolveResourceLocations(properties);
        log.info("Hosting same-origin Web GUI from locations: {}", locations);

        registry.addResourceHandler("/**")
                .addResourceLocations(locations.toArray(new String[locations.size()]))
                .resourceChain(true)
                .addResolver(new SpaFallbackResourceResolver());
    }

    static List<String> resolveResourceLocations(HarnessHubProperties properties) {
        List<String> locations = new ArrayList<String>(2);
        String configuredDir = properties != null && properties.getUi() != null
                ? trimToNull(properties.getUi().getStaticDir()) : null;
        if (configuredDir == null) {
            configuredDir = trimToNull(System.getenv("AI4J_HARNESS_HUB_UI_DIR"));
        }
        if (configuredDir != null) {
            Path dir = Paths.get(configuredDir).toAbsolutePath().normalize();
            if (Files.isDirectory(dir)) {
                String uri = dir.toUri().toString();
                if (!uri.endsWith("/")) {
                    uri = uri + "/";
                }
                locations.add(uri);
            } else {
                log.warn("Configured ai4j.harness.hub.ui.static-dir does not exist or is not a directory: {}", dir);
            }
        }
        locations.add("classpath:/static/");
        return locations;
    }

    static boolean isReservedPath(String rawPath) {
        String normalized = normalizePath(rawPath);
        return "api".equals(normalized)
                || normalized.startsWith("api/")
                || "actuator".equals(normalized)
                || normalized.startsWith("actuator/");
    }

    static boolean hasStaticAssetExtension(String rawPath) {
        String normalized = normalizePath(rawPath);
        if (normalized.isEmpty()) {
            return false;
        }
        int lastSlash = normalized.lastIndexOf('/');
        String segment = lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized;
        int dot = segment.lastIndexOf('.');
        if (dot <= 0 || dot >= segment.length() - 1) {
            return false;
        }
        String ext = segment.substring(dot).toLowerCase(Locale.ROOT);
        return STATIC_ASSET_EXTENSIONS.contains(ext);
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String trimmed = rawPath.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static final class SpaFallbackResourceResolver extends PathResourceResolver {

        @Override
        protected Resource getResource(String resourcePath, Resource location) throws IOException {
            if (isReservedPath(resourcePath)) {
                return null;
            }
            String normalized = normalizePath(resourcePath);
            if (!normalized.isEmpty()) {
                Resource requested = location.createRelative(normalized);
                if (isReadableFile(requested)) {
                    return requested;
                }
                if (hasStaticAssetExtension(normalized)) {
                    return null;
                }
            }
            Resource index = location.createRelative("index.html");
            return isReadableFile(index) ? index : null;
        }

        private static boolean isReadableFile(Resource resource) {
            if (resource == null || !resource.exists() || !resource.isReadable()) {
                return false;
            }
            if (resource.isFile()) {
                try {
                    return !resource.getFile().isDirectory();
                } catch (IOException ignored) {
                    return false;
                }
            }
            return true;
        }
    }
}
