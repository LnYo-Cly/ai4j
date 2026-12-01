package io.github.lnyocly.ai4j.skill;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SkillsTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path fakeHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        fakeHome = temporaryFolder.newFolder("fake-home").toPath().toAbsolutePath().normalize();
        System.setProperty("user.home", fakeHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void shouldResolveSkillRootsInDeterministicPriorityOrder() throws Exception {
        Path workspace = temporaryFolder.newFolder("workspace-order").toPath().toAbsolutePath().normalize();
        Path extraAbsolute = temporaryFolder.newFolder("extra-skills").toPath().toAbsolutePath().normalize();

        List<Path> roots = Skills.resolveSkillRoots(
                workspace,
                Arrays.asList("custom-skills", extraAbsolute.toString())
        );

        Assert.assertEquals(Arrays.asList(
                workspace.resolve(".ai4j").resolve("skills"),
                workspace.resolve(".agents").resolve("skills"),
                workspace.resolve(".claude").resolve("skills"),
                fakeHome.resolve(".ai4j").resolve("skills"),
                fakeHome.resolve(".agents").resolve("skills"),
                fakeHome.resolve(".claude").resolve("skills"),
                workspace.resolve("custom-skills"),
                extraAbsolute
        ), roots);
    }

    @Test
    public void shouldDiscoverClaudeSkillsInWorkspaceAndUserHome() throws Exception {
        Path workspace = temporaryFolder.newFolder("workspace-claude").toPath().toAbsolutePath().normalize();
        Path workspaceClaudeSkill = writeSkill(
                workspace.resolve(".claude").resolve("skills").resolve("ws-claude").resolve("SKILL.md"),
                "---\nname: ws-claude\ndescription: Workspace Claude skill.\n---\n"
        );
        Path userClaudeSkill = writeSkill(
                fakeHome.resolve(".claude").resolve("skills").resolve("user-claude").resolve("SKILL.md"),
                "---\nname: user-claude\ndescription: User Claude skill.\n---\n"
        );

        Skills.DiscoveryResult result = Skills.discoverDefault(workspace);
        Assert.assertEquals(2, result.getSkills().size());
        Assert.assertEquals("ws-claude", result.getSkills().get(0).getName());
        Assert.assertEquals("workspace", result.getSkills().get(0).getSource());
        Assert.assertEquals(workspaceClaudeSkill.toString(), result.getSkills().get(0).getSkillFilePath());

        Assert.assertEquals("user-claude", result.getSkills().get(1).getName());
        Assert.assertEquals("global", result.getSkills().get(1).getSource());
        Assert.assertEquals(userClaudeSkill.toString(), result.getSkills().get(1).getSkillFilePath());
    }

    @Test
    public void shouldOverrideLowerPrioritySkillsCleanlyWithoutThrowing() throws Exception {
        Path workspace = temporaryFolder.newFolder("workspace-override").toPath().toAbsolutePath().normalize();
        Path extraRoot = temporaryFolder.newFolder("extra-override").toPath().toAbsolutePath().normalize();

        // Populate same skill name across all 7 priority levels
        Path wsAi4j = writeSkill(workspace.resolve(".ai4j").resolve("skills").resolve("review").resolve("SKILL.md"),
                "---\nname: review\ndescription: From workspace .ai4j\n---\n");
        Path wsAgents = writeSkill(workspace.resolve(".agents").resolve("skills").resolve("review").resolve("SKILL.md"),
                "---\nname: REVIEW\ndescription: From workspace .agents\n---\n");
        Path wsClaude = writeSkill(workspace.resolve(".claude").resolve("skills").resolve("review").resolve("SKILL.md"),
                "---\nname: Review\ndescription: From workspace .claude\n---\n");
        writeSkill(fakeHome.resolve(".ai4j").resolve("skills").resolve("review").resolve("SKILL.md"),
                "---\nname: review\ndescription: From home .ai4j\n---\n");
        writeSkill(fakeHome.resolve(".agents").resolve("skills").resolve("review").resolve("SKILL.md"),
                "---\nname: review\ndescription: From home .agents\n---\n");
        writeSkill(fakeHome.resolve(".claude").resolve("skills").resolve("review").resolve("SKILL.md"),
                "---\nname: review\ndescription: From home .claude\n---\n");
        writeSkill(extraRoot.resolve("review").resolve("SKILL.md"),
                "---\nname: review\ndescription: From extra dir\n---\n");

        // Also add a skill only in workspace .claude and home .claude
        Path wsClaudeOnly = writeSkill(workspace.resolve(".claude").resolve("skills").resolve("deploy").resolve("SKILL.md"),
                "---\nname: deploy\ndescription: Workspace Claude deploy\n---\n");
        writeSkill(fakeHome.resolve(".claude").resolve("skills").resolve("deploy").resolve("SKILL.md"),
                "---\nname: DEPLOY\ndescription: Home Claude deploy\n---\n");

        // Level 1 (.ai4j) wins for 'review'; level 3 (.claude) wins over level 6 (~/.claude) for 'deploy'
        Skills.DiscoveryResult result = Skills.discoverDefault(workspace, Collections.singletonList(extraRoot.toString()));
        Assert.assertEquals(2, result.getSkills().size());
        Assert.assertEquals("From workspace .ai4j", findByName(result.getSkills(), "review").getDescription());
        Assert.assertEquals(wsAi4j.toString(), findByName(result.getSkills(), "review").getSkillFilePath());
        Assert.assertEquals("Workspace Claude deploy", findByName(result.getSkills(), "deploy").getDescription());
        Assert.assertEquals(wsClaudeOnly.toString(), findByName(result.getSkills(), "deploy").getSkillFilePath());

        // Removing level 1 promotes level 2 (.agents)
        Files.delete(wsAi4j);
        Skills.DiscoveryResult afterDelete1 = Skills.discoverDefault(workspace, Collections.singletonList(extraRoot.toString()));
        Assert.assertEquals("From workspace .agents", findByName(afterDelete1.getSkills(), "review").getDescription());
        Assert.assertEquals(wsAgents.toString(), findByName(afterDelete1.getSkills(), "review").getSkillFilePath());

        // Removing level 2 promotes level 3 (.claude)
        Files.delete(wsAgents);
        Skills.DiscoveryResult afterDelete2 = Skills.discoverDefault(workspace, Collections.singletonList(extraRoot.toString()));
        Assert.assertEquals("From workspace .claude", findByName(afterDelete2.getSkills(), "review").getDescription());
        Assert.assertEquals(wsClaude.toString(), findByName(afterDelete2.getSkills(), "review").getSkillFilePath());
    }

    private static SkillDescriptor findByName(List<SkillDescriptor> skills, String name) {
        for (SkillDescriptor skill : skills) {
            if (name.equalsIgnoreCase(skill.getName())) {
                return skill;
            }
        }
        return null;
    }

    private static Path writeSkill(Path skillFile, String content) throws Exception {
        Files.createDirectories(skillFile.getParent());
        Files.write(skillFile, content.getBytes(StandardCharsets.UTF_8));
        return skillFile.toAbsolutePath().normalize();
    }
}
