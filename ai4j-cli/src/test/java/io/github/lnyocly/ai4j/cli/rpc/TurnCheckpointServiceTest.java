package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentSession;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.DefaultCodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.FileCodingSessionStore;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.cli.session.StoredCodingSession;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.CodingSession;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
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

public class TurnCheckpointServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testFileBackupFallbackRewindBothModesAndRedo() throws Exception {
        Path workspace = tempFolder.newFolder("ws-fallback").toPath();
        Path sessionsRoot = tempFolder.newFolder("sessions-fallback").toPath();

        Path appFile = workspace.resolve("App.java");
        Files.write(appFile, "v1".getBytes(StandardCharsets.UTF_8));

        // Force fallback by supplying a nonexistent git binary name
        TurnCheckpointService service = new TurnCheckpointService(
                workspace, sessionsRoot, true, "nonexistent-git-binary-xyz-404"
        );
        TrajectoryLedger ledger = new TrajectoryLedger();
        ManagedCodingSession managed = createManagedSession("sess-fb", workspace);

        // Turn 1: initial file is v1, memory has 0 items, trajectory seq is 0
        int seq1 = ledger.currentSeq();
        TurnCheckpointService.TurnCheckpoint cp1 = service.captureBeforeTurn(
                "sess-fb", "turn-1", "update to v2",
                Collections.<Map<String, Object>>singletonList(Collections.<String, Object>singletonMap("name", "spec.md")),
                0, seq1
        );
        assertEquals(TurnCheckpointService.ENGINE_FILE_BACKUP, cp1.engine);
        assertEquals(1, cp1.fileCount);
        assertNotNull(cp1.backupDir);

        // Simulate Turn 1 edits + conversation
        service.recordPreEditBackup("sess-fb", "turn-1", "App.java");
        Files.write(appFile, "v2".getBytes(StandardCharsets.UTF_8));
        addMemoryPair(managed, "update to v2", "Updated App.java to v2");
        ledger.recordUserInput(1, "turn-1", "update to v2", null);

        // Turn 2: pre-turn state has v2, memory=2, seq=1
        int seq2 = ledger.currentSeq();
        TurnCheckpointService.TurnCheckpoint cp2 = service.captureBeforeTurn(
                "sess-fb", "turn-2", "add Helper.java", Collections.<Map<String, Object>>emptyList(), 2, seq2
        );
        assertEquals(TurnCheckpointService.ENGINE_FILE_BACKUP, cp2.engine);

        // Simulate Turn 2 creates Helper.java + modifies App.java to v3
        Path helperFile = workspace.resolve("Helper.java");
        service.recordPreEditBackup("sess-fb", "turn-2", "Helper.java");
        service.recordPreEditBackup("sess-fb", "turn-2", "App.java");
        Files.write(helperFile, "helper".getBytes(StandardCharsets.UTF_8));
        Files.write(appFile, "v3".getBytes(StandardCharsets.UTF_8));
        addMemoryPair(managed, "add Helper.java", "Added Helper.java");
        ledger.recordUserInput(2, "turn-2", "add Helper.java", null);

        assertEquals(4, managed.getSession().exportState().getMemorySnapshot().getItems().size());
        assertEquals(2, ledger.snapshotEntries().size());

        // Rewind to turn-2 with mode="both"
        Map<String, Object> rewound = service.rewind("sess-fb", "turn-2", "both", managed, null, ledger);
        assertEquals(Boolean.TRUE, rewound.get("rewound"));
        assertEquals("turn-2", rewound.get("targetTurnId"));
        assertEquals("add Helper.java", rewound.get("restoredUserText"));
        assertEquals(Boolean.TRUE, rewound.get("canRedo"));
        assertEquals("v2", new String(Files.readAllBytes(appFile), StandardCharsets.UTF_8));
        assertFalse("Helper.java created in turn-2 must be deleted on rewind", Files.exists(helperFile));
        assertEquals(2, managed.getSession().exportState().getMemorySnapshot().getItems().size());
        assertEquals(1, ledger.snapshotEntries().size());
        assertEquals(1, service.listCheckpoints("sess-fb").size());

