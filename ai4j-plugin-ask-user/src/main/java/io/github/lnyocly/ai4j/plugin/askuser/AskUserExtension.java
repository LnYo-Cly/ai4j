package io.github.lnyocly.ai4j.plugin.askuser;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandRequest;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandSpec;
import io.github.lnyocly.ai4j.extension.prompt.ExtensionPromptResource;
import io.github.lnyocly.ai4j.extension.skill.ExtensionSkillResource;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolCall;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolExecutor;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolSpec;

/**
 * Official sample extension for host-mediated agent-to-user questions.
 */
public final class AskUserExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "ask-user";
    public static final String TOOL_NAME = "ask_user";
    /** The tool id visible to models and callers after registry namespacing. */
    public static final String NAMESPACED_TOOL_NAME = "plugin__" + EXTENSION_ID + "__" + TOOL_NAME;
    public static final String COMMAND_NAME = "ask-user";
    public static final String SKILL_NAME = "ask-user-collaboration";
    public static final String PROMPT_NAME = "ask-user-question";

    private static final String VERSION = "2.4.2";

    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("Ask User")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.TOOL)
                .capability(ExtensionCapability.COMMAND)
                .capability(ExtensionCapability.SKILL)
                .capability(ExtensionCapability.PROMPT)
                .permission("ui.prompt")
                .configPrefix("ai4j.extensions.ask-user")
                .build();
    }

    public void apply(ExtensionContext context) {
        context.tools().register(toolSpec(), new ExtensionToolExecutor() {
            public String execute(ExtensionToolCall call) {
                String arguments = call == null ? null : call.getArguments();
                return AskUserPayloads.toolRequest(arguments);
            }
        });

        context.commands().register(commandSpec(), request -> AskUserPayloads.commandRequest(commandArguments(request)));

        context.skills().register(ExtensionSkillResource.builder()
                .name(SKILL_NAME)
                .description("Workflow for deciding when an AI4J agent should ask the application user a structured question.")
                .resourcePath("skills/ask-user/SKILL.md")
                .build());

        context.prompts().register(ExtensionPromptResource.builder()
                .name(PROMPT_NAME)
                .description("Prompt template for producing concise host-mediated user questions.")
                .resourcePath("prompts/ask-user-question.md")
                .build());
    }

    public static ExtensionToolSpec toolSpec() {
        return ExtensionToolSpec.builder()
                .name(TOOL_NAME)
                .description("Request a structured clarification or multi-field A2UI 1.0 form from the application user without blocking the extension runtime.")
                .inputSchema("{\"type\":\"object\",\"properties\":{\"question\":{\"type\":\"string\",\"description\":\"The exact question or form title to show to the user\"},\"reason\":{\"type\":\"string\",\"description\":\"Why the agent needs this answer before continuing\"},\"choices\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"Optional short choices the host can render\"},\"defaultChoice\":{\"type\":\"string\",\"description\":\"Optional recommended default choice\"},\"blocking\":{\"type\":\"boolean\",\"description\":\"Whether the agent should pause until the host receives an answer\"},\"fields\":{\"type\":\"array\",\"description\":\"Optional structured multi-field form descriptors compiled to an A2UI 1.0 surface\",\"items\":{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"},\"label\":{\"type\":\"string\"},\"type\":{\"type\":\"string\",\"description\":\"text | boolean | select | date | datetime | number | slider\"},\"required\":{\"type\":\"boolean\"},\"options\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"defaultValue\":{},\"placeholder\":{\"type\":\"string\"},\"min\":{\"type\":\"number\"},\"max\":{\"type\":\"number\"}}}},\"a2ui\":{\"type\":\"string\",\"description\":\"Optional A2UI 1.0 Express DSL or v1.0 createSurface JSON payload for custom structured forms\"}},\"required\":[\"question\"]}")
                .build();
    }

    public static ExtensionCommandSpec commandSpec() {
        return ExtensionCommandSpec.builder()
                .name(COMMAND_NAME)
                .description("Create a host-mediated ask-user request from CLI command arguments.")
                .usage("/ask-user <question>")
                .build();
    }

    private static String commandArguments(ExtensionCommandRequest request) {
        return request == null ? null : request.getArguments();
    }
}
