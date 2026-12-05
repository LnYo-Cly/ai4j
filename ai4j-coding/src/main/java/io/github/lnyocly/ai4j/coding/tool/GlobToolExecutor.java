package io.github.lnyocly.ai4j.coding.tool;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolInputException;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.coding.CodingJson;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.tool.RipgrepSearchEngine;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;

public class GlobToolExecutor implements ToolExecutor {

    static final int DEFAULT_MAX_RESULTS = RipgrepSearchEngine.DEFAULT_GLOB_MAX_RESULTS;

    private final WorkspaceContext workspaceContext;

    public GlobToolExecutor(WorkspaceContext workspaceContext) {
        this.workspaceContext = workspaceContext;
    }

    @Override
    public String execute(AgentToolCall call) throws Exception {
        ObjectNode arguments = parseArguments(call == null ? null : call.getArguments());
        String pattern = safeTrim(CodingJson.getString(arguments, "pattern"));
        if (isBlank(pattern)) {
            throw new IllegalArgumentException("pattern is required");
        }
        String basePath = safeTrim(CodingJson.getString(arguments, "path"));
        if (isBlank(basePath)) {
            basePath = ".";
        }
        Integer maxResultsRaw = CodingJson.getInteger(arguments, "maxResults");
        int maxResults = maxResultsRaw == null || maxResultsRaw.intValue() <= 0
                ? DEFAULT_MAX_RESULTS
                : maxResultsRaw.intValue();

        final Path searchBase = workspaceContext.resolveReadablePath(basePath);
        if (!Files.exists(searchBase)) {
            throw new IllegalArgumentException("Path does not exist: " + basePath);
        }

        String matcherSyntax = pattern.startsWith("glob:") || pattern.startsWith("regex:")
                ? pattern
                : "glob:" + pattern;
        final PathMatcher matcher = FileSystems.getDefault().getPathMatcher(matcherSyntax);
        final PathMatcher zeroDirMatcher = matcherSyntax.startsWith("glob:**/")
                && matcherSyntax.length() > "glob:**/".length()
                ? FileSystems.getDefault().getPathMatcher("glob:" + matcherSyntax.substring("glob:**/".length()))
                : null;

        RipgrepSearchEngine.GlobResult result = RipgrepSearchEngine.glob(
                RipgrepSearchEngine.GlobRequest.builder()
                        .workspaceRoot(workspaceContext.getRoot())
                        .searchBase(searchBase)
                        .pattern(pattern)
                        .maxResults(maxResults)
                        .excludedPatterns(workspaceContext.getExcludedPaths())
                        .customExcludePredicate(new RipgrepSearchEngine.PathPredicate() {
                            @Override
                            public boolean test(Path path) {
                                return workspaceContext.isExcluded(path);
                            }
                        })
                        .customPathMatcher(new RipgrepSearchEngine.PathPredicate() {
                            @Override
                            public boolean test(Path fullPath) {
                                return matchesPath(fullPath, searchBase, matcher, zeroDirMatcher);
                            }
                        })
                        .build()
        );

        return CodingJson.toJson(result.toResponseMap(pattern, basePath));
    }

    private boolean matchesPath(Path fullPath, Path searchBase, PathMatcher matcher, PathMatcher zeroDirMatcher) {
        if (fullPath.equals(searchBase)) {
            Path fileName = fullPath.getFileName();
            return fileName != null && matchesEither(matcher, zeroDirMatcher, fileName);
        }
        if (fullPath.startsWith(searchBase)) {
            if (matchesEither(matcher, zeroDirMatcher, searchBase.relativize(fullPath))) {
                return true;
            }
        }
        Path matchedRoot = workspaceContext.findContainingRoot(fullPath);
        if (matchedRoot != null && fullPath.startsWith(matchedRoot)) {
            return matchesEither(matcher, zeroDirMatcher, matchedRoot.relativize(fullPath));
        }
        return false;
    }

    private static boolean matchesEither(PathMatcher primary, PathMatcher secondary, Path candidate) {
        return primary.matches(candidate) || (secondary != null && secondary.matches(candidate));
    }

    private ObjectNode parseArguments(String rawArguments) {
        if (rawArguments == null || rawArguments.trim().isEmpty()) {
            return CodingJson.newObject();
        }
        try {
            ObjectNode arguments = CodingJson.parseObject(rawArguments);
            if (arguments == null) {
                throw new AgentToolInputException("glob arguments must be a JSON object");
            }
            return arguments;
        } catch (AgentToolInputException input) {
            throw input;
        } catch (RuntimeException parseFailure) {
            throw new AgentToolInputException("glob arguments must be valid JSON: " + parseFailure.getMessage(), parseFailure);
        }
    }

    private static String safeTrim(String value) {
        return value == null ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
