package io.github.lnyocly.ai4j.a2ui;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Automated anti-corruption package firewall for {@code ai4j-a2ui} (D4).
 *
 * <p>Enforces acyclic subpackage layering {@code protocol -> catalog -> macro -> express -> rpc -> extension},
 * zero Spring / Servlet / fastjson2 / ai4j-agent / ai4j-platform imports, and confines optional
 * {@code ai4j-extension-api} imports strictly to the {@code extension} subpackage.</p>
 */
public class A2uiPackageDependencyTest {

    private static final String PKG_ROOT = "io/github/lnyocly/ai4j/a2ui/";
    private static final String A2UI_PREFIX = "io.github.lnyocly.ai4j.a2ui.";
    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]+)\\s*;", Pattern.MULTILINE);

    private static final List<String> ORDERED_LAYERS =
            Arrays.asList("protocol", "catalog", "macro", "express", "rpc", "extension");

    private static final List<String> FORBIDDEN_PREFIXES = Arrays.asList(
            "org.springframework.",
            "javax.servlet.",
            "jakarta.servlet.",
            "javax.annotation.",
            "com.alibaba.fastjson",
            "io.github.lnyocly.ai4j.agent.",
            "io.github.lnyocly.ai4j.platform.",
            "io.github.lnyocly.ai4j.web."
    );

    @Test
    public void subpackagesShouldBeStrictlyAcyclicAndRespectLayerOrder() throws Exception {
        Map<String, Set<String>> imports = scanImportsByLayer();
        for (int i = 0; i < ORDERED_LAYERS.size(); i++) {
            String layer = ORDERED_LAYERS.get(i);
            for (String imp : imports.get(layer)) {
                if (!imp.startsWith(A2UI_PREFIX)) {
                    continue;
                }
                String targetLayer = firstSegment(imp.substring(A2UI_PREFIX.length()));
                int targetIndex = ORDERED_LAYERS.indexOf(targetLayer);
                if (targetIndex >= 0) {
                    Assert.assertTrue(
                            "Layering violation: " + layer + " must not depend on higher layer " + targetLayer
                                    + " (via " + imp + ")",
                            targetIndex <= i);
                }
            }
        }
    }

    @Test
    public void coreLayersMustNotImportForbiddenFrameworksOrExtensionApi() throws Exception {
        Map<String, Set<String>> imports = scanImportsByLayer();
        for (String layer : ORDERED_LAYERS) {
            for (String imp : imports.get(layer)) {
                for (String forbidden : FORBIDDEN_PREFIXES) {
                    Assert.assertFalse(
                            "Forbidden import in " + layer + ": " + imp,
                            imp.startsWith(forbidden));
                }
                if (!"extension".equals(layer)) {
                    Assert.assertFalse(
                            "Optional ai4j-extension-api import must stay inside extension package, found in "
                                    + layer + ": " + imp,
                            imp.startsWith("io.github.lnyocly.ai4j.extension."));
                }
            }
        }
    }

    private static Map<String, Set<String>> scanImportsByLayer() throws IOException {
        Map<String, Set<String>> result = new LinkedHashMap<String, Set<String>>();
        for (String layer : ORDERED_LAYERS) {
            Path root = resolveLayerRoot(layer);
            Assert.assertTrue("Expected A2UI layer directory: " + root, Files.isDirectory(root));
            Set<String> layerImports = new LinkedHashSet<String>();
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    layerImports.addAll(extractImports(file));
                }
            }
            result.put(layer, layerImports);
        }
        return result;
    }

    private static Path resolveLayerRoot(String layer) {
        Path fromReactor = Paths.get("ai4j-a2ui/src/main/java", PKG_ROOT, layer);
        if (Files.isDirectory(fromReactor)) {
            return fromReactor;
        }
        return Paths.get("src/main/java", PKG_ROOT, layer);
    }

    private static Set<String> extractImports(Path file) throws IOException {
        String source = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Set<String> imports = new HashSet<String>();
        Matcher matcher = IMPORT_PATTERN.matcher(source);
        while (matcher.find()) {
            imports.add(matcher.group(1));
        }
        return imports;
    }

    private static String firstSegment(String s) {
        int dot = s.indexOf('.');
        return dot < 0 ? s : s.substring(0, dot);
    }
}
