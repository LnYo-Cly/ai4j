package io.github.lnyocly.agent;

import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentExecutionStatus;
import io.github.lnyocly.ai4j.agent.AgentOptions;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.runtime.ReActRuntime;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

public class AgentRuntimeGuardrailsTest {

    @Test
    public void agentOptions_defaults() {
        AgentOptions opts = AgentOptions.builder().build();
        Assert.assertEquals(0, AgentOptions.DEFAULT_MAX_STEPS);
        Assert.assertEquals(0L, AgentOptions.DEFAULT_WALL_CLOCK_TIMEOUT_MS);
        Assert.assertEquals(AgentOptions.DEFAULT_MAX_STEPS, opts.getMaxSteps());
        Assert.assertEquals(AgentOptions.DEFAULT_WALL_CLOCK_TIMEOUT_MS, opts.getWallClockTimeoutMillis());
        Assert.assertEquals(AgentOptions.UNLIMITED_TOKEN_BUDGET, opts.getMaxTokenBudget());
    }

    @Test
    public void maxSteps_zero_means_unlimited() {
        AgentOptions opts = AgentOptions.builder().maxSteps(0).build();
        Assert.assertEquals(0, opts.getMaxSteps());
    }

    @Test
    public void wallClockTimeout_throws_when_exceeded() throws Exception {
        AgentModelClient loopingClient = new LoopingToolCallClient();
        CountingToolExecutor executor = new CountingToolExecutor();

        AgentContext context = AgentContext.builder()
                .modelClient(loopingClient)
                .toolExecutor(executor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder()
                        .maxSteps(0)
                        .wallClockTimeoutMillis(100L)
                        .build())
                .model("test-model")
                .build();

        try {
            new ReActRuntime().run(context, AgentRequest.builder().input("loop").build());
            Assert.fail("Expected TimeoutException");
        } catch (TimeoutException e) {
            Assert.assertTrue(e.getMessage().contains("wall-clock"));
        }
    }

    @Test
    public void tokenBudget_throws_when_exceeded() throws Exception {
        AgentModelClient tokenClient = new FixedTokenClient(1000L, 1000L, true);
        CountingToolExecutor executor = new CountingToolExecutor();

        AgentContext context = AgentContext.builder()
                .modelClient(tokenClient)
                .toolExecutor(executor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder()
                        .maxSteps(0)
                        .maxTokenBudget(1500L)
                        .wallClockTimeoutMillis(0L)
                        .build())
                .model("test-model")
                .build();

        try {
            new ReActRuntime().run(context, AgentRequest.builder().input("burn").build());
            Assert.fail("Expected TimeoutException");
        } catch (TimeoutException e) {
            Assert.assertTrue(e.getMessage().contains("token budget"));
        }
    }