        // Redo restores turn-2 code, conversation, trajectory, and checkpoints
        Map<String, Object> redone = service.redo("sess-fb", managed, null, ledger);
        assertEquals(Boolean.TRUE, redone.get("redone"));
        assertEquals(Boolean.FALSE, redone.get("canRedo"));
        assertEquals("v3", new String(Files.readAllBytes(appFile), StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(helperFile));
        assertEquals("helper", new String(Files.readAllBytes(helperFile), StandardCharsets.UTF_8));
        assertEquals(4, managed.getSession().exportState().getMemorySnapshot().getItems().size());
        assertEquals(2, ledger.snapshotEntries().size());
        assertEquals(2, service.listCheckpoints("sess-fb").size());

        // Rewind conversation_only leaves files untouched!
        Map<String, Object> convOnly = service.rewind("sess-fb", "turn-2", "conversation_only", managed, null, ledger);
        assertEquals(Boolean.TRUE, convOnly.get("rewound"));
        assertEquals("v3", new String(Files.readAllBytes(appFile), StandardCharsets.UTF_8));
        assertTrue(Files.exists(helperFile));
        assertEquals(2, managed.getSession().exportState().getMemorySnapshot().getItems().size());

        // Redo then rewind code_only leaves conversation untouched!
        service.redo("sess-fb", managed, null, ledger);
        Map<String, Object> codeOnly = service.rewind("sess-fb", "turn-2", "code_only", managed, null, ledger);
        assertEquals(Boolean.TRUE, codeOnly.get("rewound"));
        assertEquals("v2", new String(Files.readAllBytes(appFile), StandardCharsets.UTF_8));
        assertFalse(Files.exists(helperFile));
        assertEquals(4, managed.getSession().exportState().getMemorySnapshot().getItems().size());
    }

