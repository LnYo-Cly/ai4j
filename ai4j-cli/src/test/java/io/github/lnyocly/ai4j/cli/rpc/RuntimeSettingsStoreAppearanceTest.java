package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class RuntimeSettingsStoreAppearanceTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    @SuppressWarnings("unchecked")
    public void defaultsExposeSharedAppearanceWithIndependentGuiAndTui() throws Exception {
        Path settingsFile = tmp.newFolder("defaults").toPath().resolve("settings.json");
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);

        Map<String, Object> snap = store.getSnapshot(null, Collections.<Map<String, Object>>emptyList());
        Map<String, Object> values = (Map<String, Object>) snap.get("values");
        Map<String, Object> general = (Map<String, Object>) values.get("general");
        Map<String, Object> appearance = (Map<String, Object>) values.get("appearance");
        assertNotNull(appearance);

        Map<String, Object> gui = (Map<String, Object>) appearance.get("gui");
        Map<String, Object> tui = (Map<String, Object>) appearance.get("tui");
        List<Map<String, Object>> customThemes = (List<Map<String, Object>>) appearance.get("customThemes");

        assertEquals("light", general.get("theme"));
        assertEquals("light", gui.get("mode"));
        assertEquals("ai4j-neutral", gui.get("preset"));
        assertEquals("compact", gui.get("density"));
        assertEquals(Integer.valueOf(50), gui.get("contrast"));
        assertEquals(Integer.valueOf(100), gui.get("zoom"));
        assertEquals(Boolean.FALSE, gui.get("reduceMotion"));

        assertEquals("opencode", tui.get("preset"));
        assertEquals(Boolean.FALSE, tui.get("followGui"));
        assertTrue(customThemes.isEmpty());

        List<Map<String, Object>> sections = (List<Map<String, Object>>) snap.get("sections");
        boolean hasAppearanceSection = false;
        for (Map<String, Object> sec : sections) {
            if ("appearance".equals(sec.get("id"))) {
                hasAppearanceSection = true;
                break;
            }
        }
        assertTrue("sections should include appearance descriptor", hasAppearanceSection);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void legacySettingsWithOnlyGeneralThemeMapsCleanlyToAppearanceGuiMode() throws Exception {
        Path settingsFile = tmp.newFolder("legacy").toPath().resolve("settings.json");
        String legacyJson = "{\n"
                + "  \"revision\": 3,\n"
                + "  \"values\": {\n"
                + "    \"general\": {\n"
                + "      \"theme\": \"dark\",\n"
                + "      \"chatProcessMode\": \"standard\"\n"
                + "    }\n"
                + "  }\n"
                + "}\n";
        Files.write(settingsFile, legacyJson.getBytes(StandardCharsets.UTF_8));

        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);
        Map<String, Object> snap = store.getSnapshot(null, Collections.<Map<String, Object>>emptyList());
        Map<String, Object> values = (Map<String, Object>) snap.get("values");
        Map<String, Object> general = (Map<String, Object>) values.get("general");
        Map<String, Object> appearance = (Map<String, Object>) values.get("appearance");
        Map<String, Object> gui = (Map<String, Object>) appearance.get("gui");
        Map<String, Object> tui = (Map<String, Object>) appearance.get("tui");

        assertEquals("dark", general.get("theme"));
        assertEquals("dark", gui.get("mode"));
        assertEquals("ai4j-neutral", gui.get("preset"));
        assertEquals("compact", gui.get("density"));
        assertEquals("opencode", tui.get("preset"));
        assertEquals(Boolean.FALSE, tui.get("followGui"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void guiAndTuiUpdatesAreIndependentAndPersistAcrossReload() throws Exception {
        Path settingsFile = tmp.newFolder("independent").toPath().resolve("settings.json");
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);

        // 1. Update GUI only
        Map<String, Object> guiPatch = new LinkedHashMap<String, Object>();
        guiPatch.put("mode", "system");
        guiPatch.put("preset", "claude-warm");
        guiPatch.put("density", "comfortable");
        guiPatch.put("contrast", Integer.valueOf(78));
        guiPatch.put("reduceMotion", Boolean.TRUE);
        store.updateSection("appearance", Collections.<String, Object>singletonMap("gui", guiPatch));

        Map<String, Object> afterGui = (Map<String, Object>) ((Map<String, Object>) store
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values"));
        Map<String, Object> appAfterGui = (Map<String, Object>) afterGui.get("appearance");
        assertEquals("system", ((Map<String, Object>) afterGui.get("general")).get("theme"));
        assertEquals("claude-warm", ((Map<String, Object>) appAfterGui.get("gui")).get("preset"));
        assertEquals("opencode", ((Map<String, Object>) appAfterGui.get("tui")).get("preset"));
        assertEquals(Boolean.FALSE, ((Map<String, Object>) appAfterGui.get("tui")).get("followGui"));

        // 2. Update TUI only
        Map<String, Object> tuiPatch = new LinkedHashMap<String, Object>();
        tuiPatch.put("preset", "ai4j-light");
        tuiPatch.put("followGui", Boolean.FALSE);
        store.updateSection("appearance", Collections.<String, Object>singletonMap("tui", tuiPatch));

        // 3. Reload from disk and verify both sides preserved independently
        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        Map<String, Object> values = (Map<String, Object>) reloaded
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values");
        Map<String, Object> appearance = (Map<String, Object>) values.get("appearance");
        Map<String, Object> gui = (Map<String, Object>) appearance.get("gui");
        Map<String, Object> tui = (Map<String, Object>) appearance.get("tui");

        assertEquals("system", gui.get("mode"));
        assertEquals("claude-warm", gui.get("preset"));
        assertEquals("comfortable", gui.get("density"));
        assertEquals(Integer.valueOf(78), gui.get("contrast"));
        assertEquals(Boolean.TRUE, gui.get("reduceMotion"));

        assertEquals("ai4j-light", tui.get("preset"));
        assertEquals(Boolean.FALSE, tui.get("followGui"));

        // 4. Legacy general.theme update mirrors to appearance.gui.mode without touching TUI
        reloaded.updateSection("general", Collections.<String, Object>singletonMap("theme", "dark"));
        Map<String, Object> afterLegacy = (Map<String, Object>) ((Map<String, Object>) reloaded
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values")).get("appearance");
        assertEquals("dark", ((Map<String, Object>) afterLegacy.get("gui")).get("mode"));
        assertEquals("claude-warm", ((Map<String, Object>) afterLegacy.get("gui")).get("preset"));
        assertEquals("ai4j-light", ((Map<String, Object>) afterLegacy.get("tui")).get("preset"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void customThemesSanitizeInvalidEntriesAndClampValues() throws Exception {
        Path settingsFile = tmp.newFolder("custom").toPath().resolve("settings.json");
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);

        Map<String, Object> validTheme = new LinkedHashMap<String, Object>();
        validTheme.put("id", "Nordic Slate");
        validTheme.put("label", "Nordic Slate");
        validTheme.put("variant", "dark");
        validTheme.put("surface", "#10141C");
        validTheme.put("ink", "#E6ECF5");
        validTheme.put("accent", "#5E81AC");
        validTheme.put("contrast", Integer.valueOf(140));
        Map<String, Object> semantics = new LinkedHashMap<String, Object>();
        semantics.put("diffAdded", "#40A02B");
        semantics.put("diffRemoved", "not-a-color");
        semantics.put("skill", "#9B72F2");
        validTheme.put("semanticColors", semantics);

        Map<String, Object> invalidTheme = new LinkedHashMap<String, Object>();
        invalidTheme.put("id", "broken");
        invalidTheme.put("surface", "rgb(0,0,0)");
        invalidTheme.put("ink", "#ffffff");
        invalidTheme.put("accent", "#2563eb");

        Map<String, Object> patch = new LinkedHashMap<String, Object>();
        patch.put("gui", new LinkedHashMap<String, Object>() {{
            put("contrast", Integer.valueOf(-20));
            put("density", "giant");
        }});
        patch.put("customThemes", Arrays.<Object>asList(validTheme, invalidTheme));

        store.updateSection("appearance", patch);

        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        Map<String, Object> appearance = (Map<String, Object>) ((Map<String, Object>) reloaded
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values")).get("appearance");
        Map<String, Object> gui = (Map<String, Object>) appearance.get("gui");
        List<Map<String, Object>> themes = (List<Map<String, Object>>) appearance.get("customThemes");

        assertEquals(Integer.valueOf(0), gui.get("contrast"));
        assertEquals("compact", gui.get("density"));
        assertEquals(1, themes.size());

        Map<String, Object> saved = themes.get(0);
        assertEquals("nordic-slate", saved.get("id"));
        assertEquals("#10141c", saved.get("surface"));
        assertEquals(Integer.valueOf(100), saved.get("contrast"));
        Map<String, Object> savedSem = (Map<String, Object>) saved.get("semanticColors");
        assertEquals("#40a02b", savedSem.get("diffAdded"));
        assertFalse(savedSem.containsKey("diffRemoved"));
        assertEquals("#9b72f2", savedSem.get("skill"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void customThemesDisambiguateCollidingBuiltinIds() throws Exception {
        Path settingsFile = tmp.newFolder("collision").toPath().resolve("settings.json");
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);

        Map<String, Object> collidingNeutral = new LinkedHashMap<String, Object>();
        collidingNeutral.put("id", "ai4j-neutral");
        collidingNeutral.put("label", "My Neutral Copy");
        collidingNeutral.put("variant", "dark");
        collidingNeutral.put("surface", "#101218");
        collidingNeutral.put("ink", "#f4f4f5");
        collidingNeutral.put("accent", "#60a5fa");

        Map<String, Object> collidingRose = new LinkedHashMap<String, Object>();
        collidingRose.put("id", "midnight-rose");
        collidingRose.put("label", "Midnight Rose");
        collidingRose.put("variant", "dark");
        collidingRose.put("surface", "#161016");
        collidingRose.put("ink", "#f5e8ef");
        collidingRose.put("accent", "#f43f5e");

        store.updateSection("appearance", Collections.<String, Object>singletonMap(
                "customThemes", Arrays.<Object>asList(collidingNeutral, collidingRose)));

        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        Map<String, Object> appearance = (Map<String, Object>) ((Map<String, Object>) reloaded
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values")).get("appearance");
        List<Map<String, Object>> themes = (List<Map<String, Object>>) appearance.get("customThemes");

        assertEquals(2, themes.size());
        assertEquals("ai4j-neutral-custom", themes.get(0).get("id"));
        assertEquals("midnight-rose-custom", themes.get(1).get("id"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void guiZoomPersistsAcrossReloadAndClampsBounds() throws Exception {
        Path settingsFile = tmp.newFolder("zoom").toPath().resolve("settings.json");
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);

        store.updateSection("appearance", Collections.<String, Object>singletonMap(
                "gui", Collections.<String, Object>singletonMap("zoom", Integer.valueOf(120))));
        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        Map<String, Object> gui = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) reloaded
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values")).get("appearance")).get("gui");
        assertEquals(Integer.valueOf(120), gui.get("zoom"));

        store.updateSection("appearance", Collections.<String, Object>singletonMap(
                "gui", Collections.<String, Object>singletonMap("zoom", Integer.valueOf(40))));
        gui = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) store
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values")).get("appearance")).get("gui");
        assertEquals(Integer.valueOf(80), gui.get("zoom"));

        store.updateSection("appearance", Collections.<String, Object>singletonMap(
                "gui", Collections.<String, Object>singletonMap("zoom", Integer.valueOf(240))));
        gui = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) store
                .getSnapshot(null, Collections.<Map<String, Object>>emptyList()).get("values")).get("appearance")).get("gui");
        assertEquals(Integer.valueOf(150), gui.get("zoom"));
    }
}
