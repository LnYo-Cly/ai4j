import { existsSync, writeFileSync } from "node:fs"
import { basename, join } from "node:path"
import type { KeyEvent, SelectOption } from "@opentui/core"
import { useKeyboard, useRenderer, useTerminalDimensions } from "@opentui/solid"
import { Show, createEffect, createMemo, createSignal, onCleanup, onMount } from "solid-js"
import type {
  ActiveModelMeta, AgentMode, Ai4jBackendClient, BackendEvent, ContextBreakdown,
  HarnessOverviewPayload, InitializeResult, MarketplaceCatalogItem, McpGatewaySnapshot,
  MemoryListPayload, PendingQuestionItem, PluginSlashCommandItem, PluginTuiSlotItem,
  PluginViewItem, PluginsPayload, ProviderConfigSnapshot, ProviderPreset, RewindMode,
  SaveProviderInput, SessionCheckpointItem, SessionSnapshot, SessionStats, SkillItem,
  TeamBoardSnapshot, ToolDiffPayload, TrajectoryEntryItem, TrajectoryPayload,
} from "./client/types.js"
import { Composer, SLASH_COMMANDS, type SlashCommandDef } from "./components/Composer.js"
import { DynamicExtensionSlot } from "./components/DynamicExtensionSlot.js"
import { InlineA2uiDock } from "./components/InlineA2uiDock.js"
import { TuiA2uiFocusDock } from "./components/TuiA2uiFocusDock.js"
import { InlineApprovalDock } from "./components/InlineApprovalDock.js"
import { InlineQuestionDock } from "./components/InlineQuestionDock.js"
import { MessageStream, type RecentSessionSummary } from "./components/MessageStream.js"
import { ModelPickerModal, normalizeReasoningLevel, resolveReasoningOptions } from "./components/ModelPickerModal.js"
import { CommandPaletteModal, ShortcutsModal } from "./components/Overlays.js"
import { PluginHubModal } from "./components/PluginHubModal.js"
import { FALLBACK_PRESETS, ProviderSetupModal } from "./components/ProviderSetupModal.js"
import { RewindForkModal, type RewindForkIntent } from "./components/RewindForkModal.js"
import { SessionPickerModal } from "./components/SessionPickerModal.js"
import { Sidebar, formatContextTokensCompact } from "./components/Sidebar.js"
import { TodoDockBar } from "./components/TodoDockBar.js"
import { ToastOverlay, type ToastLevel, type ToastMessage } from "./components/ToastOverlay.js"
import { TopBar } from "./components/TopBar.js"
import { dispatchTaskCommand } from "./commands/taskCommand.js"
import { HarnessModal } from "./components/HarnessModal.js"
import { HarnessCenterDualPane } from "./components/HarnessCenterDualPane.js"
import type { A2uiApiClient } from "./client/a2uiClient.js"
import {
  type DeviceCodeStartResult, TuiCenterClient, type TuiCenterExecution, type TuiCenterTask,
  type TuiCenterWork, type TuiSseStatus, type TuiSupervisoryAgenda,
} from "./client/centerClient.js"
import type { TuiMeshStatus } from "./commands/meshCommand.js"
import { parseCenterSlashCommand } from "./client/centerCommands.js"
import { executeCenterSlashCommand } from "./client/centerRuntimeController.js"
import { resolveDecisionsClient, tryDispatchDecisionsSlashCommand, type DecisionsApiClient } from "./client/decisionsCommands.js"
import type { TuiCenterProfile } from "./client/centerProfileStore.js"
import { DEMO_MEMORIES_PAYLOAD, appendMissingCitationsToExport, buildDemoTurnPair, completeDemoAssistantTurn, formatTurnsAsMarkdown, isNotFoundError, summarizeMemoryPayload, truncateTurnsAtCheckpoint } from "./utils/sessionHelpers.js"
import { JobsAndSettingsModal, type BackgroundJobRow } from "./components/JobsAndSettingsModal.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import { KnowledgeV2Modals } from "./components/KnowledgeMcpModal.js"
import { KnowledgeV3Modals } from "./components/KnowledgeModelsModal.js"
import { TrajectoryModal } from "./components/TrajectoryModal.js"
import { INITIAL_FILES, INITIAL_TODOS, INITIAL_TURNS, type ChatTurn, type ModifiedFile, type TodoItem, type ToolCallItem } from "./data/demoSession.js"
import { createTuiA2uiController } from "./lib/a2uiState.js"
import { appendTurnTextDelta, normalizeReplayedTurnsAndSurfaces } from "./lib/a2uiStore.js"
import { createTuiKnowledgeController } from "./lib/kbState.js"
import { buildKbSecondaryPaletteOptions } from "./lib/kbOpsCommands.js"
import type { KnowledgeV2ApiClient } from "./lib/kbV2Client.js"
import type { KnowledgeV3ApiClient } from "./lib/kbV3Client.js"
import { createTuiAppearanceController } from "./theme/appearanceState.js"
import { buildSyntaxStyle } from "./theme/themes.js"
import { copyTextToClipboard, getLatestAssistantText, type CopyClipboardResult } from "./utils/clipboard.js"
import { createDaemonMultiAgentTransport, tryDispatchMultiAgentSlashCommand } from "./commands/multiAgentCommand.js"

export { formatTurnsAsMarkdown, summarizeMemoryPayload }

