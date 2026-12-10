import type { ChatTurn, SessionSnapshot, SessionStats, TrajectoryEntry, TrajectoryPayload } from "@/types"

export interface TurnStartStatsSnapshot {
  totalTokens: number; inputTokens: number; uncachedInputTokens: number
  cacheReadTokens: number; outputTokens: number; startedAtMs: number
}
export interface TelemetryRefreshClient {
  getSession(): Promise<SessionSnapshot>
  getTrajectory(): Promise<TrajectoryPayload>
}
export interface TelemetryStateCallbacks {
  setTrajectory: (entries: TrajectoryEntry[]) => void
  setStats: (updater: SessionStats | ((prev: SessionStats) => SessionStats)) => void
}
export interface PostCompactRefreshOptions extends TelemetryStateCallbacks { isStale?: () => boolean }
export interface PostTurnRefreshOptions extends PostCompactRefreshOptions {
  assistantTurnId?: string
  hasDirectTurnUsage?: boolean
  startSnap?: TurnStartStatsSnapshot | null
  usageModel?: string
  usageProvider?: string
  usageDuration?: number
  setTurns?: (updater: (prev: ChatTurn[]) => ChatTurn[]) => void
}

export function resolveSnapshotSessionId(
  snap: Partial<SessionSnapshot> | null | undefined,
  currentSessionId: string | null,
): string | null {
  if (!snap || typeof snap !== "object") return currentSessionId
  if (snap.sessionId !== undefined) return typeof snap.sessionId === "string" ? snap.sessionId.trim() || null : null
  return "workspace" in snap || "mode" in snap || "busy" in snap || "deliverables" in snap ? null : currentSessionId
}

export function applySessionTelemetry(
  snap: SessionSnapshot | null, traj: TrajectoryPayload | null, callbacks: TelemetryStateCallbacks,
): SessionStats | null {
  if (traj && Array.isArray(traj.entries)) callbacks.setTrajectory(traj.entries)
  const freshStats = traj?.stats ?? snap?.stats ?? null
  if (freshStats) {
    callbacks.setStats(freshStats)
  } else if (snap && (snap.contextLimit > 0 || snap.contextTokens > 0)) {
    callbacks.setStats((prev) => ({
      ...prev, contextTokens: snap.contextTokens ?? prev.contextTokens, contextLimit: snap.contextLimit || prev.contextLimit,
    }))
  }
  return freshStats
}

export function computeFallbackTurnUsage(
  freshStats: SessionStats,
  startSnap: TurnStartStatsSnapshot,
  meta: { model?: string; provider?: string; durationMs?: number },
): ChatTurn["turnUsage"] | undefined {
  const dTotal = Math.max(0, (freshStats.totalTokens || 0) - startSnap.totalTokens)
  const dInput = Math.max(0, (freshStats.inputTokens || 0) - startSnap.inputTokens)
  const dCacheRead = Math.max(0, (freshStats.cacheReadTokens || 0) - startSnap.cacheReadTokens)
  const curUncached = freshStats.uncachedInputTokens ?? Math.max(0, (freshStats.inputTokens || 0) - (freshStats.cacheReadTokens || 0))
  const dUncached = Math.max(0, curUncached - startSnap.uncachedInputTokens)
  const dOutput = Math.max(0, (freshStats.outputTokens || 0) - startSnap.outputTokens)
  if (dTotal <= 0 && dInput <= 0 && dOutput <= 0) return undefined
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

async function fetchAndApplyTelemetry(client: TelemetryRefreshClient, options: PostCompactRefreshOptions): Promise<SessionStats | null> {
  const [snap, traj] = await Promise.all([client.getSession().catch(() => null), client.getTrajectory().catch(() => null)])
  return options.isStale?.() ? null : applySessionTelemetry(snap, traj, options)
}

export async function refreshPostTurnTelemetry(client: TelemetryRefreshClient, options: PostTurnRefreshOptions): Promise<void> {
  const freshStats = await fetchAndApplyTelemetry(client, options)
  if (options.hasDirectTurnUsage || !freshStats || !options.startSnap || !options.assistantTurnId || !options.setTurns) return
  const fallbackUsage = computeFallbackTurnUsage(freshStats, options.startSnap, {
    model: options.usageModel, provider: options.usageProvider, durationMs: options.usageDuration,
  })
  if (!fallbackUsage) return
  const targetId = options.assistantTurnId
  options.setTurns((prev) => prev.map((t) => (t.id === targetId && !t.turnUsage ? { ...t, turnUsage: fallbackUsage } : t)))
}

export async function refreshPostCompactTelemetry(client: TelemetryRefreshClient, options: PostCompactRefreshOptions): Promise<void> {
  await fetchAndApplyTelemetry(client, options)
}
