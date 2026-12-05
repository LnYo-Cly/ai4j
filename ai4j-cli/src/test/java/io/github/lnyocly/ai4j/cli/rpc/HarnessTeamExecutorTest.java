package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.SquadRunRecord;
import io.github.lnyocly.ai4j.harness.SquadRunStatus;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class HarnessTeamExecutorTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void runsMoreThanThreeMembersInParallelViaSdkAgentTeam() throws Exception {
        List<String> members = Arrays.asList("architect", "backend", "frontend", "qa", "security");
        final AtomicInteger inFlight = new AtomicInteger(0);
        final AtomicInteger peakConcurrency = new AtomicInteger(0);
        final CountDownLatch overlapLatch = new CountDownLatch(2);
        final List<String> emittedSteps = Collections.synchronizedList(new ArrayList<String>());

        ObjectNode params = CliJson.newObject();
        params.put("parallel", true);
        params.put("maxConcurrency", 4);

        HarnessTeamExecutor.ExecutionResult result = HarnessTeamExecutor.execute(
                "Review end-to-end release readiness",
                "ceo-lead",
                members,
                4,
                params,
                null,
                null,
                new HarnessTeamExecutor.RuntimeInvoker() {
                    @Override
                    public String invoke(String role, String systemPrompt, String userPrompt) throws Exception {
                        if ("ceo-lead".equals(role)) {
                            return "SYNTHESIS(" + userPrompt.length() + ")";
                        }
                        int current = inFlight.incrementAndGet();
                        int prev;
                        while ((prev = peakConcurrency.get()) < current && !peakConcurrency.compareAndSet(prev, current)) {
                            // CAS retry
                        }
                        overlapLatch.countDown();
                        overlapLatch.await(2, TimeUnit.SECONDS);
                        inFlight.decrementAndGet();
                        return "findings-from-" + role;
                    }
                },
                new HarnessTeamExecutor.StepEmitter() {
                    @Override
                    public void emit(String title, String status, String detail) {
                        emittedSteps.add(title + ":" + status);
                    }
                }
        );

        assertNotNull(result);
        assertTrue("Expected parallel dispatch flag", result.parallel);
        assertEquals("All 5 members should execute (no 3-member cap)", 5, result.transcripts.size());
        assertEquals(5, result.taskStates.size());
        assertTrue("Expected concurrent member execution (peak >= 2), got " + peakConcurrency.get(),
                peakConcurrency.get() >= 2);
        assertTrue(result.synthesis.startsWith("SYNTHESIS("));
        assertFalse("Expected AgentTeam message bus records", result.messages.isEmpty());
        assertFalse("Expected step lifecycle hooks", emittedSteps.isEmpty());
    }

    @Test
    public void respectsExplicitTaskDependenciesOnAgentTeamTaskBoard() throws Exception {
        List<String> members = Arrays.asList("researcher", "reviewer");
        final List<String> executionOrder = Collections.synchronizedList(new ArrayList<String>());

        ObjectNode params = CliJson.newObject();
        params.put("parallel", true);
        ArrayNode tasks = params.putArray("tasks");
        ObjectNode t1 = tasks.addObject();
        t1.put("id", "research");
        t1.put("memberId", "researcher");
        t1.put("task", "Collect baseline facts");

        ObjectNode t2 = tasks.addObject();
        t2.put("id", "review");
        t2.put("memberId", "reviewer");
        t2.put("task", "Verify collected facts");
        t2.putArray("dependsOn").add("research");

        HarnessTeamExecutor.ExecutionResult result = HarnessTeamExecutor.execute(
                "Verify dependency DAG",
                "lead",
                members,
                3,
                params,
                null,
                null,
                new HarnessTeamExecutor.RuntimeInvoker() {
                    @Override
                    public String invoke(String role, String systemPrompt, String userPrompt) {
                        if (!"lead".equals(role)) {
                            executionOrder.add(role);
                        }
                        return "out-" + role;
                    }
                },
                null
        );

        assertEquals(Arrays.asList("researcher", "reviewer"), executionOrder);
        assertEquals(2, result.transcripts.size());
        assertEquals("out-lead", result.synthesis);
    }

    @Test
    public void deduplicatesDuplicateMemberIdsWithoutThrowing() throws Exception {
        List<String> members = Arrays.asList("analyst", "critic", "analyst", "Analyst", "  critic ");
        HarnessTeamExecutor.ExecutionResult result = HarnessTeamExecutor.execute(
                "Audit duplicate member handling",
                "lead",
                members,
                4,
                CliJson.newObject(),
                null,
                null,
                new HarnessTeamExecutor.RuntimeInvoker() {
                    @Override
                    public String invoke(String role, String systemPrompt, String userPrompt) {
                        return "ok-" + role;
                    }
                },
                null
        );
        assertEquals(2, result.transcripts.size());
        assertEquals("ok-lead", result.synthesis);
    }

    @Test
    public void runTeamWithFiveMembersAndDefaultBudgetPersistsAllTurnsAndCompletesAllSteps() throws Exception {
        Path ws = tempFolder.newFolder("team-five-members").toPath();
        HarnessControlPlaneService controlPlane = new HarnessControlPlaneService(ws, null, null, null);
        final AgentModelClient fakeModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return AgentModelResult.builder().outputText("member-output-ok").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                if (listener != null) {
                    listener.onDeltaText("member-output-ok");
                }
                return AgentModelResult.builder().outputText("member-output-ok").build();
            }
        };
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws,
                controlPlane,
                new Supplier<AgentModelClient>() {
                    @Override
                    public AgentModelClient get() {
                        return fakeModel;
                    }
                },
                new Supplier<String>() {
                    @Override
                    public String get() {
                        return "fake-model";
                    }
                },
                null,
                null
        );
        try {
            ObjectNode params = CliJson.newObject();
            params.put("objective", "Five-member architectural review");
            params.put("leaderId", "ceo-lead");
            ArrayNode memberIds = params.putArray("memberIds");
            memberIds.add("architect");
            memberIds.add("backend");
            memberIds.add("frontend");
            memberIds.add("qa");
            memberIds.add("security");
            // Intentionally omit leaderTurnBudget to verify default budget scales above 3

            Map<String, Object> result = orchestrator.runTeam(params);
            String teamId = String.valueOf(result.get("teamId"));
            SquadRunRecord persisted = controlPlane.getGateway().getSquadRun(teamId);
            assertNotNull(persisted);
            assertEquals(SquadRunStatus.CONVERGED, persisted.getStatus());
            assertTrue("Default leaderTurnBudget must cover all 5 members", persisted.getLeaderTurnBudget() >= 5);
            assertEquals("All 5 member turns must be persisted in SquadRunRecord", 5, persisted.getTurns().size());

            // Verify activity steps in orchestrator snapshot all reached terminal done status (none stuck in running)
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> activities = (List<Map<String, Object>>) orchestrator.agentsSnapshot().get("activities");
            Map<String, Object> firstAct = findActivityById(activities, String.valueOf(result.get("activityId")));
            assertNotNull(firstAct);
            assertEquals("Expected all 5 member steps to reach done status", 5, countDoneSteps(firstAct));

            // Also verify explicit tight leaderTurnBudget=2 still completes all 5 steps without leaving any stuck
            ObjectNode tightParams = CliJson.newObject();
            tightParams.put("objective", "Tight budget step completion test");
            tightParams.put("leaderId", "ceo-tight");
            tightParams.put("leaderTurnBudget", 2);
            ArrayNode tightMembers = tightParams.putArray("memberIds");
            tightMembers.add("m1");
            tightMembers.add("m2");
            tightMembers.add("m3");
            tightMembers.add("m4");
            tightMembers.add("m5");
            Map<String, Object> tightRes = orchestrator.runTeam(tightParams);
            assertNotNull(tightRes.get("synthesis"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> afterTight = (List<Map<String, Object>>) orchestrator.agentsSnapshot().get("activities");
            Map<String, Object> tightAct = findActivityById(afterTight, String.valueOf(tightRes.get("activityId")));
            assertNotNull(tightAct);
            assertEquals("Step emission must still reach done for all 5 members even under tight budget", 5, countDoneSteps(tightAct));
        } finally {
            orchestrator.shutdown();
        }
    }

    private static Map<String, Object> findActivityById(List<Map<String, Object>> activities, String id) {
        if (activities == null) return null;
        for (Map<String, Object> act : activities) {
            if (id.equals(act.get("id"))) return act;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static int countDoneSteps(Map<String, Object> activity) {
        List<Map<String, Object>> steps = (List<Map<String, Object>>) activity.get("steps");
        if (steps == null) return 0;
        int done = 0;
        for (Map<String, Object> step : steps) {
            if ("done".equals(step.get("status"))) done++;
        }
        return done;
    }
}
