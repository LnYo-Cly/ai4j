package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.AgentRuntime;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.memory.AgentMemory;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.agent.team.AgentTeam;
import io.github.lnyocly.ai4j.agent.team.AgentTeamBuilder;
import io.github.lnyocly.ai4j.agent.team.AgentTeamHook;
import io.github.lnyocly.ai4j.agent.team.AgentTeamMember;
import io.github.lnyocly.ai4j.agent.team.AgentTeamMemberResult;
import io.github.lnyocly.ai4j.agent.team.AgentTeamMessage;
import io.github.lnyocly.ai4j.agent.team.AgentTeamOptions;
import io.github.lnyocly.ai4j.agent.team.AgentTeamPlan;
import io.github.lnyocly.ai4j.agent.team.AgentTeamPlanner;
import io.github.lnyocly.ai4j.agent.team.AgentTeamResult;
import io.github.lnyocly.ai4j.agent.team.AgentTeamSynthesizer;
import io.github.lnyocly.ai4j.agent.team.AgentTeamTask;
import io.github.lnyocly.ai4j.agent.team.AgentTeamTaskState;
import io.github.lnyocly.ai4j.agent.team.InMemoryAgentTeamMessageBus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.SquadRunRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Bridges CLI/Harness {@code harness_team_run} onto the SDK's {@link AgentTeam} orchestration
 * engine (parallel execution, {@link InMemoryAgentTeamMessageBus}, task DAG dependencies,
 * {@link AgentTeamHook} lifecycle events, and pluggable {@code ai4j-sdk} / {@code acp} /
 * {@code a2a} runtime adapters).
 */
final class HarnessTeamExecutor {

    interface RuntimeInvoker {
        String invoke(String role, String systemPrompt, String userPrompt) throws Exception;
    }

    interface StepEmitter {
        void emit(String title, String status, String detail);
    }

    static final class ExecutionResult {
        final String teamId;
        final String synthesis;
        final List<Map<String, Object>> transcripts;
        final List<Map<String, Object>> taskStates;
        final List<Map<String, Object>> messages;
        final int rounds;
        final boolean parallel;

        ExecutionResult(String teamId,
                        String synthesis,
                        List<Map<String, Object>> transcripts,
                        List<Map<String, Object>> taskStates,
                        List<Map<String, Object>> messages,
                        int rounds,
                        boolean parallel) {
            this.teamId = teamId;
            this.synthesis = synthesis;
            this.transcripts = transcripts;
            this.taskStates = taskStates;
            this.messages = messages;
            this.rounds = rounds;
            this.parallel = parallel;
        }
    }

    private HarnessTeamExecutor() {
    }