function nowHHMM(): string {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`
}

export interface AppProps {
  client?: Ai4jBackendClient
  knowledgeV2Client?: KnowledgeV2ApiClient
  knowledgeV3Client?: KnowledgeV3ApiClient
  decisionsClient?: DecisionsApiClient; a2uiClient?: A2uiApiClient
  demoMode?: boolean
  initialWorkspaceName?: string
  initialCenterProfile?: TuiCenterProfile
  initialCenterOpen?: boolean
  centerClient?: TuiCenterClient
  onCopyClipboard?: (text: string) => Promise<CopyClipboardResult>
  onExportFile?: (filename: string, content: string) => Promise<string | null>
}

export function App(props: AppProps = {}) {
  const renderer = useRenderer()
  const dims = useTerminalDimensions()
  const isDemo = () => Boolean(props.demoMode || !props.client)

  const [mode, setMode] = createSignal<AgentMode>("standard")
  const [planMode, setPlanMode] = createSignal(false)
  const [activeGoalTitle, setActiveGoalTitle] = createSignal<string | null>(null)
  const [runningJobsCount, setRunningJobsCount] = createSignal(0)
  const [totalJobsCount, setTotalJobsCount] = createSignal(0)
  const [jobsList, setJobsList] = createSignal<BackgroundJobRow[]>([])
  const [webSearchMode, setWebSearchMode] = createSignal("auto")
  const [webSearchProvider, setWebSearchProvider] = createSignal("auto")
  const [webFetchProvider, setWebFetchProvider] = createSignal("builtin")
  const [closeoutProfile, setCloseoutProfile] = createSignal<"standard" | "strict">("standard")
  const [jobsSettingsModalOpen, setJobsSettingsModalOpen] = createSignal(false)
  const [jobsSettingsTab, setJobsSettingsTab] = createSignal<"jobs" | "settings">("jobs")
  const [webSearchSummary, setWebSearchSummary] = createSignal<string | null>(null)
  const [sidebarPref, setSidebarPref] = createSignal(true)
  const [diffView, setDiffView] = createSignal<"unified" | "split">("unified")
  const [toolsExpanded, setToolsExpanded] = createSignal(false)
  const [paletteOpen, setPaletteOpen] = createSignal(false)
  const [paletteInitialQuery, setPaletteInitialQuery] = createSignal("")
  const [shortcutsModalOpen, setShortcutsModalOpen] = createSignal(false)
  const [modelModalOpen, setModelModalOpen] = createSignal(false)
  const [sessionModalOpen, setSessionModalOpen] = createSignal(false)
  const [pluginModalOpen, setPluginModalOpen] = createSignal(false)
  const [trajectoryModalOpen, setTrajectoryModalOpen] = createSignal(false)
  const [harnessModalOpen, setHarnessModalOpen] = createSignal(false)
  const [centerDualPaneOpen, setCenterDualPaneOpen] = createSignal(Boolean(props.initialCenterOpen))
  const [centerProfile, setCenterProfile] = createSignal<TuiCenterProfile | null>(props.initialCenterProfile ?? null)
  const [centerSseState, setCenterSseState] = createSignal<{ status: TuiSseStatus; lastSeq: number }>({
    status: "disconnected",
    lastSeq: 0,
  })
  const [centerSnapshot, setCenterSnapshot] = createSignal<{
    works: TuiCenterWork[]
    tasks: TuiCenterTask[]
    executions: TuiCenterExecution[]
    agenda: TuiSupervisoryAgenda | null
  }>({ works: [], tasks: [], executions: [], agenda: null })
  const [pendingDeviceAuth, setPendingDeviceAuth] = createSignal<DeviceCodeStartResult | null>(null)
  const [meshStatus, setMeshStatus] = createSignal<TuiMeshStatus | null>(null)
  const [harnessOverview, setHarnessOverview] = createSignal<HarnessOverviewPayload | null>(null)
  const [liveAgents, setLiveAgents] = createSignal<HarnessOverviewPayload["agents"] | null>(null)
  const activeCenterClient = createMemo(() => {
    const p = centerProfile()
    return props.centerClient ?? (p?.url ? new TuiCenterClient({
      baseUrl: p.url, basePath: p.basePath, accessToken: p.accessToken, tenantId: p.tenantId,
    }) : null)
  })
  const [providerModalOpen, setProviderModalOpen] = createSignal(false)
  const [rewindModalOpen, setRewindModalOpen] = createSignal(false)
  const [rewindModalIntent, setRewindModalIntent] = createSignal<RewindForkIntent>("rewind")
  const [trajectoryEntries, setTrajectoryEntries] = createSignal<TrajectoryEntryItem[]>([])
  const [trajectoryStats, setTrajectoryStats] = createSignal<TrajectoryPayload["stats"]>(undefined)
  const [firstRunSetup, setFirstRunSetup] = createSignal(false)
  const [composerPopupOpen, setComposerPopupOpen] = createSignal(false)
  const [composerDraft, setComposerDraft] = createSignal("")
  const composerEmpty = () => composerDraft().trim().length === 0
  const [toast, setToast] = createSignal<ToastMessage | null>(null)
  let toastSeq = 0
  let toastTimer: ReturnType<typeof setTimeout> | null = null

  const showToast = (text: string, level: ToastLevel = "info", durationMs = 3200) => {
    const id = ++toastSeq
    setToast({ id, level, text })
    if (toastTimer) clearTimeout(toastTimer)
    toastTimer = setTimeout(() => {
      setToast((curr) => (curr && curr.id === id ? null : curr))
    }, durationMs)
  }
  const [pendingApprovals, setPendingApprovals] = createSignal<
    Array<{
      approvalId: string
      callId?: string
      tool: string
      command: string
    }>
  >([])
  const activeApproval = () => pendingApprovals()[0] ?? null
  const [pendingQuestions, setPendingQuestions] = createSignal<PendingQuestionItem[]>([])
  const activeQuestion = () => pendingQuestions()[0] ?? null

  // Global Cordis plugins state (~/.ai4j/plugins/)
  const [plugins, setPlugins] = createSignal<PluginViewItem[]>([])
  const [marketplace, setMarketplace] = createSignal<MarketplaceCatalogItem[]>([])
  const [pluginCommands, setPluginCommands] = createSignal<PluginSlashCommandItem[]>([])
  const [pluginSlots, setPluginSlots] = createSignal<PluginTuiSlotItem[]>([])
  const [pluginsDir, setPluginsDir] = createSignal<string | undefined>(undefined)
  const [mcpGateway, setMcpGateway] = createSignal<McpGatewaySnapshot | null>(null)
  const [skills, setSkills] = createSignal<SkillItem[]>([])
  const [recentSessions, setRecentSessions] = createSignal<RecentSessionSummary[]>([])
  let insertIntoComposer: ((text: string) => void) | null = null
  let setComposerText: ((text: string) => void) | null = null
  let lastEmptyEscAt = 0
  let localRedoTurns: ChatTurn[] | null = null

  // Tracks an optimistically rendered user/assistant turn so Enter shows the user message in 0ms
  // even while Turn 1 warms up the Java session / MCP servers, then seamlessly adopts `turn.started`.
  let optimisticTurnSeq = 0
  let pendingOptimisticTurn: { userId: string; assistantId: string } | null = null

  const [busy, setBusy] = createSignal(false)
  const [configured, setConfigured] = createSignal(isDemo())
  const [workspaceName, setWorkspaceName] = createSignal(
    props.initialWorkspaceName ?? (isDemo() ? "ai4j-sdk · modern-tui" : "connecting..."),
  )
  const [workspacePath, setWorkspacePath] = createSignal(process.cwd())
  const [currentSessionId, setCurrentSessionId] = createSignal<string | null>(null)
  const [providerName, setProviderName] = createSignal(isDemo() ? "openai/chat" : "connecting")
  const [protocolName, setProtocolName] = createSignal("chat")
  const [modelName, setModelName] = createSignal(isDemo() ? "qwen3.5:4b" : "not configured")
  const [reasoningEffort, setReasoningEffort] = createSignal<string | null>(null)
  const [stickyReasoningEffort, setStickyReasoningEffort] = createSignal<string | null>(null)
  const [transportLabel, setTransportLabel] = createSignal(
    props.client ? props.client.transportLabel : "Demo · offline preview",
  )
  const [mcpActiveCount, setMcpActiveCount] = createSignal(isDemo() ? 2 : 0)
  const [contextTokens, setContextTokens] = createSignal(isDemo() ? 23400 : 0)
  const [contextLimit, setContextLimit] = createSignal(128000)
  const [activeModelMeta, setActiveModelMeta] = createSignal<ActiveModelMeta | null>(null)
  const [contextBreakdown, setContextBreakdown] = createSignal<ContextBreakdown | null>(null)
  const [autoCompactEnabled, setAutoCompactEnabled] = createSignal<boolean | undefined>(undefined)
  const [autoCompactThresholdPercent, setAutoCompactThresholdPercent] = createSignal<number | undefined>(undefined)
  const [turns, setTurns] = createSignal<ChatTurn[]>(isDemo() ? INITIAL_TURNS : [])
  const [todos, setTodos] = createSignal<TodoItem[]>(isDemo() ? INITIAL_TODOS : [])
  const [teamBoard, setTeamBoard] = createSignal<TeamBoardSnapshot | null>(null)
  const [todoDockOpen, setTodoDockOpen] = createSignal(false)
  const [files, setFiles] = createSignal<ModifiedFile[]>(isDemo() ? INITIAL_FILES : [])
  const [presets, setPresets] = createSignal<ProviderPreset[]>(FALLBACK_PRESETS)
  const [currentConfig, setCurrentConfig] = createSignal<ProviderConfigSnapshot | null>(null)
  const [lastNotice, setLastNotice] = createSignal(
    isDemo() ? "Cordis UI Slot: 0 pending alerts" : "Connecting to AI4J Java daemon...",
  )
  const [reconnectingLabel, setReconnectingLabel] = createSignal<string | null>(null)

  const appearanceCtrl = createTuiAppearanceController({ client: props.client, showToast })
  const activeDecisionsClient = createMemo(() => resolveDecisionsClient(props.client, { override: props.decisionsClient, workspace: workspacePath }))
  const kbCtrl = createTuiKnowledgeController({
    client: props.client, v2Client: props.knowledgeV2Client, v3Client: props.knowledgeV3Client,
    disableDemo: !props.client && !props.demoMode && Boolean(props.initialCenterOpen || props.initialCenterProfile || props.centerClient),
    workspacePath, sessionId: currentSessionId, turns, onCopyClipboard: props.onCopyClipboard,
    setTurns, showToast, setLastNotice,
  })
  const a2uiCtrl = createTuiA2uiController({
    client: props.client, a2uiClient: props.a2uiClient, onCopyClipboard: props.onCopyClipboard, setTurns, showToast, setLastNotice,
    flushPendingDeltas: () => flushPendingDeltas(), ensureAssistantTurn: (tid) => ensureAssistantTurn(tid), onFollowupMessage: (msg) => handleSubmit(msg),
  })
  createEffect(() => { if (activeApproval() !== null || activeQuestion() !== null || a2uiCtrl.activeBlockingSurface() !== null) a2uiCtrl.exitFocus() })
  const theme = appearanceCtrl.theme
  const syntaxStyle = createMemo(() => buildSyntaxStyle(theme(), renderer))
  const showSidebar = createMemo(() => sidebarPref() && dims().width >= 106)
  const contextPercent = createMemo(() =>
    Math.round((contextTokens() / Math.max(1, contextLimit())) * 100),
  )
  const anyModalOpen = () =>
    paletteOpen() || shortcutsModalOpen() || modelModalOpen() || sessionModalOpen() || pluginModalOpen() ||
    trajectoryModalOpen() || harnessModalOpen() || kbCtrl.anyModalOpen() || centerDualPaneOpen() ||
    jobsSettingsModalOpen() || providerModalOpen() || rewindModalOpen() ||
    activeApproval() !== null || activeQuestion() !== null || a2uiCtrl.activeBlockingSurface() !== null || a2uiCtrl.focusedSurface() !== null

  const openRewindModal = (intent: RewindForkIntent = "rewind") => {
    setRewindModalIntent(intent)
    setRewindModalOpen(true)
  }

  const openPalette = (initialQuery = "") => {
    setPaletteInitialQuery(initialQuery)
    setPaletteOpen(true)
  }

  const mergedSlashCommands = createMemo<SlashCommandDef[]>(() => {
    const seen = new Set(SLASH_COMMANDS.map((c) => c.command.toLowerCase()))
    const extra: SlashCommandDef[] = []
    for (const c of pluginCommands()) {
      const cmd = c.command.startsWith("/") ? c.command : `/${c.command}`
      if (!seen.has(cmd.toLowerCase())) {
        seen.add(cmd.toLowerCase())
        extra.push({
          command: cmd,
          description: `[${c.pluginId}] ${c.description}`,
        })
      }
    }
    for (const s of skills()) {
      const trimmed = s.name.trim()
      if (!trimmed) continue
      const cmd = trimmed.startsWith("/") ? trimmed : `/${trimmed}`
      if (!seen.has(cmd.toLowerCase())) {
        seen.add(cmd.toLowerCase())
        extra.push({
          command: cmd,
          badge: "[skill]",
          description: s.description || `Insert ${cmd} skill (${s.source})`,
          insertVerbatim: true,
        })
      }
    }
    return extra.length > 0 ? [...SLASH_COMMANDS, ...extra] : SLASH_COMMANDS
  })

  // Coalesce high-frequency streaming text/thinking deltas at ~30fps so fast LLMs never choke rendering
  const pendingTextDeltas = new Map<string, string>()
  const pendingThinkingDeltas = new Map<string, string>()
  let deltaFlushTimer: ReturnType<typeof setTimeout> | null = null

  const flushPendingDeltas = () => {
    if (deltaFlushTimer) {
      clearTimeout(deltaFlushTimer)
      deltaFlushTimer = null
    }
    if (pendingTextDeltas.size === 0 && pendingThinkingDeltas.size === 0) return
    const textBatch = new Map(pendingTextDeltas)
    const thinkingBatch = new Map(pendingThinkingDeltas)
    pendingTextDeltas.clear()
    pendingThinkingDeltas.clear()

    setTurns((prev) => {
      let next = prev
      for (const turnId of new Set([...textBatch.keys(), ...thinkingBatch.keys()])) {
        const assistantId = `a-${turnId}`
        const addText = textBatch.get(turnId) ?? ""
        const addThink = thinkingBatch.get(turnId) ?? ""
        if (!next.some((t) => t.id === assistantId)) {
          next = [
            ...next,
            {
              id: assistantId,
              role: "assistant" as const,
              timestamp: nowHHMM(),
              text: addText,
              thinking: addThink,
              tools: [],
              streaming: true,
            },
          ]
        } else {
          next = next.map((t) => {
            if (t.id !== assistantId) return t
            const withText = addText ? appendTurnTextDelta(t, addText) : t
            return addThink ? { ...withText, thinking: (withText.thinking ?? "") + addThink } : withText
          })
        }
      }
      return next
    })
  }

  const scheduleDeltaFlush = () => {
    if (deltaFlushTimer) return
    deltaFlushTimer = setTimeout(flushPendingDeltas, 35)
  }

  onCleanup(() => {
    if (deltaFlushTimer) clearTimeout(deltaFlushTimer)
    if (toastTimer) clearTimeout(toastTimer)
  })

  const applyPluginsPayload = (payload: PluginsPayload) => {
    if (Array.isArray(payload.plugins)) setPlugins(payload.plugins)
    if (Array.isArray(payload.marketplace)) setMarketplace(payload.marketplace)
    if (Array.isArray(payload.commands)) setPluginCommands(payload.commands)
    if (Array.isArray(payload.slots)) setPluginSlots(payload.slots)
    if (payload.pluginsDir) setPluginsDir(payload.pluginsDir)
  }

  const applyMcpGateway = (gw: McpGatewaySnapshot) => {
    setMcpGateway(gw)
    if (typeof gw.connectedCount === "number") {
      setMcpActiveCount(gw.connectedCount)
    } else if (Array.isArray(gw.servers)) {
      setMcpActiveCount(gw.servers.filter((s) => s.connected).length)
    }
  }

  const syncReasoningEffort = (
    rawEffort: string | null | undefined,
    meta: ActiveModelMeta | null | undefined,
  ) => {
    const lower = rawEffort?.trim().toLowerCase() ?? ""
    const normalized = normalizeReasoningLevel(rawEffort)
    const hasMeta = Boolean(meta)
    const hasAdvertisedLevels = Array.isArray(meta?.reasoningLevels) && meta!.reasoningLevels!.length > 0
    const advertisedReasoning = Boolean(meta?.reasoning) || hasAdvertisedLevels
    const explicitlyNonReasoning = hasMeta && meta?.reasoning === false && !hasAdvertisedLevels

    if (explicitlyNonReasoning) {
      // Hide reasoning effort for non-reasoning models while preserving sticky preference
      setReasoningEffort(null)
      return
    }
    if (lower === "off") {
      setReasoningEffort(null)
      return
    }
    if (normalized) {
      setReasoningEffort(normalized)
      setStickyReasoningEffort(normalized)
      return
    }
    if (advertisedReasoning) {
      const opts = resolveReasoningOptions({
        reasoning: meta?.reasoning,
        reasoningLevels: meta?.reasoningLevels,
        defaultReasoningLevel: meta?.defaultReasoningLevel,
        metadataAdvertised: true,
      })
      const sticky = stickyReasoningEffort()
      if (sticky && opts.levels.includes(sticky)) {
        setReasoningEffort(sticky)
      } else {
        const initialDefault = opts.levels.includes("medium") ? "medium" : (opts.defaultLevel ?? "medium")
        setReasoningEffort(initialDefault)
      }
      return
    }
    setReasoningEffort(null)
  }

  const refreshSkills = () => {
    if (!props.client?.getSkills) return
    void props.client
      .getSkills()
      .then((res) => {
        if (Array.isArray(res?.skills)) {
          setSkills(res.skills)
        }
      })
      .catch(() => {})
  }

  const refreshRecentSessions = () => {
    if (!props.client?.listSessions) return
    void props.client
      .listSessions()
      .then((list) => {
        if (Array.isArray(list)) {
          setRecentSessions(
            list.slice(0, 4).map((s) => ({
              id: s.sessionId,
              title: s.summary?.trim() || s.sessionId.slice(0, 12),
            })),
          )
        }
      })
      .catch(() => {})
  }

  const applySessionSnapshot = (snap: SessionSnapshot) => {
    if (snap.workspace) setWorkspacePath(snap.workspace)
    if (snap.sessionId !== undefined) setCurrentSessionId(snap.sessionId ?? null)
    if (snap.workspaceName) setWorkspaceName(snap.workspaceName)
    if (
      snap.mode === "standard" ||
      snap.mode === "build" ||
      snap.mode === "minimal" ||
      snap.mode === "ptc" ||
      snap.mode === "creator" ||
      snap.mode === "harness"
    ) {
      setMode(snap.mode === "build" ? "standard" : snap.mode)
    }
    if (snap.planMode !== undefined) {
      setPlanMode(Boolean(snap.planMode))
    }
    if (snap.activeGoal !== undefined) {
      setActiveGoalTitle(snap.activeGoal?.title ?? null)
    }
    if (snap.jobs) {
      setRunningJobsCount(snap.jobs.runningCount ?? 0)
      setTotalJobsCount(snap.jobs.totalCount ?? 0)
      if (Array.isArray(snap.jobs.jobs)) setJobsList(snap.jobs.jobs)
    }
    if (snap.webConfig) {
      setWebSearchMode(snap.webConfig.searchMode || "auto")
      setWebSearchProvider(snap.webConfig.effectiveClientSearchProvider || "auto")
      setWebFetchProvider(snap.webConfig.fetchProvider || "builtin")
      setWebSearchSummary(`${snap.webConfig.searchMode} (${snap.webConfig.effectiveClientSearchProvider})`)
    }
    setBusy(Boolean(snap.busy))
    setConfigured(Boolean(snap.configured))
    setProviderName(`${snap.provider}/${snap.protocol}`)
    setProtocolName(snap.protocol || "chat")
    setModelName(snap.model || "not configured")
    setContextTokens(snap.contextTokens ?? 0)
    const syncedMeta = snap.activeModelMeta ?? snap.modelCapabilities ?? null
    setActiveModelMeta(syncedMeta)
    syncReasoningEffort(snap.reasoningEffort, syncedMeta)
    const syncedLimit =
      (snap.contextLimit && snap.contextLimit > 0 ? snap.contextLimit : 0) ||
      (syncedMeta?.contextWindow && syncedMeta.contextWindow > 0 ? syncedMeta.contextWindow : 0) ||
      128000
    setContextLimit(syncedLimit)
    if (snap.autoCompactEnabled !== undefined) {
      setAutoCompactEnabled(Boolean(snap.autoCompactEnabled))
    }
    if (typeof snap.autoCompactThresholdPercent === "number") {
      setAutoCompactThresholdPercent(snap.autoCompactThresholdPercent)
    }
    const breakdown = snap.stats?.contextBreakdown ?? snap.contextBreakdown
    if (breakdown !== undefined) {
      setContextBreakdown(breakdown ?? null)
    }
    if (Array.isArray(snap.modifiedFiles)) {
      setFiles(snap.modifiedFiles)
    }
    if (Array.isArray(snap.todos)) {
      setTodos(snap.todos)
      if (snap.todos.length === 0) setTodoDockOpen(false)
    }
    if (snap.teamBoard !== undefined) {
      setTeamBoard(snap.teamBoard ?? null)
    }
    if (Array.isArray(snap.mcpServers)) {
      setMcpActiveCount(snap.mcpServers.filter((s) => s.connected).length)
    }
    if (Array.isArray(snap.pendingApprovals)) {
      setPendingApprovals(snap.pendingApprovals)
    }
    if (Array.isArray(snap.pendingQuestions)) {
      setPendingQuestions(snap.pendingQuestions)
    }
    if (snap.plugins) {
      if (Array.isArray(snap.plugins.commands)) setPluginCommands(snap.plugins.commands)
      if (Array.isArray(snap.plugins.slots)) setPluginSlots(snap.plugins.slots)
    }
  }

  const applyInit = (init: InitializeResult) => {
    setConfigured(Boolean(init.configured))
    if (init.workspace) setWorkspacePath(init.workspace)
    if (init.workspaceName) setWorkspaceName(init.workspaceName)
    if (init.config) setCurrentConfig(init.config)
    if (Array.isArray(init.presets) && init.presets.length > 0) setPresets(init.presets)
    if (init.session) applySessionSnapshot(init.session)
    appearanceCtrl.hydrateFromSettings()
    void kbCtrl.refresh(); void a2uiCtrl.hydrate()
    refreshSkills()
    refreshRecentSessions()

    if (!init.configured) {
      setFirstRunSetup(true)
      setProviderModalOpen(true)
      setLastNotice("First run: configure model provider")
    } else {
      // Background-fetch live /v1/models once on connect so active model's real context window
      // (e.g. 1M) and capabilities auto-populate in TopBar & Sidebar without opening /models.
      if (props.client && init.config?.baseUrl) {
        void props.client
          .fetchModels({ provider: init.config.provider, baseUrl: init.config.baseUrl })
          .then((res) => {
            const currModel = modelName()
            const matched = res.items?.find((item) => item.id === currModel)
            if (matched) {
              setActiveModelMeta((prev) => prev ?? matched)
              if (matched.contextWindow && matched.contextWindow > 0 && !init.session?.contextLimit) {
                setContextLimit(matched.contextWindow)
              }
              if (init.session?.reasoningEffort?.trim().toLowerCase() !== "off") {
                syncReasoningEffort(reasoningEffort() ?? init.session?.reasoningEffort, matched)
              }
            }
          })
          .catch(() => {})
      }
      if (props.client?.listPlugins) {
        void props.client
          .listPlugins()
          .then(applyPluginsPayload)
          .catch(() => {})
      }
      if (props.client?.getMcpGateway) {
        void props.client
          .getMcpGateway()
          .then(applyMcpGateway)
          .catch(() => {})
      }
      setLastNotice(
        props.client?.daemonUrl
          ? `Connected · ${props.client.daemonUrl}`
          : `Connected · ${transportLabel()}`,
      )
    }
  }

  const ensureAssistantTurn = (turnId: string): void => {
    setTurns((prev) => {
      if (prev.some((t) => t.id === `a-${turnId}`)) return prev
      return [
        ...prev,
        {
          id: `a-${turnId}`,
          role: "assistant",
          timestamp: nowHHMM(),
          text: "",
          thinking: "",
          tools: [],
          streaming: true,
        },
      ]
    })
  }

  const handleBackendEvent = (ev: BackendEvent) => {
    const d = ev.data
    switch (ev.event) {
      case "session.status":
        applySessionSnapshot(d as unknown as SessionSnapshot)
        break
      case "config.updated": {
        const cfg = d.config as ProviderConfigSnapshot | undefined
        const sess = d.session as SessionSnapshot | undefined
        if (cfg) setCurrentConfig(cfg)
        if (sess) applySessionSnapshot(sess)
        setConfigured(Boolean(d.configured))
        break
      }
      case "turn.started": {
        const turnId = String(d.turnId ?? Date.now())
        const input = String(d.input ?? "")
        setBusy(true)
        const opt = pendingOptimisticTurn
        pendingOptimisticTurn = null
        setTurns((prev) => {
          // Adopt optimistic turn IDs seamlessly so there is zero flicker or duplicate user bubble
          if (opt && prev.some((t) => t.id === opt.userId || t.id === opt.assistantId)) {
            return prev.map((t) => {
              if (t.id === opt.userId) return { ...t, id: `u-${turnId}` }
              if (t.id === opt.assistantId) return { ...t, id: `a-${turnId}` }
              return t
            })
          }
          const hasUser = prev.some((t) => t.id === `u-${turnId}`)
          const next = hasUser
            ? prev
            : [
                ...prev,
                {
                  id: `u-${turnId}`,
                  role: "user" as const,
                  timestamp: nowHHMM(),
                  text: input,
                },
              ]
          if (next.some((t) => t.id === `a-${turnId}`)) return next
          return [
            ...next,
            {
              id: `a-${turnId}`,
              role: "assistant" as const,
              timestamp: nowHHMM(),
              text: "",
              thinking: "",
              tools: [],
              streaming: true,
            },
          ]
        })
        kbCtrl.flushPendingCitationsToLatestAssistant(turnId)
        break
      }
      case "daemon.reconnecting": {
        const attempt = Number(d.attempt ?? 1)
        const sec = (Number(d.delayMs ?? 1000) / 1000).toFixed(1)
        setReconnectingLabel(`Reconnecting Daemon #${attempt} (${sec}s)`)
        setLastNotice(`Daemon disconnected — reconnecting #${attempt}...`)
        break
      }
      case "daemon.reconnected": {
        setReconnectingLabel(null)
        void kbCtrl.refresh(); void a2uiCtrl.hydrate()
        showToast("Reconnected to AI4J daemon")
        setLastNotice("Daemon reconnected & state synced")
        break
      }
      case "turn.retry": {
        flushPendingDeltas()
        const turnId = String(d.turnId ?? "live")
        const attempt = Number(d.attempt ?? 1)
        const maxRetries = Number(d.maxRetries ?? 4)
        const sec = (Number(d.delayMs ?? 0) / 1000).toFixed(1)
        const resetPartial = Boolean(d.resetPartial)
        const reason = String(d.reason ?? "transient error")
        setReconnectingLabel(`Retry ${attempt}/${Math.max(attempt, maxRetries)} (${sec}s)`)
        setLastNotice(`Reconnecting model (${attempt}/${Math.max(attempt, maxRetries)}): ${reason.slice(0, 36)}`)
        if (resetPartial) {
          pendingTextDeltas.delete(turnId)
          pendingThinkingDeltas.delete(turnId)
          setTurns((prev) =>
            prev.map((t) => (t.id === `a-${turnId}` ? { ...t, text: "", thinking: "" } : t)),
          )
        }
        break
      }
      case "thinking.delta": {
        const turnId = String(d.turnId ?? "live")
        const delta = String(d.delta ?? "")
        if (!delta) break
        setReconnectingLabel(null)
        pendingThinkingDeltas.set(turnId, (pendingThinkingDeltas.get(turnId) ?? "") + delta)
        scheduleDeltaFlush()
        break
      }
      case "assistant.delta": {
        const turnId = String(d.turnId ?? "live")
        const delta = String(d.delta ?? "")
        if (!delta) break
        setReconnectingLabel(null)
        pendingTextDeltas.set(turnId, (pendingTextDeltas.get(turnId) ?? "") + delta)
        scheduleDeltaFlush()
        break
      }
      case "tool.started": {
        setReconnectingLabel(null)
        flushPendingDeltas()
        const turnId = String(d.turnId ?? "live")
        const callId = String(d.callId ?? `call-${Date.now()}`)
        ensureAssistantTurn(turnId)
        const item: ToolCallItem = {
          id: callId,
          verb: String(d.verb ?? d.tool ?? "Tool"),
          target: String(d.target ?? ""),
          status: "running",
          summary: "Running...",
          durationMs: 0,
        }
        setTurns((prev) =>
          prev.map((t) =>
            t.id === `a-${turnId}`
              ? { ...t, tools: [...(t.tools ?? []).filter((x) => x.id !== callId), item] }
              : t,
          ),
        )
        break
      }
      case "tool.updated": {
        const turnId = String(d.turnId ?? "live")
        const callId = String(d.callId ?? "")
        const nextStatus =
          d.status === "awaiting_approval" || d.status === "running" ? d.status : undefined
        const nextSummary = typeof d.summary === "string" ? d.summary : undefined
        if (!callId) break
        setTurns((prev) =>
          prev.map((t) => {
            if (t.id !== `a-${turnId}`) return t
            const updated = (t.tools ?? []).map((tool) =>
              tool.id === callId && (tool.status === "running" || tool.status === "awaiting_approval")
                ? {
                    ...tool,
                    status: nextStatus ?? tool.status,
                    summary: nextSummary ?? tool.summary,
                  }
                : tool,
            )
            return { ...t, tools: updated }
          }),
        )
        break
      }
      case "tool.finished": {
        const turnId = String(d.turnId ?? "live")
        const callId = String(d.callId ?? "")
        const failed = Boolean(d.failed)
        const diff = d.diff as ToolDiffPayload | undefined
        setTurns((prev) =>
          prev.map((t) => {
            if (t.id !== `a-${turnId}`) return t
            const updated = (t.tools ?? []).map((tool) =>
              tool.id === callId
                ? {
                    ...tool,
                    status: (failed ? "error" : "success") as "error" | "success",
                    summary: String(d.summary ?? (failed ? "Failed" : "Done")),
                    durationMs: Number(d.durationMs ?? 0),
                    arguments: typeof d.arguments === "string" ? d.arguments : tool.arguments,
                    rawOutput: typeof d.rawOutput === "string" ? d.rawOutput : tool.rawOutput,
                    diff: diff ?? tool.diff,
                  }
                : tool,
            )
            return { ...t, tools: updated }
          }),
        )
        break
      }
      case "approval.requested": {
        const approvalId = String(d.approvalId ?? "")
        if (!approvalId) break
        const nextItem = {
          approvalId,
          callId: typeof d.callId === "string" ? d.callId : undefined,
          tool: String(d.tool ?? "tool"),
          command: String(d.command ?? ""),
        }
        setPendingApprovals((queue) =>
          queue.some((item) => item.approvalId === approvalId) ? queue : [...queue, nextItem],
        )
        break
      }
      case "approval.resolved": {
        const resolvedId = String(d.approvalId ?? "")
        setPendingApprovals((queue) => queue.filter((item) => item.approvalId !== resolvedId))
        setLastNotice(`Approval ${String(d.decision ?? "done")} · ${String(d.tool ?? "")}`)
        break
      }
      case "question.requested": {
        const questionId = String(d.questionId ?? "")
        if (!questionId) break
        const nextQ: PendingQuestionItem = {
          questionId,
          callId: typeof d.callId === "string" ? d.callId : undefined,
          question: String(d.question ?? ""),
          options: Array.isArray(d.options) ? d.options.map((x) => String(x)) : [],
          allowFreeform: d.allowFreeform !== false,
        }
        setPendingQuestions((queue) =>
          queue.some((q) => q.questionId === questionId) ? queue : [...queue, nextQ],
        )
        break
      }
      case "question.resolved": {
        const resolvedQ = String(d.questionId ?? "")
        setPendingQuestions((queue) => queue.filter((q) => q.questionId !== resolvedQ))
        break
      }
      case "plugins.updated": {
        applyPluginsPayload(d as unknown as PluginsPayload)
        break
      }
      case "settings.updated": appearanceCtrl.handleSettingsUpdated(d); break
      case "trajectory.entry": {
        const entry = ((d.entry as TrajectoryEntryItem | undefined) ??
          (d.id ? (d as unknown as TrajectoryEntryItem) : null))
        if (entry) {
          setTrajectoryEntries((prev) => {
            const idx = prev.findIndex((e) => e.id === entry.id)
            if (idx >= 0) {
              const copy = [...prev]
              copy[idx] = entry
              return copy
            }
            return [...prev, entry]
          })
        }
        break
      }
      case "turn.completed": {
        flushPendingDeltas()
        const turnId = String(d.turnId ?? "")
        const output = typeof d.output === "string" ? d.output : ""
        const cancelled = Boolean(d.cancelled)
        const durationSec = (Number(d.durationMs ?? 0) / 1000).toFixed(1)
        if (typeof d.contextTokens === "number") setContextTokens(d.contextTokens)
        if (typeof d.contextLimit === "number" && d.contextLimit > 0) setContextLimit(d.contextLimit)
        const completedStats = d.stats as SessionStats | undefined
        const completedBreakdown =
          completedStats?.contextBreakdown ?? (d.contextBreakdown as ContextBreakdown | undefined)
        if (completedBreakdown !== undefined) {
          setContextBreakdown(completedBreakdown ?? null)
        }
        setBusy(false)
        setReconnectingLabel(null)
        kbCtrl.clearPendingCitations()
        setTurns((prev) =>
          prev.map((t) => {
            if (t.id !== `a-${turnId}`) return t
            return {
              ...t,
              text: t.text.length > 0 ? t.text : output,
              streaming: false,
              meta: `${modelName()} · ${durationSec}s${cancelled ? " · aborted" : ""}`,
            }
          }),
        )
        break
      }
      case "harness.updated": { const ov = d as unknown as HarnessOverviewPayload; setHarnessOverview(ov); if (ov?.agents) setLiveAgents(ov.agents); break }
      case "team.board.updated": { setTeamBoard(d as unknown as TeamBoardSnapshot); break }
      case "agents.updated": { const ag = d as unknown as HarnessOverviewPayload["agents"]; setLiveAgents(ag); setHarnessOverview((prev) => prev ? { ...prev, agents: ag } : prev); break }
      case "knowledge.citations": { kbCtrl.handleKnowledgeCitationsEvent(d); break }
      case "a2ui.streaming": case "a2ui.surface": case "a2ui.state": case "a2ui.dataModel": { a2uiCtrl.handleBackendEvent(ev.event, d); break }
      case "error": {
        flushPendingDeltas()
        pendingOptimisticTurn = null
        const turnId = d.turnId ? String(d.turnId) : null
        const msg = String(d.message ?? "Unknown backend error")
        setBusy(false)
        setReconnectingLabel(null)
        kbCtrl.clearPendingCitations()
        setLastNotice(`Error: ${msg.slice(0, 44)}`)
        setTurns((prev) => {
          if (turnId && prev.some((t) => t.id === `a-${turnId}`)) {
            return prev.map((t) =>
              t.id === `a-${turnId}` ? { ...t, streaming: false, error: msg } : t,
            )
          }
          // Attach to the last streaming assistant turn if present, otherwise add a clean error card
          const last = prev[prev.length - 1]
          if (last && last.role === "assistant" && last.streaming) {
            return prev.map((t, idx) =>
              idx === prev.length - 1 ? { ...t, streaming: false, error: msg } : t,
            )
          }
          return [
            ...prev,
            {
              id: `err-${Date.now()}`,
              role: "assistant",
              timestamp: nowHHMM(),
              text: "",
              error: msg,
              streaming: false,
            },
          ]
        })
        break
      }
    }
  }

  onMount(() => {
    const client = props.client
    if (!client) return
    const unsub = client.onEvent(handleBackendEvent)
    onCleanup(() => {
      unsub()
      void client.disconnect()
    })
    void client
      .connect()
      .then((init) => applyInit(init))
      .catch((err) => {
        const msg = err instanceof Error ? err.message : String(err)
        setLastNotice(`Backend error: ${msg.slice(0, 44)}`)
        setTurns((prev) => [
          ...prev,
          {
            id: `boot-err-${Date.now()}`,
            role: "assistant",
            timestamp: nowHHMM(),
            text: `**无法连接到 Java 后端 (` + client.transportLabel + `)**\n\n\`${msg}\`\n\n请先确认已构建 \`ai4j-cli\` fat-JAR（\`mvn -pl ai4j-cli -DskipTests package\`），或使用 \`--demo\` 进入离线预览模式。`,
          },
        ])
      })
  })

  const cycleTheme = appearanceCtrl.cycleTheme

  const setAgentMode = (next: AgentMode) => {
    setMode(next)
    showToast(
      next === "harness"
        ? "Mode: HARNESS · durable tasks, ledger, human consent gates & multi-node fleet (Ctrl+H)"
        : next === "creator"
          ? "Mode: CREATOR · describe any plugin/tool/widget and AI will compile & hot-load it"
          : `Mode: ${next.toUpperCase()}`,
      next === "creator" || next === "harness" ? "success" : "info",
    )
    if (props.client) {
      void props.client.setMode(next).catch((err) => {
        showToast(`Mode error: ${err instanceof Error ? err.message : String(err)}`, "error")
      })
    }
  }

  const toggleMode = (direction: 1 | -1 = 1) => {
    const order: AgentMode[] = ["standard", "harness", "ptc", "minimal", "creator"]
    const normalized = mode() === "build" || mode() === "plan" ? "standard" : mode()
    const idx = Math.max(0, order.indexOf(normalized))
    const next = order[(idx + direction + order.length) % order.length]
    setAgentMode(next)
  }

  const togglePlanMode = (explicit?: boolean) => {
    const next = explicit !== undefined ? explicit : !planMode()
    setPlanMode(next)
    showToast(
      next
        ? "Plan Mode ON (read-only analysis, KV prefix cache preserved)"
        : "Plan Mode OFF",
      next ? "info" : "success",
    )
    if (props.client?.setPlanMode) {
      void props.client.setPlanMode(next).then(applySessionSnapshot).catch((err) => {
        showToast(`Plan mode error: ${err instanceof Error ? err.message : String(err)}`, "error")
      })
    }
  }

  const handleUndoSession = async () => {
    if (!props.client?.undoSession) {
      showToast("Demo mode: nothing to undo", "info")
      return
    }
    try {
      const res = await props.client.undoSession()
      if (res.session) applySessionSnapshot(res.session)
      if (res.undone) {
        showToast(`Reverted ${res.restoredFiles.length} file(s): ${res.restoredFiles.join(", ")}`, "success")
      } else {
        showToast(res.message ?? "No file changes to undo", "warning")
      }
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), "error")
    }
  }

  const handleRewindCheckpoint = async (checkpoint: SessionCheckpointItem, rewindMode: RewindMode) => {
    const snapshotBefore = turns()
    let restoredUserText = rewindMode === "code_only" ? "" : checkpoint.userText
    let restoredFiles: string[] = []
    let rewound = true
    let message: string | undefined

    if (props.client?.rewindSession) {
      try {
        const res = await props.client.rewindSession(checkpoint.turnId, rewindMode)
        rewound = res.rewound !== false
        restoredFiles = Array.isArray(res.restoredFiles) ? res.restoredFiles : []
        if (typeof res.restoredUserText === "string" && res.restoredUserText.length > 0) {
          restoredUserText = res.restoredUserText
        }
        message = res.message
        if (res.session) applySessionSnapshot(res.session)
        if (rewound && rewindMode !== "code_only") {
          localRedoTurns = snapshotBefore
          if (Array.isArray(res.turns)) {
            const replayed = normalizeReplayedTurnsAndSurfaces(res.turns)
            setTurns(replayed.turns); a2uiCtrl.hydrateFromRecords(replayed.seededSurfaces)
          } else {
            setTurns((prev) => truncateTurnsAtCheckpoint(prev, checkpoint))
          }
        }
      } catch (err) {
        if (!isNotFoundError(err)) {
          throw err
        }
        // Graceful fallback on older daemon without /session/rewind
        if (rewindMode !== "code_only") {
          localRedoTurns = snapshotBefore
          setTurns((prev) => truncateTurnsAtCheckpoint(prev, checkpoint))
        }
      }
    } else {
      if (rewindMode !== "code_only") {
        localRedoTurns = snapshotBefore
        setTurns((prev) => truncateTurnsAtCheckpoint(prev, checkpoint))
      }
    }

    if (!rewound) {
      showToast(message ?? "Unable to rewind checkpoint", "warning")
      return
    }

    if (restoredUserText) {
      setComposerText?.(restoredUserText)
    }

    if (rewindMode === "both") {
      const filePart = restoredFiles.length > 0 ? ` & ${restoredFiles.length} file(s)` : ""
      showToast(`Rewound turn${filePart} · prompt restored to composer`, "success")
    } else if (rewindMode === "conversation_only") {
      showToast("Rewound conversation · prompt restored to composer", "success")
    } else {
      showToast(`Rewound code (${restoredFiles.length} file(s))`, "success")
    }
  }

  const handleForkCheckpoint = async (
    checkpoint: SessionCheckpointItem | null,
    opts: { createWorktree: boolean; title?: string },
  ) => {
    const forkReq = {
      ...(checkpoint ? { fromTurnId: checkpoint.turnId } : {}),
      createWorktree: opts.createWorktree,
      ...(opts.title ? { title: opts.title } : {}),
    }

    let result: {
      forked: boolean
      sessionId: string
      worktreePath?: string
      message?: string
      session?: SessionSnapshot
    }

    if (props.client?.forkSession) {
      try {
        result = await props.client.forkSession(forkReq)
      } catch (err) {
        if (!isNotFoundError(err)) {
          throw err
        }
        result = {
          forked: true,
          sessionId: `fork-${Date.now().toString(36)}`,
          worktreePath: opts.createWorktree ? `.worktrees/fork-${Date.now().toString(36)}` : undefined,
        }
      }
    } else {
      result = {
        forked: true,
        sessionId: `fork-demo-${Date.now().toString(36)}`,
        worktreePath: opts.createWorktree ? `.worktrees/fork-demo` : undefined,
      }
    }

    if (result.session) applySessionSnapshot(result.session)
    if (!result.forked) {
      showToast(result.message ?? "Fork failed", "warning")
      return
    }
    refreshRecentSessions()
    const wtPart = result.worktreePath
      ? ` · worktree: ${result.worktreePath}`
      : opts.createWorktree
        ? " · git worktree"
        : ""
    showToast(`Forked session ${result.sessionId.slice(0, 12)}${wtPart}`, "success")
    setLastNotice(`Forked → ${result.sessionId}${wtPart}`)
  }

  const handleRedoSession = async () => {
    if (props.client?.redoSession) {
      try {
        const res = await props.client.redoSession()
        if (res.session) applySessionSnapshot(res.session)
        if (res.redone) {
          if (localRedoTurns) {
            setTurns(localRedoTurns)
            localRedoTurns = null
          }
          const filesNote =
            res.restoredFiles.length > 0
              ? ` (${res.restoredFiles.length} file(s): ${res.restoredFiles.join(", ")})`
              : ""
          showToast(`Redone last rewound checkpoint${filesNote}`, "success")
        } else {
          showToast(res.message ?? "Nothing to redo", "warning")
        }
        return
      } catch (err) {
        if (!isNotFoundError(err)) {
          showToast(err instanceof Error ? err.message : String(err), "error")
          return
        }
      }
    }
    if (localRedoTurns) {
      setTurns(localRedoTurns)
      localRedoTurns = null
      showToast("Redone last rewound turn", "success")
    } else {
      showToast("Nothing to redo", "warning")
    }
  }

  const handleMemorySummary = async () => {
    let payload: MemoryListPayload
    if (props.client?.listMemories) {
      try {
        payload = await props.client.listMemories()
      } catch {
        payload = { memories: [], indexLines: 0 }
      }
    } else {
      payload = DEMO_MEMORIES_PAYLOAD
    }
    const summary = summarizeMemoryPayload(payload)
    setLastNotice(summary)
    showToast(summary, "info", 5500)
  }

  const handleExportSession = async (includeTools = false) => {
    let exported: { markdown: string; filename: string } | null = null
    if (props.client?.exportSessionMarkdown) {
      try {
        exported = await props.client.exportSessionMarkdown(includeTools)
        if (exported?.markdown) {
          exported = { ...exported, markdown: appendMissingCitationsToExport(exported.markdown, turns()) }
        }
      } catch (err) {
        if (!isNotFoundError(err)) {
          showToast(err instanceof Error ? err.message : String(err), "error")
          return
        }
      }
    }
    if (!exported) {
      exported = formatTurnsAsMarkdown(turns(), {
        workspaceName: workspaceName(),
        model: modelName(),
        includeTools,
      })
    }
    if (!exported.markdown.trim()) {
      showToast("Nothing to export yet", "warning")
      return
    }

    const safeFilename = basename(exported.filename || "ai4j-session.md") || "ai4j-session.md"
    let savedPath: string | null = null
    if (props.onExportFile) {
      try {
        savedPath = await props.onExportFile(safeFilename, exported.markdown)
      } catch {
        savedPath = null
      }
    } else {
      try {
        const wsDir = currentConfig()?.workspace
        const targetDir = wsDir && existsSync(wsDir) ? wsDir : process.cwd()
        const outPath = join(targetDir, safeFilename)
        writeFileSync(outPath, exported.markdown, "utf8")
        savedPath = outPath
      } catch {
        savedPath = null
      }
    }

    if (savedPath) {
      setLastNotice(`Exported → ${savedPath}`)
      showToast(`Exported ${safeFilename} (${exported.markdown.length} chars)`, "success")
      return
    }

    const copyFn = props.onCopyClipboard ?? copyTextToClipboard
    const clipRes = await copyFn(exported.markdown)
    if (clipRes.ok) {
      setLastNotice(`Exported to clipboard (${clipRes.chars} chars)`)
      showToast(`Exported session to clipboard (${clipRes.chars} chars)`, "success")
    } else {
      showToast(`Export failed: ${clipRes.error ?? "unable to save or copy"}`, "error")
    }
  }

  const handleCopyLastAssistant = async () => {
    const latest = getLatestAssistantText(turns())
    if (!latest) {
      showToast("No assistant response to copy yet", "warning")
      return
    }
    const copyFn = props.onCopyClipboard ?? copyTextToClipboard
    const result = await copyFn(latest)
    if (result.ok) {
      showToast(`Copied last assistant response (${result.chars} chars)`, "success")
    } else {
      showToast(`Copy failed: ${result.error ?? "clipboard unavailable"}`, "error")
    }
  }

  const toggleDiffView = () => {
    const next = diffView() === "unified" ? "split" : "unified"
    setDiffView(next)
    showToast(`Diff view: ${next}`, "info")
  }

  const toggleToolsExpanded = () => {
    const next = !toolsExpanded()
    setToolsExpanded(next)
    showToast(next ? "Tool outputs & thinking expanded" : "Tool outputs collapsed", "info")
  }

  const handleCompactSession = async () => {
    if (!props.client) {
      showToast("Demo mode: simulated compact (23.4k → 8.2k tokens)", "success")
      setContextTokens(8200)
      return
    }
    showToast("Compacting conversation context...", "info", 5000)
    try {
      const res = await props.client.compactSession()
      if (res.session) applySessionSnapshot(res.session)
      const beforeK = (res.beforeTokens / 1000).toFixed(1)
      const afterK = (res.afterTokens / 1000).toFixed(1)
      showToast(`Compacted ${beforeK}k → ${afterK}k tokens`, "success")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), "warning")
    }
  }

  const handleResumeSession = async (sessionId: string) => {
    if (!props.client) {
      showToast(`Demo session resumed: ${sessionId}`, "info")
      return
    }
    const res = await props.client.resumeSession(sessionId)
    pendingOptimisticTurn = null
    kbCtrl.clearPendingCitations(); a2uiCtrl.reset()
    if (res.session) applySessionSnapshot(res.session)
    if (Array.isArray(res.turns)) {
      const replayed = normalizeReplayedTurnsAndSurfaces(res.turns)
      setTurns(replayed.turns); a2uiCtrl.hydrateFromRecords(replayed.seededSurfaces)
    }
    void a2uiCtrl.hydrate()
    showToast(`Resumed session ${sessionId.slice(0, 12)}`, "success")
  }

  const handleSaveProvider = async (input: SaveProviderInput) => {
    const normalizedInputEffort = normalizeReasoningLevel(input.reasoningEffort)
    if (normalizedInputEffort) {
      setStickyReasoningEffort(normalizedInputEffort)
    }
    if (props.client) {
      const res = await props.client.saveProvider(input)
      setConfigured(res.configured)
      setCurrentConfig(res.config)
      applySessionSnapshot(res.session)
      setFirstRunSetup(false)
      setLastNotice(`Provider saved · ${input.provider}/${input.model}`)
      showToast(`Switched to ${input.model}`, "success")
    } else {
      setProviderName(`${input.provider}/${input.protocol ?? "chat"}`)
      setModelName(input.model)
      setReasoningEffort(normalizedInputEffort)
      setConfigured(true)
      setFirstRunSetup(false)
      setLastNotice(`Demo provider set · ${input.provider}/${input.model}`)
      showToast(`Demo model: ${input.model}`, "success")
    }
  }

  const runDemoTurn = (prompt: string) => {
    const idBase = String(Date.now())
    const { userTurn, initialAssistant, assistantId } = buildDemoTurnPair(idBase, nowHHMM(), prompt, mode())
    setBusy(true)
    setTurns((prev) => [...prev, userTurn, initialAssistant])
    setTimeout(() => {
      setTurns((prev) =>
        prev.map((t) => (t.id === assistantId ? completeDemoAssistantTurn(t, idBase, prompt, mode(), theme().label, modelName()) : t)),
      )
      setContextTokens((c) => Math.min(contextLimit(), c + 1250))
      setBusy(false)
    }, 550)
  }

  const refreshHarnessOverview = () => { void props.client?.getHarnessOverview?.().then(setHarnessOverview).catch(() => {}) }
  const handleSubmit = (raw: string) => {
    const cmd = raw.trim().toLowerCase()
    if (kbCtrl.handleKbCommand(raw)) {
      return
    }
    if (cmd === "/theme" || cmd.startsWith("/theme ")) {
      appearanceCtrl.handleThemeCommand(raw)
      return
    }
    if (cmd === "/mode") {
      toggleMode()
      return
    }
    if (cmd === "/plan" || cmd === "/plan on") {
      togglePlanMode(true)
      return
    }
    if (cmd === "/plan off") {
      togglePlanMode(false)
      return
    }
    if (cmd === "/jobs") {
      setJobsSettingsTab("jobs")
      setJobsSettingsModalOpen(true)
      return
    }
    if (cmd === "/settings") {
      setJobsSettingsTab("settings")
      setJobsSettingsModalOpen(true)
      return
    }
    if (cmd === "/sidebar") {
      setSidebarPref((v) => !v)
      return
    }
    if (cmd === "/diff") {
      toggleDiffView()
      return
    }
    if (cmd === "/model" || cmd === "/models") {
      setModelModalOpen(true)
      return
    }
    if (cmd === "/plugins" || cmd === "/plugin" || cmd === "/mcp") {
      setPluginModalOpen(true)
      return
    }
    if (cmd === "/skills") {
      refreshSkills()
      openPalette("[skill]")
      return
    }
    if (cmd === "/creator") {
      setAgentMode("creator")
      return
    }
    if (cmd === "/ptc") {
      setAgentMode("ptc")
      return
    }
    if (cmd === "/minimal") {
      setAgentMode("minimal")
      return
    }
    if (dispatchTaskCommand(raw, props.client, activeCenterClient(), (message, level) => {
      setLastNotice(message)
      showToast(message, level, 5000)
    }, refreshHarnessOverview)) return
    if (cmd === "/harness") {
      setAgentMode("harness")
      return
    }
    if (cmd === "/control" || cmd === "/fleet") {
      setHarnessModalOpen(true)
      return
    }
    if (a2uiCtrl.tryDispatchSlashCommand(raw)) return
    if (tryDispatchDecisionsSlashCommand(raw, { client: activeDecisionsClient(), setLastNotice, showToast, onMutated: refreshHarnessOverview })) return
    if (tryDispatchMultiAgentSlashCommand(raw, { transport: createDaemonMultiAgentTransport(() => ({ baseUrl: props.client?.daemonUrl, token: props.client?.daemonToken })), overview: harnessOverview(), liveAgents: liveAgents(), onAgentsUpdated: setLiveAgents, onTeamBoardUpdated: setTeamBoard, onHarnessMutated: refreshHarnessOverview, showToast, setLastNotice })) return
    const centerCmd = parseCenterSlashCommand(raw)
    if (centerCmd) {
      const live = centerSnapshot()
      const sse = centerSseState()
      void executeCenterSlashCommand(centerCmd, {
        client: activeCenterClient(),
        profile: centerProfile(),
        overview: harnessOverview(),
        liveState: { ...live, sseStatus: sse.status, lastSeq: sse.lastSeq },
        pendingDeviceAuth: pendingDeviceAuth(),
        onOpenDualPane: () => setCenterDualPaneOpen(true),
        onSessionUpdated: (nextProfile) => setCenterProfile(nextProfile),
        onPendingDeviceAuth: (pending) => setPendingDeviceAuth(pending),
        daemonUrl: props.client?.daemonUrl, daemonToken: props.client?.daemonToken, onMeshStatusUpdated: setMeshStatus,
      }).then((res) => {
        if (res.text) {
          setLastNotice(res.text.split("\n")[0] || res.text)
          showToast(res.text, res.level ?? "info", 5000)
        }
      })
      return
    }
    if (cmd === "/trajectory" || cmd === "/trace") {
      setTrajectoryModalOpen(true)
      return
    }
    if (cmd === "/undo") {
      void handleUndoSession()
      return
    }
    if (cmd === "/rewind") {
      openRewindModal("rewind")
      return
    }
    if (cmd === "/fork" || cmd === "/branch") {
      openRewindModal("fork")
      return
    }
    if (cmd.startsWith("/fork ") || cmd.startsWith("/branch ")) {
      const rawArgs = raw.trim().replace(/^\/(?:fork|branch)\s+/i, "").trim()
      const createWorktree = /(?:^|\s)--worktree(?:\s|$)/i.test(rawArgs)
      const title = rawArgs.replace(/(?:^|\s)--worktree(?:\s|$)/gi, " ").trim() || undefined
      void handleForkCheckpoint(null, { createWorktree, title }).catch((err) => {
        showToast(err instanceof Error ? err.message : String(err), "error")
      })
      return
    }
    if (cmd === "/redo") {
      void handleRedoSession()
      return
    }
    if (cmd === "/memory" || cmd === "/memories") {
      void handleMemorySummary()
      return
    }
    if (cmd === "/export" || cmd === "/export --tools" || cmd === "/export tools") {
      void handleExportSession(cmd !== "/export")
      return
    }
    if (cmd === "/copy") {
      void handleCopyLastAssistant()
      return
    }
    if (cmd === "/sessions" || cmd === "/session") {
      setSessionModalOpen(true)
      return
    }
    if (cmd === "/compact") {
      void handleCompactSession()
      return
    }
    if (cmd === "/connect" || cmd === "/provider") {
      setFirstRunSetup(false)
      setProviderModalOpen(true)
      return
    }
    if (cmd === "/approve" && isDemo()) {
      setPendingApprovals([
        {
          approvalId: "demo-apr-1",
          tool: "bash",
          command: "mvn -pl ai4j-cli -DskipTests=false test",
        },
      ])
      return
    }
    if (cmd === "/clear") {
      pendingOptimisticTurn = null
      kbCtrl.clearPendingCitations(); a2uiCtrl.reset()
      setPendingApprovals([])
      setTurns([])
      setFiles([])
      if (props.client) {
        void props.client.clearSession().then((snap) => {
          applySessionSnapshot(snap)
          void kbCtrl.refresh()
        }).catch(() => {})
      }
      return
    }
    if (cmd === "/stop-daemon" && props.client?.shutdownDaemon) {
      void props.client.shutdownDaemon().then(() => {
        setLastNotice("Shared Java daemon stopped")
      })
      return
    }
    if (cmd === "/shortcuts" || cmd === "/keys" || cmd === "/help") {
      setShortcutsModalOpen(true)
      return
    }
    if (cmd === "/quit" || cmd === "/exit") {
      renderer.destroy()
      return
    }
    if (cmd === "/commands" || cmd === "/palette" || cmd === "/") {
      openPalette("")
      return
    }

    if (props.client) {
      if (!configured()) {
        setFirstRunSetup(true)
        setProviderModalOpen(true)
        return
      }
      // Optimistically render the user prompt & streaming assistant placeholder in 0ms
      // so Turn 1 never feels frozen while the Java daemon initializes the session / MCP servers.
      const seq = ++optimisticTurnSeq
      const optUserId = `u-opt-${seq}`
      const optAssistantId = `a-opt-${seq}`
      const ts = nowHHMM()
      pendingOptimisticTurn = { userId: optUserId, assistantId: optAssistantId }
      setBusy(true)
      setTurns((prev) => [
        ...prev,
        {
          id: optUserId,
          role: "user" as const,
          timestamp: ts,
          text: raw,
        },
        {
          id: optAssistantId,
          role: "assistant" as const,
          timestamp: ts,
          text: "",
          thinking: "",
          tools: [],
          streaming: true,
        },
      ])
      void props.client.sendPrompt(raw).catch((err) => {
        if (pendingOptimisticTurn?.assistantId === optAssistantId) {
          pendingOptimisticTurn = null
        }
        setBusy(false)
        const msg = err instanceof Error ? err.message : String(err)
        setLastNotice(`Prompt error: ${msg.slice(0, 44)}`)
        setTurns((prev) =>
          prev.map((t) =>
            t.id === optAssistantId ? { ...t, streaming: false, error: msg } : t,
          ),
        )
      })
    } else {
      runDemoTurn(raw)
    }
  }

  const handleApprovalDecision = (decision: "allow" | "always" | "reject") => {
    const current = activeApproval()
    if (!current) return
    setPendingApprovals((queue) => queue.filter((item) => item.approvalId !== current.approvalId))
    if (props.client) {
      void props.client.approve(current.approvalId, decision).catch((err) => {
        setLastNotice(`Approval error: ${err instanceof Error ? err.message : String(err)}`)
      })
    } else {
      setLastNotice(`Approval decision: ${decision} · ${current.tool}`)
    }
  }

  const handleQuestionAnswer = (answer: string) => {
    const current = activeQuestion()
    if (!current) return
    setPendingQuestions((queue) => queue.filter((q) => q.questionId !== current.questionId))
    if (props.client?.answerQuestion) {
      void props.client.answerQuestion(current.questionId, answer).catch((err) => {
        setLastNotice(`Answer error: ${err instanceof Error ? err.message : String(err)}`)
      })
    } else {
      setLastNotice(`Answered: ${answer}`)
    }
  }

  const paletteOptions = createMemo<SelectOption[]>(() => {
    const items: SelectOption[] = [
      {
        name: `Switch Model (${modelName()})`,
        description: "Search & switch models, thinking effort, and protocol (/model)",
        value: "models",
      },
      {
        name: `Plugin Hub & Marketplace (${plugins().length} installed)`,
        description: "Install from GitHub URL, browse Marketplace, or manage global Cordis plugins (/plugins, Ctrl+E)",
        value: "plugins",
      },
      {
        name: `Knowledge Base (${kbCtrl.mount().mountedDatasetIds.length} mounted)`,
        description: "Browse Personal/Workspace/Remote datasets, toggle mounts, sync, reindex & search (/kb)",
        value: "knowledge",
      },
      {
        name: "Enter Creator Mode (AI Self-Extension)",
        description: "Let AI write, compile & hot-load Java tools, slash commands, and TUI widgets (/creator)",
        value: "creator",
      },
      {
        name: "Undo Last Turn File Edits",
        description: "Revert files modified in the previous agent turn (/undo)",
        value: "undo",
      },
      {
        name: "Copy Last Assistant Response",
        description: "Copy the latest assistant response to system clipboard (/copy)",
        value: "copy",
      },
      {
        name: "Browse & Resume Sessions",
        description: "List, search, resume, or delete saved workspace sessions (/sessions)",
        value: "sessions",
      },
      {
        name: "Rewind / Fork Checkpoints (Esc Esc)",
        description: "Rewind code/conversation to an earlier turn or fork session (/rewind, /fork)",
        value: "rewind",
      },
      {
        name: "Redo Last Rewound Checkpoint",
        description: "Restore files & state from the last rewind (/redo)",
        value: "redo",
      },
      {
        name: "Persistent Memory Summary",
        description: "Inspect categorized user/feedback/project/reference memories (/memory)",
        value: "memory",
      },
      {
        name: "Export Session Markdown",
        description: "Save transcript to Markdown file or clipboard (/export)",
        value: "export",
      },
      {
        name: "Enter Harness 2.0 Mode (Governed Control Plane)",
        description: "Full durable tasks, facts/decisions ledger, human consent gates & multi-node fleet (/harness)",
        value: "harness",
      },
      {
        name: "Open Harness Owner Governance (Ctrl+H / Ctrl+G)",
        description: "Audit tasks, sign off reviews, accept/reject proposed decisions, and inspect Fleet",
        value: "harness-modal",
      },
      {
        name: "Keyboard Shortcuts (Ctrl+/)",
        description: "View grouped keybindings without polluting chat history (/shortcuts)",
        value: "shortcuts",
      },
      {
        name: "Compact Context Window",
        description: "Summarize conversation history to reclaim context tokens (/compact)",
        value: "compact",
      },
      {
        name: `Connect Model Provider (${providerName()})`,
        description: "Configure OpenAI, DeepSeek, Zhipu, Claude, Gemini, Ollama, or Custom endpoint (/connect)",
        value: "connect",
      },
      {
        name: `${toolsExpanded() ? "Collapse" : "Expand"} Tool Outputs & Thinking`,
        description: "Toggle full tool arguments, raw stdout/stderr, and reasoning text (Ctrl+O)",
        value: "expand-tools",
      },
      {
        name: `Switch Theme (${theme().label})`,
        description: "Cycle OpenCode Dark / Claude Warm / Catppuccin Mocha / Tokyo Night",
        value: "theme",
      },
      {
        name: `Cycle Agent Preset (${mode().toUpperCase()})`,
        description: "Cycle STANDARD / HARNESS / PTC / MINIMAL / CREATOR preset (Tab / Shift+Tab)",
        value: "mode",
      },
      {
        name: `Toggle Diff View (${diffView()})`,
        description: "Switch native <diff> renderer between unified and split view",
        value: "diff",
      },
      {
        name: `Toggle Right Sidebar (${sidebarPref() ? "on" : "off"})`,
        description: "Show or hide OpenCode-style Context / Tasks / Changes sidebar",
        value: "sidebar",
      },
      {
        name: "Clear Session Transcript",
        description: "Reset current session conversation and context window",
        value: "clear",
      },
      ...buildKbSecondaryPaletteOptions(),
    ]
    for (const s of skills()) {
      const trimmed = s.name.trim()
      if (!trimmed) continue
      const slashName = trimmed.startsWith("/") ? trimmed : `/${trimmed}`
      items.push({
        name: `[skill] ${slashName}`,
        description: s.description || `Insert ${slashName} verbatim into composer (${s.source})`,
        value: `skill:${slashName}`,
      })
    }
    if (isDemo()) {
      items.push({
        name: "Preview Tool Approval Overlay",
        description: "Open centered floating permission confirmation modal",
        value: "approve",
      })
    }
    if (props.client?.shutdownDaemon) {
      items.push({
        name: "Stop Shared Background Java Daemon",
        description: "Gracefully shut down the shared ai4j-cli serve JVM process",
        value: "stop-daemon",
      })
    }
    items.push({
      name: "Quit AI4J Studio",
      description: "Cleanly exit terminal session (shared JVM stays warm for other windows)",
      value: "quit",
    })
    return items
  })

  const handlePaletteAction = (action: string) => {
    setPaletteOpen(false)
    setPaletteInitialQuery("")
    if (action.startsWith("skill:")) {
      const slashName = action.slice("skill:".length)
      insertIntoComposer?.(`${slashName} `)
      showToast(`Inserted ${slashName}`, "info")
      return
    }
    if (action === "models") {
      setModelModalOpen(true)
    } else if (action === "knowledge") {
      kbCtrl.openModal()
    } else if (action.startsWith("kb:")) {
      kbCtrl.handleKbCommand(action.slice(3))
    } else if (action === "plugins") {
      setPluginModalOpen(true)
    } else if (action === "harness") {
      setAgentMode("harness")
    } else if (action === "harness-modal") {
      setHarnessModalOpen(true)
    } else if (action === "shortcuts") {
      setShortcutsModalOpen(true)
    } else if (action === "creator") {
      setAgentMode("creator")
    } else if (action === "rewind") {
      openRewindModal("rewind")
    } else if (action === "redo") {
      void handleRedoSession()
    } else if (action === "memory") {
      void handleMemorySummary()
    } else if (action === "export") {
      void handleExportSession(false)
    } else if (action === "undo") {
      void handleUndoSession()
    } else if (action === "copy") {
      void handleCopyLastAssistant()
    } else if (action === "sessions") {
      setSessionModalOpen(true)
    } else if (action === "compact") {
      void handleCompactSession()
    } else if (action === "expand-tools") {
      toggleToolsExpanded()
    } else if (action === "connect") {
      setFirstRunSetup(false)
      setProviderModalOpen(true)
    } else if (action === "theme") cycleTheme()
    else if (action === "mode") toggleMode()
    else if (action === "diff") toggleDiffView()
    else if (action === "sidebar") setSidebarPref((v) => !v)
    else if (action === "approve") {
      setPendingApprovals([
        {
          approvalId: "demo-apr-1",
          tool: "bash",
          command: "mvn -pl ai4j-cli -DskipTests=false test",
        },
      ])
    } else if (action === "clear") {
      pendingOptimisticTurn = null
      kbCtrl.clearPendingCitations(); a2uiCtrl.reset()
      setPendingApprovals([])
      setTurns([])
      setFiles([])
      if (props.client) {
        void props.client.clearSession().then((snap) => {
          applySessionSnapshot(snap)
          void kbCtrl.refresh()
        }).catch(() => {})
      }
    } else if (action === "stop-daemon" && props.client?.shutdownDaemon) {
      void props.client.shutdownDaemon().then(() => setLastNotice("Shared Java daemon stopped"))
    } else if (action === "quit") {
      renderer.destroy()
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (key.ctrl && key.name === "c") {
      renderer.destroy()
      return
    }
    if (
      providerModalOpen() ||
      modelModalOpen() ||
      sessionModalOpen() ||
      pluginModalOpen() ||
      trajectoryModalOpen() ||
      harnessModalOpen() ||
      kbCtrl.anyModalOpen() ||
      centerDualPaneOpen() ||
      jobsSettingsModalOpen() ||
      rewindModalOpen() ||
      activeApproval() !== null ||
      activeQuestion() !== null ||
      a2uiCtrl.activeBlockingSurface() !== null || (a2uiCtrl.focusedSurface() !== null && !key.ctrl)
    ) {
      lastEmptyEscAt = 0
      return
    }
    if (key.ctrl && (key.name === "/" || key.name === "_" || key.name === "slash")) {
      lastEmptyEscAt = 0
      setShortcutsModalOpen((v) => !v)
      return
    }
    if (shortcutsModalOpen()) {
      lastEmptyEscAt = 0
      return
    }
    if (paletteOpen()) {
      lastEmptyEscAt = 0
      if (key.name === "escape") {
        setPaletteOpen(false)
      }
      return
    }
    if (key.name !== "escape") {
      lastEmptyEscAt = 0
    }
    if (key.name === "escape" && composerPopupOpen()) {
      lastEmptyEscAt = 0
      return
    }
    if (key.name === "escape" && busy() && props.client) {
      lastEmptyEscAt = 0
      void props.client.abort().catch(() => {})
      showToast("Aborting active turn...", "warning")
      return
    }
    if (key.name === "escape" && !busy() && composerEmpty()) {
      const now = Date.now()
      if (lastEmptyEscAt > 0 && now - lastEmptyEscAt <= 600) {
        lastEmptyEscAt = 0
        key.preventDefault()
        queueMicrotask(() => openRewindModal("rewind"))
        return
      }
      lastEmptyEscAt = now
      setLastNotice("Press Esc again to rewind / fork")
      return
    }
    if (key.ctrl && key.name === "l") {
      setModelModalOpen(true)
      return
    }
    if (key.ctrl && key.name === "e") {
      setPluginModalOpen(true)
      return
    }
    if (key.ctrl && key.name === "y") {
      setTrajectoryModalOpen(true)
      return
    }
    if (key.ctrl && (key.name === "h" || key.name === "g")) {
      setHarnessModalOpen(true)
      return
    }
    if (key.ctrl && key.name === "s") {
      setSessionModalOpen(true)
      return
    }
    if (key.ctrl && key.name === "o") {
      toggleToolsExpanded()
      return
    }
    if (key.ctrl && key.name === "k") {
      setFirstRunSetup(false)
      setProviderModalOpen(true)
      return
    }
    if (key.ctrl && key.name === "p") {
      openPalette("")
      return
    }
    if ((key.meta || key.option) && key.name === "t") {
      setTodoDockOpen((v) => !v)
      return
    }
    if (key.ctrl && key.name === "t") {
      cycleTheme()
      return
    }
    if (key.ctrl && key.name === "b") {
      setSidebarPref((v) => !v)
      return
    }
    if (key.ctrl && key.name === "d") {
      toggleDiffView()
      return
    }
    if ((key.name === "tab" || key.name === "backtab") && !composerPopupOpen()) {
      toggleMode(key.shift || key.name === "backtab" ? -1 : 1)
    }
  })

  return (
    <box
      flexDirection="row"
      width="100%"
      height="100%"
      backgroundColor={theme().background}
    >
      {/* Main workspace column */}
      <box flexDirection="column" flexGrow={1} flexShrink={1} height="100%">
        <TopBar
          theme={theme()}
          mode={mode()}
          planMode={planMode()}
          kbBadge={kbCtrl.topBarBadge()}
          runningJobsCount={runningJobsCount()}
          reconnectingLabel={reconnectingLabel()}
          sessionTitle={workspaceName()}
          contextPercent={contextPercent()}
          contextTokensLabel={`${(contextTokens() / 1000).toFixed(1)}K / ${formatContextTokensCompact(contextLimit())}`}
          sidebarOpen={showSidebar()}
        />

        <MessageStream
          theme={theme()}
          syntaxStyle={syntaxStyle()}
          turns={turns()}
          diffView={diffView()}
          toolsExpanded={toolsExpanded()}
          workspaceName={workspaceName()}
          providerSummary={`${providerName()} · ${modelName()}`}
          configured={configured()}
          recentSessions={recentSessions()}
          sidebarOpen={showSidebar()}
          a2uiSurfacesById={a2uiCtrl.surfacesById()}
          a2uiUnplacedForTurn={a2uiCtrl.unplacedSurfacesForTurn} a2uiFocusState={a2uiCtrl.focusState()}
        />

        <TodoDockBar theme={theme()} todos={todos()} teamBoard={teamBoard()} sidebarOpen={showSidebar()} expanded={todoDockOpen()} />

        {/* Inline bottom-docked permission prompt, agent question dock, blocking A2UI form, or Composer */}
        <Show
          when={activeApproval()}
          fallback={
            <Show
              when={activeQuestion()}
              fallback={
                <Show when={Boolean(a2uiCtrl.activeBlockingSurface())} fallback={
                  <Show when={a2uiCtrl.focusedSurface()} fallback={
                    <Composer
                      theme={theme()} mode={mode()} planMode={planMode()} model={modelName()} provider={providerName()}
                      reasoningEffort={reasoningEffort()} focused={!anyModalOpen()} busy={busy()} commands={mergedSlashCommands()}
                      knowledgeDatasets={kbCtrl.datasets()} mountedKnowledgeIds={kbCtrl.mount().mountedDatasetIds} knowledgeProgress={kbCtrl.progress()}
                      onSelectKnowledgeDataset={(ds) => { void kbCtrl.mountDataset(ds).catch((err) => { showToast(`Failed to mount KB "${ds.name}": ${err instanceof Error ? err.message : String(err)}`, "error", 4200) }) }}
                      onSearchFiles={props.client ? (q) => props.client!.searchFiles(q, 16) : undefined}
                      onPopupOpenChange={setComposerPopupOpen} onDraftChange={setComposerDraft}
                      onPasteFolded={(label) => showToast(label, "info")}
                      onRegisterInsert={(fn) => { insertIntoComposer = fn }} onRegisterSetText={(fn) => { setComposerText = fn }}
                      onSubmit={handleSubmit}
                    />
                  }>
                    {(surf) => <TuiA2uiFocusDock theme={theme()} surface={surf()} focusState={a2uiCtrl.focusState()!} onChangeFocus={a2uiCtrl.setFocusState} onExitFocus={a2uiCtrl.exitFocus} onUpdatePath={a2uiCtrl.updatePath} onDispatchCall={a2uiCtrl.dispatchCall} onNotify={showToast} />}
                  </Show>
                }>
                  <InlineA2uiDock
                    theme={theme()}
                    surface={a2uiCtrl.activeBlockingSurface()!}
                    busyAction={a2uiCtrl.busyAction()}
                    onUpdatePath={a2uiCtrl.updatePath}
                    onDispatchCall={a2uiCtrl.dispatchCall}
                  />
                </Show>
              }
            >
              {(q) => (
                <InlineQuestionDock
                  theme={theme()}
                  questionId={q().questionId}
                  question={q().question}
                  options={q().options}
                  allowFreeform={q().allowFreeform}
                  onAnswer={handleQuestionAnswer}
                />
              )}
            </Show>
          }
        >
          {(approval) => (
            <InlineApprovalDock
              theme={theme()}
              approvalId={approval().approvalId}
              toolName={approval().tool}
              command={approval().command}
              queueTotal={pendingApprovals().length}
              onDecision={handleApprovalDecision}
            />
          )}
        </Show>
      </box>

      {/* OpenCode-style responsive right sidebar */}
      <Show when={showSidebar()}>
        <Sidebar
          theme={theme()}
          model={modelName()}
          provider={providerName()}
          transportLabel={transportLabel()}
          mcpActiveCount={mcpActiveCount()}
          contextTokens={contextTokens()}
          contextLimit={contextLimit()}
          contextBreakdown={contextBreakdown()}
          autoCompactEnabled={autoCompactEnabled()}
          autoCompactThresholdPercent={autoCompactThresholdPercent()}
          todos={todos()}
          teamBoard={teamBoard()}
          files={files()}
          diffView={diffView()}
          activeGoalTitle={activeGoalTitle()}
          runningJobsCount={runningJobsCount()}
          totalJobsCount={totalJobsCount()}
          webSearchSummary={webSearchSummary()}
          kbMountedCount={kbCtrl.mount().mountedDatasetIds.length} kbTotalCount={kbCtrl.datasets().length} kbRetrievalMode={kbCtrl.mount().retrievalMode}
          customSlot={
            <DynamicExtensionSlot
              theme={theme()}
              slots={pluginSlots()}
              fallbackNotice={lastNotice()}
              model={modelName()}
              provider={providerName()}
              pluginCount={plugins().filter((p) => p.status === "active").length}
              contextPercent={contextPercent()}
            />
          }
        />
      </Show>

      {/* True centered floating modals */}
      <CommandPaletteModal
        open={paletteOpen()}
        initialQuery={paletteInitialQuery()}
        theme={theme()}
        options={paletteOptions()}
        onSelect={handlePaletteAction}
        onClose={() => {
          setPaletteOpen(false)
          setPaletteInitialQuery("")
        }}
      />

      <ShortcutsModal
        open={shortcutsModalOpen()}
        theme={theme()}
        onClose={() => setShortcutsModalOpen(false)}
      />

      <JobsAndSettingsModal
        open={jobsSettingsModalOpen()}
        initialTab={jobsSettingsTab()}
        theme={theme()}
        planMode={planMode()}
        closeoutProfile={closeoutProfile()}
        webSearchMode={webSearchMode()}
        webSearchProvider={webSearchProvider()}
        webFetchProvider={webFetchProvider()}
        jobs={jobsList()}
        onRefreshJobs={() => {
          if (props.client?.listJobs) {
            void props.client.listJobs().then((snap) => {
              setJobsList(snap.jobs)
              setRunningJobsCount(snap.runningCount)
              setTotalJobsCount(snap.totalCount)
            })
          }
        }}
        onKillJob={(jobId) => {
          if (props.client?.killJob) {
            void props.client.killJob(jobId).then(() => {
              showToast(`Killed job ${jobId}`, "warning")
              void props.client?.listJobs?.().then((s) => {
                setJobsList(s.jobs)
                setRunningJobsCount(s.runningCount)
                setTotalJobsCount(s.totalCount)
              })
            })
          }
        }}
        onTogglePlanMode={() => togglePlanMode()}
        onCycleWebSearchMode={() => {
          const order = ["auto", "native", "client", "off"]
          const next = order[(order.indexOf(webSearchMode()) + 1) % order.length]
          setWebSearchMode(next)
          setWebSearchSummary(`${next} (${webSearchProvider()})`)
          void props.client?.updateSettings?.("web", { searchMode: next })
          showToast(`Web search mode: ${next}`, "info")
        }}
        onCycleWebSearchProvider={() => {
          const order = ["auto", "tavily", "searxng", "brave", "duckduckgo"]
          const next = order[(order.indexOf(webSearchProvider()) + 1) % order.length]
          setWebSearchProvider(next)
          setWebSearchSummary(`${webSearchMode()} (${next})`)
          void props.client?.updateSettings?.("web", { searchProvider: next })
          showToast(`Client search provider: ${next}`, "info")
        }}
        onCycleWebFetchProvider={() => {
          const order = ["builtin", "jina", "tavily"]
          const next = order[(order.indexOf(webFetchProvider()) + 1) % order.length]
          setWebFetchProvider(next)
          void props.client?.updateSettings?.("web", { fetchProvider: next })
          showToast(`Web fetch backend: ${next}`, "info")
        }}
        onToggleCloseoutProfile={() => {
          const next = closeoutProfile() === "standard" ? "strict" : "standard"
          setCloseoutProfile(next)
          void props.client?.setCloseoutProfile?.(next)
          showToast(`Harness closeout profile: ${next}`, "success")
        }}
        onClose={() => setJobsSettingsModalOpen(false)}
      />

      <ModelPickerModal
        open={modelModalOpen()}
        theme={theme()}
        currentModel={modelName()}
        currentProtocol={protocolName()}
        currentReasoningEffort={reasoningEffort()}
        stickyReasoningEffort={stickyReasoningEffort()}
        activeModelMeta={activeModelMeta()}
        currentConfig={currentConfig()}
        onFetchModels={props.client ? (input) => props.client!.fetchModels(input) : undefined}
        onSelectModel={handleSaveProvider}
        onOpenConnectProvider={() => {
          setFirstRunSetup(false)
          setProviderModalOpen(true)
        }}
        onClose={() => setModelModalOpen(false)}
      />

      <SessionPickerModal
        open={sessionModalOpen()}
        theme={theme()}
        onLoadSessions={props.client ? () => props.client!.listSessions() : undefined}
        onResumeSession={handleResumeSession}
        onDeleteSession={
          props.client
            ? async (id) => {
                await props.client!.deleteSession(id)
                showToast(`Deleted session ${id.slice(0, 10)}`, "info")
              }
            : undefined
        }
        onNewSession={async () => {
          pendingOptimisticTurn = null
          kbCtrl.clearPendingCitations()
          setPendingApprovals([])
          setTurns([])
          setFiles([])
          if (props.client) {
            const snap = await props.client.clearSession()
            applySessionSnapshot(snap)
            void kbCtrl.refresh()
          }
          showToast("Started fresh session", "success")
        }}
        onClose={() => setSessionModalOpen(false)}
      />

      <RewindForkModal
        open={rewindModalOpen()}
        intent={rewindModalIntent()}
        theme={theme()}
        turns={turns()}
        onLoadCheckpoints={
          props.client?.listCheckpoints ? () => props.client!.listCheckpoints!() : undefined
        }
        onRewind={handleRewindCheckpoint}
        onFork={(cp, opts) => handleForkCheckpoint(cp, opts)}
        onClose={() => setRewindModalOpen(false)}
      />

      <PluginHubModal
        open={pluginModalOpen()}
        theme={theme()}
        plugins={plugins()}
        marketplace={marketplace()}
        mcpGateway={mcpGateway()}
        pluginsDir={pluginsDir()}
        onRefresh={
          props.client?.listPlugins
            ? async () => {
                const payload = await props.client!.listPlugins!()
                applyPluginsPayload(payload)
                return payload
              }
            : undefined
        }
        onRefreshMcp={
          props.client?.getMcpGateway
            ? async () => {
                const gw = await props.client!.getMcpGateway!()
                applyMcpGateway(gw)
                return gw
              }
            : undefined
        }
        onToggleMcp={
          props.client?.toggleMcpServer
            ? async (server, enabled) => {
                const gw = await props.client!.toggleMcpServer!(server, enabled)
                applyMcpGateway(gw)
                showToast(`MCP ${server}: ${enabled ? "enabled" : "disabled"}`, "info")
                return gw
              }
            : undefined
        }
        onInstall={
          props.client?.installPlugin
            ? async (source) => {
                const payload = await props.client!.installPlugin!(source)
                applyPluginsPayload(payload)
                showToast(`Installed plugin: ${payload.plugin?.name ?? source}`, "success")
                return payload
              }
            : undefined
        }
        onToggle={
          props.client?.togglePlugin
            ? async (id, enabled) => {
                const payload = await props.client!.togglePlugin!(id, enabled)
                applyPluginsPayload(payload)
                showToast(`${enabled ? "Enabled" : "Disabled"} ${id}`, "info")
                return payload
              }
            : undefined
        }
        onReload={
          props.client?.reloadPlugins
            ? async (id) => {
                const payload = await props.client!.reloadPlugins!(id)
                applyPluginsPayload(payload)
                showToast(`Reloaded ${id ?? "all plugins"}`, "info")
                return payload
              }
            : undefined
        }
        onUpdate={
          props.client?.updatePlugin
            ? async (id) => {
                const payload = await props.client!.updatePlugin!(id)
                applyPluginsPayload(payload)
                showToast(`Updated ${id}`, "success")
                return payload
              }
            : undefined
        }
        onRemove={
          props.client?.removePlugin
            ? async (id) => {
                const payload = await props.client!.removePlugin!(id)
                applyPluginsPayload(payload)
                showToast(`Removed ${id}`, "info")
                return payload
              }
            : undefined
        }
        onEnterCreatorMode={() => setAgentMode("creator")}
        onClose={() => setPluginModalOpen(false)}
      />

      <ToastOverlay toast={toast()} theme={theme()} />

      <TrajectoryModal
        open={trajectoryModalOpen()}
        theme={theme()}
        entries={trajectoryEntries()}
        stats={trajectoryStats()}
        onRefresh={
          props.client?.getTrajectory
            ? async () => {
                const payload = await props.client!.getTrajectory!()
                setTrajectoryEntries(payload.entries || [])
                setTrajectoryStats(payload.stats)
                return payload
              }
            : undefined
        }
        onClose={() => setTrajectoryModalOpen(false)}
      />

      <HarnessModal
        open={harnessModalOpen()}
        theme={theme()}
        overview={harnessOverview() ? (liveAgents() ? { ...harnessOverview()!, agents: liveAgents()! } : harnessOverview()) : (liveAgents() ? ({ agents: liveAgents()! } as HarnessOverviewPayload) : null)}
        workspaceLabel={workspaceName()}
        onRefresh={
          props.client?.getHarnessOverview
            ? async () => {
                const ov = await props.client!.getHarnessOverview!()
                setHarnessOverview(ov)
                if (ov?.agents) setLiveAgents(ov.agents)
                return ov
              }
            : undefined
        }
        onApproveAndComplete={
          props.client?.approveAndCompleteHarnessTask
            ? (taskId, subId, digest) =>
                props.client!.approveAndCompleteHarnessTask!(taskId, subId, digest)
            : undefined
        }
        onRequestChanges={
          props.client?.reworkHarnessSubmission
            ? (subId) => props.client!.reworkHarnessSubmission!(subId)
            : undefined
        }
        onDecideDecision={
          props.client?.resolveHarnessDecision
            ? (decisionId, status) => props.client!.resolveHarnessDecision!(decisionId, status)
            : undefined
        }
        onToggleCloseoutProfile={
          props.client?.setCloseoutProfile
            ? (profile) => props.client!.setCloseoutProfile!(profile)
            : undefined
        }
        onProbeNode={
          props.client?.probeRemoteNode
            ? (nodeId) => props.client!.probeRemoteNode!(nodeId)
            : undefined
        }
        onProbeRuntime={props.client?.probeRuntimeInstance ? (rtId) => props.client!.probeRuntimeInstance!(rtId) : undefined}
        onDetectRuntimes={props.client?.detectRuntimeClients ? () => props.client!.detectRuntimeClients!() : undefined}
        onToggleInboundA2a={props.client?.daemonUrl ? async (running) => { const t = createDaemonMultiAgentTransport(() => ({ baseUrl: props.client?.daemonUrl, token: props.client?.daemonToken })); if (!t) return; if (running) await t.stopInboundA2aServer(); else await t.startInboundA2aServer({}) } : undefined}
        decisionsClient={activeDecisionsClient()}
        onOpenCenterDualPane={() => setCenterDualPaneOpen(true)}
        onEnterHarnessMode={() => setAgentMode("harness")}
        onClose={() => setHarnessModalOpen(false)}
      />

      <KnowledgeModal
        open={kbCtrl.modalOpen()}
        theme={theme()}
        datasets={kbCtrl.datasets()}
        mountedDatasetIds={kbCtrl.mount().mountedDatasetIds}
        retrievalMode={kbCtrl.mount().retrievalMode}
        progress={kbCtrl.progress()}
        initialSearch={kbCtrl.modalInitialSearch()}
        onRefresh={() => kbCtrl.refresh()}
        onLoadDocuments={(id) => kbCtrl.loadDocuments(id)}
        onToggleMount={(id) => kbCtrl.toggleDatasetMount(id)}
        onToggleRetrievalMode={() => kbCtrl.toggleRetrievalMode()}
        onSyncDataset={(id) => kbCtrl.syncDataset(id)}
        onReindexDataset={(id) => kbCtrl.reindexDataset(id)}
        onSearch={(q, ids) => kbCtrl.searchKnowledge(q, ids)}
        onInsertCitation={(text) => {
          insertIntoComposer?.(`${text} `)
          showToast("Inserted citation into composer", "info")
        }}
        onClose={() => kbCtrl.closeModal()}
      />
      <KnowledgeV2Modals theme={theme()} v2={kbCtrl.v2} />
      <KnowledgeV3Modals theme={theme()} v3={kbCtrl.v3} />

      <HarnessCenterDualPane
        open={centerDualPaneOpen()}
        theme={theme()}
        profile={centerProfile()}
        client={activeCenterClient()}
        onSseStateChange={(status, lastSeq) => setCenterSseState({ status, lastSeq })}
        onSessionUpdated={(nextProfile) => setCenterProfile(nextProfile)}
        onSnapshotUpdated={(snap) => setCenterSnapshot(snap)}
        meshStatus={meshStatus()}
        onClose={() => setCenterDualPaneOpen(false)}
      />

      <ProviderSetupModal
        open={providerModalOpen()}
        firstRun={firstRunSetup()}
        theme={theme()}
        presets={presets()}
        currentConfig={currentConfig()}
        onFetchModels={props.client ? (input) => props.client!.fetchModels(input) : undefined}
        onSave={handleSaveProvider}
        onClose={() => setProviderModalOpen(false)}
      />
    </box>
  )
}
