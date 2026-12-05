import type { SessionListItem } from "@/types"

export type SessionAttentionLevel =
  | "awaiting_approval"
  | "awaiting_question"
  | "running"
  | "completed_unread"
  | "idle"

export type RawSessionRuntimeState =
  | "awaiting_approval"
  | "awaiting_question"
  | "running"
  | "idle"

export interface SessionAttentionTrackerState {
  prevStatusById: Record<string, RawSessionRuntimeState>
  unreadCompletedIds: Record<string, number>
  clearedUpdatedAtById: Record<string, number>
}

export interface SessionAttentionInput {
  sessions: SessionListItem[]
  activeSessionId: string | null
  activeSessionBusy: boolean
  activePendingApprovalCount: number
  activePendingQuestionCount: number
}

export interface WorkspaceAttentionSummary {
  awaitingCount: number
  runningCount: number
  unreadCompletedCount: number
  highestLevel: SessionAttentionLevel
}

const ATTENTION_PRIORITY: Record<SessionAttentionLevel, number> = {
  awaiting_approval: 4,
  awaiting_question: 4,
  running: 3,
  completed_unread: 2,
  idle: 1,
}

export function createInitialSessionAttentionState(): SessionAttentionTrackerState {
  return {
    prevStatusById: {},
    unreadCompletedIds: {},
    clearedUpdatedAtById: {},
  }
}

export function resolveRawSessionRuntimeState(
  session: SessionListItem,
  isCurrent: boolean,
  activeSessionBusy: boolean,
  activePendingApprovalCount: number,
  activePendingQuestionCount: number,
): RawSessionRuntimeState {
  if (isCurrent) {
    if (activePendingApprovalCount > 0) return "awaiting_approval"
    if (activePendingQuestionCount > 0) return "awaiting_question"
    if (activeSessionBusy) return "running"
    return "idle"
  }
  const raw = String(session.status || "").toLowerCase()
  if (raw === "awaiting_approval") return "awaiting_approval"
  if (raw === "awaiting_question") return "awaiting_question"
  if (session.running || raw === "running") return "running"
  return "idle"
}

function isActiveRuntimeState(state: RawSessionRuntimeState | undefined): boolean {
  return (
    state === "running" ||
    state === "awaiting_approval" ||
    state === "awaiting_question"
  )
}

/**
 * Pure state-transition reconciler for multi-session attention badges.
 * Priority strictly follows: awaiting_approval / awaiting_question > running > completed_unread > idle.
 * Repeated identical snapshots never re-trigger a cleared `completed_unread` session.
 */
export function reconcileSessionAttention(
  prev: SessionAttentionTrackerState,
  input: SessionAttentionInput,
): SessionAttentionTrackerState {
  const nextPrevStatus: Record<string, RawSessionRuntimeState> = {}
  const nextUnread: Record<string, number> = { ...prev.unreadCompletedIds }
  const nextCleared: Record<string, number> = { ...prev.clearedUpdatedAtById }
  const seenIds = new Set<string>()
  let changed = false

  for (let i = 0; i < input.sessions.length; i++) {
    const s = input.sessions[i]
    const sid = s.sessionId
    seenIds.add(sid)
    const isCurrent = input.activeSessionId === sid
    const rawState = resolveRawSessionRuntimeState(
      s,
      isCurrent,
      input.activeSessionBusy,
      input.activePendingApprovalCount,
      input.activePendingQuestionCount,
    )
    const prevState = prev.prevStatusById[sid]
    nextPrevStatus[sid] = rawState
    if (prevState !== rawState) changed = true

    const updatedAt = typeof s.updatedAt === "number" ? s.updatedAt : 0

    if (isCurrent) {
      // Focusing/activating a session deterministically clears its unread badge
      if (nextUnread[sid] !== undefined) {
        delete nextUnread[sid]
        changed = true
      }
      if (updatedAt > 0 && nextCleared[sid] !== updatedAt) {
        nextCleared[sid] = updatedAt
        changed = true
      }
      continue
    }

    // Background session transitioned from active (running / awaiting) -> idle: mark completed unread!
    if (rawState === "idle" && isActiveRuntimeState(prevState)) {
      const lastCleared = nextCleared[sid] ?? -1
      const marker = updatedAt > 0 ? updatedAt : Date.now()
      if (updatedAt === 0 || updatedAt > lastCleared) {
        nextUnread[sid] = marker
        changed = true
      }
    } else if (rawState !== "idle" && nextUnread[sid] !== undefined) {
      // Higher-priority live state supersedes old unread marker until next completion
      delete nextUnread[sid]
      changed = true
    }
  }

  // Prune removed sessions
  for (const sid of Object.keys(prev.prevStatusById)) {
    if (!seenIds.has(sid)) changed = true
  }
  for (const sid of Object.keys(nextUnread)) {
    if (!seenIds.has(sid)) {
      delete nextUnread[sid]
      changed = true
    }
  }

  if (!changed) return prev
  return {
    prevStatusById: nextPrevStatus,
    unreadCompletedIds: nextUnread,
    clearedUpdatedAtById: nextCleared,
  }
}