    static List<String> deduplicateMembers(List<String> rawMembers) {
        if (rawMembers == null || rawMembers.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        Set<String> seenIds = new LinkedHashSet<String>();
        for (String raw : rawMembers) {
            String trimmed = safeTrim(raw);
            if (trimmed == null) {
                continue;
            }
            String resolvedId;
            try {
                resolvedId = AgentTeamMember.builder().id(trimmed).name(trimmed).build().resolveId();
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (seenIds.add(resolvedId)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    static int countPlannedTasks(ObjectNode params, List<String> uniqueMembers) {
        List<AgentTeamTask> explicit = parseExplicitTasks(params, uniqueMembers);
        return Math.max(uniqueMembers == null ? 0 : uniqueMembers.size(), explicit.size());
    }

    static ExecutionResult execute(final String objective,
                                   final String leaderId,
                                   final List<String> memberIds,
                                   final int leaderTurnBudget,
                                   final ObjectNode params,
                                   final SquadRunRecord squadRun,
                                   final HarnessCommandGateway gateway,
                                   final RuntimeInvoker invoker,
                                   final StepEmitter stepEmitter) throws Exception {
        final List<String> uniqueMembers = deduplicateMembers(memberIds);
        final boolean parallel = params == null || !params.has("parallel") || params.path("parallel").asBoolean(true);
        final int maxConcurrency = params != null && params.has("maxConcurrency")
                ? clamp(params.get("maxConcurrency").asInt(4), 1, 8)
                : clamp(uniqueMembers.size(), 1, 4);

        final List<AgentTeamMember> teamMembers = new ArrayList<AgentTeamMember>();
        for (final String memberId : uniqueMembers) {
            Agent memberAgent = buildRuntimeAdapterAgent(memberId, leaderId, invoker);
            teamMembers.add(AgentTeamMember.builder()
                    .id(memberId)
                    .name(memberId)
                    .description("Team member " + memberId + " led by " + leaderId)
                    .agent(memberAgent)
                    .build());
        }

        final List<AgentTeamTask> explicitTasks = parseExplicitTasks(params, uniqueMembers);
        AgentTeamPlanner planner = new AgentTeamPlanner() {
            @Override
            public AgentTeamPlan plan(String obj, List<AgentTeamMember> members, AgentTeamOptions options) {
                List<AgentTeamTask> planned = new ArrayList<AgentTeamTask>();
                if (!explicitTasks.isEmpty()) {
                    planned.addAll(explicitTasks);
                } else {
                    int idx = 1;
                    for (AgentTeamMember m : members) {
                        planned.add(AgentTeamTask.builder()
                                .id("task-" + idx++)
                                .memberId(m.resolveId())
                                .task("Analyze the shared objective from your `" + m.getName()
                                        + "` role perspective and provide 4-6 concrete findings and recommendations.")
                                .context("Shared Team Objective: " + obj)
                                .build());
                    }
                }
                return AgentTeamPlan.builder()
                        .tasks(planned)
                        .rawPlanText("Planned " + planned.size() + " tasks across " + members.size() + " members")
                        .build();
            }
        };

        AgentTeamSynthesizer synthesizer = new AgentTeamSynthesizer() {
            @Override
            public AgentResult synthesize(String obj,
                                          AgentTeamPlan plan,
                                          List<AgentTeamMemberResult> memberResults,
                                          AgentTeamOptions options) throws Exception {
                StringBuilder board = new StringBuilder();
                board.append("Team Objective: ").append(obj).append("\n\n");
                if (memberResults != null) {
                    for (AgentTeamMemberResult r : memberResults) {
                        board.append("### Member `").append(r.getMemberName() != null ? r.getMemberName() : r.getMemberId()).append("`");
                        if (r.getTaskId() != null) {
                            board.append(" (").append(r.getTaskId()).append(")");
                        }
                        board.append(":\n");
                        if (r.isSuccess()) {
                            board.append(r.getOutput() == null ? "" : r.getOutput()).append("\n\n");
                        } else {
                            board.append("[ERROR] ").append(r.getError()).append("\n\n");
                        }
                    }
                }
                String synthSys = "You are Squad Leader `" + leaderId + "`. Synthesize all member findings into a single "
                        + "clear, actionable synthesis with key agreements, risks, and next steps.";
                String output = invoker.invoke(leaderId, synthSys, board.toString());
                return AgentResult.builder()
                        .outputText(output == null ? "" : output)
                        .steps(1)
                        .build();
            }
        };

        final InMemoryAgentTeamMessageBus messageBus = new InMemoryAgentTeamMessageBus();
        AgentTeamOptions options = AgentTeamOptions.builder()
                .parallelDispatch(parallel)
                .maxConcurrency(maxConcurrency)
                .continueOnMemberError(true)
                .enableMessageBus(true)
                .enableMemberTeamTools(false)
                .maxRounds(Math.max(1, leaderTurnBudget * 2))
                .build();

        AgentTeamHook hook = new AgentTeamHook() {
            @Override
            public void beforeTask(String obj, AgentTeamTask task, AgentTeamMember member) {
                if (stepEmitter != null) {
                    String mName = member != null ? member.getName() : (task != null ? task.getMemberId() : "member");
                    stepEmitter.emit("member:" + mName, "running",
                            task == null ? "Executing task" : clip(task.getTask(), 120));
                }
            }

            @Override
            public void afterTask(String obj, AgentTeamMemberResult result) {
                if (result == null) {
                    return;
                }
                String mName = result.getMemberName() != null ? result.getMemberName() : result.getMemberId();
                String summary = result.isSuccess() ? result.getOutput() : ("ERROR: " + result.getError());
                if (gateway != null && squadRun != null) {
                    synchronized (gateway) {
                        try {
                            gateway.recordSquadLeaderTurn(squadRun.getSquadRunId(),
                                    "ASK_MEMBER", mName,
                                    "Collected perspective from " + mName,
                                    clip(summary, 600),
                                    HarnessActor.agent(leaderId));
                        } catch (RuntimeException ignored) {
                            // Explicit tight leaderTurnBudget should not block terminal step emission.
                        }
                    }
                }
                if (stepEmitter != null) {
                    stepEmitter.emit("member:" + mName, result.isSuccess() ? "done" : "failed", clip(summary, 120));
                }
            }
        };

        String teamId = squadRun != null && squadRun.getSquadRunId() != null
                ? squadRun.getSquadRunId()
                : ("team-" + System.currentTimeMillis());

        AgentTeam team = AgentTeamBuilder.builder()
                .teamId(teamId)
                .members(teamMembers)
                .planner(planner)
                .synthesizer(synthesizer)
                .messageBus(messageBus)
                .options(options)
                .hook(hook)
                .build();

        AgentTeamResult teamResult = team.run(objective);

        List<Map<String, Object>> transcripts = new ArrayList<Map<String, Object>>();
        if (teamResult.getMemberResults() != null) {
            for (AgentTeamMemberResult mr : teamResult.getMemberResults()) {
                Map<String, Object> entry = new LinkedHashMap<String, Object>();
                entry.put("taskId", mr.getTaskId());
                entry.put("member", mr.getMemberName() != null ? mr.getMemberName() : mr.getMemberId());
                entry.put("memberId", mr.getMemberId());
                entry.put("status", mr.getTaskStatus() == null ? (mr.isSuccess() ? "COMPLETED" : "FAILED") : mr.getTaskStatus().name());
                entry.put("durationMs", Long.valueOf(mr.getDurationMillis()));
                entry.put("output", mr.isSuccess() ? mr.getOutput() : ("ERROR: " + mr.getError()));
                if (!mr.isSuccess()) {
                    entry.put("error", mr.getError());
                }
                transcripts.add(entry);
            }
        }

        List<Map<String, Object>> taskStates = new ArrayList<Map<String, Object>>();
        if (teamResult.getTaskStates() != null) {
            for (AgentTeamTaskState st : teamResult.getTaskStates()) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("taskId", st.getTaskId());
                row.put("memberId", st.getClaimedBy() != null ? st.getClaimedBy()
                        : (st.getTask() != null ? st.getTask().getMemberId() : null));
                row.put("status", st.getStatus() == null ? "UNKNOWN" : st.getStatus().name());
                row.put("detail", st.getDetail());
                taskStates.add(row);
            }
        }

        List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
        if (teamResult.getMessages() != null) {
            for (AgentTeamMessage m : teamResult.getMessages()) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("id", m.getId());
                row.put("from", m.getFromMemberId());
                row.put("to", m.getToMemberId());
                row.put("type", m.getType());
                row.put("taskId", m.getTaskId());
                row.put("content", clip(m.getContent(), 400));
                row.put("createdAt", Long.valueOf(m.getCreatedAt()));
                messages.add(row);
            }
        }

        return new ExecutionResult(
                teamResult.getTeamId(),
                teamResult.getOutput() == null ? "" : teamResult.getOutput(),
                transcripts,
                taskStates,
                messages,
                teamResult.getRounds(),
                parallel
        );
    }

    private static Agent buildRuntimeAdapterAgent(final String memberName,
                                                  final String leaderId,
                                                  final RuntimeInvoker invoker) {
        final String sysPrompt = "You are Team Member `" + memberName + "` inside an AgentTeam Squad led by `" + leaderId + "`. "
                + "Provide your focused domain perspective and concrete findings in 4-6 bullet points.";
        AgentRuntime runtime = new AgentRuntime() {
            @Override
            public AgentResult run(AgentContext context, AgentRequest request) throws Exception {
                String input = request == null || request.getInput() == null ? "" : String.valueOf(request.getInput());
                String output = invoker.invoke(memberName, sysPrompt, input);
                return AgentResult.builder().outputText(output == null ? "" : output).steps(1).build();
            }

            @Override
            public void runStream(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
                AgentResult res = run(context, request);
                if (listener != null) {
                    listener.onEvent(AgentEvent.builder()
                            .type(AgentEventType.FINAL_OUTPUT)
                            .step(1)
                            .message(res.getOutputText())
                            .build());
                }
            }
        };
        AgentContext ctx = AgentContext.builder()
                .memory(new InMemoryAgentMemory())
                .systemPrompt(sysPrompt)
                .build();
        return new Agent(runtime, ctx, new Supplier<AgentMemory>() {
            @Override
            public AgentMemory get() {
                return new InMemoryAgentMemory();
            }
        });
    }

    private static List<AgentTeamTask> parseExplicitTasks(ObjectNode params, List<String> memberIds) {
        if (params == null || !params.has("tasks") || !params.get("tasks").isArray()) {
            return Collections.emptyList();
        }
        ArrayNode arr = (ArrayNode) params.get("tasks");
        List<AgentTeamTask> out = new ArrayList<AgentTeamTask>();
        for (int i = 0; i < arr.size(); i++) {
            JsonNode n = arr.get(i);
            if (n == null || !n.isObject()) {
                continue;
            }
            String taskText = safeTrim(n.path("task").asText(null));
            if (taskText == null) {
                continue;
            }
            String id = safeTrim(n.path("id").asText(null));
            String member = safeTrim(n.path("memberId").asText(null));
            if (member == null && !memberIds.isEmpty()) {
                member = memberIds.get(i % memberIds.size());
            }
            String context = safeTrim(n.path("context").asText(null));
            List<String> dependsOn = new ArrayList<String>();
            JsonNode deps = n.get("dependsOn");
            if (deps != null && deps.isArray()) {
                for (JsonNode d : deps) {
                    String ds = safeTrim(d.asText(null));
                    if (ds != null) dependsOn.add(ds);
                }
            }
            out.add(AgentTeamTask.builder()
                    .id(id == null ? ("task-" + (i + 1)) : id)
                    .memberId(member)
                    .task(taskText)
                    .context(context)
                    .dependsOn(dependsOn.isEmpty() ? null : dependsOn)
                    .build());
        }
        return out;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String safeTrim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }
}
