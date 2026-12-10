import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
import { EMPTY_STATS } from "@/lib/demoData"
import { filterDeliverablesForSession } from "@/lib/deliverableScope"
import { createPromptHistoryState, type PromptHistoryState } from "@/lib/promptHistory"
import { resolveSnapshotSessionId } from "@/lib/sessionSync"
import {
  applyDrainedOverlaysToTurns,
  createStreamingDeltaStore,
  type StreamingDeltaStore,
} from "@/lib/streamingDeltaBuffer"
import { getActiveModelMeta } from "@/lib/studioGuards"
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import type { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal,
  AgentMode,
  AgentsSnapshot,
  ApprovalMode,
  ChatTurn,
  DeliverableItem,
  HarnessOverview,
  InterruptedTurnInfo,
  JobsSnapshot,
  MarketplaceItem,
  McpGatewaySnapshot,
  ModelDescriptor,
  ModifiedFileItem,
  PendingApproval,
  PendingQuestion,
  PluginCatalogItem,
  PluginItem,
  PluginRegistrySource,
  PluginsPayload,
  ProviderConfigSnapshot,
  QueuedPromptItem,
  SessionListItem,
  SessionSnapshot,
  SessionStats,
  SettingsSnapshot,
  SkillItem,
  TeamBoardSnapshot,
  TodoItem,
  TrajectoryEntry,
  WebConfigSnapshot,
  WorkspaceFolderItem,
} from "@/types"

export interface TurnRetryState {
  turnId: string
  attempt: number
  maxRetries: number
  delayMs: number
  reason: string
  resetPartial: boolean
}

export interface TurnStartStats {
  totalTokens: number
  inputTokens: number
  uncachedInputTokens: number
  cacheReadTokens: number
  outputTokens: number
  startedAtMs: number
}

