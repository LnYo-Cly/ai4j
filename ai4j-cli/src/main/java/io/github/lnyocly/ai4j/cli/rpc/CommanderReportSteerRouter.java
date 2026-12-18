package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAction;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoActionContext;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAuthorizationDecision;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAuthorizationPolicy;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoProfile;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadRecord;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadRuntime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Routes a child {@code runtime_report(question|blocker)} to its owning Commander
 * ({@link TaskThreadRuntime}) or, for top-level tasks without a parent Commander thread, to the
 * project-isolated {@link ProjectResidentCeoService}.
 *
 * <p>Inside authorized scope (checked against {@link ResidentCeoAuthorizationPolicy} action tiers)
 * the router injects guidance back to the reporting child through {@code runtime_steer}
 * ({@link HarnessCommandGateway#steer} or a custom {@link SteerSink}). Any Tier 2 forbidden or
 * over-privileged request (merge/release, force-push, secret/config write, force takeover,
 * review consent, task completion, CI gate change, or an explicit {@code ESCALATE_HUMAN} /
 * {@code DENY} decision) fails closed to {@code escalate_human} and is NEVER auto-steered.</p>
 */
final class CommanderReportSteerRouter {

    static final String REPORT_QUESTION = "question";
    static final String REPORT_BLOCKER = "blocker";

    static final String DECISION_ESCALATE_HUMAN = "escalate_human";
    static final String DECISION_DENY = "deny";

    static final String ERROR_EXECUTION_REQUIRED = "REPORT_CHILD_EXECUTION_REQUIRED";

    /** Tokens in {@code requestedAction}/{@code decision} that are always over-privileged. */
    private static final List<String> FORBIDDEN_ACTION_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "force_push", "force-push", "forcepush", "force push",
            "merge_pr", "merge-pr", "merge", "release", "deploy", "publish",
            "secret", "secret_write", "write_secret", "config_write", "write_config",
            "force_takeover", "task_complete", "review_consent", "modify_ci_gate"));

    /** Delivery seam for {@code runtime_steer}; defaults to {@link HarnessCommandGateway#steer}. */
    interface SteerSink {
        SteerRecord deliver(String executionId, String taskId, long expectedVersion,
                            String instructions, HarnessActor actor);
    }

    /** One child {@code runtime_report} entering the auto-steer router. */
    static final class ReportRequest {
        final String childExecutionId;
        final String childActorId;
        final String reportKind;
        final String summary;
        final String requestedAction;
        final String decision;
        final String guidance;
        final Map<String, Object> payload;

        private ReportRequest(Builder b) {
            this.childExecutionId = b.childExecutionId;
            this.childActorId = b.childActorId;
            this.reportKind = b.reportKind;
            this.summary = b.summary;
            this.requestedAction = b.requestedAction;
            this.decision = b.decision;
            this.guidance = b.guidance;
            this.payload = b.payload == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(b.payload));
        }

        static Builder builder(String childExecutionId, String reportKind) {
            return new Builder(childExecutionId, reportKind);
        }

        static final class Builder {
            private final String childExecutionId;
            private final String reportKind;
            private String childActorId;
            private String summary;
            private String requestedAction;
            private String decision;
            private String guidance;
            private Map<String, Object> payload;

            private Builder(String childExecutionId, String reportKind) {
                this.childExecutionId = childExecutionId;
                this.reportKind = reportKind;
            }

            Builder childActorId(String value) { this.childActorId = value; return this; }
            Builder summary(String value) { this.summary = value; return this; }
            Builder requestedAction(String value) { this.requestedAction = value; return this; }
            Builder decision(String value) { this.decision = value; return this; }
            Builder guidance(String value) { this.guidance = value; return this; }
            Builder payload(Map<String, Object> value) { this.payload = value; return this; }

            ReportRequest build() {
                return new ReportRequest(this);
            }
        }
    }

    enum Outcome { STEERED, ESCALATED }

    /** Result of routing one report: either a delivered {@code runtime_steer} or an escalation. */
    static final class RoutingOutcome {
        private final Outcome outcome;
        private final String steerId;
        private final String escalationId;
        private final String threadId;
        private final String supervisorActorId;
        private final String reason;

        private RoutingOutcome(Outcome outcome, String steerId, String escalationId,
                               String threadId, String supervisorActorId, String reason) {
            this.outcome = outcome;
            this.steerId = steerId;
            this.escalationId = escalationId;
            this.threadId = threadId;
            this.supervisorActorId = supervisorActorId;
            this.reason = reason;
        }

        Outcome getOutcome() {
            return outcome;
        }

        String getSteerId() {
            return steerId;
        }

        String getEscalationId() {
            return escalationId;
        }

        String getThreadId() {
            return threadId;
        }

        String getSupervisorActorId() {
            return supervisorActorId;
        }

        String getReason() {
            return reason;
        }

        boolean isSteered() {
            return outcome == Outcome.STEERED;
        }

        boolean isEscalated() {
            return outcome == Outcome.ESCALATED;
        }
    }

    private final HarnessCommandGateway gateway;
    private final TaskThreadRuntime threadRuntime;
    private final ProjectResidentCeoService ceoService;
    private final SteerSink steerSink;
    private final ResidentCeoAuthorizationPolicy authorizationPolicy = new ResidentCeoAuthorizationPolicy();

    CommanderReportSteerRouter(HarnessCommandGateway gateway,
                               TaskThreadRuntime threadRuntime,
                               ProjectResidentCeoService ceoService) {
        this(gateway, threadRuntime, ceoService, null);
    }

    CommanderReportSteerRouter(HarnessCommandGateway gateway,
                               TaskThreadRuntime threadRuntime,
                               ProjectResidentCeoService ceoService,
                               SteerSink steerSink) {
        if (gateway == null) {
            throw new IllegalArgumentException("Harness command gateway is required");
        }
        this.gateway = gateway;
        this.threadRuntime = threadRuntime;
        this.ceoService = ceoService;
        this.steerSink = steerSink == null ? new SteerSink() {
            @Override
            public SteerRecord deliver(String executionId, String taskId, long expectedVersion,
                                       String instructions, HarnessActor actor) {
                return gateway.steer(executionId, taskId, expectedVersion, instructions, actor);
            }
        } : steerSink;
    }

    /**
     * Routes one {@code runtime_report(question|blocker)}: escalates over-privileged requests,
     * otherwise wakes the owning Commander thread (when present) and delivers an authorized
     * {@code runtime_steer} back to the reporting child.
     */
    RoutingOutcome route(ReportRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("report request is required");
        }
        String childExecutionId = trim(request.childExecutionId);
        if (childExecutionId == null) {
            throw new IllegalArgumentException(ERROR_EXECUTION_REQUIRED);
        }
        ExecutionRecord child = gateway.getExecution(childExecutionId);
        if (child == null) {
            throw new IllegalArgumentException("child execution not found: " + childExecutionId);
        }
        TaskRecord task = trim(child.getTaskId()) == null ? null : gateway.getTask(child.getTaskId());
        TaskThreadRecord thread = threadRuntime == null
                ? null : threadRuntime.findThreadForChild(childExecutionId);
        ExecutionRecord parent = trim(child.getParentExecutionId()) == null
                ? null : gateway.getExecution(child.getParentExecutionId());
        String ownerPerson = ownerPerson(task);

        // 1. Fail closed on Tier 2 / over-privileged / explicit escalation requests.
        String forbiddenReason = forbiddenReason(request);
        if (forbiddenReason != null) {
            return escalate(request, child, task, thread, ownerPerson, forbiddenReason);
        }

        // 2. Evaluate the requested action against the Resident CEO tier matrix.
        ResidentCeoAction action = resolveAction(request);
        ResidentCeoProfile profile = profileFor(task, ownerPerson);
        ResidentCeoActionContext context = ResidentCeoActionContext.builder()
                .callerActorId(commanderActorId(thread, parent, ownerPerson))
                .senderActorId(trim(request.childActorId))
                .leaseOwnerPersonId(ownerPerson)
                .targetRef(childExecutionId)
                .summary(request.summary)
                .build();
        ResidentCeoAuthorizationDecision decision = authorizationPolicy.evaluate(action, profile, context);
        if (!decision.isAllowed()) {
            return escalate(request, child, task, thread, ownerPerson, decision.getReasonCode()
                    + ": " + decision.getMessage());
        }

        // 3. Authorized: wake the owning Commander thread, then inject runtime_steer.
        if (thread != null && threadRuntime != null) {
            threadRuntime.reportFromChild(thread.getThreadId(), childExecutionId,
                    request.childActorId, request.reportKind, request.summary,
                    request.requestedAction, request.payload);
        }
        HarnessActor supervisor = supervisorActor(thread, parent, ownerPerson);
        String guidance = guidanceFor(request);
        ExecutionRecord latest = gateway.getExecution(childExecutionId);
        long expectedVersion = latest == null ? child.getVersion() : latest.getVersion();
        SteerRecord steer = steerSink.deliver(childExecutionId, child.getTaskId(),
                expectedVersion, guidance, supervisor);
        return new RoutingOutcome(Outcome.STEERED, steer == null ? null : steer.getSteerId(),
                null, thread == null ? null : thread.getThreadId(),
                supervisor == null ? null : supervisor.getId(), decision.getReasonCode());
    }

    // ---- Classification ----

    private static String forbiddenReason(ReportRequest request) {
        String decision = normalizeToken(request.decision);
        if (DECISION_ESCALATE_HUMAN.equals(decision) || DECISION_DENY.equals(decision)) {
            return "explicit_child_decision:" + decision;
        }
        Object payloadDecision = request.payload.get("decision");
        String payloadToken = normalizeToken(payloadDecision == null ? null : String.valueOf(payloadDecision));
        if (DECISION_ESCALATE_HUMAN.equals(payloadToken) || DECISION_DENY.equals(payloadToken)) {
            return "explicit_child_decision:" + payloadToken;
        }
        ResidentCeoAction action = ResidentCeoAction.fromWire(request.requestedAction);
        if (action != null && action.isTier2()) {
            return "tier2_forbidden:" + action.wireValue();
        }
        String raw = normalizeToken(request.requestedAction);
        if (raw != null) {
            for (String token : FORBIDDEN_ACTION_TOKENS) {
                if (raw.equals(token) || raw.contains(token)) {
                    return "over_privileged_action:" + request.requestedAction;
                }
            }
        }
        return null;
    }

    private static ResidentCeoAction resolveAction(ReportRequest request) {
        ResidentCeoAction action = ResidentCeoAction.fromWire(request.requestedAction);
        return action == null ? ResidentCeoAction.RUNTIME_STEER : action;
    }

    private static String guidanceFor(ReportRequest request) {
        String guidance = trim(request.guidance);
        if (guidance != null) {
            return guidance;
        }
        String kind = trim(request.reportKind);
        String summary = trim(request.summary);
        StringBuilder sb = new StringBuilder("Commander guidance on ");
        sb.append(kind == null ? "report" : kind);
        if (summary != null) {
            sb.append(": ").append(summary);
        }
        sb.append(" -- continue within your current scope and report back when resolved.");
        return sb.toString();
    }

    // ---- Escalation ----

    private RoutingOutcome escalate(ReportRequest request,
                                    ExecutionRecord child,
                                    TaskRecord task,
                                    TaskThreadRecord thread,
                                    String ownerPerson,
                                    String reason) {
        HarnessActor supervisor = supervisorActor(thread, parentOf(child), ownerPerson);
        String question = trim(request.summary) == null
                ? "Child report requires human decision (" + request.reportKind + ")"
                : request.summary;
        List<String> options = new ArrayList<String>();
        options.add("Approve the requested action for the child");
        options.add("Deny the requested action and keep the child in its current scope");
        HarnessEscalateSpec spec = HarnessEscalateSpec.builder()
                .scopeKey(task == null ? child.getScopeKey() : task.getScopeKey())
                .taskId(task == null ? child.getTaskId() : task.getTaskId())
                .executionId(child.getExecutionId())
                .question(question)
                .options(options)
                .recommend("Deny the requested action and keep the child in its current scope")
                .reason(reason)
                .createWait(true)
                .metadata(new LinkedHashMap<String, Object>())
                .build();
        EscalationRecord escalation = gateway.escalate(spec, supervisor);
        if (thread != null && threadRuntime != null) {
            threadRuntime.reportFromChild(thread.getThreadId(), child.getExecutionId(),
                    request.childActorId, request.reportKind, request.summary,
                    request.requestedAction, request.payload);
        }
        return new RoutingOutcome(Outcome.ESCALATED, null,
                escalation == null ? null : escalation.getEscalationId(),
                thread == null ? null : thread.getThreadId(),
                supervisor == null ? null : supervisor.getId(), reason);
    }

    private ExecutionRecord parentOf(ExecutionRecord child) {
        String parentId = child == null ? null : trim(child.getParentExecutionId());
        return parentId == null ? null : gateway.getExecution(parentId);
    }

    // ---- Identity & profile resolution ----

    private ResidentCeoProfile profileFor(TaskRecord task, String ownerPerson) {
        String project = task == null ? null : trim(task.getScopeKey());
        String owner = ownerPerson == null ? "owner" : ownerPerson;
        if (ceoService != null) {
            return ceoService.stateFor(project == null ? "default" : project, owner).profile;
        }
        return ResidentCeoProfile.builder()
                .projectId(project == null ? "default" : project)
                .personId(owner)
                .build();
    }

    private static String ownerPerson(TaskRecord task) {
        if (task == null) {
            return null;
        }
        String createdBy = trim(task.getCreatedBy());
        if (createdBy == null) {
            return null;
        }
        String stripped = trim(VersionedGovernanceSupport.stripActorPrefix(createdBy));
        return stripped == null ? null : stripped.toLowerCase(Locale.ROOT);
    }

    private static String commanderActorId(TaskThreadRecord thread,
                                           ExecutionRecord parent,
                                           String ownerPerson) {
        if (thread != null && trim(thread.getCommanderActorId()) != null) {
            return thread.getCommanderActorId().trim();
        }
        if (parent != null) {
            String agentId = trim(parent.getAgentId());
            if (agentId != null) {
                return agentId;
            }
            String workerId = trim(parent.getWorkerId());
            if (workerId != null) {
                return workerId;
            }
        }
        return ownerPerson == null ? null : "resident-ceo:" + ownerPerson;
    }

    /**
     * Supervisor identity used for the steer/escalation: the parent Commander for subordinate
     * executions, or the owner-bound Resident CEO for top-level tasks without a parent.
     */
    private static HarnessActor supervisorActor(TaskThreadRecord thread,
                                                ExecutionRecord parent,
                                                String ownerPerson) {
        if (parent != null) {
            String agentId = trim(parent.getAgentId());
            if (agentId != null) {
                return HarnessActor.agent(agentId);
            }
            String workerId = trim(parent.getWorkerId());
            if (workerId != null) {
                return HarnessActor.agent(workerId);
            }
        }
        if (thread != null && trim(thread.getCommanderActorId()) != null) {
            return HarnessActor.agent(thread.getCommanderActorId().trim());
        }
        if (ownerPerson != null) {
            return HarnessActor.agent("resident-ceo:" + ownerPerson);
        }
        return HarnessActor.system("commander-report-router");
    }

    private static String normalizeToken(String raw) {
        String trimmed = trim(raw);
        if (trimmed == null) {
            return null;
        }
        return trimmed.toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}