    @Test
    public void cancel_terminates_looping_agent() throws Exception {
        final ReActRuntime runtime = new ReActRuntime();
        final CountingToolExecutor executor = new CountingToolExecutor();

        AgentContext context = AgentContext.builder()
                .modelClient(new LoopingToolCallClient())
                .toolExecutor(executor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder()
                        .maxSteps(0)
                        .wallClockTimeoutMillis(0L)
                        .build())
                .model("test-model")
                .build();

        final CountDownLatch started = new CountDownLatch(1);
        final AtomicReference<Throwable> errorRef = new AtomicReference<Throwable>();

        Thread agentThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    started.countDown();
                    runtime.run(context, AgentRequest.builder().input("loop").build());
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            }
        });
        agentThread.setDaemon(true);
        agentThread.start();

        Assert.assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread.sleep(200);
        runtime.cancel();
        agentThread.join(5000);

        Throwable error = errorRef.get();
        Assert.assertNotNull("Expected agent to terminate with an exception", error);
        Assert.assertTrue("Expected InterruptedException, got: " + error.getClass().getName(),
                error instanceof InterruptedException);
    }

    @Test
    public void defaultMaxSteps_doesNotStopACompletedLongLoop() throws Exception {
        AgentModelClient loopingClient = new FiniteToolCallClient(21);
        CountingToolExecutor executor = new CountingToolExecutor();

        AgentContext context = AgentContext.builder()
                .modelClient(loopingClient)
                .toolExecutor(executor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder()
                        .wallClockTimeoutMillis(0L)
                        .build())
                .model("test-model")
                .build();

        AgentResult result = new ReActRuntime().run(context, AgentRequest.builder().input("loop").build());

        Assert.assertEquals(22, result.getSteps().intValue());
        Assert.assertEquals(21, executor.count);
        Assert.assertEquals(AgentExecutionStatus.COMPLETED, result.getExecutionStatus());
    }

    @Test
    public void explicitMaxSteps_stillLimitsAnInfiniteToolLoop() throws Exception {
        AgentModelClient loopingClient = new LoopingToolCallClient();
        CountingToolExecutor executor = new CountingToolExecutor();

        AgentContext context = AgentContext.builder()
                .modelClient(loopingClient)
                .toolExecutor(executor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder()
                        .maxSteps(3)
                        .wallClockTimeoutMillis(0L)
                        .build())
                .model("test-model")
                .build();

        AgentResult result = new ReActRuntime().run(context, AgentRequest.builder().input("loop").build());

        Assert.assertEquals(3, result.getSteps().intValue());
        Assert.assertEquals(3, executor.count);
        Assert.assertEquals(AgentExecutionStatus.CONTINUATION_REQUIRED, result.getExecutionStatus());
    }

    @Test
    public void nestedSameThreadRun_preservesOuterCancelRegistration() throws Exception {
        final ReActRuntime sharedRuntime = new ReActRuntime();
        final CountDownLatch nestedFinishedAndOuterResumed = new CountDownLatch(1);
        final CountDownLatch allowOuterContinue = new CountDownLatch(1);
        final AtomicReference<Throwable> errorRef = new AtomicReference<Throwable>();

        AgentModelClient outerClient = new AgentModelClient() {
            private int step = 0;

            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                if (step++ == 0) {
                    return AgentModelResult.builder()
                            .toolCalls(Arrays.asList(AgentToolCall.builder()
                                    .callId("call_delegate")
                                    .name("delegate")
                                    .arguments("{}")
                                    .type("function_call")
                                    .build()))
                            .memoryItems(new ArrayList<Object>())
                            .build();
                }
                nestedFinishedAndOuterResumed.countDown();
                try {
                    allowOuterContinue.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return AgentModelResult.builder()
                        .outputText("should-not-complete")
                        .toolCalls(new ArrayList<AgentToolCall>())
                        .memoryItems(new ArrayList<Object>())
                        .build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        ToolExecutor nestedExecutor = new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                AgentContext childContext = AgentContext.builder()
                        .modelClient(new FiniteToolCallClient(0))
                        .toolExecutor(new CountingToolExecutor())
                        .memory(new InMemoryAgentMemory())
                        .options(AgentOptions.builder().build())
                        .model("test-model")
                        .build();
                AgentResult childResult = sharedRuntime.run(childContext, AgentRequest.builder().input("child").build());
                return childResult.getOutputText();
            }
        };

        final AgentContext outerContext = AgentContext.builder()
                .modelClient(outerClient)
                .toolExecutor(nestedExecutor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder().build())
                .model("test-model")
                .build();

        Thread agentThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    sharedRuntime.run(outerContext, AgentRequest.builder().input("outer").build());
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            }
        });
        agentThread.setDaemon(true);
        agentThread.start();

        Assert.assertTrue("Outer run should resume after nested run",
                nestedFinishedAndOuterResumed.await(5, TimeUnit.SECONDS));
        sharedRuntime.cancel();
        allowOuterContinue.countDown();
        agentThread.join(5000);

        Throwable error = errorRef.get();
        Assert.assertNotNull("Expected outer run to remain cancellable after nested run", error);
        Assert.assertTrue("Expected InterruptedException, got: " + error.getClass().getName(),
                error instanceof InterruptedException);
    }

    @Test
    public void nestedSameThreadRun_preservesCancelFlagWhenInnerSwallowsInterrupt() throws Exception {
        final ReActRuntime sharedRuntime = new ReActRuntime();
        final CountDownLatch insideChild = new CountDownLatch(1);
        final AtomicReference<Throwable> errorRef = new AtomicReference<Throwable>();

        ToolExecutor nestedSwallowingExecutor = new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) {
                AgentModelClient blockingChildClient = new AgentModelClient() {
                    @Override
                    public AgentModelResult create(AgentPrompt prompt) {
                        insideChild.countDown();
                        try {
                            Thread.sleep(5000L);
                        } catch (InterruptedException ignored) {
                            // Deliberately clear interrupt status to mirror a delegate wrapper
                            // that catches child InterruptedException and returns a failed payload.
                        }
                        return AgentModelResult.builder()
                                .outputText("child-swallowed-cancel")
                                .toolCalls(new ArrayList<AgentToolCall>())
                                .memoryItems(new ArrayList<Object>())
                                .build();
                    }

                    @Override
                    public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                        return create(prompt);
                    }
                };
                AgentContext childContext = AgentContext.builder()
                        .modelClient(blockingChildClient)
                        .toolExecutor(new CountingToolExecutor())
                        .memory(new InMemoryAgentMemory())
                        .options(AgentOptions.builder().build())
                        .model("test-model")
                        .build();
                try {
                    sharedRuntime.run(childContext, AgentRequest.builder().input("child").build());
                } catch (Exception ignored) {
                    // Simulate DefaultCodingRuntime.runTask() catching child exception and returning JSON
                }
                return "{\"status\":\"failed\"}";
            }
        };

        final AgentContext outerContext = AgentContext.builder()
                .modelClient(new LoopingToolCallClient())
                .toolExecutor(nestedSwallowingExecutor)
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder().build())
                .model("test-model")
                .build();

        Thread agentThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    sharedRuntime.run(outerContext, AgentRequest.builder().input("outer").build());
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            }
        });
        agentThread.setDaemon(true);
        agentThread.start();

        Assert.assertTrue("Child run should start", insideChild.await(5, TimeUnit.SECONDS));
        sharedRuntime.cancel();
        agentThread.join(5000);

        Throwable error = errorRef.get();
        Assert.assertNotNull("Expected outer run to abort on preserved cancel flag", error);
        Assert.assertTrue("Expected InterruptedException, got: " + error.getClass().getName(),
                error instanceof InterruptedException);
    }

    // ---- helpers ----

    private static class LoopingToolCallClient implements AgentModelClient {
        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            List<AgentToolCall> calls = Arrays.asList(AgentToolCall.builder()
                    .callId("call_loop")
                    .name("echo")
                    .arguments("{}")
                    .type("function_call")
                    .build());
            return AgentModelResult.builder()
                    .toolCalls(calls)
                    .memoryItems(new ArrayList<Object>())
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            return create(prompt);
        }
    }

    private static class FiniteToolCallClient implements AgentModelClient {
        private int remainingToolCalls;

        FiniteToolCallClient(int toolCalls) {
            this.remainingToolCalls = toolCalls;
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (remainingToolCalls-- > 0) {
                return AgentModelResult.builder()
                        .toolCalls(Arrays.asList(AgentToolCall.builder()
                                .callId("call_finite")
                                .name("echo")
                                .arguments("{}")
                                .type("function_call")
                                .build()))
                        .memoryItems(new ArrayList<Object>())
                        .build();
            }
            return AgentModelResult.builder()
                    .outputText("done")
                    .toolCalls(new ArrayList<AgentToolCall>())
                    .memoryItems(new ArrayList<Object>())
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            return create(prompt);
        }
    }

    private static class FixedTokenClient implements AgentModelClient {
        private final long inputTokens;
        private final long outputTokens;
        private final boolean withToolCall;

        FixedTokenClient(long inputTokens, long outputTokens, boolean withToolCall) {
            this.inputTokens = inputTokens;
            this.outputTokens = outputTokens;
            this.withToolCall = withToolCall;
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            AgentModelResult.AgentModelResultBuilder builder = AgentModelResult.builder()
                    .inputTokens(inputTokens)
                    .outputTokens(outputTokens)
                    .memoryItems(new ArrayList<Object>());
            if (withToolCall) {
                builder.toolCalls(Arrays.asList(AgentToolCall.builder()
                        .callId("call_t")
                        .name("echo")
                        .arguments("{}")
                        .type("function_call")
                        .build()));
            } else {
                builder.outputText("done");
                builder.toolCalls(new ArrayList<AgentToolCall>());
            }
            return builder.build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            return create(prompt);
        }
    }

    private static class CountingToolExecutor implements ToolExecutor {
        private int count = 0;

        @Override
        public String execute(AgentToolCall call) {
            count += 1;
            return "{\"ok\":true}";
        }
    }
}
