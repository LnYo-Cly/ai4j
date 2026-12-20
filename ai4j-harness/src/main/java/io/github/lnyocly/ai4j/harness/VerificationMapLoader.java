package io.github.lnyocly.ai4j.harness;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Parses a declarative {@code verification-map.yaml} document into a
 * {@link VerificationMapSpec}. The loader only converts opaque strings and
 * lists; it performs no filesystem discovery beyond the supplied path and runs
 * no commands.
 */
public final class VerificationMapLoader {

    private static final String KEY_MODULES = "modules";
    private static final String KEY_GLOBAL_TRIGGERS = "globalTriggers";

    private VerificationMapLoader() {
    }

    public static VerificationMapSpec load(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("verification map path is required");
        }
        try {
            return loadText(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalArgumentException("cannot read verification map: " + file, ex);
        }
    }

    public static VerificationMapSpec loadText(String yamlText) {
        if (yamlText == null || yamlText.trim().isEmpty()) {
            throw new IllegalArgumentException("verification map document is empty");
        }
        Object root;
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setAllowRecursiveKeys(false);
            root = new Yaml(new SafeConstructor(options)).load(yamlText);
        } catch (YAMLException ex) {
            throw new IllegalArgumentException("invalid verification map YAML: " + ex.getMessage(), ex);
        }
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException("verification map must be a YAML mapping");
        }
        Map<?, ?> map = (Map<?, ?>) root;
        VerificationMapSpec.VerificationMapSpecBuilder builder = VerificationMapSpec.builder();
        builder.globalTriggers(stringList(map.get(KEY_GLOBAL_TRIGGERS), KEY_GLOBAL_TRIGGERS));
        List<VerificationMapSpec.Module> modules = new ArrayList<VerificationMapSpec.Module>();
        Object rawModules = map.get(KEY_MODULES);
        if (rawModules != null) {
            if (!(rawModules instanceof List)) {
                throw new IllegalArgumentException("verification map 'modules' must be a list");
            }
            int index = 0;
            for (Object entry : (List<?>) rawModules) {
                modules.add(parseModule(entry, index++));
            }
        }
        builder.modules(modules);
        return builder.build();
    }

    private static VerificationMapSpec.Module parseModule(Object entry, int index) {
        if (!(entry instanceof Map)) {
            throw new IllegalArgumentException("verification map module #" + index + " must be a mapping");
        }
        Map<?, ?> map = (Map<?, ?>) entry;
        String id = trimToNull(map.get("id"));
        if (id == null) {
            throw new IllegalArgumentException("verification map module #" + index + " is missing 'id'");
        }
        String context = "module '" + id + "'";
        List<VerificationSelector> selectors = new ArrayList<VerificationSelector>();
        Object rawSelectors = map.get("selectors");
        if (rawSelectors != null) {
            if (!(rawSelectors instanceof List)) {
                throw new IllegalArgumentException("verification map " + context + " 'selectors' must be a list");
            }
            for (Object rawSelector : (List<?>) rawSelectors) {
                selectors.add(parseSelector(rawSelector, context));
            }
        }
        return VerificationMapSpec.Module.builder()
                .id(id)
                .paths(stringList(map.get("paths"), context + " paths"))
                .contractPaths(stringList(map.get("contractPaths"), context + " contractPaths"))
                .dependsOn(stringList(map.get("dependsOn"), context + " dependsOn"))
                .fastChecks(stringList(map.get("fastChecks"), context + " fastChecks"))
                .selectors(selectors)
                .build();
    }

    private static VerificationSelector parseSelector(Object raw, String context) {
        if (!(raw instanceof Map)) {
            throw new IllegalArgumentException("verification map " + context + " selector must be a mapping");
        }
        Map<?, ?> map = (Map<?, ?>) raw;
        return VerificationSelector.builder()
                .project(trimToNull(map.get("project")))
                .suite(trimToNull(map.get("suite")))
                .layer(trimToNull(map.get("layer")))
                .tags(stringList(map.get("tags"), context + " selector tags"))
                .skipTags(stringList(map.get("skipTags"), context + " selector skipTags"))
                .build();
    }

    private static List<String> stringList(Object raw, String label) {
        List<String> out = new ArrayList<String>();
        if (raw == null) {
            return out;
        }
        if (!(raw instanceof List)) {
            throw new IllegalArgumentException("verification map " + label + " must be a list");
        }
        for (Object item : (List<?>) raw) {
            String value = trimToNull(item);
            if (value != null) {
                out.add(value);
            }
        }
        return out;
    }

    private static String trimToNull(Object value) {
        if (value == null) {
            return null;
        }
        String trimmed = String.valueOf(value).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
