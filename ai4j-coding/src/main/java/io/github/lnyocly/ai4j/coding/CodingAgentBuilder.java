package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentBuilder;
import io.github.lnyocly.ai4j.agent.AgentOptions;
import io.github.lnyocly.ai4j.agent.AgentRuntime;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.permission.AgentPermissionPolicies;
import io.github.lnyocly.ai4j.agent.permission.AgentPermissionPolicy;
import io.github.lnyocly.ai4j.agent.subagent.HandoffPolicy;
import io.github.lnyocly.ai4j.agent.subagent.StaticSubAgentRegistry;
import io.github.lnyocly.ai4j.agent.subagent.SubAgentDefinition;
import io.github.lnyocly.ai4j.agent.subagent.SubAgentRegistry;
import io.github.lnyocly.ai4j.agent.subagent.SubAgentToolExecutor;
import io.github.lnyocly.ai4j.agent.sandbox.SandboxSession;
import io.github.lnyocly.ai4j.agent.extension.ExtensionAgentTools;
import io.github.lnyocly.ai4j.agent.extension.ExtensionGuardrailToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.AgentToolVisibility;
import io.github.lnyocly.ai4j.agent.tool.AsyncToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.CompositeToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.StaticToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.agent.interceptor.ToolInterceptor;
import io.github.lnyocly.ai4j.agent.trace.TracePricingResolver;
import io.github.lnyocly.ai4j.agent.interceptor.ModelRequestHook;
import io.github.lnyocly.ai4j.agent.interceptor.PromptInterceptor;
import io.github.lnyocly.ai4j.extension.lifecycle.AgentLifecycleHook;
import io.github.lnyocly.ai4j.coding.definition.BuiltInCodingAgentDefinitions;
import io.github.lnyocly.ai4j.coding.definition.CodingAgentDefinitionRegistry;
import io.github.lnyocly.ai4j.coding.delegate.CodingDelegateToolExecutor;
import io.github.lnyocly.ai4j.coding.delegate.CodingDelegateToolRegistry;
import io.github.lnyocly.ai4j.coding.policy.CodingToolPolicyResolver;
import io.github.lnyocly.ai4j.coding.process.SessionProcessRegistry;
import io.github.lnyocly.ai4j.coding.prompt.CodingContextPromptAssembler;
import io.github.lnyocly.ai4j.coding.runtime.CodingRuntime;
import io.github.lnyocly.ai4j.coding.runtime.DefaultCodingRuntime;
import io.github.lnyocly.ai4j.coding.sandbox.CodingSandboxRuntime;
import io.github.lnyocly.ai4j.coding.skill.CodingExtensionResources;
import io.github.lnyocly.ai4j.coding.session.CodingSessionLinkStore;
import io.github.lnyocly.ai4j.coding.session.InMemoryCodingSessionLinkStore;
import io.github.lnyocly.ai4j.coding.skill.CodingSkillDiscovery;
import io.github.lnyocly.ai4j.coding.task.CodingTaskManager;
import io.github.lnyocly.ai4j.coding.task.InMemoryCodingTaskManager;
import io.github.lnyocly.ai4j.coding.tool.ApplyPatchToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.BashToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.CodingToolRegistryFactory;
import io.github.lnyocly.ai4j.coding.tool.CodingToolNames;
import io.github.lnyocly.ai4j.coding.tool.EditToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.GlobToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.GrepToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.ReadFileToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.RoutingToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.ToolExecutorDecorator;
import io.github.lnyocly.ai4j.coding.tool.UpdateAgentsMdToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.WriteFileToolExecutor;
import io.github.lnyocly.ai4j.coding.shell.SandboxShellCommandExecutor;
import io.github.lnyocly.ai4j.coding.shell.ShellCommandExecutor;
import io.github.lnyocly.ai4j.coding.workspace.LocalWorkspaceFileService;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFileService;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class CodingAgentBuilder {

    private AgentRuntime runtime;
    private AgentModelClient modelClient;
    private WorkspaceContext workspaceContext;
    private AgentOptions agentOptions;
    private CodingAgentOptions codingOptions;
    private AgentToolRegistry toolRegistry;
    private AgentToolVisibility toolVisibility;
    private ToolExecutor toolExecutor;
    private AgentPermissionPolicy permissionPolicy;
    private boolean permissionPolicyExplicitlySet;
    private ToolInterceptor toolInterceptor;
    private PromptInterceptor promptInterceptor;
    private ModelRequestHook modelRequestHook;
    private final List<AgentLifecycleHook> additionalLifecycleHooks = new ArrayList<AgentLifecycleHook>();
    private ExtensionRegistry extensionRegistry;
    private ExtensionAgentTools extensionTools;
    private CodingAgentDefinitionRegistry definitionRegistry;
    private SubAgentRegistry subAgentRegistry;
    private HandoffPolicy handoffPolicy;
    private final List<SubAgentDefinition> subAgentDefinitions = new ArrayList<SubAgentDefinition>();
    private CodingTaskManager taskManager;
    private CodingSessionLinkStore sessionLinkStore;
    private CodingToolPolicyResolver toolPolicyResolver;
    private CodingRuntime codingRuntime;
    private CodingSandboxRuntime sandboxRuntime;
    private TracePricingResolver pricingResolver;
    private String model;
    private String instructions;
    private String systemPrompt;
    private Double temperature;
    private Double topP;
    private Integer maxOutputTokens;
    private Object reasoning;
    private Object toolChoice;
    private Boolean parallelToolCalls;
    private Boolean store;
    private String user;
    private Map<String, Object> extraBody;

    public CodingAgentBuilder runtime(AgentRuntime runtime) {
        this.runtime = runtime;
        return this;
    }

    public CodingAgentBuilder modelClient(AgentModelClient modelClient) {
        this.modelClient = modelClient;
        return this;
    }

    public CodingAgentBuilder workspaceContext(WorkspaceContext workspaceContext) {
        this.workspaceContext = workspaceContext;
        return this;
    }

    public CodingAgentBuilder agentOptions(AgentOptions agentOptions) {
        this.agentOptions = agentOptions;
        return this;
    }

    public CodingAgentBuilder codingOptions(CodingAgentOptions codingOptions) {
        this.codingOptions = codingOptions;
        return this;
    }

    public CodingAgentBuilder toolRegistry(AgentToolRegistry toolRegistry) {
        this.toolRegistry = toolRegistry;
        return this;
    }

    /**
     * Sets the model-facing tool view while leaving CodingAgent's complete
     * executor and permission boundary intact.
     */
    public CodingAgentBuilder toolVisibility(AgentToolVisibility toolVisibility) {
        this.toolVisibility = toolVisibility;
        return this;
    }

    /** Convenience form for exposing only the named registered tools. */
    public CodingAgentBuilder visibleToolNames(Collection<String> names) {
        this.toolVisibility = AgentToolVisibility.named(names);
        return this;
    }

    public CodingAgentBuilder toolExecutor(ToolExecutor toolExecutor) {
        this.toolExecutor = toolExecutor;
        return this;
    }

    /**
     * Sets the host-side permission policy for every CodingAgent session,
     * including the built-in workspace tools. The default remains the
     * AgentBuilder SAFE policy; automated hosts should opt into
     * {@code AgentPermissionPolicies.allowAll()} only when their surrounding
     * Harness or approval layer is the authoritative gate. When a
     * {@code CodingAgentOptions.toolExecutorDecorator} is installed and no
     * explicit policy is set, the builder applies {@code allowAll()} so the
     * decorator stays the authoritative gate.
     */
    public CodingAgentBuilder permissionPolicy(AgentPermissionPolicy permissionPolicy) {
        this.permissionPolicy = permissionPolicy;
        this.permissionPolicyExplicitlySet = true;
        return this;
    }

    public CodingAgentBuilder toolInterceptor(ToolInterceptor toolInterceptor) {
        this.toolInterceptor = toolInterceptor;
        return this;
    }

    public CodingAgentBuilder promptInterceptor(PromptInterceptor promptInterceptor) {
        this.promptInterceptor = promptInterceptor;
        return this;
    }

    public CodingAgentBuilder modelRequestHook(ModelRequestHook modelRequestHook) {
        this.modelRequestHook = modelRequestHook;
        return this;
    }

    public CodingAgentBuilder lifecycleHook(AgentLifecycleHook hook) {
        if (hook != null) {
            additionalLifecycleHooks.add(hook);
        }
        return this;
    }

    public CodingAgentBuilder extensions(ExtensionRegistry registry) {
        this.extensionRegistry = registry;
        this.extensionTools = registry == null ? null : ExtensionAgentTools.from(registry);
        return this;
    }

    public CodingAgentBuilder extensions(ExtensionAgentTools extensionTools) {
        this.extensionTools = extensionTools;
        return this;
    }

    public CodingAgentBuilder definitionRegistry(CodingAgentDefinitionRegistry definitionRegistry) {
        this.definitionRegistry = definitionRegistry;
        return this;
    }

    public CodingAgentBuilder subAgentRegistry(SubAgentRegistry subAgentRegistry) {
        this.subAgentRegistry = subAgentRegistry;
        return this;
    }

    public CodingAgentBuilder handoffPolicy(HandoffPolicy handoffPolicy) {
        this.handoffPolicy = handoffPolicy;
        return this;
    }

    public CodingAgentBuilder subAgent(SubAgentDefinition definition) {
        if (definition != null) {
            this.subAgentDefinitions.add(definition);
        }
        return this;
    }

    public CodingAgentBuilder subAgents(List<SubAgentDefinition> definitions) {
        if (definitions != null && !definitions.isEmpty()) {
            this.subAgentDefinitions.addAll(definitions);
        }
        return this;
    }

    public CodingAgentBuilder taskManager(CodingTaskManager taskManager) {
        this.taskManager = taskManager;
        return this;
    }

    public CodingAgentBuilder sessionLinkStore(CodingSessionLinkStore sessionLinkStore) {
        this.sessionLinkStore = sessionLinkStore;
        return this;
    }

    public CodingAgentBuilder toolPolicyResolver(CodingToolPolicyResolver toolPolicyResolver) {
        this.toolPolicyResolver = toolPolicyResolver;
        return this;
    }

    public CodingAgentBuilder codingRuntime(CodingRuntime codingRuntime) {
        this.codingRuntime = codingRuntime;
        return this;
    }

    public CodingAgentBuilder sandbox(SandboxSession sandboxSession) {
        this.sandboxRuntime = sandboxSession == null ? null : CodingSandboxRuntime.of(sandboxSession);
        return this;
    }

    public CodingAgentBuilder sandboxRuntime(CodingSandboxRuntime sandboxRuntime) {
        this.sandboxRuntime = sandboxRuntime;
        return this;
    }

    /** Resolves model-specific token prices for {@link CodingAgentResult} cost fields. */
    public CodingAgentBuilder pricingResolver(TracePricingResolver pricingResolver) {
        this.pricingResolver = pricingResolver;
        return this;
    }

    public CodingAgentBuilder model(String model) {
        this.model = model;
        return this;
    }

    public CodingAgentBuilder instructions(String instructions) {
        this.instructions = instructions;
        return this;
    }

    public CodingAgentBuilder systemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
        return this;
    }

    public CodingAgentBuilder temperature(Double temperature) {
        this.temperature = temperature;
        return this;
    }

    public CodingAgentBuilder topP(Double topP) {
        this.topP = topP;
        return this;
    }

    public CodingAgentBuilder maxOutputTokens(Integer maxOutputTokens) {
        this.maxOutputTokens = maxOutputTokens;
        return this;
    }

    public CodingAgentBuilder reasoning(Object reasoning) {
        this.reasoning = reasoning;
        return this;
    }

    public CodingAgentBuilder toolChoice(Object toolChoice) {
        this.toolChoice = toolChoice;
        return this;
    }

    public CodingAgentBuilder parallelToolCalls(Boolean parallelToolCalls) {
        this.parallelToolCalls = parallelToolCalls;
        return this;
    }

    public CodingAgentBuilder store(Boolean store) {
        this.store = store;
        return this;
    }

    public CodingAgentBuilder user(String user) {
        this.user = user;
        return this;
    }

    public CodingAgentBuilder extraBody(Map<String, Object> extraBody) {
        this.extraBody = extraBody;
        return this;
    }

    public CodingAgent build() {
        if (modelClient == null) {
            throw new IllegalStateException("modelClient is required");
        }
        if (isBlank(model)) {
            throw new IllegalStateException("model is required");
        }

        WorkspaceContext resolvedWorkspaceContext = workspaceContext == null
                ? WorkspaceContext.builder().build()
                : workspaceContext;
        resolvedWorkspaceContext = CodingSkillDiscovery.enrich(resolvedWorkspaceContext);
        resolvedWorkspaceContext = CodingExtensionResources.enrich(resolvedWorkspaceContext, extensionRegistry);
        CodingAgentOptions resolvedCodingOptions = codingOptions == null
                ? CodingAgentOptions.builder().build()
                : codingOptions;
        AgentOptions resolvedAgentOptions = agentOptions == null
                ? AgentOptions.builder().maxSteps(0).build()
                : agentOptions;
        CodingAgentDefinitionRegistry resolvedDefinitionRegistry = definitionRegistry == null
                ? BuiltInCodingAgentDefinitions.registry()
                : definitionRegistry;
        SubAgentRegistry resolvedSubAgentRegistry = resolveSubAgentRegistry();
        HandoffPolicy resolvedHandoffPolicy = handoffPolicy == null ? HandoffPolicy.builder().build() : handoffPolicy;
        CodingTaskManager resolvedTaskManager = taskManager == null ? new InMemoryCodingTaskManager() : taskManager;
        CodingSessionLinkStore resolvedSessionLinkStore = sessionLinkStore == null ? new InMemoryCodingSessionLinkStore() : sessionLinkStore;
        CodingToolPolicyResolver resolvedToolPolicyResolver = toolPolicyResolver == null ? new CodingToolPolicyResolver() : toolPolicyResolver;
        AgentToolRegistry configuredToolRegistry = mergeExtensionToolRegistry(toolRegistry, extensionTools);
        ToolExecutor configuredToolExecutor = mergeExtensionToolExecutor(toolRegistry, toolExecutor, extensionTools);
        CodingRuntime resolvedCodingRuntime = codingRuntime == null
                ? new DefaultCodingRuntime(
                resolvedWorkspaceContext,
                resolvedCodingOptions,
                configuredToolRegistry,
                configuredToolExecutor,
                resolvedDefinitionRegistry,
                resolvedTaskManager,
                resolvedSessionLinkStore,
                resolvedToolPolicyResolver,
                resolvedSubAgentRegistry,
                resolvedHandoffPolicy,
                extensionTools
        )
                : codingRuntime;

        AgentToolRegistry builtInRegistry = createBuiltInRegistry(resolvedCodingOptions, resolvedDefinitionRegistry);
        ToolExecutor builtInExecutor = createBuiltInToolExecutor(
                resolvedWorkspaceContext,
                resolvedCodingOptions,
                new SessionProcessRegistry(resolvedWorkspaceContext, resolvedCodingOptions),
                resolvedCodingRuntime,
                resolvedDefinitionRegistry
        );

        AgentToolRegistry resolvedToolRegistry = mergeToolRegistry(builtInRegistry, configuredToolRegistry);
        ToolExecutor resolvedToolExecutor = mergeToolExecutor(builtInRegistry, builtInExecutor, configuredToolRegistry, configuredToolExecutor);
        resolvedToolRegistry = mergeSubAgentToolRegistry(resolvedToolRegistry, resolvedSubAgentRegistry);
        resolvedToolExecutor = mergeSubAgentToolExecutor(resolvedToolExecutor, resolvedSubAgentRegistry, resolvedHandoffPolicy);
        resolvedToolExecutor = applyExtensionGuardrails(resolvedToolExecutor, extensionTools);
        Collection<String> visibleToolNames = resolveVisibleToolNames(resolvedToolRegistry, toolVisibility);
        String resolvedSystemPrompt = resolvedCodingOptions.isPrependWorkspaceInstructions()
                ? CodingContextPromptAssembler.mergeSystemPrompt(systemPrompt, resolvedWorkspaceContext, visibleToolNames)
                : systemPrompt;
        AgentBuilder delegate = new AgentBuilder();
        if (runtime != null) {
            delegate.runtime(runtime);
        }
        if (permissionPolicyExplicitlySet) {
            delegate.permissionPolicy(permissionPolicy);
        } else if (resolvedCodingOptions.getToolExecutorDecorator() != null) {
            // A tool executor decorator is the host's authoritative tool-call
            // gate (e.g. the CLI approval decorator). Opt out of the agent-level
            // SAFE default so it does not double-gate or bypass that layer.
            delegate.permissionPolicy(AgentPermissionPolicies.allowAll());
        }
        for (AgentLifecycleHook hook : additionalLifecycleHooks) {
            delegate.lifecycleHook(hook);
        }
        Agent agent = delegate
                .modelClient(modelClient)
                .model(model)
                .instructions(instructions)
                .systemPrompt(resolvedSystemPrompt)
                .options(resolvedAgentOptions)
                .pricingResolver(pricingResolver)
                .toolRegistry(resolvedToolRegistry)
                .toolVisibility(toolVisibility)
                .toolExecutor(resolvedToolExecutor)
                .toolInterceptor(toolInterceptor)
                .promptInterceptor(promptInterceptor)
                .modelRequestHook(modelRequestHook)
                .temperature(temperature)
                .topP(topP)
                .maxOutputTokens(maxOutputTokens)
                .reasoning(reasoning)
                .toolChoice(toolChoice)
                .parallelToolCalls(parallelToolCalls)
                .store(store)
                .user(user)
                .extraBody(extraBody)
                .build();

        return new CodingAgent(
                agent,
                resolvedWorkspaceContext,
                resolvedCodingOptions,
                configuredToolRegistry,
                configuredToolExecutor,
                resolvedCodingRuntime,
                resolvedSubAgentRegistry,
                resolvedHandoffPolicy,
                extensionTools,
                sandboxRuntime
        );
    }

    public static AgentToolRegistry createBuiltInRegistry(CodingAgentOptions options) {
        return createBuiltInRegistry(options, null);
    }

    public static AgentToolRegistry createBuiltInRegistry(CodingAgentOptions options,
                                                          CodingAgentDefinitionRegistry definitionRegistry) {
        if (options == null || !options.isIncludeBuiltInTools()) {
            return StaticToolRegistry.empty();
        }
        AgentToolRegistry builtInRegistry = CodingToolRegistryFactory.createBuiltInRegistry();
        AgentToolRegistry delegateRegistry = new CodingDelegateToolRegistry(definitionRegistry);
        if (delegateRegistry.getTools().isEmpty()) {
            return builtInRegistry;
        }
        return new CompositeToolRegistry(builtInRegistry, delegateRegistry);
    }

    public static ToolExecutor createBuiltInToolExecutor(WorkspaceContext workspaceContext,
                                                         CodingAgentOptions options,
                                                         SessionProcessRegistry processRegistry) {
        return createBuiltInToolExecutor(workspaceContext, options, processRegistry, null, null);
    }

    public static ToolExecutor createBuiltInToolExecutor(WorkspaceContext workspaceContext,
                                                         CodingAgentOptions options,
                                                         SessionProcessRegistry processRegistry,
                                                         CodingRuntime codingRuntime,
                                                         CodingAgentDefinitionRegistry definitionRegistry) {
        return createBuiltInToolExecutor(workspaceContext, options, processRegistry, codingRuntime, definitionRegistry, null);
    }

    public static ToolExecutor createBuiltInToolExecutor(WorkspaceContext workspaceContext,
                                                         CodingAgentOptions options,
                                                         SessionProcessRegistry processRegistry,
                                                         CodingRuntime codingRuntime,
                                                         CodingAgentDefinitionRegistry definitionRegistry,
                                                         CodingSandboxRuntime sandboxRuntime) {
        if (options == null || !options.isIncludeBuiltInTools()) {
            return null;
        }
        CodingAgentOptions resolvedOptions = options == null ? CodingAgentOptions.builder().build() : options;
        WorkspaceFileService workspaceFileService = new LocalWorkspaceFileService(
                workspaceContext,
                resolvedOptions.getBinaryFileHandler()
        );
        ToolExecutorDecorator decorator = resolvedOptions.getToolExecutorDecorator();
        ShellCommandExecutor shellCommandExecutor = createShellCommandExecutor(workspaceContext, resolvedOptions, sandboxRuntime);
        List<RoutingToolExecutor.Route> routes = new ArrayList<RoutingToolExecutor.Route>();
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.READ),
                decorate(CodingToolNames.READ, new ReadFileToolExecutor(workspaceFileService, resolvedOptions), decorator)));
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.WRITE),
                decorate(CodingToolNames.WRITE, new WriteFileToolExecutor(workspaceContext), decorator)));
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.APPLY_PATCH),
                decorate(CodingToolNames.APPLY_PATCH, new ApplyPatchToolExecutor(workspaceContext), decorator)));
        routes.add(RoutingToolExecutor.route(new HashSet<String>(Arrays.asList(
                        CodingToolNames.BASH, CodingToolNames.BASH_PROCESS)),
                decorate(CodingToolNames.BASH,
                        new BashToolExecutor(workspaceContext, resolvedOptions, processRegistry, shellCommandExecutor), decorator)));
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.GLOB),
                decorate(CodingToolNames.GLOB, new GlobToolExecutor(workspaceContext), decorator)));
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.GREP),
                decorate(CodingToolNames.GREP, new GrepToolExecutor(workspaceContext), decorator)));
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.EDIT),
                decorate(CodingToolNames.EDIT, new EditToolExecutor(workspaceContext), decorator)));
        routes.add(RoutingToolExecutor.route(Collections.singleton(CodingToolNames.UPDATE_AGENTS_MD),
                decorate(CodingToolNames.UPDATE_AGENTS_MD, new UpdateAgentsMdToolExecutor(workspaceContext), decorator)));
        if (codingRuntime != null && definitionRegistry != null) {
            ToolExecutor delegateExecutor = new CodingDelegateToolExecutor(codingRuntime, definitionRegistry);
            routes.add(RoutingToolExecutor.route(resolveToolNames(new CodingDelegateToolRegistry(definitionRegistry)), delegateExecutor));
        }
        return new RoutingToolExecutor(routes, null);
    }

    public static AgentToolRegistry mergeToolRegistry(AgentToolRegistry builtInRegistry, AgentToolRegistry customRegistry) {
        if (customRegistry == null) {
            return builtInRegistry;
        }
        return new CompositeToolRegistry(builtInRegistry, customRegistry);
    }

    public static ToolExecutor mergeToolExecutor(AgentToolRegistry builtInRegistry,
                                                 ToolExecutor builtInExecutor,
                                                 AgentToolRegistry customRegistry,
                                                 ToolExecutor customExecutor) {
        if (customRegistry != null && customExecutor == null) {
            throw new IllegalStateException("toolExecutor is required when custom toolRegistry is provided");
        }
        if (builtInExecutor == null) {
            return customExecutor;
        }
        if (customExecutor == null) {
            return builtInExecutor;
        }

        List<RoutingToolExecutor.Route> routes = new ArrayList<>();
        routes.add(RoutingToolExecutor.route(resolveToolNames(builtInRegistry), builtInExecutor));
        routes.add(RoutingToolExecutor.route(resolveToolNames(customRegistry), customExecutor));
        return new RoutingToolExecutor(routes, null);
    }

    private static ShellCommandExecutor createShellCommandExecutor(WorkspaceContext workspaceContext,
                                                                  CodingAgentOptions options,
                                                                  CodingSandboxRuntime sandboxRuntime) {
        if (sandboxRuntime == null || sandboxRuntime.getSandboxSession() == null) {
            return null;
        }
        return new SandboxShellCommandExecutor(
                workspaceContext,
                sandboxRuntime.getSandboxSession(),
                options == null ? CodingAgentOptions.builder().build().getDefaultCommandTimeoutMs() : options.getDefaultCommandTimeoutMs()
        );
    }

    private static AgentToolRegistry mergeExtensionToolRegistry(AgentToolRegistry customRegistry,
                                                                ExtensionAgentTools extensionTools) {
        if (extensionTools == null) {
            return customRegistry;
        }
        if (customRegistry == null) {
            return extensionTools.getToolRegistry();
        }
        return new CompositeToolRegistry(customRegistry, extensionTools.getToolRegistry());
    }

    private static ToolExecutor mergeExtensionToolExecutor(AgentToolRegistry customRegistry,
                                                           ToolExecutor customExecutor,
                                                           ExtensionAgentTools extensionTools) {
        if (extensionTools == null) {
            return customExecutor;
        }
        if (customExecutor == null) {
            if (customRegistry != null) {
                throw new IllegalStateException("toolExecutor is required when custom toolRegistry is provided");
            }
            return extensionTools.getToolExecutor();
        }
        List<RoutingToolExecutor.Route> routes = new ArrayList<RoutingToolExecutor.Route>();
        routes.add(RoutingToolExecutor.route(resolveToolNames(customRegistry), customExecutor));
        routes.add(RoutingToolExecutor.route(resolveToolNames(extensionTools.getToolRegistry()), extensionTools.getToolExecutor()));
        return new RoutingToolExecutor(routes, null);
    }

    public static AgentToolRegistry mergeSubAgentToolRegistry(AgentToolRegistry baseRegistry,
                                                              SubAgentRegistry subAgentRegistry) {
        if (subAgentRegistry == null || subAgentRegistry.getTools() == null || subAgentRegistry.getTools().isEmpty()) {
            return baseRegistry == null ? StaticToolRegistry.empty() : baseRegistry;
        }
        AgentToolRegistry safeBaseRegistry = baseRegistry == null ? StaticToolRegistry.empty() : baseRegistry;
        return new CompositeToolRegistry(safeBaseRegistry, new StaticToolRegistry(subAgentRegistry.getTools()));
    }

    public static ToolExecutor mergeSubAgentToolExecutor(ToolExecutor baseExecutor,
                                                         SubAgentRegistry subAgentRegistry,
                                                         HandoffPolicy handoffPolicy) {
        if (subAgentRegistry == null) {
            return baseExecutor;
        }
        return new SubAgentToolExecutor(
                subAgentRegistry,
                baseExecutor,
                handoffPolicy == null ? HandoffPolicy.builder().build() : handoffPolicy
        );
    }

    public static ToolExecutor applyExtensionGuardrails(ToolExecutor executor, ExtensionAgentTools extensionTools) {
        if (executor == null || extensionTools == null || extensionTools.getGuardrails().isEmpty()) {
            return executor;
        }
        return new ExtensionGuardrailToolExecutor(executor, extensionTools.getGuardrails());
    }

    public static Set<String> resolveToolNames(AgentToolRegistry registry) {
        if (registry == null || registry.getTools() == null) {
            return Collections.emptySet();
        }
        Set<String> toolNames = new HashSet<>();
        for (Object tool : registry.getTools()) {
            String name = AgentToolVisibility.toolName(tool);
            if (!isBlank(name)) {
                toolNames.add(name);
            }
        }
        return toolNames;
    }

    static Set<String> resolveVisibleToolNames(AgentToolRegistry registry, AgentToolVisibility visibility) {
        if (registry == null || registry.getTools() == null) {
            return null;
        }
        List<Object> tools = visibility == null ? registry.getTools() : visibility.filter(registry.getTools());
        if (tools == null) {
            return Collections.emptySet();
        }
        Set<String> toolNames = new HashSet<String>();
        for (Object tool : tools) {
            String name = AgentToolVisibility.toolName(tool);
            if (!isBlank(name)) {
                toolNames.add(name);
            }
        }
        return toolNames;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static ToolExecutor decorate(String toolName, ToolExecutor executor, ToolExecutorDecorator decorator) {
        if (decorator == null || executor == null) {
            return executor;
        }
        if (executor instanceof AsyncToolExecutor) {
            return decorator.decorateAsync(toolName, (AsyncToolExecutor) executor);
        }
        return decorator.decorate(toolName, executor);
    }

    private SubAgentRegistry resolveSubAgentRegistry() {
        if (subAgentRegistry != null) {
            return subAgentRegistry;
        }
        if (!subAgentDefinitions.isEmpty()) {
            return new StaticSubAgentRegistry(subAgentDefinitions);
        }
        return null;
    }
}
