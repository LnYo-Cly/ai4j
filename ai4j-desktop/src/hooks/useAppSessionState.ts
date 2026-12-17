import { useCallback, useEffect, useMemo, useReducer, useRef, type Dispatch, type SetStateAction } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
import { readStorage, useLatestRef, writeStorage } from "@/hooks/hookUtils"
import { normalizeTreeWorkspaceKey } from "@/hooks/useWorkspaceTreeSessions"
import { EMPTY_STATS } from "@/lib/demoData"
import { filterDeliverablesForSession } from "@/lib/deliverableScope"
import { createPromptHistoryState } from "@/lib/promptHistory"
import { resolveSnapshotSessionId } from "@/lib/sessionSync"
import { applyDrainedOverlaysToTurns, createStreamingDeltaStore, type StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { getActiveModelMeta } from "@/lib/studioGuards"
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import type { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal, AgentMode, AgentsSnapshot, ApprovalMode, ChatTurn, DeliverableItem, HarnessOverview,
  InterruptedTurnInfo, JobsSnapshot, MarketplaceItem, McpGatewaySnapshot, ModelDescriptor, ModifiedFileItem,
  PendingApproval, PendingQuestion, PluginCatalogItem, PluginItem, PluginRegistrySource, PluginsPayload,
  ProviderConfigSnapshot, QueuedPromptItem, SessionListItem, SessionSnapshot, SessionStats, SettingsSnapshot,
  SkillItem, TeamBoardSnapshot, TodoItem, TrajectoryEntry, WebConfigSnapshot, WorkspaceFolderItem,
} from "@/types"

export const RELOAD_SESSION_STORAGE_KEY = "ai4j:studio:reload-session:v1"

export interface TurnRetryState { turnId: string, attempt: number, maxRetries: number, delayMs: number, reason: string, resetPartial: boolean }
export interface TurnStartStats { totalTokens: number, inputTokens: number, uncachedInputTokens: number, cacheReadTokens: number, outputTokens: number, startedAtMs: number }

const normalizeEffort = (raw?: string | null): string | null => {
  const clean = (raw || "").trim().toLowerCase()
  return clean && clean !== "default" && clean !== "auto" ? clean : null
}
const normalizeApproval = (raw: string): ApprovalMode =>
  raw === "manual" || raw === "read_only" || raw === "readonly" ? "manual"
    : raw === "auto" || raw === "full" || raw === "full_access" ? "auto" : "safe"

const createInitialFields = (workspace: string | null) => ({
  activeWorkspacePath: workspace as string | null, rawWorkspaceName: "",
  activeWorkspaceAdditionalFolders: [] as WorkspaceFolderItem[], workspaces: [] as SessionSnapshot[],
  sessions: [] as SessionListItem[], sessionsLoading: false, activeSessionId: null as string | null,
  mode: "standard" as AgentMode, approvalMode: "safe" as ApprovalMode, planMode: false,
  busy: false, busyElapsedSec: 0, compacting: false, compactElapsedSec: 0, taskTrayOpen: false,
  turnRetry: null as TurnRetryState | null, model: readStorage("ai4j-studio-last-model") || "claude-sonnet-5-5",
  protocol: "chat", reasoningEffort: (normalizeEffort(readStorage("ai4j-studio-last-effort")) ?? "medium") as string | null,
  modelCatalog: [] as ModelDescriptor[], activeModelMeta: null as ModelDescriptor | null,
  activeRuntimeId: "sdk-default" as string, activeRuntimeName: "AI4J Agent" as string,
  activeRuntimeType: "ai4j-sdk" as string, activeRuntimeIcon: "ai4j" as string,
  activeRuntimeModel: null as string | null, activeRuntimeModels: [] as string[],
  autoCompactEnabled: undefined as boolean | undefined, autoCompactThresholdPercent: undefined as number | undefined,
  teamCollaborationEnabled: false, teamBoard: null as TeamBoardSnapshot | null,
  interruptedTurn: null as InterruptedTurnInfo | null, canRedo: false,
  config: null as ProviderConfigSnapshot | null, settings: null as SettingsSnapshot | null,
  webConfig: null as WebConfigSnapshot | null, jobs: { jobs: [], runningCount: 0, totalCount: 0 } as JobsSnapshot,
  deliverables: [] as DeliverableItem[], selectedDeliverable: null as DeliverableItem | null,
  queuedPrompts: [] as QueuedPromptItem[], registrySources: [] as PluginRegistrySource[],
  registryCatalog: [] as PluginCatalogItem[], turns: [] as ChatTurn[], trajectory: [] as TrajectoryEntry[],
  stats: EMPTY_STATS as SessionStats, todos: [] as TodoItem[], files: [] as ModifiedFileItem[],
  approvals: [] as PendingApproval[], questions: [] as PendingQuestion[], plugins: [] as PluginItem[],
  marketplace: [] as MarketplaceItem[], pluginCommands: [] as SlashCmdItem[], skills: [] as SkillItem[],
  pluginsDir: "", mcpGateway: null as McpGatewaySnapshot | null, harnessOverview: null as HarnessOverview | null,
  harnessLoading: false, activeNodeId: "local", activeGoal: null as ActiveGoal | null, agentsSnapshot: null as AgentsSnapshot | null,
})

type SessionFields = ReturnType<typeof createInitialFields>
type SetterKey<K extends string> = K extends "rawWorkspaceName" ? "setWorkspaceName" : `set${Capitalize<K>}`
type SessionSetters = { [K in Exclude<keyof SessionFields, "busyElapsedSec"> as SetterKey<K & string>]: Dispatch<SetStateAction<SessionFields[K]>> }
type SessionAction = { kind: "patch", patch: Partial<SessionFields> } | { kind: "field", key: keyof SessionFields, value: SetStateAction<unknown> }

const TRUTHY_SNAP_KEYS: ReadonlyArray<readonly [keyof SessionSnapshot, keyof SessionFields]> = [
  ["workspace", "activeWorkspacePath"], ["workspaceName", "rawWorkspaceName"],
  ["protocol", "protocol"], ["stats", "stats"], ["agents", "agentsSnapshot"], ["jobs", "jobs"], ["webConfig", "webConfig"],
]
const BOOL_SNAP_KEYS: ReadonlyArray<readonly [keyof SessionSnapshot, keyof SessionFields]> = [
  ["planMode", "planMode"], ["teamCollaborationEnabled", "teamCollaborationEnabled"], ["autoCompactEnabled", "autoCompactEnabled"], ["canRedo", "canRedo"],
]
const ARRAY_SNAP_KEYS: ReadonlyArray<readonly [keyof SessionSnapshot, keyof SessionFields]> = [
  ["modifiedFiles", "files"], ["pendingApprovals", "approvals"], ["pendingQuestions", "questions"], ["queuedPrompts", "queuedPrompts"],
]
const SESSION_FIELD_KEYS = Object.keys(createInitialFields(null)) as Array<keyof SessionFields>

function sessionReducer(state: SessionFields, action: SessionAction): SessionFields {
  if (action.kind === "patch") {
    return (Object.keys(action.patch) as Array<keyof SessionFields>).some((k) => !Object.is(state[k], action.patch[k])) ? { ...state, ...action.patch } : state
  }
  const prev = state[action.key]
  const next = typeof action.value === "function" ? (action.value as (p: unknown) => unknown)(prev) : action.value
  return Object.is(prev, next) ? state : { ...state, [action.key]: next }
}

export function useAppSessionState(client: DesktopDaemonClient, slotRegistry: UiSlotRegistry) {
  const streamingStoreRef = useRef<StreamingDeltaStore | null>(null)
  const streamingStore = (streamingStoreRef.current ??= createStreamingDeltaStore())
  const [state, dispatch] = useReducer(sessionReducer, undefined, () => createInitialFields(client.getWorkspace()))
  const patchState = useCallback((patch: Partial<SessionFields>) => dispatch({ kind: "patch", patch }), [])
  const activeSessionIdRef = useLatestRef(state.activeSessionId)
  const turnRetryRef = useLatestRef(state.turnRetry)
  const refs = useMemo(() => ({
    activeSessionIdRef, connectEpochRef: { current: 0 }, sessionDataEpochRef: { current: 0 }, liveStatusSeqRef: { current: 0 },
    pendingOptRef: { current: null as { userId: string, assistantId: string, clientRequestId?: string } | null }, explicitNewSessionRef: { current: false },
    todoTrayUserToggledRef: { current: false }, promptHistoryStateRef: { current: createPromptHistoryState() },
    turnStartStatsRef: { current: null as TurnStartStats | null },
  }), [activeSessionIdRef])
  const set = useMemo(() => {
    const out: Record<string, unknown> = {}
    for (const key of SESSION_FIELD_KEYS) {
      if (key === "busyElapsedSec") continue
      const name = key === "rawWorkspaceName" ? "setWorkspaceName" : `set${key[0].toUpperCase()}${key.slice(1)}`
      out[name] = (value: SetStateAction<unknown>) => dispatch({ kind: "field", key, value })
    }
    return out as SessionSetters
  }, [])

  const hadActiveSessionRef = useRef(false)
  useEffect(() => {
    if (state.activeSessionId) {
      hadActiveSessionRef.current = true
      writeStorage(RELOAD_SESSION_STORAGE_KEY, JSON.stringify({
        workspace: normalizeTreeWorkspaceKey(state.activeWorkspacePath),
        sessionId: state.activeSessionId,
      }), true)
    } else if (hadActiveSessionRef.current) {
      writeStorage(RELOAD_SESSION_STORAGE_KEY, "", true)
    }
  }, [state.activeWorkspacePath, state.activeSessionId])

  useEffect(() => {
    if (!state.model || !state.modelCatalog.length) return
    const m = findModelDescriptor(state.modelCatalog, state.model)
    if (m) set.setActiveModelMeta((prev) => (prev && prev.id === m.id && prev.contextWindow === m.contextWindow && prev.reasoningLevels.length === m.reasoningLevels.length ? prev : m))
  }, [state.model, state.modelCatalog, set])

  const clearTurnRetryIfActive = useCallback(() => {
    if (turnRetryRef.current === null) return
    turnRetryRef.current = null
    patchState({ turnRetry: null })
  }, [patchState, turnRetryRef])
  const flushAllStreamingToTurns = useCallback(() => {
    const drained = streamingStore.drainAll()
    if (drained.size > 0) set.setTurns((prev) => applyDrainedOverlaysToTurns(prev, drained))
  }, [set, streamingStore])
  const applyPlugins = useCallback((payload: PluginsPayload) => {
    patchState({
      ...(Array.isArray(payload.plugins) ? { plugins: payload.plugins } : {}),
      ...(Array.isArray(payload.marketplace) ? { marketplace: payload.marketplace } : {}),
      ...(Array.isArray(payload.commands) ? {
        pluginCommands: payload.commands.map((c) => ({ cmd: c.command.startsWith("/") ? c.command : `/${c.command}`, desc: `${c.description || "插件指令"} (${c.pluginId})`, source: "plugin" as const })),
      } : {}),
      ...(payload.pluginsDir ? { pluginsDir: payload.pluginsDir } : {}),
    })
    if (Array.isArray(payload.guiBundles)) void slotRegistry.syncPluginBundles(payload.guiBundles, (u) => client.resolvePluginAssetUrl(u))
  }, [client, patchState, slotRegistry])
  const applySnapshot = useCallback((snap: SessionSnapshot, options?: { syncBusy?: boolean }) => {
    const nextSid = resolveSnapshotSessionId(snap, activeSessionIdRef.current)
    if (nextSid !== activeSessionIdRef.current) refs.todoTrayUserToggledRef.current = false
    activeSessionIdRef.current = nextSid
    const rawEffort = normalizeEffort(snap.reasoningEffort)
    const patch: Record<string, unknown> = { activeWorkspaceAdditionalFolders: snap.additionalFolders ?? [], activeSessionId: nextSid, activeModelMeta: getActiveModelMeta(snap) }
    if (typeof snap.model === "string" && snap.model.trim()) {
      patch.model = snap.model
      writeStorage("ai4j-studio-last-model", snap.model)
    } else if (snap.model === null || snap.model === "" || snap.configured === false) {
      patch.model = ""
      writeStorage("ai4j-studio-last-model", "")
    }
    if (rawEffort) writeStorage("ai4j-studio-last-effort", rawEffort)
    else set.setReasoningEffort((prev) => normalizeEffort(prev) ?? "medium")
    for (const [sk, tk] of TRUTHY_SNAP_KEYS) if (snap[sk]) patch[tk] = snap[sk]
    for (const [sk, tk] of BOOL_SNAP_KEYS) if (snap[sk] !== undefined) patch[tk] = Boolean(snap[sk])
    for (const [sk, tk] of ARRAY_SNAP_KEYS) if (Array.isArray(snap[sk])) patch[tk] = snap[sk]
    if (snap.mode) patch.mode = snap.mode === "build" ? "standard" : snap.mode
    if (snap.approvalMode) patch.approvalMode = normalizeApproval(String(snap.approvalMode).toLowerCase())
    if (snap.teamBoard) Object.assign(patch, { teamBoard: snap.teamBoard, teamCollaborationEnabled: Boolean(snap.teamBoard.enabled) })
    if (options?.syncBusy !== false) patch.busy = Boolean(snap.busy)
    if (snap.autoCompactThresholdPercent !== undefined) patch.autoCompactThresholdPercent = snap.autoCompactThresholdPercent
    if (rawEffort) patch.reasoningEffort = rawEffort
    if (snap.activeGoal !== undefined) patch.activeGoal = snap.activeGoal ?? null
    if (snap.activeRuntimeId !== undefined) {
      patch.activeRuntimeId = snap.activeRuntimeId || "sdk-default"
      patch.activeRuntimeName = snap.activeRuntimeName || "AI4J Agent"
      patch.activeRuntimeType = snap.activeRuntimeType || "ai4j-sdk"
      patch.activeRuntimeIcon = snap.activeRuntimeIcon || "ai4j"
      patch.activeRuntimeModel = snap.activeRuntimeModel ?? null
      patch.activeRuntimeModels = Array.isArray(snap.activeRuntimeModels) ? snap.activeRuntimeModels : []
    }
    if (snap.interruptedTurn !== undefined) patch.interruptedTurn = snap.interruptedTurn ?? null
    if (Array.isArray(snap.todos)) {
      patch.todos = snap.todos
      if (!snap.todos.length) {
        refs.todoTrayUserToggledRef.current = false
        patch.taskTrayOpen = false
      } else if (!refs.todoTrayUserToggledRef.current) patch.taskTrayOpen = true
    }
    if (!snap.stats && (snap.contextLimit > 0 || snap.contextTokens > 0)) {
      set.setStats((prev) => ({ ...prev, contextTokens: snap.contextTokens ?? prev.contextTokens, contextLimit: snap.contextLimit || prev.contextLimit }))
    }
    if (Array.isArray(snap.deliverables)) {
      const scoped = filterDeliverablesForSession(snap.deliverables, nextSid)
      patch.deliverables = scoped
      set.setSelectedDeliverable((cur) => (cur && scoped.some((d) => d.id === cur.id) ? cur : null))
    }
    patchState(patch as Partial<SessionFields>)
  }, [activeSessionIdRef, patchState, refs, set])
  const upsertTrajectoryEntry = useCallback((entry: TrajectoryEntry) => {
    set.setTrajectory((prev) => {
      const idx = prev.findIndex((e) => e.id === entry.id)
      return idx >= 0 ? prev.map((e, i) => (i === idx ? entry : e)) : [...prev, entry]
    })
  }, [set])
  return { ...state, streamingStore, refs, set, patchState, clearTurnRetryIfActive, flushAllStreamingToTurns, applyPlugins, applySnapshot, upsertTrajectoryEntry }
}
export type AppSessionState = ReturnType<typeof useAppSessionState>
