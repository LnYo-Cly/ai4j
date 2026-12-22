package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.VerificationImpactResolver;
import io.github.lnyocly.ai4j.harness.VerificationMapLoader;
import io.github.lnyocly.ai4j.harness.VerificationMapSpec;
import io.github.lnyocly.ai4j.harness.VerificationSelector;
import org.junit.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Guards the contract between the repository {@code verification-map.yaml} and the
 * real {@code da} case files: a selector must match at least one real case, every
 * case must declare {@code covers} (or {@code always_run}), and a case that covers
 * a module's paths must be reachable from that module's selectors. Without this,
 * an impact-routed run silently selects nothing or selects the wrong cases.
 */
public class VerificationMapDaCaseConsistencyTest {

    private static final Path REPO_ROOT = Paths.get("..").toAbsolutePath().normalize();
    private static final List<String> CASE_ROOTS = Arrays.asList("e2e/da", "ai4j-desktop/tests", "scripts/e2e");

    private static final class DaCase {
        final String file;
        final String project;
        final String suite;
        final String layer;
        final List<String> tags;
        final List<String> covers;
        final boolean alwaysRun;

        DaCase(String file, String project, String suite, String layer,
               List<String> tags, List<String> covers, boolean alwaysRun) {
            this.file = file;
            this.project = project;
            this.suite = suite;
            this.layer = layer;
            this.tags = tags;
            this.covers = covers;
            this.alwaysRun = alwaysRun;
        }

        String describe() {
            return file + " (" + project + "/" + suite + "/" + layer + ")";
        }
    }

    private static VerificationMapSpec repositoryMap() {
        Path map = REPO_ROOT.resolve("verification-map.yaml");
        assertTrue("expected repository verification map at " + map.toAbsolutePath(), Files.isRegularFile(map));
        return VerificationMapLoader.load(map);
    }

    private static List<DaCase> repositoryCases() throws IOException {
        List<DaCase> cases = new ArrayList<DaCase>();
        for (String root : CASE_ROOTS) {
            Path dir = REPO_ROOT.resolve(root);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            List<Path> files = new ArrayList<Path>();
            try (Stream<Path> stream = Files.walk(dir)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> {
                            String name = path.getFileName().toString().toLowerCase();
                            return name.endsWith(".yaml") || name.endsWith(".yml");
                        })
                        .forEach(files::add);
            }
            Collections.sort(files);
            for (Path file : files) {
                DaCase parsed = parseCase(file);
                if (parsed != null) {
                    cases.add(parsed);
                }
            }
        }
        assertFalse("expected real da cases under " + CASE_ROOTS, cases.isEmpty());
        return cases;
    }

    @SuppressWarnings("unchecked")
    private static DaCase parseCase(Path file) throws IOException {
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Object root;
        try {
            LoaderOptions options = new LoaderOptions();
            root = new Yaml(new SafeConstructor(options)).load(text);
        } catch (RuntimeException ex) {
            return null;
        }
        if (!(root instanceof Map)) {
            return null;
        }
        Map<String, Object> map = (Map<String, Object>) root;
        if (map.get("project") == null || map.get("steps") == null) {
            return null;
        }
        return new DaCase(
                REPO_ROOT.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/'),
                string(map.get("project")),
                string(map.get("suite")),
                string(map.get("layer")),
                strings(map.get("tags")),
                strings(map.get("covers")),
                Boolean.TRUE.equals(map.get("always_run")));
    }

    private static String string(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<String>();
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                String text = string(item);
                if (text != null) {
                    out.add(text);
                }
            }
        }
        return out;
    }

    private static boolean selectorMatchesCase(VerificationSelector selector, DaCase daCase) {
        if (selector.getProject() != null && !selector.getProject().equals(daCase.project)) {
            return false;
        }
        if (selector.getSuite() != null && !selector.getSuite().equals(daCase.suite)) {
            return false;
        }
        if (selector.getLayer() != null && !selector.getLayer().equals(daCase.layer)) {
            return false;
        }
        if (!selector.getTags().isEmpty()) {
            boolean anyTag = false;
            for (String tag : selector.getTags()) {
                if (daCase.tags.contains(tag)) {
                    anyTag = true;
                    break;
                }
            }
            if (!anyTag) {
                return false;
            }
        }
        for (String skipTag : selector.getSkipTags()) {
            if (daCase.tags.contains(skipTag)) {
                return false;
            }
        }
        return true;
    }

    /** Replaces every wildcard of a glob with a concrete segment so it can be matched as a path. */
    private static String witnessOf(String glob) {
        String witness = glob.replace("**", "probe").replace("*", "probe").replace("?", "p");
        while (witness.endsWith("/")) {
            witness = witness.substring(0, witness.length() - 1);
        }
        return witness;
    }

    private static boolean caseCoversModule(DaCase daCase, VerificationMapSpec.Module module) {
        for (String modulePath : module.getPaths()) {
            for (String coverGlob : daCase.covers) {
                if (VerificationImpactResolver.matchesPath(witnessOf(coverGlob), modulePath)
                        || VerificationImpactResolver.matchesPath(witnessOf(modulePath), coverGlob)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    public void everyMapSelectorMatchesRealCasesThatCoverItsModule() throws Exception {
        VerificationMapSpec map = repositoryMap();
        List<DaCase> cases = repositoryCases();
        List<String> violations = new ArrayList<String>();
        for (VerificationMapSpec.Module module : map.getModules()) {
            for (VerificationSelector selector : module.getSelectors()) {
                boolean matched = false;
                boolean covering = false;
                for (DaCase daCase : cases) {
                    if (!selectorMatchesCase(selector, daCase)) {
                        continue;
                    }
                    matched = true;
                    if (caseCoversModule(daCase, module)) {
                        covering = true;
                    }
                }
                if (!matched) {
                    violations.add("module " + module.getId() + " selector [" + selector.describe()
                            + "] matches no real da case");
                } else if (!covering) {
                    violations.add("module " + module.getId() + " selector [" + selector.describe()
                            + "] matches only cases that do not cover its paths");
                }
            }
        }
        assertTrue("verification-map.yaml selectors must stay real: " + violations, violations.isEmpty());
    }

    @Test
    public void everyRealDaCaseDeclaresCoversOrAlwaysRun() throws Exception {
        List<String> violations = new ArrayList<String>();
        for (DaCase daCase : repositoryCases()) {
            if (daCase.covers.isEmpty() && !daCase.alwaysRun) {
                violations.add(daCase.describe());
            }
        }
        assertTrue("every da case must declare covers or always_run: " + violations, violations.isEmpty());
    }

    @Test
    public void everyCaseCoveringAModuleIsReachableFromThatModulesSelectors() throws Exception {
        VerificationMapSpec map = repositoryMap();
        List<DaCase> cases = repositoryCases();
        List<String> violations = new ArrayList<String>();
        for (VerificationMapSpec.Module module : map.getModules()) {
            for (DaCase daCase : cases) {
                if (!caseCoversModule(daCase, module)) {
                    continue;
                }
                boolean reachable = false;
                for (VerificationSelector selector : module.getSelectors()) {
                    if (selectorMatchesCase(selector, daCase)) {
                        reachable = true;
                        break;
                    }
                }
                if (!reachable) {
                    violations.add("module " + module.getId() + " cannot select " + daCase.describe()
                            + " although the case covers its paths");
                }
            }
        }
        assertTrue("impact routing must be able to reach every covering case: " + violations, violations.isEmpty());
    }
}
