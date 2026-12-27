package io.github.lnyocly.ai4j.coding.prompt;

import io.github.lnyocly.ai4j.coding.skill.CodingSkillDescriptor;
import io.github.lnyocly.ai4j.coding.shell.ShellCommandSupport;
import io.github.lnyocly.ai4j.coding.workspace.AgentsMdStore;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFolder;
import io.github.lnyocly.ai4j.skill.SkillDescriptor;
import io.github.lnyocly.ai4j.skill.Skills;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CodingContextPromptAssembler {

    private CodingContextPromptAssembler() {
    }

    public static String mergeSystemPrompt(String basePrompt, WorkspaceContext workspaceContext) {
        return mergeSystemPrompt(basePrompt, workspaceContext, null);
    }

    public static String mergeSystemPrompt(String basePrompt,
                                           WorkspaceContext workspaceContext,
                                           Collection<String> activeToolNames) {
        String workspacePrompt = buildWorkspacePrompt(workspaceContext, activeToolNames);
        if (isBlank(basePrompt)) {
            return workspacePrompt;
        }
        if (isBlank(workspacePrompt)) {
            return basePrompt;
        }
        return basePrompt + "\n\n" + workspacePrompt;
    }

    private static String buildWorkspacePrompt(WorkspaceContext workspaceContext, Collection<String> activeToolNames) {
        if (workspaceContext == null) {
            return null;
        }
        boolean canEditFiles = hasFileMutationTool(activeToolNames);
        // L1: Lean, immutable core coding guidance (KV-cache friendly; XML-sectioned; only mentions enabled tools)
        StringBuilder builder = new StringBuilder();
        builder.append("<workspace>\n");
        builder.append("You are an AI4J coding agent operating inside a local workspace.\n");
        builder.append("Workspace root: ").append(workspaceContext.getRoot().toString()).append("\n");
        if (!isBlank(workspaceContext.getDescription())) {
            builder.append("Workspace description: ").append(workspaceContext.getDescription()).append("\n");
        }
        List<WorkspaceFolder> additionalFolders = workspaceContext.getAdditionalFolders();
        if (additionalFolders != null && !additionalFolders.isEmpty()) {
            builder.append("Additional workspace folders:\n");
            for (WorkspaceFolder folder : additionalFolders) {
                Path folderPath = folder == null ? null : folder.resolvePath();
                if (folderPath == null) {
                    continue;
                }
                builder.append("- ")
                        .append(folder.displayName())
                        .append(": ")
                        .append(folderPath.toString())
                        .append(folder.isWritable() ? " [read-write]\n" : " [read-only reference]\n");
            }
            builder.append("Use absolute paths when inspecting, searching, or (where read-write) editing files inside additional folders.\n");
        }
        if (!workspaceContext.isAllowOutsideWorkspace()) {
            builder.append("Do not rely on files outside the workspace root unless the user explicitly allows it.\n");
        }
        builder.append("</workspace>\n");

        builder.append("<instruction_priority>\n");
        builder.append("Follow rules in order: (1) host permission gates, Plan Mode, and read-only limits; ")
                .append("(2) explicit instructions in the user's current request; ")
                .append("(3) project files (`.ai4j/SYSTEM.md`, `AGENTS.md`, `CLAUDE.md`); ")
                .append("(4) default execution, preset, style, and UI guidelines.\n");
        builder.append("</instruction_priority>\n");

        builder.append("<execution_policy>\n");
        builder.append("- Reply in the user's language. Keep responses direct and technical; omit filler, flattery, and raw tool-output recaps.\n");
        builder.append("- Inspect relevant files or state before stating facts or making edits.\n");
        if (canEditFiles) {
            builder.append("- For clear implementation or fix requests (outside Plan Mode or read-only/advisory turns), ")
                    .append("proceed through editing and targeted verification instead of stopping at a proposed plan. ")
                    .append("Decide routine, reversible details yourself; pause to ask only when missing details materially block correctness ")
                    .append("or before irreversible/external actions. Never edit files during pure Q&A or design discussions.\n");
        } else {
            builder.append("- Stay strictly read-only; cite concrete paths and observed evidence directly.\n");
        }
        builder.append("- For multi-step work, give a 1-sentence update only at major phase shifts; skip narration on quick calls.\n");
        builder.append("</execution_policy>\n");

        StringBuilder toolsSection = new StringBuilder();
        String toolGuidance = buildToolSelectionGuidance(activeToolNames, canEditFiles);
        if (!isBlank(toolGuidance)) {
            toolsSection.append(toolGuidance).append("\n");
        }
        if (activeToolNames == null || containsTool(activeToolNames, "apply_patch")) {
            toolsSection.append("apply_patch grammar: *** Begin Patch, then *** Add File:/*** Update File:/*** Delete File:, end with *** End Patch.\n");
        }
        if (activeToolNames == null || containsTool(activeToolNames, "bash") || containsTool(activeToolNames, "bash_process")) {
            toolsSection.append(ShellCommandSupport.buildShellUsageGuidance()).append("\n");
        }
        if (toolsSection.length() > 0) {
            builder.append("<tools>\n").append(toolsSection).append("</tools>\n");
        }
        // L2: Progressive-disclosure Skills/Prompts + Workspace-scoped AGENTS.md / CLAUDE.md / .ai4j/SYSTEM.md (ALL modes)
        appendSkillGuidance(builder, workspaceContext.getAvailableSkills());
        appendPromptGuidance(builder, workspaceContext.getAvailablePrompts());
        appendProjectInstructions(builder, workspaceContext);
        return builder.toString().trim();
    }

    private static boolean hasFileMutationTool(Collection<String> activeToolNames) {
        if (activeToolNames == null) {
            return true;
        }
        return containsTool(activeToolNames, "write")
                || containsTool(activeToolNames, "edit")
                || containsTool(activeToolNames, "apply_patch")
                || containsTool(activeToolNames, "update_agents_md");
    }

    private static String buildToolSelectionGuidance(Collection<String> activeToolNames, boolean canEditFiles) {
        if (activeToolNames == null) {
            return "Tool selection (prefer structured dedicated tools over shell pipelines for token efficiency and reliability): glob to find files by path; grep (ripgrep) to search file contents; read (with line ranges) to inspect files before editing; write for new/whole files; edit for targeted replacements; apply_patch for multi-file diffs; bash only for commands without a dedicated tool (git, build, test, da) — avoid bash cat/sed/head/tail/grep/find for file inspection; bash_process for interactive or long-running processes; update_agents_md to persist project conventions. Batch independent read-only tool calls in parallel in the same turn, and converge promptly from discovery to verification or edits once the root cause is clear.";
        }
        Set<String> set = new HashSet<String>();
        for (String name : activeToolNames) {
            if (!isBlank(name)) {
                set.add(name.trim().toLowerCase());
            }
        }
        List<String> parts = new ArrayList<String>();
        if (set.contains("glob")) parts.add("glob to find files by path");
        if (set.contains("grep")) parts.add("grep (ripgrep) to search file contents");
        if (set.contains("read")) parts.add(canEditFiles ? "read before editing" : "read to inspect files");
        if (set.contains("write")) parts.add("write for new/whole files");
        if (set.contains("edit")) parts.add("edit for targeted replacements");
        if (set.contains("apply_patch")) parts.add("apply_patch for multi-file diffs");
        if (set.contains("bash")) parts.add("bash for commands without a dedicated tool (git, build, test, da) — avoid bash cat/sed/head/tail/grep/find for file inspection");
        if (set.contains("bash_process")) parts.add("bash_process for interactive/long-running processes");
        if (set.contains("update_agents_md")) parts.add("update_agents_md to persist project conventions");
        if (parts.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Tool selection (prefer dedicated tools over shell pipelines; batch independent read-only calls in parallel): ");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append("; ");
            sb.append(parts.get(i));
        }
        sb.append('.');
        return sb.toString();
    }

    private static boolean containsTool(Collection<String> activeToolNames, String target) {
        for (String n : activeToolNames) {
            if (n != null && n.trim().equalsIgnoreCase(target)) {
                return true;
            }
        }
        return false;
    }

    private static void appendSkillGuidance(StringBuilder builder, List<CodingSkillDescriptor> availableSkills) {
        String skillPrompt = Skills.buildAvailableSkillsPrompt(toSkillDescriptors(availableSkills));
        if (isBlank(skillPrompt)) {
            return;
        }
        builder.append(skillPrompt).append("\n");
    }

    private static void appendProjectInstructions(StringBuilder builder, WorkspaceContext workspaceContext) {
        if (workspaceContext == null) {
            return;
        }
        try {
            AgentsMdStore store = new AgentsMdStore(workspaceContext);
            String systemOverride = store.readSystemPromptOverride();
            if (!isBlank(systemOverride)) {
                builder.append("<project_system_md>\n");
                builder.append(systemOverride.trim()).append("\n");
                builder.append("</project_system_md>\n");
            }
            Map<String, String> instructions = store.readProjectInstructionFiles();
            for (Map.Entry<String, String> entry : instructions.entrySet()) {
                if (!isBlank(entry.getValue())) {
                    builder.append("<").append(entry.getKey()).append(">\n");
                    builder.append(entry.getValue().trim()).append("\n");
                    builder.append("</").append(entry.getKey()).append(">\n");
                }
            }
        } catch (Exception ignored) {
            // Project instruction files are optional; ignore read errors
        }
    }

    private static void appendPromptGuidance(StringBuilder builder, List<CodingPromptDescriptor> availablePrompts) {
        if (availablePrompts == null || availablePrompts.isEmpty()) {
            return;
        }
        builder.append("Some reusable prompt templates are available. Do not paste every prompt file up front. ")
                .append("When a task clearly matches a prompt, read that file with read first and adapt it to the user's request.\n");
        builder.append("<available_prompts>\n");
        for (CodingPromptDescriptor prompt : availablePrompts) {
            if (prompt == null) {
                continue;
            }
            builder.append("- name: ").append(firstNonBlank(prompt.getName(), "prompt")).append("\n");
            builder.append("  path: ").append(firstNonBlank(prompt.getPromptFilePath(), "(missing)")).append("\n");
            builder.append("  description: ").append(firstNonBlank(prompt.getDescription(), "No description available.")).append("\n");
        }
        builder.append("</available_prompts>\n");
    }

    private static List<SkillDescriptor> toSkillDescriptors(List<CodingSkillDescriptor> availableSkills) {
        if (availableSkills == null || availableSkills.isEmpty()) {
            return null;
        }
        List<SkillDescriptor> descriptors = new ArrayList<SkillDescriptor>();
        for (CodingSkillDescriptor skill : availableSkills) {
            if (skill == null) {
                continue;
            }
            descriptors.add(SkillDescriptor.builder()
                    .name(skill.getName())
                    .description(skill.getDescription())
                    .skillFilePath(skill.getSkillFilePath())
                    .source(skill.getSource())
                    .disableModelInvocation(skill.isDisableModelInvocation())
                    .build());
        }
        return descriptors;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