export function markSessionAttentionRead(
  prev: SessionAttentionTrackerState,
  sessionId: string,
  updatedAt?: number,
): SessionAttentionTrackerState {
  if (!sessionId) return prev
  const hasUnread = prev.unreadCompletedIds[sessionId] !== undefined
  const stamp = typeof updatedAt === "number" && updatedAt > 0 ? updatedAt : prev.clearedUpdatedAtById[sessionId] ?? 0
  const stampChanged = stamp > 0 && prev.clearedUpdatedAtById[sessionId] !== stamp
  if (!hasUnread && !stampChanged) return prev

  const nextUnread = { ...prev.unreadCompletedIds }
  delete nextUnread[sessionId]
  const nextCleared = { ...prev.clearedUpdatedAtById }
  if (stamp > 0) nextCleared[sessionId] = stamp
  return {
    ...prev,
    unreadCompletedIds: nextUnread,
    clearedUpdatedAtById: nextCleared,
  }
}

export function getSessionAttentionLevel(
  session: SessionListItem,
  tracker: SessionAttentionTrackerState,
  activeSessionId: string | null,
  activeSessionBusy: boolean,
  activePendingApprovalCount: number,
  activePendingQuestionCount: number,
): SessionAttentionLevel {
  const isCurrent = activeSessionId === session.sessionId
  const rawState = resolveRawSessionRuntimeState(
    session,
    isCurrent,
    activeSessionBusy,
    activePendingApprovalCount,
    activePendingQuestionCount,
  )
  // Priority 1: Awaiting approval / question
  if (rawState === "awaiting_approval" || rawState === "awaiting_question") {
    return rawState
  }
  // Priority 2: Running
  if (rawState === "running") {
    return "running"
  }
  // Priority 3: Completed unread (background only)
  if (!isCurrent && tracker.unreadCompletedIds[session.sessionId] !== undefined) {
    return "completed_unread"
  }
  return "idle"
}

export function summarizeWorkspaceAttention(
  levels: SessionAttentionLevel[],
  workspaceBusy = false,
): WorkspaceAttentionSummary {
  let awaitingCount = 0
  let runningCount = 0
  let unreadCompletedCount = 0
  let highestLevel: SessionAttentionLevel = workspaceBusy ? "running" : "idle"

  for (let i = 0; i < levels.length; i++) {
    const lv = levels[i]
    if (lv === "awaiting_approval" || lv === "awaiting_question") awaitingCount += 1
    else if (lv === "running") runningCount += 1
    else if (lv === "completed_unread") unreadCompletedCount += 1
    if (ATTENTION_PRIORITY[lv] > ATTENTION_PRIORITY[highestLevel]) {
      highestLevel = lv
    }
  }

  return {
    awaitingCount,
    runningCount,
    unreadCompletedCount,
    highestLevel,
  }
}
