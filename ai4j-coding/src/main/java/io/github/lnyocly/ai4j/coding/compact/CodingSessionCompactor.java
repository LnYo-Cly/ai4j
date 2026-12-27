package io.github.lnyocly.ai4j.coding.compact;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolVisibility;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.CodingJson;
import io.github.lnyocly.ai4j.coding.CodingSessionCheckpoint;
import io.github.lnyocly.ai4j.coding.CodingSessionCheckpointFormatter;
import io.github.lnyocly.ai4j.coding.CodingSessionCompactResult;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class CodingSessionCompactor {

    public static final String FORKED_COMPACT_MARKER = "This is a forked context compaction request.";

    private static final int MAX_SUMMARIZATION_PROMPT_TOO_LONG_RETRIES = 3;
    private static final double PROMPT_TOO_LONG_RETRY_DROP_RATIO = 0.25d;
    private static final int FALLBACK_RECENT_CONTEXT_ITEMS = 6;
    private static final int MAX_ACTIVE_FILES_SNAPSHOT = 20;
    private static final String COMPACTION_FALLBACK_MARKER = "**Compaction fallback**";
    private static final String SESSION_MEMORY_FALLBACK_MARKER = "**Session-memory fallback**";

    private static final String SUMMARIZATION_SYSTEM_PROMPT =
            "You create context checkpoint summaries for coding sessions. "
                    + "Do not call any tools. Respond with plain text containing an <analysis> scratchpad followed by a <summary> block.";

    private static final String COMPACT_PREAMBLE =
            "CRITICAL: " + FORKED_COMPACT_MARKER
                    + " DO NOT call any tools, DO NOT continue executing the task, and DO NOT emit tool calls. "
                    + "Respond with plain text ONLY.\n\n";

    private static final String NINE_SECTION_FORMAT_SPEC =
            "Before writing your final summary, first organize your thoughts inside <analysis>...</analysis> tags. "
                    + "The <analysis> section is a chronological scratchpad (which will be stripped before saving): review every user message, "
                    + "tool call, file read/edit, error, fix, and open task so nothing important is dropped.\n\n"
                    + "Then output the final handoff summary inside <summary>...</summary> tags using these exact 9 numbered Markdown sections:\n\n"
                    + "## 1. Primary Request and Intent\n"
                    + "Capture all of the user's explicit goals, requirements, constraints, and preferences in detail.\n\n"
                    + "## 2. Key Technical Concepts\n"
                    + "List important technical concepts, architectures, libraries, module boundaries, and design decisions.\n\n"
                    + "## 3. Files and Code Sections\n"
                    + "Enumerate exact file paths, classes, methods, line numbers, and key code snippets that were examined, created, or modified, and why each matters.\n\n"
                    + "## 4. Errors and Fixes\n"
                    + "List errors, test failures, build issues, or user corrections encountered and exactly how each was resolved.\n\n"
                    + "## 5. Problem Solving\n"
                    + "Document completed investigations, verified findings, and approaches that worked or were ruled out.\n\n"
                    + "## 6. All User Messages\n"
                    + "List all user messages that are not tool results (verbatim or near-verbatim) in chronological order so user intent and feedback are never lost.\n\n"
                    + "## 7. Pending Tasks\n"
                    + "Outline any remaining tasks the user explicitly asked for that have not yet been completed.\n\n"
                    + "## 8. Current Work\n"
                    + "Describe precisely what was being worked on immediately before this compaction, including partial edits and latest test/build state.\n\n"
                    + "## 9. Optional Next Step\n"
                    + "List the immediate next concrete step aligned with the user's latest request. If directly continuing recent work, include brief verbatim quotes from the most recent conversation to prevent drift.\n\n"
                    + "Be thorough and exact with file paths, symbol names, commands, and error messages. "
                    + "Output ONLY the <analysis>...</analysis> and <summary>...</summary> blocks as plain text.";

    private static final String INITIAL_COMPACT_DIRECTIVE =
            "Your task is to create a detailed, lossless context checkpoint summary of the conversation above so another turn can resume seamlessly.\n\n"
                    + NINE_SECTION_FORMAT_SPEC;

    private static final String UPDATE_COMPACT_DIRECTIVE =
            "Incorporate the NEW conversation messages into the existing checkpoint provided inside <existing_checkpoint> tags.\n"
                    + "RULES:\n"
                    + "- PRESERVE all still-relevant facts, file paths, user messages, decisions, and error resolutions from the existing checkpoint.\n"
                    + "- MERGE new progress, code edits, errors/fixes, and user messages from the new turns.\n"
                    + "- MOVE completed tasks out of Pending Tasks / Current Work into Problem Solving / Errors and Fixes.\n"
                    + "- UPDATE Current Work and Optional Next Step to reflect the exact latest state.\n\n"
                    + NINE_SECTION_FORMAT_SPEC;

    private static final String TURN_PREFIX_COMPACT_DIRECTIVE =
            "The conversation above is the EARLY PART of an in-progress turn that was too large to keep in full.\n"
                    + "Summarize the critical context from this partial turn so the later kept messages remain completely understandable.\n\n"
                    + NINE_SECTION_FORMAT_SPEC;

    public CodingCompactionPreparation prepare(MemorySnapshot snapshot,
                                               CodingAgentOptions options,
                                               boolean force) {
        List<Object> rawItems = snapshot == null || snapshot.getItems() == null
                ? Collections.<Object>emptyList()
                : new ArrayList<Object>(snapshot.getItems());
        String previousSummary = snapshot == null ? null : snapshot.getSummary();
        int estimatedTokensBefore = estimateContextTokens(rawItems, previousSummary);
        if (!force && !shouldCompact(estimatedTokensBefore, options)) {
            return null;
        }

        if (rawItems.isEmpty()) {
            return CodingCompactionPreparation.builder()
                    .rawItems(rawItems)
                    .itemsToSummarize(Collections.emptyList())
                    .turnPrefixItems(Collections.emptyList())
                    .keptItems(Collections.emptyList())
                    .previousSummary(previousSummary)
                    .splitTurn(false)
                    .firstKeptItemIndex(0)
                    .estimatedTokensBefore(estimatedTokensBefore)
                    .build();
        }

        CutPoint cutPoint = findCutPoint(rawItems, options.getCompactKeepRecentTokens());
        int firstKeptItemIndex = cutPoint.firstKeptItemIndex;
        int historyEnd = cutPoint.splitTurn ? cutPoint.turnStartItemIndex : firstKeptItemIndex;

        List<Object> itemsToSummarize = copySlice(rawItems, 0, historyEnd);
        List<Object> turnPrefixItems = cutPoint.splitTurn
                ? copySlice(rawItems, cutPoint.turnStartItemIndex, firstKeptItemIndex)
                : Collections.<Object>emptyList();
        List<Object> keptItems = copySlice(rawItems, firstKeptItemIndex, rawItems.size());

        if (force && itemsToSummarize.isEmpty() && turnPrefixItems.isEmpty()) {
            itemsToSummarize = new ArrayList<Object>(rawItems);
            keptItems = Collections.emptyList();
            firstKeptItemIndex = rawItems.size();
            cutPoint = new CutPoint(firstKeptItemIndex, -1, false);
        }

        return CodingCompactionPreparation.builder()
                .rawItems(rawItems)
                .itemsToSummarize(itemsToSummarize)
                .turnPrefixItems(turnPrefixItems)
                .keptItems(keptItems)
                .previousSummary(previousSummary)
                .splitTurn(cutPoint.splitTurn)
                .firstKeptItemIndex(firstKeptItemIndex)
                .estimatedTokensBefore(estimatedTokensBefore)
                .build();
    }

    public CodingSessionCompactResult compact(String sessionId,
                                              AgentContext context,
                                              InMemoryAgentMemory memory,
                                              CodingAgentOptions options,
                                              String customInstructions,
                                              List<StoredProcessSnapshot> processSnapshots,
                                              CodingSessionCheckpoint previousCheckpoint,
                                              boolean force) throws Exception {
        MemorySnapshot snapshot = memory.snapshot();
        CodingCompactionPreparation preparation = prepare(snapshot, options, force);
        if (preparation == null) {
            return null;
        }

        CodingSessionCheckpoint existingCheckpoint = copyCheckpoint(previousCheckpoint);
        if (!hasCheckpointContent(existingCheckpoint) && !isBlank(preparation.getPreviousSummary())) {
            existingCheckpoint = CodingSessionCheckpointFormatter.parse(preparation.getPreviousSummary());
        }
        boolean checkpointReused = hasCheckpointContent(existingCheckpoint)
                || !isBlank(preparation.getPreviousSummary());
        int deltaItemCount = safeSize(preparation.getItemsToSummarize()) + safeSize(preparation.getTurnPrefixItems());

        SummarizeOutcome outcome = buildCheckpoint(
                context,
                preparation,
                options,
                customInstructions,
                existingCheckpoint
        );
        CodingSessionCheckpoint checkpoint = outcome.checkpoint;
        boolean forkedPrefixUsed = outcome.forkedPrefixUsed;

        boolean aggressiveCompactionApplied = false;
        List<Object> keptItems = preparation.getKeptItems() == null
                ? Collections.<Object>emptyList()
                : preparation.getKeptItems();
        String renderedSummary = CodingSessionCheckpointFormatter.render(checkpoint);
        int afterTokens = estimateContextTokens(keptItems, renderedSummary);
        if (needsAggressiveCompaction(afterTokens, preparation.getEstimatedTokensBefore(), options, force)
                && preparation.getRawItems() != null
                && !preparation.getRawItems().isEmpty()
                && !keptItems.isEmpty()) {
            aggressiveCompactionApplied = true;
            List<Object> history = preparation.getRawItems();
            int last = history.size() - 1;
            int end = !force && isUserMessage(history.get(last)) ? last : history.size();
            keptItems = copySlice(history, end, history.size());
            history = history.subList(0, end);
            SummarizeOutcome aggressiveOutcome = summarize(
                    context, history,
                    options,
                    appendInstructions(customInstructions, "Aggressively compact the full conversation into a single checkpoint."),
                    existingCheckpoint,
                    false
            );
            checkpoint = aggressiveOutcome.checkpoint;
            forkedPrefixUsed = aggressiveOutcome.forkedPrefixUsed;
            if (checkpoint == null) {
                checkpoint = buildFallbackCheckpoint(history, existingCheckpoint);
                forkedPrefixUsed = false;
            }
            renderedSummary = CodingSessionCheckpointFormatter.render(checkpoint);
            afterTokens = estimateContextTokens(keptItems, renderedSummary);
        }

        checkpoint = attachActiveFilesSnapshot(checkpoint, preparation.getRawItems());
        checkpoint = attachCheckpointMetadata(
                checkpoint,
                processSnapshots,
                preparation.getRawItems() == null ? 0 : preparation.getRawItems().size(),
                preparation.isSplitTurn()
        );
        renderedSummary = CodingSessionCheckpointFormatter.render(checkpoint);
        memory.restore(MemorySnapshot.from(keptItems, renderedSummary));
        afterTokens = estimateContextTokens(keptItems, renderedSummary);

        return CodingSessionCompactResult.builder()
                .sessionId(sessionId)
                .beforeItemCount(preparation.getRawItems() == null ? 0 : preparation.getRawItems().size())
                .afterItemCount(keptItems.size())
                .summary(renderedSummary)
                .automatic(!force)
                .splitTurn(preparation.isSplitTurn())
                .estimatedTokensBefore(preparation.getEstimatedTokensBefore())
                .estimatedTokensAfter(afterTokens)
                .strategy(resolveCheckpointStrategy(aggressiveCompactionApplied, checkpointReused))
                .deltaItemCount(deltaItemCount)
                .checkpointReused(checkpointReused)
                .fallbackSummary(detectFallbackSummary(checkpoint))
                .forkedPrefix(forkedPrefixUsed)
                .checkpoint(checkpoint)
                .build();
    }

    public int estimateContextTokens(List<Object> rawItems, String summary) {
        int tokens = isBlank(summary) ? 0 : estimateTextTokens(summary);
        if (rawItems != null) {
            for (Object rawItem : rawItems) {
                tokens += estimateItemTokens(rawItem);
            }
        }
        return tokens;
    }

    private boolean shouldCompact(int estimatedTokens, CodingAgentOptions options) {
        return options != null && options.isAutoCompactEnabled() && estimatedTokens > 0
                && estimatedTokens >= options.getCompactContextWindowTokens() - options.getCompactReserveTokens();
    }

    private boolean needsAggressiveCompaction(int afterTokens,
                                              int beforeTokens,
                                              CodingAgentOptions options,
                                              boolean force) {
        return (!force && afterTokens >= beforeTokens)
                || (options != null && afterTokens > options.getCompactContextWindowTokens() - options.getCompactReserveTokens());
    }

    private CutPoint findCutPoint(List<Object> rawItems, int keepRecentTokens) {
        List<Integer> cutPoints = new ArrayList<Integer>();
        for (int i = 0; i < rawItems.size(); i++) {
            if (isValidCutPoint(rawItems.get(i))) {
                cutPoints.add(i);
            }
        }
        if (cutPoints.isEmpty()) {
            return new CutPoint(0, -1, false);
        }

        int accumulatedTokens = 0;
        int cutIndex = cutPoints.get(0);
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            accumulatedTokens += estimateItemTokens(rawItems.get(i));
            if (accumulatedTokens >= keepRecentTokens) {
                cutIndex = findNearestCutPointAtOrAfter(cutPoints, i);
                break;
            }
        }

        boolean cutAtUserMessage = isUserMessage(rawItems.get(cutIndex));
        int turnStartItemIndex = cutAtUserMessage ? -1 : findTurnStartIndex(rawItems, cutIndex);
        return new CutPoint(cutIndex, turnStartItemIndex, !cutAtUserMessage && turnStartItemIndex >= 0);
    }

    private int findNearestCutPointAtOrAfter(List<Integer> cutPoints, int index) {
        for (Integer cutPoint : cutPoints) {
            if (cutPoint >= index) {
                return cutPoint;
            }
        }
        return cutPoints.get(cutPoints.size() - 1);
    }

    private int findTurnStartIndex(List<Object> rawItems, int index) {
        for (int i = index; i >= 0; i--) {
            if (isUserMessage(rawItems.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private boolean isValidCutPoint(Object item) {
        ObjectNode object = toObjectNode(item);
        return "message".equals(CodingJson.getString(object, "type"));
    }

    private boolean isUserMessage(Object item) {
        ObjectNode object = toObjectNode(item);
        return "message".equals(CodingJson.getString(object, "type"))
                && "user".equals(CodingJson.getString(object, "role"));
    }

    private int estimateItemTokens(Object item) {
        ObjectNode object = toObjectNode(item);
        String type = CodingJson.getString(object, "type");
        if ("function_call_output".equals(type)) {
            return estimateTextTokens(CodingJson.getString(object, "output"));
        }
        if ("message".equals(type)) {
            ArrayNode content = CodingJson.getArray(object, "content");
            if (content == null) {
                return estimateTextTokens(CodingJson.toJson(object));
            }
            int chars = 0;
            for (int i = 0; i < content.size(); i++) {
                ObjectNode part = CodingJson.getObject(content, i);
                if (part == null) {
                    continue;
                }
                String partType = CodingJson.getString(part, "type");
                if ("input_text".equals(partType) || "output_text".equals(partType)) {
                    chars += safeText(CodingJson.getString(part, "text")).length();
                } else if ("input_image".equals(partType)) {
                    chars += 4800;
                } else {
                    chars += CodingJson.toJson(part).length();
                }
            }
            return estimateChars(chars);
        }
        return estimateTextTokens(CodingJson.toJson(object));
    }

    private SummarizeOutcome buildCheckpoint(AgentContext context,
                                             CodingCompactionPreparation preparation,
                                             CodingAgentOptions options,
                                             String customInstructions,
                                             CodingSessionCheckpoint previousCheckpoint) throws Exception {
        CodingSessionCheckpoint historyCheckpoint = copyCheckpoint(previousCheckpoint);
        if (!hasCheckpointContent(historyCheckpoint) && !isBlank(preparation.getPreviousSummary())) {
            historyCheckpoint = CodingSessionCheckpointFormatter.parse(preparation.getPreviousSummary());
        }
        boolean forkedPrefixUsed = false;

        if (preparation.getItemsToSummarize() != null && !preparation.getItemsToSummarize().isEmpty()) {
            SummarizeOutcome historyOutcome = summarize(
                    context,
                    preparation.getItemsToSummarize(),
                    options,
                    customInstructions,
                    historyCheckpoint,
                    false
            );
            historyCheckpoint = historyOutcome.checkpoint;
            forkedPrefixUsed = forkedPrefixUsed || historyOutcome.forkedPrefixUsed;
        }

        if (preparation.getTurnPrefixItems() != null && !preparation.getTurnPrefixItems().isEmpty()) {
            String turnPrefixInstructions = appendInstructions(
                    customInstructions,
                    "These messages are the early part of an in-progress turn that precedes newer kept messages."
            );
            SummarizeOutcome turnOutcome = summarize(
                    context,
                    preparation.getTurnPrefixItems(),
                    options,
                    turnPrefixInstructions,
                    hasCheckpointContent(historyCheckpoint) ? historyCheckpoint : null,
                    !hasCheckpointContent(historyCheckpoint)
            );
            historyCheckpoint = turnOutcome.checkpoint;
            forkedPrefixUsed = forkedPrefixUsed || turnOutcome.forkedPrefixUsed;
        }

        if (!hasCheckpointContent(historyCheckpoint)) {
            historyCheckpoint = buildFallbackCheckpoint(preparation.getRawItems(), previousCheckpoint);
            forkedPrefixUsed = false;
        }
        return new SummarizeOutcome(historyCheckpoint, forkedPrefixUsed);
    }

    private SummarizeOutcome summarize(AgentContext context,
                                       List<Object> items,
                                       CodingAgentOptions options,
                                       String customInstructions,
                                       CodingSessionCheckpoint previousCheckpoint,
                                       boolean turnPrefix) throws Exception {
        if (items == null || items.isEmpty()) {
            return new SummarizeOutcome(copyCheckpoint(previousCheckpoint), false);
        }

        AgentModelClient modelClient = context == null ? null : context.getModelClient();
        if (modelClient == null) {
            return new SummarizeOutcome(buildFallbackCheckpoint(items, previousCheckpoint), false);
        }

        boolean useForkedPrefix = context != null && !isBlank(context.getSystemPrompt());
        List<Object> contextTools = useForkedPrefix ? resolveContextTools(context) : null;

        List<Object> attemptItems = new ArrayList<Object>(items);
        int retryCount = 0;
        int droppedItemCount = 0;
        while (true) {
            AgentPrompt summarizationPrompt;
            if (useForkedPrefix) {
                if (attemptItems.isEmpty()) {
                    return new SummarizeOutcome(
                            annotatePromptTooLongRetry(
                                    buildFallbackCheckpoint(items, previousCheckpoint),
                                    retryCount,
                                    droppedItemCount,
                                    retryCount > 0
                            ),
                            false
                    );
                }
                List<Object> forkedItems = new ArrayList<Object>(attemptItems.size() + 1);
                forkedItems.addAll(attemptItems);
                forkedItems.add(AgentInputItem.userMessage(
                        buildForkedCompactInstruction(customInstructions, previousCheckpoint, turnPrefix)
                ));
                AgentPrompt.AgentPromptBuilder promptBuilder = AgentPrompt.builder()
                        .model(context.getModel())
                        .systemPrompt(context.getSystemPrompt())
                        .instructions(context.getInstructions())
                        .tools(contextTools)
                        .items(forkedItems)
                        .maxOutputTokens(options == null ? null : options.getCompactSummaryMaxOutputTokens())
                        .store(Boolean.FALSE);
                if (context.getExtraBody() != null) {
                    promptBuilder.extraBody(context.getExtraBody());
                }
                summarizationPrompt = promptBuilder.build();
            } else {
                String conversationText = serializeConversation(attemptItems);
                if (isBlank(conversationText)) {
                    return new SummarizeOutcome(
                            annotatePromptTooLongRetry(
                                    buildFallbackCheckpoint(items, previousCheckpoint),
                                    retryCount,
                                    droppedItemCount,
                                    retryCount > 0
                            ),
                            false
                    );
                }
                summarizationPrompt = AgentPrompt.builder()
                        .model(context.getModel())
                        .systemPrompt(SUMMARIZATION_SYSTEM_PROMPT)
                        .items(Collections.<Object>singletonList(AgentInputItem.userMessage(
                                buildLegacySummarizationPromptText(conversationText, customInstructions, previousCheckpoint, turnPrefix)
                        )))
                        .maxOutputTokens(options == null ? null : options.getCompactSummaryMaxOutputTokens())
                        .store(Boolean.FALSE)
                        .build();
            }

            AgentModelResult result;
            try {
                result = modelClient.create(summarizationPrompt);
            } catch (Exception ex) {
                if (!isPromptTooLongError(ex)) {
                    if (hasCheckpointContent(previousCheckpoint)) {
                        return new SummarizeOutcome(buildFallbackCheckpoint(items, previousCheckpoint), false);
                    }
                    throw ex;
                }
                PromptTooLongRetrySlice retrySlice = truncateForPromptTooLongRetry(attemptItems);
                if (retryCount >= MAX_SUMMARIZATION_PROMPT_TOO_LONG_RETRIES || retrySlice == null) {
                    return new SummarizeOutcome(
                            annotatePromptTooLongRetry(
                                    buildFallbackCheckpoint(items, previousCheckpoint),
                                    retryCount + 1,
                                    droppedItemCount,
                                    true
                            ),
                            false
                    );
                }
                retryCount += 1;
                droppedItemCount += retrySlice.droppedItemCount;
                attemptItems = retrySlice.items;
                continue;
            }

            String outputText = result == null ? null : result.getOutputText();
            boolean usedFallback = false;
            CodingSessionCheckpoint parsed;
            if (isBlank(outputText)) {
                parsed = buildFallbackCheckpoint(items, previousCheckpoint);
                usedFallback = true;
            } else {
                parsed = CodingSessionCheckpointFormatter.parse(outputText);
                if (!hasCheckpointContent(parsed)) {
                    parsed = buildFallbackCheckpoint(items, previousCheckpoint);
                    usedFallback = true;
                }
            }
            CodingSessionCheckpoint annotated = annotatePromptTooLongRetry(parsed, retryCount, droppedItemCount, false);
            return new SummarizeOutcome(annotated, useForkedPrefix && !usedFallback);
        }
    }

    private List<Object> resolveContextTools(AgentContext context) {
        if (context == null || context.getToolRegistry() == null) {
            return null;
        }
        List<Object> registered = context.getToolRegistry().getTools();
        AgentToolVisibility visibility = context.getToolVisibility();
        return visibility == null ? registered : visibility.filter(registered);
    }

    private String buildForkedCompactInstruction(String customInstructions,
                                                 CodingSessionCheckpoint previousCheckpoint,
                                                 boolean turnPrefix) {
        StringBuilder prompt = new StringBuilder();
        prompt.append(COMPACT_PREAMBLE);
        if (hasCheckpointContent(previousCheckpoint)) {
            prompt.append("<existing_checkpoint>\n")
                    .append(CodingSessionCheckpointFormatter.render(previousCheckpoint))
                    .append("\n</existing_checkpoint>\n\n");
        }
        prompt.append(turnPrefix
                ? TURN_PREFIX_COMPACT_DIRECTIVE
                : (hasCheckpointContent(previousCheckpoint) ? UPDATE_COMPACT_DIRECTIVE : INITIAL_COMPACT_DIRECTIVE));
        if (!isBlank(customInstructions)) {
            prompt.append("\n\nAdditional focus: ").append(customInstructions.trim());
        }
        return prompt.toString();
    }

    private String buildLegacySummarizationPromptText(String conversationText,
                                                      String customInstructions,
                                                      CodingSessionCheckpoint previousCheckpoint,
                                                      boolean turnPrefix) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("<conversation>\n").append(conversationText).append("\n</conversation>\n");
        if (hasCheckpointContent(previousCheckpoint)) {
            prompt.append("\n<existing_checkpoint>\n")
                    .append(CodingSessionCheckpointFormatter.render(previousCheckpoint))
                    .append("\n</existing_checkpoint>\n");
        }
        prompt.append("\n");
        prompt.append(turnPrefix
                ? TURN_PREFIX_COMPACT_DIRECTIVE
                : (hasCheckpointContent(previousCheckpoint) ? UPDATE_COMPACT_DIRECTIVE : INITIAL_COMPACT_DIRECTIVE));
        if (!isBlank(customInstructions)) {
            prompt.append("\n\nAdditional focus: ").append(customInstructions.trim());
        }
        return prompt.toString();
    }

    private CodingSessionCheckpoint attachActiveFilesSnapshot(CodingSessionCheckpoint checkpoint,
                                                              List<Object> rawItems) {
        if (checkpoint == null || rawItems == null || rawItems.isEmpty()) {
            return checkpoint;
        }
        List<String> touchedFiles = extractTouchedFilePaths(rawItems);
        if (touchedFiles.isEmpty()) {
            return checkpoint;
        }
        CodingSessionCheckpoint effective = copyCheckpoint(checkpoint);
        String markdown = effective.getMarkdownSummary();
        String existingCritical = joinStrings(effective.getCriticalContext());
        List<String> missingFromMarkdown = new ArrayList<String>();

        for (String path : touchedFiles) {
            if (!containsPath(existingCritical, path) && !containsPath(markdown, path)) {
                addUnique(effective.getCriticalContext(), "Active file: " + path);
            }
            if (!isBlank(markdown) && !containsPath(markdown, path)) {
                missingFromMarkdown.add(path);
            }
        }

        if (!isBlank(markdown)
                && !missingFromMarkdown.isEmpty()
                && !markdown.toLowerCase(Locale.ROOT).contains("### active files snapshot")) {
            StringBuilder updated = new StringBuilder(markdown.trim());
            updated.append("\n\n### Active Files Snapshot\n");
            for (String path : missingFromMarkdown) {
                updated.append("- `").append(path).append("`\n");
            }
            effective.setMarkdownSummary(updated.toString().trim());
        }
        return effective;
    }

    private List<String> extractTouchedFilePaths(List<Object> rawItems) {
        Set<String> paths = new LinkedHashSet<String>();
        for (Object item : rawItems) {
            ObjectNode object = toObjectNode(item);
            if (object == null || object.isEmpty()) {
                continue;
            }
            String type = CodingJson.getString(object, "type");
            if ("function_call".equals(type) || "tool_call".equals(type)) {
                collectFilePathsFromArguments(CodingJson.getString(object, "arguments"), paths);
            } else {
                ArrayNode toolCalls = CodingJson.getArray(object, "tool_calls");
                if (toolCalls != null) {
                    for (int i = 0; i < toolCalls.size(); i++) {
                        ObjectNode tc = CodingJson.getObject(toolCalls, i);
                        if (tc == null) {
                            continue;
                        }
                        ObjectNode fn = CodingJson.getObject(tc, "function");
                        String args = fn != null
                                ? CodingJson.getString(fn, "arguments")
                                : CodingJson.getString(tc, "arguments");
                        collectFilePathsFromArguments(args, paths);
                    }
                }
            }
        }
        if (paths.size() <= MAX_ACTIVE_FILES_SNAPSHOT) {
            return new ArrayList<String>(paths);
        }
        List<String> all = new ArrayList<String>(paths);
        return all.subList(all.size() - MAX_ACTIVE_FILES_SNAPSHOT, all.size());
    }

    private void collectFilePathsFromArguments(String rawArgs, Set<String> target) {
        if (isBlank(rawArgs) || target == null) {
            return;
        }
        try {
            ObjectNode args = CodingJson.parseObject(rawArgs);
            if (args == null || args.isEmpty()) {
                return;
            }
            addFilePathCandidate(target, CodingJson.getString(args, "path"));
            addFilePathCandidate(target, CodingJson.getString(args, "file"));
            addFilePathCandidate(target, CodingJson.getString(args, "filePath"));
            addFilePathCandidate(target, CodingJson.getString(args, "file_path"));
            addFilePathCandidate(target, CodingJson.getString(args, "targetPath"));
        } catch (RuntimeException ignore) {
            // Non-JSON or malformed tool arguments; skip gracefully.
        }
    }

    private void addFilePathCandidate(Set<String> target, String candidate) {
        if (isBlank(candidate)) {
            return;
        }
        String trimmed = candidate.trim();
        if (trimmed.length() > 260 || trimmed.contains("\n") || trimmed.contains("\r")) {
            return;
        }
        target.add(trimmed);
    }

    private boolean containsPath(String haystack, String path) {
        if (isBlank(haystack) || isBlank(path)) {
            return false;
        }
        if (haystack.contains(path)) {
            return true;
        }
        String normalizedSlash = path.replace('\\', '/');
        return haystack.replace('\\', '/').contains(normalizedSlash);
    }

    private String joinStrings(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (!isBlank(v)) {
                sb.append(v).append('\n');
            }
        }
        return sb.toString();
    }

    private String serializeConversation(List<Object> items) {
        StringBuilder builder = new StringBuilder();
        if (items == null) {
            return "";
        }
        for (Object item : items) {
            String line = serializeItem(item);
            if (!isBlank(line)) {
                if (builder.length() > 0) {
                    builder.append("\n\n");
                }
                builder.append(line);
            }
        }
        return builder.toString();
    }

    private String serializeItem(Object item) {
        ObjectNode object = toObjectNode(item);
        String type = CodingJson.getString(object, "type");
        if ("function_call_output".equals(type)) {
            return "[Tool Result]: " + truncateForSummary(CodingJson.getString(object, "output"));
        }
        if (!"message".equals(type)) {
            return "[Context]: " + truncateForSummary(CodingJson.toJson(object));
        }

        String role = CodingJson.getString(object, "role");
        String text = extractMessageText(CodingJson.getArray(object, "content"));
        if ("user".equals(role)) {
            return "[User]: " + truncateForSummary(text);
        }
        if ("assistant".equals(role)) {
            return "[Assistant]: " + truncateForSummary(text);
        }
        if ("system".equals(role)) {
            return "[System]: " + truncateForSummary(text);
        }
        return "[" + safeText(role) + "]: " + truncateForSummary(text);
    }

    private String extractMessageText(ArrayNode content) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < content.size(); i++) {
            ObjectNode part = CodingJson.getObject(content, i);
            if (part == null) {
                continue;
            }
            String partType = CodingJson.getString(part, "type");
            if ("input_text".equals(partType) || "output_text".equals(partType)) {
                if (builder.length() > 0) {
                    builder.append(' ');
                }
                builder.append(safeText(CodingJson.getString(part, "text")));
            } else if ("input_image".equals(partType)) {
                if (builder.length() > 0) {
                    builder.append(' ');
                }
                builder.append("[image]");
            } else {
                if (builder.length() > 0) {
                    builder.append(' ');
                }
                builder.append(CodingJson.toJson(part));
            }
        }
        return builder.toString().trim();
    }

    private String truncateForSummary(String text) {
        String value = safeText(text);
        int maxChars = 2000;
        if (value.length() <= maxChars) {
            return value;
        }
        int truncatedChars = value.length() - maxChars;
        return value.substring(0, maxChars) + "\n\n[... " + truncatedChars + " more characters truncated]";
    }

    private CodingSessionCheckpoint buildFallbackCheckpoint(List<Object> items,
                                                            CodingSessionCheckpoint previousCheckpoint) {
        if (hasCheckpointContent(previousCheckpoint)) {
            return buildSessionMemoryFallbackCheckpoint(items, previousCheckpoint);
        }
        CodingSessionCheckpoint checkpoint = copyCheckpoint(previousCheckpoint);
        if (checkpoint == null) {
            checkpoint = CodingSessionCheckpoint.builder().build();
        }
        checkpoint.setMarkdownSummary(null);

        if (isBlank(checkpoint.getGoal())) {
            checkpoint.setGoal("Continue the current coding session.");
        }
        if (hasCheckpointContent(previousCheckpoint)) {
            addUnique(checkpoint.getDoneItems(), "Previous compacted context retained.");
            addUnique(checkpoint.getCriticalContext(), "Previous summary exists and should be preserved.");
        } else {
            addUnique(checkpoint.getDoneItems(), "Conversation summarized from existing context.");
        }
        addUnique(checkpoint.getInProgressItems(), "Resume from the latest workspace state.");
        addUnique(checkpoint.getKeyDecisions(), COMPACTION_FALLBACK_MARKER + ": Used local summary because the model summary was unavailable.");
        addUnique(checkpoint.getNextSteps(), "Inspect the latest files and continue from the kept recent context.");
        mergeRecentContextIntoCheckpoint(checkpoint, items, false);
        return checkpoint;
    }

    private CodingSessionCheckpoint buildSessionMemoryFallbackCheckpoint(List<Object> items,
                                                                        CodingSessionCheckpoint previousCheckpoint) {
        CodingSessionCheckpoint checkpoint = copyCheckpoint(previousCheckpoint);
        if (checkpoint == null) {
            checkpoint = CodingSessionCheckpoint.builder().build();
        }
        checkpoint.setMarkdownSummary(null);
        if (isBlank(checkpoint.getGoal())) {
            checkpoint.setGoal(resolveLatestUserGoal(items));
        }
        if (isBlank(checkpoint.getGoal())) {
            checkpoint.setGoal("Continue the current coding session.");
        }
        addUnique(checkpoint.getDoneItems(), "Previous compacted context retained.");
        addUnique(checkpoint.getInProgressItems(), "Continue from the latest kept context and recent delta.");
        addUnique(checkpoint.getKeyDecisions(),
                SESSION_MEMORY_FALLBACK_MARKER + ": Reused the existing checkpoint and merged recent delta locally because the model summary was unavailable.");
        addUnique(checkpoint.getNextSteps(), "Continue from the latest kept context, recent delta, and current workspace state.");
        mergeRecentContextIntoCheckpoint(checkpoint, items, true);
        String latestUserGoal = resolveLatestUserGoal(items);
        if (!isBlank(latestUserGoal)) {
            addUnique(checkpoint.getCriticalContext(), "Latest user delta: " + latestUserGoal);
        }
        return checkpoint;
    }

    private void mergeRecentContextIntoCheckpoint(CodingSessionCheckpoint checkpoint,
                                                  List<Object> items,
                                                  boolean sessionMemoryFallback) {
        if (checkpoint == null || items == null || items.isEmpty()) {
            return;
        }
        int start = Math.max(0, items.size() - FALLBACK_RECENT_CONTEXT_ITEMS);
        for (int i = start; i < items.size(); i++) {
            Object item = items.get(i);
            String line = serializeItem(item);
            if (!isBlank(line)) {
                addUnique(checkpoint.getCriticalContext(), line.replace('\n', ' '));
            }
            mergeFallbackSignals(checkpoint, item, sessionMemoryFallback);
        }
    }

    private void mergeFallbackSignals(CodingSessionCheckpoint checkpoint,
                                      Object item,
                                      boolean sessionMemoryFallback) {
        if (checkpoint == null || item == null) {
            return;
        }
        ObjectNode object = toObjectNode(item);
        String type = CodingJson.getString(object, "type");
        if ("function_call_output".equals(type)) {
            String output = singleLine(CodingJson.getString(object, "output"));
            if (isBlank(output)) {
                return;
            }
            String lower = output.toLowerCase(Locale.ROOT);
            if (lower.contains("[approval-rejected]")) {
                addUnique(checkpoint.getBlockedItems(), "Approval was rejected in recent delta: " + clip(output, 220));
            } else if (lower.contains("tool_error:") || lower.contains("tool error")) {
                addUnique(checkpoint.getBlockedItems(), "Tool error preserved from recent delta: " + clip(output, 220));
            } else if (sessionMemoryFallback) {
                addUnique(checkpoint.getCriticalContext(), "Recent tool delta: " + clip(output, 220));
            }
            return;
        }
        if (!"message".equals(type)) {
            return;
        }
        String role = CodingJson.getString(object, "role");
        String text = singleLine(extractMessageText(CodingJson.getArray(object, "content")));
        if (isBlank(text)) {
            return;
        }
        if ("assistant".equals(role) && sessionMemoryFallback) {
            addUnique(checkpoint.getCriticalContext(), "Recent assistant delta: " + clip(text, 220));
        }
        if ("system".equals(role) && sessionMemoryFallback) {
            addUnique(checkpoint.getCriticalContext(), "Recent system delta: " + clip(text, 220));
        }
    }

    private CodingSessionCheckpoint annotatePromptTooLongRetry(CodingSessionCheckpoint checkpoint,
                                                               int retryCount,
                                                               int droppedItemCount,
                                                               boolean fallbackAfterRetry) {
        if (retryCount <= 0 && !fallbackAfterRetry) {
            return checkpoint;
        }
        CodingSessionCheckpoint effective = copyCheckpoint(checkpoint);
        if (effective == null) {
            effective = CodingSessionCheckpoint.builder().build();
        }
        StringBuilder keyDecision = new StringBuilder();
        keyDecision.append("**Compaction retry**: Summary prompt exceeded model context");
        if (fallbackAfterRetry) {
            keyDecision.append(" and fell back to the local checkpoint after ")
                    .append(Math.max(1, retryCount))
                    .append(" retry attempt");
        } else {
            keyDecision.append("; dropped ").append(Math.max(1, droppedItemCount))
                    .append(" oldest item");
            if (droppedItemCount != 1) {
                keyDecision.append("s");
            }
            keyDecision.append(" across ").append(retryCount).append(" retry attempt");
        }
        if (retryCount != 1) {
            keyDecision.append("s");
        }
        keyDecision.append(".");
        String retryNote = keyDecision.toString();
        addUnique(effective.getKeyDecisions(), retryNote);
        addUnique(effective.getCriticalContext(),
                "Oldest summarized context may be partially omitted because the compaction summary request exceeded model context.");
        if (!isBlank(effective.getMarkdownSummary()) && !effective.getMarkdownSummary().contains("Compaction retry")) {
            effective.setMarkdownSummary(effective.getMarkdownSummary().trim() + "\n\n> " + retryNote);
        }
        return effective;
    }

    private String resolveLatestUserGoal(List<Object> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        for (int i = items.size() - 1; i >= 0; i--) {
            ObjectNode object = toObjectNode(items.get(i));
            if (!"message".equals(CodingJson.getString(object, "type"))
                    || !"user".equals(CodingJson.getString(object, "role"))) {
                continue;
            }
            String text = singleLine(extractMessageText(CodingJson.getArray(object, "content")));
            if (!isBlank(text)) {
                return clip(text, 220);
            }
        }
        return null;
    }

    private PromptTooLongRetrySlice truncateForPromptTooLongRetry(List<Object> items) {
        if (items == null || items.size() <= 1) {
            return null;
        }
        int totalTokens = 0;
        for (Object item : items) {
            totalTokens += estimateItemTokens(item);
        }
        int targetTokensToDrop = Math.max(1, (int) Math.ceil(totalTokens * PROMPT_TOO_LONG_RETRY_DROP_RATIO));
        int accumulatedTokens = 0;
        int candidateDropIndex = 1;
        for (int i = 0; i < items.size() - 1; i++) {
            accumulatedTokens += estimateItemTokens(items.get(i));
            candidateDropIndex = i + 1;
            if (accumulatedTokens >= targetTokensToDrop) {
                break;
            }
        }
        int adjustedDropIndex = adjustPromptTooLongRetryDropIndex(items, candidateDropIndex);
        adjustedDropIndex = Math.min(items.size() - 1, Math.max(1, adjustedDropIndex));
        return new PromptTooLongRetrySlice(copySlice(items, adjustedDropIndex, items.size()), adjustedDropIndex);
    }

    private int adjustPromptTooLongRetryDropIndex(List<Object> items, int candidateDropIndex) {
        if (items == null || items.isEmpty()) {
            return candidateDropIndex;
        }
        List<Integer> cutPoints = new ArrayList<Integer>();
        for (int i = 1; i < items.size(); i++) {
            if (isValidCutPoint(items.get(i))) {
                cutPoints.add(i);
            }
        }
        if (cutPoints.isEmpty()) {
            return candidateDropIndex;
        }
        for (Integer cutPoint : cutPoints) {
            if (cutPoint >= candidateDropIndex) {
                return cutPoint;
            }
        }
        return candidateDropIndex;
    }

    private boolean isPromptTooLongError(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            String message = safeText(current.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("prompt too long")
                    || message.contains("prompt_too_long")
                    || message.contains("context length")
                    || message.contains("maximum context")
                    || message.contains("maximum context length")
                    || message.contains("too many tokens")
                    || message.contains("token limit")
                    || message.contains("context window")
                    || message.contains("request too large")
                    || message.contains("payload too large")
                    || message.contains("request entity too large")
                    || message.contains("input is too long")
                    || message.contains("status code: 413")
                    || message.contains("error code: 413")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private CodingSessionCheckpoint attachCheckpointMetadata(CodingSessionCheckpoint checkpoint,
                                                             List<StoredProcessSnapshot> processSnapshots,
                                                             int sourceItemCount,
                                                             boolean splitTurn) {
        CodingSessionCheckpoint effective = copyCheckpoint(checkpoint);
        if (effective == null) {
            effective = CodingSessionCheckpoint.builder().build();
        }
        if (isBlank(effective.getGoal())) {
            effective.setGoal("Continue the current coding session.");
        }
        effective.setProcessSnapshots(copyProcesses(processSnapshots));
        effective.setSourceItemCount(sourceItemCount);
        effective.setSplitTurn(splitTurn);
        effective.setGeneratedAtEpochMs(System.currentTimeMillis());
        return effective;
    }

    private CodingSessionCheckpoint copyCheckpoint(CodingSessionCheckpoint checkpoint) {
        if (checkpoint == null) {
            return null;
        }
        return CodingSessionCheckpoint.builder()
                .goal(checkpoint.getGoal())
                .constraints(copyStrings(checkpoint.getConstraints()))
                .doneItems(copyStrings(checkpoint.getDoneItems()))
                .inProgressItems(copyStrings(checkpoint.getInProgressItems()))
                .blockedItems(copyStrings(checkpoint.getBlockedItems()))
                .keyDecisions(copyStrings(checkpoint.getKeyDecisions()))
                .nextSteps(copyStrings(checkpoint.getNextSteps()))
                .criticalContext(copyStrings(checkpoint.getCriticalContext()))
                .processSnapshots(copyProcesses(checkpoint.getProcessSnapshots()))
                .generatedAtEpochMs(checkpoint.getGeneratedAtEpochMs())
                .sourceItemCount(checkpoint.getSourceItemCount())
                .splitTurn(checkpoint.isSplitTurn())
                .markdownSummary(checkpoint.getMarkdownSummary())
                .build();
    }

    private List<String> copyStrings(List<String> values) {
        if (values == null || values.isEmpty()) {
            return new ArrayList<String>();
        }
        return new ArrayList<String>(values);
    }

    private List<StoredProcessSnapshot> copyProcesses(List<StoredProcessSnapshot> processSnapshots) {
        if (processSnapshots == null || processSnapshots.isEmpty()) {
            return new ArrayList<StoredProcessSnapshot>();
        }
        List<StoredProcessSnapshot> copies = new ArrayList<StoredProcessSnapshot>();
        for (StoredProcessSnapshot snapshot : processSnapshots) {
            if (snapshot != null) {
                copies.add(snapshot.toBuilder().build());
            }
        }
        return copies;
    }

    private boolean hasCheckpointContent(CodingSessionCheckpoint checkpoint) {
        if (checkpoint == null) {
            return false;
        }
        return !isBlank(checkpoint.getGoal())
                || !isBlank(checkpoint.getMarkdownSummary())
                || !copyStrings(checkpoint.getConstraints()).isEmpty()
                || !copyStrings(checkpoint.getDoneItems()).isEmpty()
                || !copyStrings(checkpoint.getInProgressItems()).isEmpty()
                || !copyStrings(checkpoint.getBlockedItems()).isEmpty()
                || !copyStrings(checkpoint.getKeyDecisions()).isEmpty()
                || !copyStrings(checkpoint.getNextSteps()).isEmpty()
                || !copyStrings(checkpoint.getCriticalContext()).isEmpty();
    }

    private boolean detectFallbackSummary(CodingSessionCheckpoint checkpoint) {
        if (checkpoint == null || checkpoint.getKeyDecisions() == null) {
            return false;
        }
        for (String keyDecision : checkpoint.getKeyDecisions()) {
            String normalized = safeText(keyDecision);
            if (normalized.contains(COMPACTION_FALLBACK_MARKER)
                    || normalized.contains(SESSION_MEMORY_FALLBACK_MARKER)) {
                return true;
            }
        }
        return false;
    }

    private void addUnique(List<String> target, String value) {
        if (target == null || isBlank(value)) {
            return;
        }
        String normalized = value.trim();
        for (String existing : target) {
            if (normalized.equals(existing == null ? null : existing.trim())) {
                return;
            }
        }
        target.add(normalized);
    }

    private ObjectNode toObjectNode(Object item) {
        return CodingJson.toObjectNode(item);
    }

    private List<Object> copySlice(List<Object> rawItems, int from, int to) {
        if (rawItems == null || rawItems.isEmpty() || from >= to) {
            return Collections.emptyList();
        }
        return new ArrayList<Object>(rawItems.subList(Math.max(0, from), Math.min(rawItems.size(), to)));
    }

    private int estimateTextTokens(String text) {
        return estimateChars(safeText(text).length());
    }

    private String resolveCheckpointStrategy(boolean aggressiveCompactionApplied, boolean checkpointReused) {
        if (aggressiveCompactionApplied) {
            return checkpointReused ? "aggressive-checkpoint-delta" : "aggressive-checkpoint";
        }
        return checkpointReused ? "checkpoint-delta" : "checkpoint";
    }

    private int safeSize(List<?> values) {
        return values == null ? 0 : values.size();
    }

    private int estimateChars(int chars) {
        return (chars + 3) / 4;
    }

    private String safeText(String value) {
        return value == null ? "" : value;
    }

    private String singleLine(String value) {
        return safeText(value).replace('\r', ' ').replace('\n', ' ').trim();
    }

    private String clip(String value, int maxChars) {
        String text = safeText(value).trim();
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, Math.max(0, maxChars - 3)) + "...";
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private String appendInstructions(String base, String extra) {
        if (isBlank(base)) {
            return extra;
        }
        if (isBlank(extra)) {
            return base;
        }
        return base.trim() + " " + extra.trim();
    }

    private static final class SummarizeOutcome {

        private final CodingSessionCheckpoint checkpoint;
        private final boolean forkedPrefixUsed;

        private SummarizeOutcome(CodingSessionCheckpoint checkpoint, boolean forkedPrefixUsed) {
            this.checkpoint = checkpoint;
            this.forkedPrefixUsed = forkedPrefixUsed;
        }
    }

    private static final class CutPoint {

        private final int firstKeptItemIndex;
        private final int turnStartItemIndex;
        private final boolean splitTurn;

        private CutPoint(int firstKeptItemIndex, int turnStartItemIndex, boolean splitTurn) {
            this.firstKeptItemIndex = firstKeptItemIndex;
            this.turnStartItemIndex = turnStartItemIndex;
            this.splitTurn = splitTurn;
        }
    }

    private static final class PromptTooLongRetrySlice {

        private final List<Object> items;
        private final int droppedItemCount;

        private PromptTooLongRetrySlice(List<Object> items, int droppedItemCount) {
            this.items = items;
            this.droppedItemCount = droppedItemCount;
        }
    }
}
