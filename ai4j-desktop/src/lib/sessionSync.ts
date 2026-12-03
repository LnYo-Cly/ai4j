import type {
  ChatTurn,
  SessionSnapshot,
  SessionStats,
  TrajectoryEntry,
  TrajectoryPayload,
} from "@/types"

export interface TurnStartStatsSnapshot {
  totalTokens: number
  inputTokens: number
  uncachedInputTokens: number
  cacheReadTokens: number
  outputTokens: number
  startedAtMs: number
}

export interface TelemetryRefreshClient {
  getSession(): Promise<SessionSnapshot>
  getTrajectory(): Promise<TrajectoryPayload>
}

export interface TelemetryStateCallbacks {
  setTrajectory: (entries: TrajectoryEntry[]) => void
  setStats: (updater: SessionStats | ((prev: SessionStats) => SessionStats)) => void
}

export interface PostTurnRefreshOptions extends TelemetryStateCallbacks {
  isStale?: () => boolean
  assistantTurnId?: string
  hasDirectTurnUsage?: boolean
  startSnap?: TurnStartStatsSnapshot | null
  usageModel?: string
  usageProvider?: string
  usageDuration?: number
  setTurns?: (updater: (prev: ChatTurn[]) => ChatTurn[]) => void
}

export interface PostCompactRefreshOptions extends TelemetryStateCallbacks {
  isStale?: () => boolean
}

/**
 * Resolves the authoritative active `sessionId` from a daemon `SessionSnapshot`.
 *
 * Because the Java daemon serializes JSON with `JsonInclude.Include.NON_NULL`,
 * older or cleared snapshots may omit `sessionId` (`undefined`) or emit `""`/`null`
 * when no session is active (e.g. after `/session/clear`, `/session/delete`, or
 * daemon restart). Any full snapshot (`workspace`, `mode`, `busy`, or `deliverables`
 * present) with an omitted/empty `sessionId` therefore resolves to `null` instead of
 * keeping a stale previous session highlighted in the sidebar.
 */
export function resolveSnapshotSessionId(
  snap: Partial<SessionSnapshot> | null | undefined,
  currentSessionId: string | null,
): string | null {
  if (!snap || typeof snap !== "object") {
    return currentSessionId
  }
  if (snap.sessionId !== undefined) {
    const trimmed = typeof snap.sessionId === "string" ? snap.sessionId.trim() : ""
    return trimmed || null
  }
  const isFullSnapshot =
    "workspace" in snap || "mode" in snap || "busy" in snap || "deliverables" in snap
  if (isFullSnapshot) {
    return null
  }
  return currentSessionId
}

/**
 * Applies only trajectory and usage/context telemetry from a background REST
 * refresh. Live execution state (`busy`, approvals, questions, queued prompts)
 * is owned by real-time SSE events so a slow or pre-idle HTTP snapshot can
 * never revert an idle turn back to "running" (or clear a newly started turn).
 */
export function applySessionTelemetry(
  snap: SessionSnapshot | null,
  traj: TrajectoryPayload | null,
  callbacks: TelemetryStateCallbacks,
): SessionStats | null {
  if (traj && Array.isArray(traj.entries)) {
    callbacks.setTrajectory(traj.entries)
  }
  const freshStats = traj?.stats ?? snap?.stats ?? null
  if (freshStats) {
    callbacks.setStats(freshStats)
  } else if (snap && (snap.contextLimit > 0 || snap.contextTokens > 0)) {
    callbacks.setStats((prev) => ({
      ...prev,
      contextTokens: snap.contextTokens ?? prev.contextTokens,
      contextLimit: snap.contextLimit || prev.contextLimit,
    }))
  }
  return freshStats
}

export function computeFallbackTurnUsage(
  freshStats: SessionStats,
  startSnap: TurnStartStatsSnapshot,
  meta: {
    model?: string
    provider?: string
    durationMs?: number
  },
): ChatTurn["turnUsage"] | undefined {
  const dTotal = Math.max(0, (freshStats.totalTokens || 0) - startSnap.totalTokens)
  const dInput = Math.max(0, (freshStats.inputTokens || 0) - startSnap.inputTokens)
  const dCacheRead = Math.max(0, (freshStats.cacheReadTokens || 0) - startSnap.cacheReadTokens)
  const dUncached = Math.max(
    0,
    (freshStats.uncachedInputTokens ??
      Math.max(0, (freshStats.inputTokens || 0) - (freshStats.cacheReadTokens || 0))) -
      startSnap.uncachedInputTokens,
  )
  const dOutput = Math.max(0, (freshStats.outputTokens || 0) - startSnap.outputTokens)
  if (dTotal <= 0 && dInput <= 0 && dOutput <= 0) {
    return undefined
  }
  return {
    totalTokens: dTotal || dInput + dOutput,
    inputTokens: dInput || undefined,
    uncachedInputTokens: dUncached || undefined,
    cacheReadTokens: dCacheRead || undefined,
    outputTokens: dOutput || undefined,
    model: meta.model,
    provider: meta.provider,
    durationMs: meta.durationMs || undefined,
  }
}

export async function refreshPostTurnTelemetry(
  client: TelemetryRefreshClient,
  options: PostTurnRefreshOptions,
): Promise<void> {
  const [snap, traj] = await Promise.all([
    client.getSession().catch(() => null),
    client.getTrajectory().catch(() => null),
  ])
  if (options.isStale?.()) return
  const freshStats = applySessionTelemetry(snap, traj, options)
  if (
    !options.hasDirectTurnUsage &&
    freshStats &&
    options.startSnap &&
    options.assistantTurnId &&
    options.setTurns
  ) {
    const fallbackUsage = computeFallbackTurnUsage(freshStats, options.startSnap, {
      model: options.usageModel,
      provider: options.usageProvider,
      durationMs: options.usageDuration,
    })
    if (fallbackUsage) {
      const targetId = options.assistantTurnId
      options.setTurns((prev) =>
        prev.map((t) => (t.id === targetId && !t.turnUsage ? { ...t, turnUsage: fallbackUsage } : t)),
      )
    }
  }
}

export async function refreshPostCompactTelemetry(
  client: TelemetryRefreshClient,
  options: PostCompactRefreshOptions,
): Promise<void> {
  const [snap, traj] = await Promise.all([
    client.getSession().catch(() => null),
    client.getTrajectory().catch(() => null),
  ])
  if (options.isStale?.()) return
  applySessionTelemetry(snap, traj, options)
}