export function useAppSessionState(client: DesktopDaemonClient, slotRegistry: UiSlotRegistry) {
  const streamingStoreRef = useRef<StreamingDeltaStore | null>(null)
  if (!streamingStoreRef.current) streamingStoreRef.current = createStreamingDeltaStore()
  const streamingStore = streamingStoreRef.current

  const promptHistoryStateRef = useRef<PromptHistoryState>(createPromptHistoryState())
  const todoTrayUserToggledRef = useRef(false)
  const connectEpochRef = useRef(0)
  const sessionDataEpochRef = useRef(0)
  const liveStatusSeqRef = useRef(0)
  const pendingOptRef = useRef<{ userId: string; assistantId: string } | null>(null)
  const explicitNewSessionRef = useRef(false)
  const turnStartStatsRef = useRef<TurnStartStats | null>(null)

  const [activeWorkspacePath, setActiveWorkspacePath] = useState<string | null>(() => client.getWorkspace())
  const [rawWorkspaceName, setWorkspaceName] = useState("")
  const [activeWorkspaceAdditionalFolders, setActiveWorkspaceAdditionalFolders] = useState<WorkspaceFolderItem[]>([])
  const [workspaces, setWorkspaces] = useState<SessionSnapshot[]>([])
  const [sessions, setSessions] = useState<SessionListItem[]>([])
  const [sessionsLoading, setSessionsLoading] = useState(false)
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null)
  const activeSessionIdRef = useRef<string | null>(null)
  activeSessionIdRef.current = activeSessionId

  const [mode, setMode] = useState<AgentMode>("standard")
  const [approvalMode, setApprovalMode] = useState<ApprovalMode>("safe")
  const [planMode, setPlanMode] = useState(false)
  const [busy, setBusy] = useState(false)
  const [busyStartedAt, setBusyStartedAt] = useState<number | null>(null)
  const [busyElapsedSec, setBusyElapsedSec] = useState(0)
  const [compacting, setCompacting] = useState(false)
  const [compactElapsedSec, setCompactElapsedSec] = useState(0)
  const [taskTrayOpen, setTaskTrayOpen] = useState(false)
  const [turnRetry, setTurnRetry] = useState<TurnRetryState | null>(null)
  const turnRetryRef = useRef(turnRetry)
  turnRetryRef.current = turnRetry

  const [model, setModel] = useState(() => {
    try { return localStorage.getItem("ai4j-studio-last-model") || "claude-sonnet-5-5" } catch { return "claude-sonnet-5-5" }
  })
  const [protocol, setProtocol] = useState("chat")
  const [reasoningEffort, setReasoningEffort] = useState<string | null>(() => {
    try {
      const saved = (localStorage.getItem("ai4j-studio-last-effort") || "").trim().toLowerCase()
      if (saved && saved !== "default" && saved !== "auto") return saved
    } catch { /* ignore */ }
    return "medium"
  })
  const [modelCatalog, setModelCatalog] = useState<ModelDescriptor[]>([])
  const [activeModelMeta, setActiveModelMeta] = useState<ModelDescriptor | null>(null)
  const [autoCompactEnabled, setAutoCompactEnabled] = useState<boolean | undefined>(undefined)
  const [autoCompactThresholdPercent, setAutoCompactThresholdPercent] = useState<number | undefined>(undefined)
  const [teamCollaborationEnabled, setTeamCollaborationEnabled] = useState(false)
  const [teamBoard, setTeamBoard] = useState<TeamBoardSnapshot | null>(null)
  const [interruptedTurn, setInterruptedTurn] = useState<InterruptedTurnInfo | null>(null)
  const [canRedo, setCanRedo] = useState(false)
  const [config, setConfig] = useState<ProviderConfigSnapshot | null>(null)
  const [settings, setSettings] = useState<SettingsSnapshot | null>(null)
  const [webConfig, setWebConfig] = useState<WebConfigSnapshot | null>(null)
  const [jobs, setJobs] = useState<JobsSnapshot>({ jobs: [], runningCount: 0, totalCount: 0 })
  const [deliverables, setDeliverables] = useState<DeliverableItem[]>([])
  const [selectedDeliverable, setSelectedDeliverable] = useState<DeliverableItem | null>(null)
  const [queuedPrompts, setQueuedPrompts] = useState<QueuedPromptItem[]>([])
  const [registrySources, setRegistrySources] = useState<PluginRegistrySource[]>([])
  const [registryCatalog, setRegistryCatalog] = useState<PluginCatalogItem[]>([])
  const [turns, setTurns] = useState<ChatTurn[]>([])
  const [trajectory, setTrajectory] = useState<TrajectoryEntry[]>([])
  const [stats, setStats] = useState<SessionStats>(EMPTY_STATS)
  const [todos, setTodos] = useState<TodoItem[]>([])
  const [files, setFiles] = useState<ModifiedFileItem[]>([])
  const [approvals, setApprovals] = useState<PendingApproval[]>([])
  const [questions, setQuestions] = useState<PendingQuestion[]>([])
  const [plugins, setPlugins] = useState<PluginItem[]>([])
  const [marketplace, setMarketplace] = useState<MarketplaceItem[]>([])
  const [pluginCommands, setPluginCommands] = useState<SlashCmdItem[]>([])
  const [skills, setSkills] = useState<SkillItem[]>([])
  const [pluginsDir, setPluginsDir] = useState("")
  const [mcpGateway, setMcpGateway] = useState<McpGatewaySnapshot | null>(null)
  const [harnessOverview, setHarnessOverview] = useState<HarnessOverview | null>(null)
  const [harnessLoading, setHarnessLoading] = useState(false)
  const [activeNodeId, setActiveNodeId] = useState("local")
  const [activeGoal, setActiveGoal] = useState<ActiveGoal | null>(null)
  const [agentsSnapshot, setAgentsSnapshot] = useState<AgentsSnapshot | null>(null)

  useEffect(() => {
    if (!compacting) { setCompactElapsedSec(0); return }
    const started = Date.now()
    const timer = window.setInterval(() => setCompactElapsedSec(Math.floor((Date.now() - started) / 1000)), 1000)
    return () => window.clearInterval(timer)
  }, [compacting])

  useEffect(() => {
    if (!busy) { setBusyStartedAt(null); setBusyElapsedSec(0); return }
    const start = busyStartedAt ?? Date.now()
    if (!busyStartedAt) setBusyStartedAt(start)
    const id = window.setInterval(() => setBusyElapsedSec(Math.max(0, Math.floor((Date.now() - start) / 1000))), 1000)
    return () => window.clearInterval(id)
  }, [busy, busyStartedAt])

  useEffect(() => {
    if (!model || modelCatalog.length === 0) return
    const matched = findModelDescriptor(modelCatalog, model)
    if (matched) {
      setActiveModelMeta((prev) =>
        prev && prev.id === matched.id && prev.contextWindow === matched.contextWindow && prev.reasoningLevels.length === matched.reasoningLevels.length
          ? prev
          : matched,
      )
    }
  }, [model, modelCatalog])

  const clearTurnRetryIfActive = useCallback(() => {
    if (turnRetryRef.current !== null) {
      turnRetryRef.current = null
      setTurnRetry(null)
    }
  }, [])

  const flushAllStreamingToTurns = useCallback(() => {
    const drained = streamingStore.drainAll()
    if (drained.size > 0) setTurns((prev) => applyDrainedOverlaysToTurns(prev, drained))
  }, [streamingStore])

  const applyPlugins = useCallback(
    (payload: PluginsPayload) => {
      if (Array.isArray(payload.plugins)) setPlugins(payload.plugins)
      if (Array.isArray(payload.marketplace)) setMarketplace(payload.marketplace)
      if (Array.isArray(payload.commands)) {
        setPluginCommands(
          payload.commands.map((c) => ({
            cmd: c.command.startsWith("/") ? c.command : `/${c.command}`,
            desc: `${c.description || "插件指令"} (${c.pluginId})`,
            source: "plugin",
          })),
        )
      }
      if (payload.pluginsDir) setPluginsDir(payload.pluginsDir)
      if (Array.isArray(payload.guiBundles)) {
        void slotRegistry.syncPluginBundles(payload.guiBundles, (u) => client.resolvePluginAssetUrl(u))
      }
    },
    [client, slotRegistry],
  )

  const applySnapshot = useCallback((snap: SessionSnapshot, options?: { syncBusy?: boolean }) => {
    if (snap.workspace) setActiveWorkspacePath(snap.workspace)
    if (snap.workspaceName) setWorkspaceName(snap.workspaceName)
    setActiveWorkspaceAdditionalFolders(snap.additionalFolders ?? [])
    const nextSid = resolveSnapshotSessionId(snap, activeSessionIdRef.current)
    if (nextSid !== activeSessionIdRef.current) todoTrayUserToggledRef.current = false
    activeSessionIdRef.current = nextSid
    setActiveSessionId(nextSid)
    if (snap.mode) setMode(snap.mode === "build" ? "standard" : snap.mode)
    if (snap.approvalMode) {
      const raw = String(snap.approvalMode).toLowerCase()
      setApprovalMode(
        raw === "manual" || raw === "read_only" || raw === "readonly"
          ? "manual"
          : raw === "auto" || raw === "full" || raw === "full_access"
            ? "auto"
            : "safe",
      )
    }
    if (snap.planMode !== undefined) setPlanMode(Boolean(snap.planMode))
    if (snap.teamCollaborationEnabled !== undefined) setTeamCollaborationEnabled(Boolean(snap.teamCollaborationEnabled))
    if (snap.teamBoard) {
      setTeamBoard(snap.teamBoard)
      setTeamCollaborationEnabled(Boolean(snap.teamBoard.enabled))
    }
    if (options?.syncBusy !== false) setBusy(Boolean(snap.busy))
    if (snap.model) {
      setModel(snap.model)
      try { localStorage.setItem("ai4j-studio-last-model", snap.model) } catch { /* ignore */ }
    }
    if (snap.protocol) setProtocol(snap.protocol)
    setActiveModelMeta(getActiveModelMeta(snap))
    if (snap.autoCompactEnabled !== undefined) setAutoCompactEnabled(Boolean(snap.autoCompactEnabled))
    if (snap.autoCompactThresholdPercent !== undefined) setAutoCompactThresholdPercent(snap.autoCompactThresholdPercent)
    const rawEffort = (snap.reasoningEffort || "").trim().toLowerCase()
    if (rawEffort && rawEffort !== "default" && rawEffort !== "auto") {
      setReasoningEffort(rawEffort)
      try { localStorage.setItem("ai4j-studio-last-effort", rawEffort) } catch { /* ignore */ }
    } else {
      setReasoningEffort((prev) => {
        const cleanPrev = (prev || "").trim().toLowerCase()
        return cleanPrev && cleanPrev !== "default" && cleanPrev !== "auto" ? cleanPrev : "medium"
      })
    }
    if (Array.isArray(snap.todos)) {
      setTodos(snap.todos)
      if (snap.todos.length === 0) {
        todoTrayUserToggledRef.current = false
        setTaskTrayOpen(false)
      } else if (!todoTrayUserToggledRef.current) {
        setTaskTrayOpen(true)
      }
    }
    if (Array.isArray(snap.modifiedFiles)) setFiles(snap.modifiedFiles)
    if (Array.isArray(snap.pendingApprovals)) setApprovals(snap.pendingApprovals)
    if (Array.isArray(snap.pendingQuestions)) setQuestions(snap.pendingQuestions)
    if (snap.stats) setStats(snap.stats)
    else if (snap.contextLimit > 0 || snap.contextTokens > 0) {
      setStats((prev) => ({ ...prev, contextTokens: snap.contextTokens ?? prev.contextTokens, contextLimit: snap.contextLimit || prev.contextLimit }))
    }
    if (snap.activeGoal !== undefined) setActiveGoal(snap.activeGoal ?? null)
    if (snap.agents) setAgentsSnapshot(snap.agents)
    if (snap.jobs) setJobs(snap.jobs)
    if (Array.isArray(snap.deliverables)) {
      const scoped = filterDeliverablesForSession(snap.deliverables, nextSid)
      setDeliverables(scoped)
      setSelectedDeliverable((cur) => (cur && scoped.some((d) => d.id === cur.id) ? cur : null))
    }
    if (Array.isArray(snap.queuedPrompts)) setQueuedPrompts(snap.queuedPrompts)
    if (snap.webConfig) setWebConfig(snap.webConfig)
    if (snap.interruptedTurn !== undefined) setInterruptedTurn(snap.interruptedTurn ?? null)
    if (snap.canRedo !== undefined) setCanRedo(Boolean(snap.canRedo))
  }, [])

  const upsertTrajectoryEntry = useCallback((entry: TrajectoryEntry) => {
    setTrajectory((prev) => {
      const idx = prev.findIndex((e) => e.id === entry.id)
      if (idx >= 0) {
        const copy = [...prev]
        copy[idx] = entry
        return copy
      }
      return [...prev, entry]
    })
  }, [])

  const refs = useMemo(
    () => ({
      activeSessionIdRef,
      connectEpochRef,
      sessionDataEpochRef,
      liveStatusSeqRef,
      pendingOptRef,
      explicitNewSessionRef,
      todoTrayUserToggledRef,
      promptHistoryStateRef,
      turnStartStatsRef,
    }),
    [],
  )

  const set = useMemo(
    () => ({
      setActiveWorkspacePath, setWorkspaceName, setActiveWorkspaceAdditionalFolders,
      setWorkspaces, setSessions, setSessionsLoading, setActiveSessionId,
      setMode, setApprovalMode, setPlanMode, setBusy, setCompacting, setCompactElapsedSec,
      setTaskTrayOpen, setTurnRetry, setModel, setProtocol, setReasoningEffort,
      setModelCatalog, setActiveModelMeta, setAutoCompactEnabled, setAutoCompactThresholdPercent,
      setTeamCollaborationEnabled, setTeamBoard, setInterruptedTurn, setCanRedo,
      setConfig, setSettings, setWebConfig, setJobs, setDeliverables, setSelectedDeliverable,
      setQueuedPrompts, setRegistrySources, setRegistryCatalog, setTurns, setTrajectory,
      setStats, setTodos, setFiles, setApprovals, setQuestions, setPlugins, setMarketplace,
      setPluginCommands, setSkills, setPluginsDir, setMcpGateway, setHarnessOverview,
      setHarnessLoading, setActiveNodeId, setActiveGoal, setAgentsSnapshot,
    }),
    [],
  )

  return {
    streamingStore, refs, set,
    activeWorkspacePath, rawWorkspaceName, activeWorkspaceAdditionalFolders,
    workspaces, sessions, sessionsLoading, activeSessionId,
    mode, approvalMode, planMode, busy, busyElapsedSec, compacting, compactElapsedSec,
    taskTrayOpen, turnRetry, model, protocol, reasoningEffort, modelCatalog, activeModelMeta,
    autoCompactEnabled, autoCompactThresholdPercent, teamCollaborationEnabled, teamBoard,
    interruptedTurn, canRedo, config, settings, webConfig, jobs, deliverables, selectedDeliverable,
    queuedPrompts, registrySources, registryCatalog, turns, trajectory, stats, todos, files,
    approvals, questions, plugins, marketplace, pluginCommands, skills, pluginsDir, mcpGateway,
    harnessOverview, harnessLoading, activeNodeId, activeGoal, agentsSnapshot,
    clearTurnRetryIfActive, flushAllStreamingToTurns, applyPlugins, applySnapshot, upsertTrajectoryEntry,
  }
}

export type AppSessionState = ReturnType<typeof useAppSessionState>
