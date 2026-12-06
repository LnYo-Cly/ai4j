package io.github.lnyocly.ai4j.cli.command;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * CLI execution support for M2 {@code dispatch}, {@code dispatch-review}, and
 * {@code recover-dispatch} commands backed by {@link HarnessPackageCliSupport}.
 */
final class HarnessDispatchCliSupport {

    private final HarnessPackageCliSupport parent;

    HarnessDispatchCliSupport(HarnessPackageCliSupport parent) {
        this.parent = parent;
    }

    int runDispatch(List<String> args, TerminalIO terminal) {
        HarnessPackageCliSupport.CommonOpts common = new HarnessPackageCliSupport.CommonOpts();
        String taskId = null;
        String executionId = null;
        String parentExecutionId = null;
        String scope = null;
        String agentId = null;
        String squadId = null;
        String targetNodeId = null;
        String targetModel = null;
        String inputSummary = null;
        Integer priority = null;
        Long staleThresholdMs = null;
        boolean requireEligibleNode = false;
        boolean candidatesOnly = false;
        List<String> requiredTags = new ArrayList<String>();
        List<String> excludedActors = new ArrayList<String>();
        List<String> excludedNodeIds = new ArrayList<String>();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printDispatchHelp(terminal);
                return 0;
            }
            if ("--require-eligible-node".equals(arg)) {
                requireEligibleNode = true;
                continue;
            }
            if ("--candidates-only".equals(arg)) {
                candidatesOnly = true;
                continue;
            }
            int consumed = parent.parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String v;
            if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--task")) != null) {
                taskId = v;
                if ("--task".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--execution-id")) != null) {
                executionId = v;
                if ("--execution-id".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--parent-execution-id")) != null) {
                parentExecutionId = v;
                if ("--parent-execution-id".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--scope")) != null) {
                scope = v;
                if ("--scope".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--agent")) != null) {
                agentId = v;
                if ("--agent".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--squad")) != null) {
                squadId = v;
                if ("--squad".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--target-node")) != null) {
                targetNodeId = v;
                if ("--target-node".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--tag")) != null
                    || (v = HarnessPackageCliSupport.readOptionValue(args, i, "--tags")) != null) {
                HarnessPackageCliSupport.addCsvValues(requiredTags, v);
                if ("--tag".equals(arg) || "--tags".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--model")) != null) {
                targetModel = v;
                if ("--model".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--input")) != null) {
                inputSummary = v;
                if ("--input".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--priority")) != null) {
                priority = HarnessPackageCliSupport.parseInt(v);
                if (priority == null) {
                    return usageError(terminal, "--priority must be an integer", "dispatch");
                }
                if ("--priority".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--stale-threshold-ms")) != null) {
                staleThresholdMs = HarnessPackageCliSupport.parseLong(v);
                if (staleThresholdMs == null || staleThresholdMs.longValue() < 0L) {
                    return usageError(terminal, "--stale-threshold-ms must be a non-negative integer", "dispatch");
                }
                if ("--stale-threshold-ms".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--exclude-actor")) != null) {
                HarnessPackageCliSupport.addCsvValues(excludedActors, v);
                if ("--exclude-actor".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--exclude-node")) != null) {
                HarnessPackageCliSupport.addCsvValues(excludedNodeIds, v);
                if ("--exclude-node".equals(arg)) {
                    i++;
                }
            } else {
                return usageError(terminal, "Unknown option: " + arg, "dispatch");
            }
        }

        try {
            if (candidatesOnly) {
                StringBuilder qs = new StringBuilder();
                HarnessPackageCliSupport.appendQuery(qs, "scope", scope);
                HarnessPackageCliSupport.appendQuery(qs, "agentId", agentId);
                HarnessPackageCliSupport.appendQuery(qs, "squadId", squadId);
                HarnessPackageCliSupport.appendQuery(qs, "targetNodeId", targetNodeId);
                if (!requiredTags.isEmpty()) {
                    HarnessPackageCliSupport.appendQuery(qs, "requiredTags", HarnessPackageCliSupport.joinCsv(requiredTags));
                }
                if (!excludedNodeIds.isEmpty()) {
                    HarnessPackageCliSupport.appendQuery(qs, "excludedNodeIds", HarnessPackageCliSupport.joinCsv(excludedNodeIds));
                }
                if (staleThresholdMs != null) {
                    HarnessPackageCliSupport.appendQuery(qs, "staleNodeThresholdMs", String.valueOf(staleThresholdMs));
                }
                JsonNode resp = parent.sendRequest(common, "GET", "/dispatch/candidates" + qs, null, null);
                if (common.json) {
                    terminal.println(CliJson.toJson(resp));
                } else {
                    terminal.println("Dispatch candidates: eligible="
                            + CliJson.getIntValue(resp, "eligibleCount")
                            + "/" + CliJson.getIntValue(resp, "totalCount"));
                }
                return 0;
            }

            Map<String, Object> body = new LinkedHashMap<String, Object>();
            HarnessPackageCliSupport.putIfNotBlank(body, "taskId", taskId);
            HarnessPackageCliSupport.putIfNotBlank(body, "executionId", executionId);
            HarnessPackageCliSupport.putIfNotBlank(body, "parentExecutionId", parentExecutionId);
            HarnessPackageCliSupport.putIfNotBlank(body, "scopeKey", scope);
            HarnessPackageCliSupport.putIfNotBlank(body, "agentId", agentId);
            HarnessPackageCliSupport.putIfNotBlank(body, "squadId", squadId);
            HarnessPackageCliSupport.putIfNotBlank(body, "targetNodeId", targetNodeId);
            HarnessPackageCliSupport.putIfNotBlank(body, "targetModel", targetModel);
            HarnessPackageCliSupport.putIfNotBlank(body, "inputSummary", inputSummary);
            if (priority != null) {
                body.put("priority", priority);
            }
            if (!requiredTags.isEmpty()) {
                body.put("requiredTags", requiredTags);
            }
            if (!excludedActors.isEmpty()) {
                body.put("excludedActors", excludedActors);
            }
            if (!excludedNodeIds.isEmpty()) {
                body.put("excludedNodeIds", excludedNodeIds);
            }
            if (requireEligibleNode) {
                body.put("requireEligibleNode", Boolean.TRUE);
            }
            if (staleThresholdMs != null) {
                body.put("staleNodeThresholdMs", staleThresholdMs);
            }
            String idemKey = HarnessPackageCliSupport.ensureIdempotencyKey(common.idempotencyKey, "dispatch");
            JsonNode resp = parent.sendRequest(common, "POST", "/dispatch", body, idemKey);
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else {
                JsonNode exec = resp == null ? null : resp.get("execution");
                terminal.println("Dispatched execution: " + HarnessPackageCliSupport.safeText(CliJson.getString(exec, "executionId")));
                terminal.println("  status: " + HarnessPackageCliSupport.safeText(CliJson.getString(exec, "status")));
                if (!HarnessPackageCliSupport.isBlank(CliJson.getString(exec, "agentId"))) {
                    terminal.println("  agent:  " + CliJson.getString(exec, "agentId"));
                }
            }
            return 0;
        } catch (Exception ex) {
            return HarnessPackageCliSupport.fail(terminal, "dispatch", ex, common.token);
        }
    }

    int runDispatchReview(List<String> args, TerminalIO terminal) {
        HarnessPackageCliSupport.CommonOpts common = new HarnessPackageCliSupport.CommonOpts();
        String taskId = null;
        String submissionId = null;
        String reviewerAgentId = null;
        String targetNodeId = null;
        String targetModel = null;
        String inputSummary = null;
        Integer priority = null;
        boolean strictNodeIsolation = false;
        boolean requireEligibleNode = false;
        List<String> requiredTags = new ArrayList<String>();
        List<String> excludedActors = new ArrayList<String>();
        List<String> excludedNodeIds = new ArrayList<String>();

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printDispatchReviewHelp(terminal);
                return 0;
            }
            if ("--strict-node-isolation".equals(arg)) {
                strictNodeIsolation = true;
                continue;
            }
            if ("--require-eligible-node".equals(arg)) {
                requireEligibleNode = true;
                continue;
            }
            int consumed = parent.parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String v;
            if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--task")) != null) {
                taskId = v;
                if ("--task".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--submission")) != null) {
                submissionId = v;
                if ("--submission".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--reviewer")) != null) {
                reviewerAgentId = v;
                if ("--reviewer".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--target-node")) != null) {
                targetNodeId = v;
                if ("--target-node".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--tag")) != null
                    || (v = HarnessPackageCliSupport.readOptionValue(args, i, "--tags")) != null) {
                HarnessPackageCliSupport.addCsvValues(requiredTags, v);
                if ("--tag".equals(arg) || "--tags".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--model")) != null) {
                targetModel = v;
                if ("--model".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--input")) != null) {
                inputSummary = v;
                if ("--input".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--priority")) != null) {
                priority = HarnessPackageCliSupport.parseInt(v);
                if (priority == null) {
                    return usageError(terminal, "--priority must be an integer", "dispatch-review");
                }
                if ("--priority".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--exclude-actor")) != null) {
                HarnessPackageCliSupport.addCsvValues(excludedActors, v);
                if ("--exclude-actor".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--exclude-node")) != null) {
                HarnessPackageCliSupport.addCsvValues(excludedNodeIds, v);
                if ("--exclude-node".equals(arg)) {
                    i++;
                }
            } else if (!arg.startsWith("-") && taskId == null) {
                taskId = arg;
            } else {
                return usageError(terminal, "Unknown option: " + arg, "dispatch-review");
            }
        }
        if (HarnessPackageCliSupport.isBlank(taskId)) {
            return usageError(terminal, "--task <taskId> (or positional <taskId>) is required", "dispatch-review");
        }
        try {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            HarnessPackageCliSupport.putIfNotBlank(body, "submissionId", submissionId);
            HarnessPackageCliSupport.putIfNotBlank(body, "reviewerAgentId", reviewerAgentId);
            HarnessPackageCliSupport.putIfNotBlank(body, "targetNodeId", targetNodeId);
            HarnessPackageCliSupport.putIfNotBlank(body, "targetModel", targetModel);
            HarnessPackageCliSupport.putIfNotBlank(body, "inputSummary", inputSummary);
            if (priority != null) {
                body.put("priority", priority);
            }
            if (strictNodeIsolation) {
                body.put("strictNodeIsolation", Boolean.TRUE);
            }
            if (requireEligibleNode) {
                body.put("requireEligibleNode", Boolean.TRUE);
            }
            if (!requiredTags.isEmpty()) {
                body.put("requiredTags", requiredTags);
            }
            if (!excludedActors.isEmpty()) {
                body.put("excludedActors", excludedActors);
            }
            if (!excludedNodeIds.isEmpty()) {
                body.put("excludedNodeIds", excludedNodeIds);
            }
            String idemKey = HarnessPackageCliSupport.ensureIdempotencyKey(common.idempotencyKey, "dispatch-review");
            JsonNode resp = parent.sendRequest(common, "POST",
                    "/tasks/" + HarnessPackageCliSupport.urlEncode(taskId.trim()) + "/dispatch-review", body, idemKey);
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else {
                JsonNode exec = resp == null ? null : resp.get("execution");
                boolean reused = CliJson.getBooleanValue(resp, "alreadyDispatched");
                terminal.println((reused ? "Reused active review execution: " : "Dispatched review execution: ")
                        + HarnessPackageCliSupport.safeText(CliJson.getString(exec, "executionId")));
                terminal.println("  task:       " + taskId.trim());
                if (!HarnessPackageCliSupport.isBlank(CliJson.getString(exec, "reviewSubmissionId"))) {
                    terminal.println("  submission: " + CliJson.getString(exec, "reviewSubmissionId"));
                }
            }
            return 0;
        } catch (Exception ex) {
            return HarnessPackageCliSupport.fail(terminal, "dispatch-review", ex, common.token);
        }
    }

    int runRecoverDispatch(List<String> args, TerminalIO terminal) {
        HarnessPackageCliSupport.CommonOpts common = new HarnessPackageCliSupport.CommonOpts();
        String executionId = null;
        String mode = "REQUEUE";
        String targetNodeId = null;
        String reason = null;
        String expectedLeaseId = null;
        Long expectedVersion = null;
        Long expectedFencingToken = null;
        Long staleThresholdMs = null;
        Integer limit = null;
        boolean force = false;
        List<String> requiredTags = new ArrayList<String>();
        boolean hasTags = false;

        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                printRecoverHelp(terminal);
                return 0;
            }
            if ("--force".equals(arg)) {
                force = true;
                continue;
            }
            int consumed = parent.parseCommonOption(common, args, i, terminal);
            if (consumed < 0) {
                return 2;
            }
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            String v;
            if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--execution")) != null) {
                executionId = v;
                if ("--execution".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--mode")) != null) {
                mode = v.trim().toUpperCase(Locale.ROOT);
                if ("--mode".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--reason")) != null) {
                reason = v;
                if ("--reason".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--target-node")) != null) {
                targetNodeId = v;
                if ("--target-node".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--expected-lease-id")) != null) {
                expectedLeaseId = v;
                if ("--expected-lease-id".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--expected-version")) != null) {
                expectedVersion = HarnessPackageCliSupport.parseLong(v);
                if (expectedVersion == null) {
                    return usageError(terminal, "--expected-version must be an integer", "recover-dispatch");
                }
                if ("--expected-version".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--expected-fencing-token")) != null) {
                expectedFencingToken = HarnessPackageCliSupport.parseLong(v);
                if (expectedFencingToken == null) {
                    return usageError(terminal, "--expected-fencing-token must be an integer", "recover-dispatch");
                }
                if ("--expected-fencing-token".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--stale-threshold-ms")) != null) {
                staleThresholdMs = HarnessPackageCliSupport.parseLong(v);
                if (staleThresholdMs == null || staleThresholdMs.longValue() < 0L) {
                    return usageError(terminal, "--stale-threshold-ms must be a non-negative integer", "recover-dispatch");
                }
                if ("--stale-threshold-ms".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--limit")) != null) {
                limit = HarnessPackageCliSupport.parseInt(v);
                if (limit == null || limit.intValue() <= 0) {
                    return usageError(terminal, "--limit must be a positive integer", "recover-dispatch");
                }
                if ("--limit".equals(arg)) {
                    i++;
                }
            } else if ((v = HarnessPackageCliSupport.readOptionValue(args, i, "--tag")) != null
                    || (v = HarnessPackageCliSupport.readOptionValue(args, i, "--tags")) != null) {
                hasTags = true;
                HarnessPackageCliSupport.addCsvValues(requiredTags, v);
                if ("--tag".equals(arg) || "--tags".equals(arg)) {
                    i++;
                }
            } else if (!arg.startsWith("-") && executionId == null) {
                executionId = arg;
            } else {
                return usageError(terminal, "Unknown option: " + arg, "recover-dispatch");
            }
        }

        try {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("mode", mode);
            HarnessPackageCliSupport.putIfNotBlank(body, "reason", reason);
            if (staleThresholdMs != null) {
                body.put("staleNodeThresholdMs", staleThresholdMs);
            }
            String idemKey = HarnessPackageCliSupport.ensureIdempotencyKey(common.idempotencyKey, "recover");
            JsonNode resp;
            if (!HarnessPackageCliSupport.isBlank(executionId)) {
                if (force) {
                    body.put("force", Boolean.TRUE);
                }
                HarnessPackageCliSupport.putIfNotBlank(body, "targetNodeId", targetNodeId);
                HarnessPackageCliSupport.putIfNotBlank(body, "expectedLeaseId", expectedLeaseId);
                if (expectedVersion != null) {
                    body.put("expectedVersion", expectedVersion);
                }
                if (expectedFencingToken != null) {
                    body.put("expectedFencingToken", expectedFencingToken);
                }
                if (hasTags) {
                    body.put("requiredTags", requiredTags);
                }
                resp = parent.sendRequest(common, "POST",
                        "/executions/" + HarnessPackageCliSupport.urlEncode(executionId.trim()) + "/recover", body, idemKey);
            } else {
                if (limit != null) {
                    body.put("limit", limit);
                }
                resp = parent.sendRequest(common, "POST", "/dispatch/recover", body, idemKey);
            }
            if (common.json) {
                terminal.println(CliJson.toJson(resp));
            } else if (!HarnessPackageCliSupport.isBlank(executionId)) {
                JsonNode exec = resp == null ? null : resp.get("execution");
                terminal.println("Recovered execution: " + executionId.trim()
                        + " -> " + HarnessPackageCliSupport.safeText(CliJson.getString(exec, "status")));
            } else {
                terminal.println("Recovered stale dispatches: total="
                        + CliJson.getIntValue(resp, "recoveredCount")
                        + ", requeued=" + CliJson.getIntValue(resp, "requeuedCount")
                        + ", markedUnknown=" + CliJson.getIntValue(resp, "markedUnknownCount"));
            }
            return 0;
        } catch (Exception ex) {
            return HarnessPackageCliSupport.fail(terminal, "recover-dispatch", ex, common.token);
        }
    }

    private int usageError(TerminalIO terminal, String message, String sub) {
        terminal.errorln("Error: " + message);
        if ("dispatch".equals(sub)) {
            printDispatchHelp(terminal);
        } else if ("dispatch-review".equals(sub)) {
            printDispatchReviewHelp(terminal);
        } else {
            printRecoverHelp(terminal);
        }
        return 2;
    }

    static void printDispatchHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness dispatch --task <taskId> [--agent <id>] [--squad <id>] [--tags <csv>] [--target-node <nodeId>] [--candidates-only] [--json]");
    }

    static void printDispatchReviewHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness dispatch-review <taskId> [--submission <id>] [--reviewer <agentId>] [--strict-node-isolation] [--tags <csv>] [--json]");
    }

    static void printRecoverHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli harness recover-dispatch [<executionId>] [--mode REQUEUE|MARK_UNKNOWN] [--stale-threshold-ms <ms>] [--force] [--reason <text>] [--json]");
    }
}
