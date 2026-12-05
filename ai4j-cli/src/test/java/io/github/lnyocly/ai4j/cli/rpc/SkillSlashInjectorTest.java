package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.ApprovalMode;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class SkillSlashInjectorTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testMultiRootPriorityOverrideAndCanonicalXmlInjection() throws Exception {
        Path ws = tempFolder.newFolder("ws-skills").toPath();

        // Same skill name in user ~/.claude/skills and workspace .agents/skills -> workspace wins without throwing
        writeSkill(isolatedHome.resolve(".claude/skills/deploy-app/SKILL.md"),
                "---\nname: deploy-app\ndescription: User deploy skill\n---\nUser instructions");
        writeSkill(ws.resolve(".agents/skills/deploy-app/SKILL.md"),
                "---\nname: deploy-app\ndescription: Workspace deploy skill\n---\nWorkspace deploy body");
        // Skill only in user ~/.agents/skills with disable-model-invocation: true
        writeSkill(isolatedHome.resolve(".agents/skills/secret-audit/SKILL.md"),
                "---\nname: secret-audit\ndescription: Run audit\ndisable-model-invocation: true\n---\nCheck secrets carefully.");

        SkillSlashInjector injector = new SkillSlashInjector(ws, isolatedHome);
        List<SkillSlashInjector.SkillEntry> discovered = injector.discoverSkills();
        assertEquals(2, discovered.size());

        SkillSlashInjector.SkillEntry deploy = findByName(discovered, "deploy-app");
        assertNotNull(deploy);
        assertEquals("Workspace deploy skill", deploy.description);
        assertEquals("workspace:.agents", deploy.source);
        assertTrue(deploy.modelInvocable);

        SkillSlashInjector.SkillEntry audit = findByName(discovered, "secret-audit");
        assertNotNull(audit);
        assertEquals("user:.agents", audit.source);
        assertFalse(audit.modelInvocable);

        // Prompt with whitespace-bounded /deploy-app and non-matching path foo/secret-audit
        String prompt = "Please run /deploy-app on staging, ignore path foo/secret-audit and https://x.io/deploy-app";
        SkillSlashInjector.InjectionResult res = injector.scanAndBuildInjection(prompt, discovered);
        assertTrue(res.hasInjections());
        assertEquals(1, res.matchedSkills.size());
        assertEquals("deploy-app", res.matchedSkills.get(0).name);
        assertEquals(1, res.readableRoots.size());

        assertTrue(res.injectedXml.contains("<skill_content name=\"deploy-app\">"));
        assertTrue(res.injectedXml.contains("<skill_resources>"));
        assertTrue(res.injectedXml.contains("Base directory for this skill: "));
        assertTrue(res.injectedXml.contains("Workspace deploy body"));
        assertTrue(res.injectedXml.contains("</skill_content>"));
        assertFalse(res.injectedXml.contains("User instructions"));
    }

    @Test
    public void testSkillsMcpAndSettingsHttpEndpoints() throws Exception {
        Path ws = tempFolder.newFolder("ws-http").toPath();
        writeSkill(ws.resolve(".ai4j/skills/code-review/SKILL.md"),
                "---\nname: code-review\ndescription: Review diffs\n---\nReview all modified files.");

        String token = "wave1b-skill-token";
        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.SAFE, true, false, false, null);
        server.start();
        try {
            String base = server.getUrl();
            String skillsBody = httpGet(base + "/skills", token);
            assertTrue(skillsBody.contains("\"skills\""));
            assertTrue(skillsBody.contains("\"code-review\""));
            assertTrue(skillsBody.contains("\"modelInvocable\":true"));

            String promptsBody = httpGet(base + "/mcp/prompts", token);
            assertTrue(promptsBody.contains("\"prompts\""));

            String resourcesBody = httpGet(base + "/mcp/resources", token);
            assertTrue(resourcesBody.contains("\"resources\""));

            String settingsBody = httpGet(base + "/settings", token);
            assertTrue(settingsBody.contains("\"shell\""));
            assertTrue(settingsBody.contains("\"availableShells\""));
            assertTrue(settingsBody.contains("\"webSearch\""));
            assertTrue(settingsBody.contains("\"docParser\""));
            assertTrue(settingsBody.contains("\"security\""));
            assertTrue(settingsBody.contains("\"models\""));
        } finally {
            server.close();
        }
    }

    private static void writeSkill(Path skillFile, String content) throws IOException {
        Files.createDirectories(skillFile.getParent());
        Files.write(skillFile, content.getBytes(StandardCharsets.UTF_8));
    }

    private static SkillSlashInjector.SkillEntry findByName(List<SkillSlashInjector.SkillEntry> list, String name) {
        for (SkillSlashInjector.SkillEntry e : list) {
            if (name.equals(e.name)) {
                return e;
            }
        }
        return null;
    }

    private static String httpGet(String url, String token) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Authorization", "Bearer " + token);
        int code = conn.getResponseCode();
        assertEquals(200, code);
        try (InputStream is = conn.getInputStream()) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }
}
