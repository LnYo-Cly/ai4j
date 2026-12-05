package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class HarnessTeamExecutorTest {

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
}