    @Test
    public void testShadowGitCheckpointNeverTouchesWorkspaceGitAndRewindsCleanly() throws Exception {
        Path workspace = tempFolder.newFolder("ws-shadow").toPath();
        Path sessionsRoot = tempFolder.newFolder("sessions-shadow").toPath();

        Path src = workspace.resolve("README.md");
        Files.write(src, "initial readme\n".getBytes(StandardCharsets.UTF_8));

        TurnCheckpointService service = new TurnCheckpointService(workspace, sessionsRoot, true);
        ManagedCodingSession managed = createManagedSession("sess-git", workspace);
        TrajectoryLedger ledger = new TrajectoryLedger();

        TurnCheckpointService.TurnCheckpoint cp1 = service.captureBeforeTurn(
                "sess-git", "turn-1", "edit readme", Collections.<Map<String, Object>>emptyList(), 0, 0
        );
        // Workspace must NOT have a .git directory created by shadow git!
        assertFalse("Shadow git must NEVER create <workspace>/.git", Files.exists(workspace.resolve(".git")));
        assertEquals(TurnCheckpointService.ENGINE_SHADOW_GIT, cp1.engine);
        assertNotNull(cp1.treeSha);
        assertTrue(Files.isDirectory(service.getShadowGitDir("sess-git")));

        // Modify file and add a new file
        Files.write(src, "mutated readme\n".getBytes(StandardCharsets.UTF_8));
        Path extra = workspace.resolve("sub").resolve("extra.txt");
        Files.createDirectories(extra.getParent());
        Files.write(extra, "new file\n".getBytes(StandardCharsets.UTF_8));
        addMemoryPair(managed, "edit readme", "Edited README");
        ledger.recordUserInput(1, "turn-1", "edit readme", null);

        Map<String, Object> rewound = service.rewind("sess-git", "turn-1", "both", managed, null, ledger);
        assertEquals(Boolean.TRUE, rewound.get("rewound"));
        assertEquals("initial readme\n", new String(Files.readAllBytes(src), StandardCharsets.UTF_8));
        assertFalse("Extra file must be removed on shadow-git rewind", Files.exists(extra));
        assertFalse("Workspace .git must still not exist", Files.exists(workspace.resolve(".git")));

        // Redo restores mutated file & extra file
        Map<String, Object> redone = service.redo("sess-git", managed, null, ledger);
        assertEquals(Boolean.TRUE, redone.get("redone"));
        assertEquals("mutated readme\n", new String(Files.readAllBytes(src), StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(extra));
    }

    @Test
    public void testForkClonesPrefixPersistsLineageAndOptionallyCreatesWorktree() throws Exception {
        Path workspace = tempFolder.newFolder("ws-fork").toPath();
        Path sessionsRoot = tempFolder.newFolder("sessions-fork").toPath();

        // Initialize a real git repo in workspace so createWorktree=true can be verified end-to-end
        Files.write(workspace.resolve("base.txt"), "base\n".getBytes(StandardCharsets.UTF_8));
        runGit(workspace, "init");
        runGit(workspace, "config", "user.email", "test@ai4j.local");
        runGit(workspace, "config", "user.name", "AI4J Test");
        runGit(workspace, "add", ".");
        runGit(workspace, "commit", "-m", "initial");

        Path storeDir = workspace.resolve(".ai4j").resolve("sessions");
        CodingSessionManager sessionManager = new DefaultCodingSessionManager(
                new FileCodingSessionStore(storeDir),
                new FileSessionEventStore(storeDir.resolve("events"))
        );
        SessionMetadataStore metadataStore = new SessionMetadataStore(workspace);
        WorktreeToolsExecutor worktreeTools = new WorktreeToolsExecutor(workspace);
        TurnCheckpointService checkpointService = new TurnCheckpointService(workspace, sessionsRoot, false);
        TrajectoryLedger ledger = new TrajectoryLedger();

        ManagedCodingSession managed = createManagedSession("sess-main", workspace);

        // Turn 1
        checkpointService.captureBeforeTurn("sess-main", "turn-1", "first question", null, 0, ledger.currentSeq());
        addMemoryPair(managed, "first question", "first answer");
        ledger.recordUserInput(1, "turn-1", "first question", null);
        sessionManager.appendEvent("sess-main", SessionEvent.builder()
                .sessionId("sess-main").turnId("turn-1").type(SessionEventType.USER_MESSAGE)
                .summary("first question").payload(Collections.<String, Object>singletonMap("input", "first question"))
                .build());
        sessionManager.appendEvent("sess-main", SessionEvent.builder()
                .sessionId("sess-main").turnId("turn-1").type(SessionEventType.ASSISTANT_MESSAGE)
                .summary("first answer").payload(Collections.<String, Object>singletonMap("output", "first answer"))
                .build());

        // Turn 2
        checkpointService.captureBeforeTurn("sess-main", "turn-2", "second question", null, 2, ledger.currentSeq());
        addMemoryPair(managed, "second question", "second answer");
        ledger.recordUserInput(2, "turn-2", "second question", null);
        sessionManager.appendEvent("sess-main", SessionEvent.builder()
                .sessionId("sess-main").turnId("turn-2").type(SessionEventType.USER_MESSAGE)
                .summary("second question").payload(Collections.<String, Object>singletonMap("input", "second question"))
                .build());
        sessionManager.save(managed);

        // Fork from turn-1 with createWorktree=true
        Map<String, Object> forked = checkpointService.fork(
                managed, "sess-main", "turn-1", true, "Branch Experiment",
                sessionManager, metadataStore, ledger, worktreeTools, null
        );
        assertEquals(Boolean.TRUE, forked.get("forked"));
        String newSid = String.valueOf(forked.get("sessionId"));
        assertTrue(newSid.startsWith("sess-main-fork-"));
        assertEquals("sess-main", forked.get("parentSessionId"));
        assertEquals("turn-1", forked.get("forkedFromTurnId"));
        String wtPathStr = String.valueOf(forked.get("worktreePath"));
        assertNotNull(wtPathStr);
        Path wtPath = workspace.resolve(".worktrees").toAbsolutePath().normalize();
        assertTrue("Expected worktree under .worktrees/fork-*: " + wtPathStr,
                wtPathStr.replace('\\', '/').contains(".worktrees/fork-"));
        assertTrue(Files.isDirectory(java.nio.file.Paths.get(wtPathStr)));

        // Verify cloned session only has turn-1's 2 memory items (not turn-2's 4 items!)
        StoredCodingSession loadedFork = sessionManager.load(newSid);
        assertNotNull(loadedFork);
        assertEquals("sess-main", loadedFork.getParentSessionId());
        assertEquals(2, loadedFork.getState().getMemorySnapshot().getItems().size());

        // Verify SessionMetadataStore persisted lineage
        SessionMetadataStore.SessionMeta meta = metadataStore.get(newSid);
        assertNotNull(meta);
        assertEquals("sess-main", meta.parentSessionId);
        assertEquals("turn-1", meta.forkedFromTurnId);
        assertEquals("Branch Experiment", meta.title);

        // Cleanup worktree cleanly
        worktreeTools.exitWorktree(wtPathStr, true, false, null);
    }

    private static ManagedCodingSession createManagedSession(String sessionId, Path workspace) {
        InMemoryAgentMemory memory = new InMemoryAgentMemory();
        AgentContext ctx = AgentContext.builder().memory(memory).build();
        AgentSession agentSession = new AgentSession(null, ctx, null, null, null, "run-1");
        CodingSession codingSession = new CodingSession(
                sessionId,
                agentSession,
                WorkspaceContext.builder().rootPath(workspace.toString()).build(),
                CodingAgentOptions.builder().build(),
                null
        );
        long now = System.currentTimeMillis();
        return new ManagedCodingSession(
                codingSession, "openai", "chat", "gpt-4o",
                workspace.toString(), null, null, null,
                sessionId, null, now, now
        );
    }

    private static void addMemoryPair(ManagedCodingSession managed, String userText, String assistantText) {
        InMemoryAgentMemory mem = (InMemoryAgentMemory) managed.getSession().getDelegate().getContext().getMemory();
        mem.addUserInput(userText);
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("role", "assistant");
        a.put("content", assistantText);
        mem.addOutputItems(Collections.<Object>singletonList(a));
    }

    private static void runGit(Path dir, String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        byte[] buf = new byte[4096];
        while (p.getInputStream().read(buf) != -1) {
            // drain
        }
        int code = p.waitFor();
        assertEquals("git " + Arrays.toString(args) + " failed", 0, code);
    }
}
