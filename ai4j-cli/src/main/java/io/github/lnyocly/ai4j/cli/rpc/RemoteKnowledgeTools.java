package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Adapt only the Hub-bound chat schema. Local management keeps its existing tool contract. */
final class RemoteKnowledgeTools {
    static final String DECISION_MANAGE = "harness_decision_manage";

    private RemoteKnowledgeTools() {}

    static boolean isDecision(String name) {
        return DECISION_MANAGE.equals(name) || HarnessToolNames.DECISION_PROPOSE.equals(name);
    }

    static boolean supports(String name) {
        return isDecision(name) || HarnessToolNames.FACT_RECORD.equals(name) || HarnessToolNames.EVIDENCE_RECORD.equals(name);
    }

    static boolean isManagementTool(String name) {
        return DECISION_MANAGE.equals(name) || HarnessToolNames.isManagementTool(name);
    }

    static List<Object> forHub(List<Object> tools) {
        for (int i = 0; i < tools.size(); i++) {
            if (!(tools.get(i) instanceof Tool)) continue;
            Tool.Function original = ((Tool) tools.get(i)).getFunction();
            String name = original.getName();
            if (!supports(name)) continue;
            Map<String, Tool.Function.Property> fields = new LinkedHashMap<>(original.getParameters().getProperties());
            String operations;
            if (isDecision(name)) {
                name = DECISION_MANAGE;
                fields.remove("status");
                fields.put("decisionId", new Tool.Function.Property("string", "Decision id for get.", null, null));
                operations = "propose, list or get. Only the project owner may resolve decisions.";
            } else if (HarnessToolNames.FACT_RECORD.equals(name)) {
                fields.remove("reason");
                operations = "record, list or get.";
            } else {
                operations = "record or list.";
            }
            fields.put("operation", new Tool.Function.Property("string", operations, null, null));
            Tool.Function.Parameter params = new Tool.Function.Parameter("object", fields, Collections.singletonList("operation"));
            tools.set(i, new Tool("function", new Tool.Function(name, "Bound Hub project: " + operations, params)));
        }
        return tools;
    }
}
