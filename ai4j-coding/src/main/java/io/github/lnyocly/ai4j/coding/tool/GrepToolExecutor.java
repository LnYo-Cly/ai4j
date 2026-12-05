package io.github.lnyocly.ai4j.coding.tool;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolInputException;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.coding.CodingJson;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.tool.RipgrepSearchEngine;

import java.nio.file.Files;
import java.nio.file.Path;

public class GrepToolExecutor implements ToolExecutor {

    static final int DEFAULT_MAX_RESULTS = RipgrepSearchEngine.DEFAULT_GREP_MAX_RESULTS;

    private final WorkspaceContext workspaceContext;

    public GrepToolExecutor(WorkspaceContext workspaceContext) {
        this.workspaceContext = workspaceContext;
    }

    @Override
    public String execute(AgentToolCall call) throws Exception {
        ObjectNode arguments = parseArguments(call == null ? null : call.getArguments());
        String patternStr = safeTrim(CodingJson.getString(arguments, "pattern"));
        if (isBlank(patternStr)) {
            throw new IllegalArgumentException("pattern is required");
        }
        String basePath = safeTrim(CodingJson.getString(arguments, "path"));
        if (isBlank(basePath)) {
            basePath = ".";
        }
        String glob = firstNonBlank(safeTrim(CodingJson.getString(arguments, "glob")),
                safeTrim(CodingJson.getString(arguments, "include")));
        String type = safeTrim(CodingJson.getString(arguments, "type"));
        String outputMode = safeTrim(CodingJson.getString(arguments, "outputMode"));
        Integer contextLines = CodingJson.getInteger(arguments, "context");
        Integer before = CodingJson.getInteger(arguments, "before");
        Integer after = CodingJson.getInteger(arguments, "after");
        int beforeCtx = before != null
                ? Math.max(0, before.intValue())
                : (contextLines != null ? Math.max(0, contextLines.intValue()) : 0);
        int afterCtx = after != null
                ? Math.max(0, after.intValue())
                : (contextLines != null ? Math.max(0, contextLines.intValue()) : 0);

        Boolean caseInsensitive = CodingJson.getBoolean(arguments, "caseInsensitive");
        Boolean fixedStrings = CodingJson.getBoolean(arguments, "fixedStrings");
        Boolean multiline = CodingJson.getBoolean(arguments, "multiline");
        Integer maxResultsRaw = CodingJson.getInteger(arguments, "maxResults");
        int maxResults = maxResultsRaw == null || maxResultsRaw.intValue() <= 0
                ? DEFAULT_MAX_RESULTS
                : maxResultsRaw.intValue();

        Path searchBase = workspaceContext.resolveReadablePath(basePath);
        if (!Files.exists(searchBase)) {
            throw new IllegalArgumentException("Path does not exist: " + basePath);
        }

        RipgrepSearchEngine.GrepResult result = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(workspaceContext.getRoot())
                        .searchBase(searchBase)
                        .pattern(patternStr)
                        .glob(glob)
                        .type(type)
                        .outputMode(outputMode)
                        .beforeContext(beforeCtx)
                        .afterContext(afterCtx)
                        .caseInsensitive(Boolean.TRUE.equals(caseInsensitive))
                        .fixedStrings(Boolean.TRUE.equals(fixedStrings))
                        .multiline(Boolean.TRUE.equals(multiline))
                        .maxResults(maxResults)
                        .excludedPatterns(workspaceContext.getExcludedPaths())
                        .customExcludePredicate(new RipgrepSearchEngine.PathPredicate() {
                            @Override
                            public boolean test(Path path) {
                                return workspaceContext.isExcluded(path);
                            }
                        })
                        .build()
        );

        return CodingJson.toJson(result.toResponseMap(patternStr, basePath));
    }

    private ObjectNode parseArguments(String rawArguments) {
        if (rawArguments == null || rawArguments.trim().isEmpty()) {
            return CodingJson.newObject();
        }
        try {
            ObjectNode arguments = CodingJson.parseObject(rawArguments);
            if (arguments == null) {
                throw new AgentToolInputException("grep arguments must be a JSON object");
            }
            return arguments;
        } catch (AgentToolInputException input) {
            throw input;
        } catch (RuntimeException parseFailure) {
            throw new AgentToolInputException("grep arguments must be valid JSON: " + parseFailure.getMessage(), parseFailure);
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (!isBlank(a)) {
            return a;
        }
        return isBlank(b) ? null : b;
    }

    private static String safeTrim(String value) {
        return value == null ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
