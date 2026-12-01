package io.github.lnyocly.ai4j.coding.prompt;

import io.github.lnyocly.ai4j.coding.skill.CodingSkillDescriptor;
import io.github.lnyocly.ai4j.coding.shell.ShellCommandSupport;
import io.github.lnyocly.ai4j.coding.workspace.AgentsMdStore;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.skill.SkillDescriptor;
import io.github.lnyocly.ai4j.skill.Skills;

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
        // L1: Lean, immutable core coding guidance (KV-cache friendly; only mentions enabled tools)
        StringBuilder builder = new StringBuilder();
        builder.append("You are an AI4J coding agent operating inside a local workspace.\n");
        builder.append("Workspace root: ").append(workspaceContext.getRoot().toString()).append("\n");
        if (!isBlank(workspaceContext.getDescription())) {
            builder.append("Workspace description: ").append(workspaceContext.getDescription()).append("\n");
        }
        String toolGuidance = buildToolSelectionGuidance(activeToolNames);
        if (!isBlank(toolGuidance)) {
            builder.append(toolGuidance).append("\n");
        }
        if (activeToolNames == null || containsTool(activeToolNames, "apply_patch")) {
            builder.append("apply_patch grammar: *** Begin Patch, then *** Add File:/*** Update File:/*** Delete File:, end with *** End Patch.\n");
        }
        if (activeToolNames == null || containsTool(activeToolNames, "bash") || containsTool(activeToolNames, "bash_process")) {
            builder.append(ShellCommandSupport.buildShellUsageGuidance()).append("\n");
        }
        if (!workspaceContext.isAllowOutsideWorkspace()) {
            builder.append("Do not rely on files outside the workspace root unless the user explicitly allows it.\n");
        }
        // L2: Progressive-disclosure Skills/Prompts + Workspace-scoped AGENTS.md / CLAUDE.md / .ai4j/SYSTEM.md (ALL modes)
        appendSkillGuidance(builder, workspaceContext.getAvailableSkills());
        appendPromptGuidance(builder, workspaceContext.getAvailablePrompts());
        appendProjectInstructions(builder, workspaceContext);
        return builder.toString().trim();
    }

    private static String buildToolSelectionGuidance(Collection<String> activeToolNames) {
        if (activeToolNames == null) {
            return "Tool selection: read_file before editing; write_file for new/whole files; edit for targeted replacements; apply_patch for multi-file diffs; bash for self-terminating commands (search, git, build, test); bash_process for interactive or long-running processes; update_agents_md to persist project conventions.";
        }
        Set<String> set = new HashSet<String>();
        for (String name : activeToolNames) {
            if (!isBlank(name)) {
                set.add(name.trim().toLowerCase());
            }
        }
        List<String> parts = new ArrayList<String>();
        if (set.contains("read_file")) parts.add("read_file before editing");
        if (set.contains("write_file")) parts.add("write_file for new/whole files");
        if (set.contains("edit")) parts.add("edit for targeted replacements");
        if (set.contains("apply_patch")) parts.add("apply_patch for multi-file diffs");
        if (set.contains("bash")) parts.add("bash for commands (search, git, build, test)");
        if (set.contains("bash_process")) parts.add("bash_process for interactive/long-running processes");
        if (set.contains("update_agents_md")) parts.add("update_agents_md to persist project conventions");
        if (parts.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Tool selection: ");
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
                .append("When a task clearly matches a prompt, read that file with read_file first and adapt it to the user's request.\n");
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
