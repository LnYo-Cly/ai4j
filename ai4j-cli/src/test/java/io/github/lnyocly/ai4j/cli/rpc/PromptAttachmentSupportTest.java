package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.cli.CliUiMode;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.service.PlatformType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PromptAttachmentSupportTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void resolveProfileNameNeverOverwritesSameWebsiteMultiKeyConnections() {
        Set<String> existing = new LinkedHashSet<String>();

        String first = PromptAttachmentSupport.resolveProfileName(
                null, "openai", "https://sub2api.example.com/v1", true, existing);
        assertEquals("sub2api", first);
        existing.add(first);

        String second = PromptAttachmentSupport.resolveProfileName(
                null, "openai", "https://sub2api.example.com/v1", true, existing);
        assertEquals("sub2api-2", second);
        existing.add(second);

        String third = PromptAttachmentSupport.resolveProfileName(
                "sub2api", "openai", "https://sub2api.example.com/v1", true, existing);
        assertEquals("sub2api-3", third);

        // Editing an existing profile keeps exact name when createNew=false
        String edited = PromptAttachmentSupport.resolveProfileName(
                "sub2api", "openai", "https://sub2api.example.com/v1", false, existing);
        assertEquals("sub2api", edited);
    }

    @Test
    public void extractVisionImagePartsSupportsInlineDataUrlAndLocalUploadedImageFallback() throws Exception {
        Path ws = tempFolder.newFolder("vision-ws").toPath();
        Path attachDir = ws.resolve(".ai4j").resolve("attachments");
        Files.createDirectories(attachDir);
        Path imgFile = attachDir.resolve("screenshot.png");
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        Files.write(imgFile, pngHeader);

        Map<String, Object> inlineImg = new LinkedHashMap<String, Object>();
        inlineImg.put("type", "IMAGE");
        inlineImg.put("name", "inline.png");
        inlineImg.put("mimeType", "image/png");
        inlineImg.put("url", "data:image/png;base64,iVBORw0KGgo=");

        Map<String, Object> uploadedImg = new LinkedHashMap<String, Object>();
        uploadedImg.put("type", "IMAGE");
        uploadedImg.put("name", "screenshot.png");
        uploadedImg.put("mimeType", "image/png");
        uploadedImg.put("path", ".ai4j/attachments/screenshot.png");
        uploadedImg.put("url", "/files/raw?path=.ai4j%2Fattachments%2Fscreenshot.png");

        List<Map<String, Object>> parts = PromptAttachmentSupport.extractVisionImageParts(
                ws, Arrays.asList(inlineImg, uploadedImg));

        assertEquals(2, parts.size());
        assertEquals("input_image", parts.get(0).get("type"));
        assertEquals("data:image/png;base64,iVBORw0KGgo=", parts.get(0).get("image_url"));
        assertEquals("input_image", parts.get(1).get("type"));
        assertTrue(String.valueOf(parts.get(1).get("image_url")).startsWith("data:image/png;base64,"));
    }

    @Test
    public void attachmentOnlyPromptProvidesFallbackInstructionAndTitleHint() {
        ObjectNode params = CliJson.newObject();
        ArrayNode arr = params.putArray("attachments");
        ObjectNode att = arr.addObject();
        att.put("type", "IMAGE");
        att.put("name", "error-dialog.png");
        att.put("mimeType", "image/png");
        att.put("url", "data:image/png;base64,iVBORw0KGgo=");

        List<Map<String, Object>> parsed = PromptAttachmentSupport.parsePromptAttachments(params);
        assertEquals(1, parsed.size());
        assertTrue(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(parsed).contains("image"));
        assertEquals("error-dialog.png", PromptAttachmentSupport.resolveAttachmentTitleHint(parsed));

        Map<String, Object> doc = new LinkedHashMap<String, Object>();
        doc.put("type", "DOCUMENT");
        doc.put("name", "spec.pdf");
        doc.put("mimeType", "application/pdf");
        assertTrue(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(Collections.singletonList(doc)).contains("file"));
        assertFalse(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(Collections.<Map<String, Object>>emptyList()).length() > 0);
    }

    @Test
    public void materializeRejectsPathTraversalAndPersistsValidBase64Image() throws Exception {
        Path ws = tempFolder.newFolder("mat-ws").toPath();
        Map<String, Object> img = new LinkedHashMap<String, Object>();
        img.put("type", "IMAGE");
        img.put("name", "../escape.png");
        img.put("mimeType", "image/png");
        img.put("url", "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString("pngdata".getBytes(StandardCharsets.UTF_8)));

        String formatted = PromptAttachmentSupport.materializeAndFormatAttachments(ws, Collections.singletonList(img));
        assertTrue(formatted.contains("<attachments>"));
        assertTrue(formatted.contains("localPath="));
        assertTrue(String.valueOf(img.get("savedPath")).startsWith(ws.resolve(".ai4j").resolve("attachments").toAbsolutePath().normalize().toString()));
    }

    @Test
    public void maskApiKeyDistinguishesShortAndLongTokensWithoutLeakingMiddle() {
        assertEquals("", PromptAttachmentSupport.maskApiKey(null));
        assertEquals("", PromptAttachmentSupport.maskApiKey("   "));
        assertEquals("**", PromptAttachmentSupport.maskApiKey("ab"));
        assertEquals("k***1", PromptAttachmentSupport.maskApiKey("key1"));
        assertEquals("k***2", PromptAttachmentSupport.maskApiKey("key2"));
        assertEquals("sk***34", PromptAttachmentSupport.maskApiKey("sk-1234"));
        assertEquals("sk-****9a4f", PromptAttachmentSupport.maskApiKey("sk-proj-abcdef12349a4f"));
    }

    @Test
    public void deleteProfileReassignsActiveFallbackAndHandlesChineseNames() throws Exception {
        String prevHome = System.getProperty("user.home");
        Path fakeHome = tempFolder.newFolder("fake-home").toPath();
        Path ws = tempFolder.newFolder("del-ws").toPath();
        System.setProperty("user.home", fakeHome.toString());
        try {
            CliProviderConfigManager mgr = new CliProviderConfigManager(ws);
            CliProvidersConfig prov = new CliProvidersConfig();
            prov.getProfiles().put("magpie-local", CliProviderProfile.builder().provider("openai").protocol("chat").baseUrl("http://127.0.0.1:3425/v1").model("m1").apiKey("key-aaa1").build());
            prov.getProfiles().put("发算法", CliProviderProfile.builder().provider("openai").protocol("chat").baseUrl("https://api.example.com/v1").model("m2").apiKey("key-bbb2").build());
            prov.setDefaultProfile("magpie-local");
            mgr.saveProvidersConfig(prov);

            CliWorkspaceConfig wsCfg = new CliWorkspaceConfig();
            wsCfg.setActiveProfile("magpie-local");
            mgr.saveWorkspaceConfig(wsCfg);

            // Deleting inactive profile preserves active profile
            String inactiveKey = PromptAttachmentSupport.resolveExistingProfileKey(prov, "发算法");
            assertEquals("发算法", inactiveKey);
            assertFalse(PromptAttachmentSupport.isProfileCurrentlyActive(prov, wsCfg, inactiveKey));
            boolean changed1 = PromptAttachmentSupport.removeProfileAndReassignActive(mgr, prov, wsCfg, inactiveKey);
            assertFalse(changed1);
            assertEquals("magpie-local", mgr.loadWorkspaceConfig().getActiveProfile());
            assertEquals(1, mgr.loadProvidersConfig().getProfiles().size());

            // Deleting the last active profile clears active/default AND stale workspace modelOverride to null
            CliProvidersConfig reloaded = mgr.loadProvidersConfig();
            CliWorkspaceConfig reloadedWs = mgr.loadWorkspaceConfig();
            reloadedWs.setActiveProfile(null);
            reloadedWs.setModelOverride("specai-hy/hy4");
            mgr.saveWorkspaceConfig(reloadedWs);
            assertTrue(PromptAttachmentSupport.isProfileCurrentlyActive(reloaded, reloadedWs, "magpie-local"));
            boolean changed2 = PromptAttachmentSupport.removeProfileAndReassignActive(mgr, reloaded, reloadedWs, "magpie-local");
            assertTrue(changed2);
            assertNull(mgr.loadProvidersConfig().getDefaultProfile());
            assertNull(mgr.loadWorkspaceConfig().getActiveProfile());
            assertNull(mgr.loadWorkspaceConfig().getModelOverride());
            assertTrue(mgr.loadProvidersConfig().getProfiles().isEmpty());
            assertNull(mgr.resolve(null, null, null, null, null, Collections.<String, String>emptyMap(), null).getModel());
        } finally {
            if (prevHome != null) System.setProperty("user.home", prevHome);
        }
    }

    @Test
    public void resolveProviderCredentialsForFetchNeverLeaksActiveApiKeyToOtherEndpoint() {
        CodeCommandOptions current = new CodeCommandOptions(
                false, CliUiMode.TUI, PlatformType.OPENAI, CliProtocol.CHAT,
                "gpt-4o", "sk-secret-active-key", "https://active.example.com/v1",
                ".", null, null, null, null, 0, null, null, null, Boolean.FALSE, false,
                null, null, null, ".", null, null, false, true, false, 128000, 16000, 20000, 8192, false);

        ObjectNode otherEndpoint = CliJson.newObject();
        otherEndpoint.put("provider", "openai");
        otherEndpoint.put("baseUrl", "http://127.0.0.1:3425/v1");
        String[] resolvedOther = RuntimeConnectivityProbeSupport.resolveProviderCredentialsForFetch(otherEndpoint, null, null, current);
        assertEquals("http://127.0.0.1:3425/v1", resolvedOther[1]);
        assertNull(resolvedOther[2]);

        ObjectNode sameEndpoint = CliJson.newObject();
        sameEndpoint.put("provider", "openai");
        sameEndpoint.put("baseUrl", "https://active.example.com/v1");
        String[] resolvedSame = RuntimeConnectivityProbeSupport.resolveProviderCredentialsForFetch(sameEndpoint, null, null, current);
        assertEquals("sk-secret-active-key", resolvedSame[2]);

        // parseCustomModelsParam distinguishes omitted vs explicit empty vs deduplicated IDs
        assertNull(PromptAttachmentSupport.parseCustomModelsParam(CliJson.newObject()));
        ObjectNode withCustom = CliJson.newObject();
        ArrayNode customArr = withCustom.putArray("customModels");
        customArr.add("  sub2api-61/deepseek-v4.1-flash ");
        customArr.add("");
        customArr.add("sub2api-61/deepseek-v4.1-flash");
        customArr.add("my-private-model");
        assertEquals(Arrays.asList("sub2api-61/deepseek-v4.1-flash", "my-private-model"),
                PromptAttachmentSupport.parseCustomModelsParam(withCustom));

        // parseEnabledModelsParam preserves explicit empty list vs omitted null vs deduplicated allowlist
        assertNull(PromptAttachmentSupport.parseEnabledModelsParam(CliJson.newObject()));
        ObjectNode emptyEnabled = CliJson.newObject();
        emptyEnabled.putArray("enabledModels");
        assertEquals(Collections.<String>emptyList(), PromptAttachmentSupport.parseEnabledModelsParam(emptyEnabled));
        ObjectNode withEnabled = CliJson.newObject();
        ArrayNode enabledArr = withEnabled.putArray("enabledModels");
        enabledArr.add(" deepseek-v4.1-flash ");
        enabledArr.add("deepseek-v4-pro");
        enabledArr.add("deepseek-v4.1-flash");
        assertEquals(Arrays.asList("deepseek-v4.1-flash", "deepseek-v4-pro"),
                PromptAttachmentSupport.parseEnabledModelsParam(withEnabled));
    }

    @Test
    public void enabledModelsRoundTripsDistinguishingNullEmptyAndAllowlist() throws Exception {
        String prevHome = System.getProperty("user.home");
        Path fakeHome = tempFolder.newFolder("enabled-home").toPath();
        Path ws = tempFolder.newFolder("enabled-ws").toPath();
        System.setProperty("user.home", fakeHome.toString());
        try {
            CliProviderConfigManager mgr = new CliProviderConfigManager(ws);
            CliProvidersConfig prov = new CliProvidersConfig();
            prov.getProfiles().put("legacy", CliProviderProfile.builder().provider("openai").protocol("chat").baseUrl("https://a.example.com/v1").model("m1").build());
            prov.getProfiles().put("none-enabled", CliProviderProfile.builder().provider("openai").protocol("chat").baseUrl("https://b.example.com/v1").enabledModels(Collections.<String>emptyList()).build());
            prov.getProfiles().put("curated", CliProviderProfile.builder().provider("openai").protocol("chat").baseUrl("https://c.example.com/v1").model("deepseek-v4.1-flash").enabledModels(Arrays.asList("deepseek-v4.1-flash", "deepseek-v4-pro", "deepseek-v4.1-flash")).build());
            mgr.saveProvidersConfig(prov);

            CliProvidersConfig reloaded = mgr.loadProvidersConfig();
            assertNull(reloaded.getProfiles().get("legacy").getEnabledModels());
            assertEquals(Collections.<String>emptyList(), reloaded.getProfiles().get("none-enabled").getEnabledModels());
            assertEquals(Arrays.asList("deepseek-v4.1-flash", "deepseek-v4-pro"), reloaded.getProfiles().get("curated").getEnabledModels());
        } finally {
            if (prevHome != null) System.setProperty("user.home", prevHome);
        }
    }
}
