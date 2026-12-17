import type { SessionListItem } from "@/types"

export type SessionAttentionLevel = "awaiting_approval" | "awaiting_question" | "running" | "completed_unread" | "idle"
export type RawSessionRuntimeState = "awaiting_approval" | "awaiting_question" | "running" | "idle"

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
  awaiting_approval: 4, awaiting_question: 4, running: 3, completed_unread: 2, idle: 1,
}

export const createInitialSessionAttentionState = (): SessionAttentionTrackerState => ({
  prevStatusById: {}, unreadCompletedIds: {}, clearedUpdatedAtById: {},
})

export function resolveRawSessionRuntimeState(
  session: SessionListItem, isCurrent: boolean, activeSessionBusy: boolean,
  activePendingApprovalCount: number, activePendingQuestionCount: number,
): RawSessionRuntimeState {
  if (isCurrent) {
    if (activePendingApprovalCount > 0) return "awaiting_approval"
    if (activePendingQuestionCount > 0) return "awaiting_question"
    return activeSessionBusy ? "running" : "idle"
  }
  const raw = String(session.status || "").toLowerCase()
  if (raw === "awaiting_approval" || raw === "awaiting_question") return raw
  return session.running || raw === "running" ? "running" : "idle"
}

export function reconcileSessionAttention(
  prev: SessionAttentionTrackerState,
  input: SessionAttentionInput,
): SessionAttentionTrackerState {
  const nextPrevStatus: Record<string, RawSessionRuntimeState> = {}
  const nextUnread: Record<string, number> = { ...prev.unreadCompletedIds }
  const nextCleared: Record<string, number> = { ...prev.clearedUpdatedAtById }
  const seenIds = new Set<string>()
  let changed = false

  for (const s of input.sessions) {
    const sid = s.sessionId
    seenIds.add(sid)
    const isCurrent = input.activeSessionId === sid
    const rawState = resolveRawSessionRuntimeState(
      s, isCurrent, input.activeSessionBusy, input.activePendingApprovalCount, input.activePendingQuestionCount,
    )
    const prevState = prev.prevStatusById[sid]
    nextPrevStatus[sid] = rawState
    if (prevState !== rawState) changed = true

    const updatedAt = typeof s.updatedAt === "number" ? s.updatedAt : 0
    if (isCurrent) {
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
    if (rawState === "idle" && prevState !== undefined && prevState !== "idle") {
      if (updatedAt === 0 || updatedAt > (nextCleared[sid] ?? -1)) {
        nextUnread[sid] = updatedAt > 0 ? updatedAt : Date.now()
        changed = true
      }
    } else if (rawState !== "idle" && nextUnread[sid] !== undefined) {
      delete nextUnread[sid]
      changed = true
    }
  }

  for (const sid of Object.keys(prev.prevStatusById)) {
    if (!seenIds.has(sid)) changed = true
  }
  for (const sid of Object.keys(nextUnread)) {
    if (!seenIds.has(sid)) {
      delete nextUnread[sid]
      changed = true
    }
  }
  return changed ? { prevStatusById: nextPrevStatus, unreadCompletedIds: nextUnread, clearedUpdatedAtById: nextCleared } : prev
}

export function markSessionAttentionRead(
  prev: SessionAttentionTrackerState, sessionId: string, updatedAt?: number,
): SessionAttentionTrackerState {
  if (!sessionId) return prev
  const hasUnread = prev.unreadCompletedIds[sessionId] !== undefined
  const stamp = typeof updatedAt === "number" && updatedAt > 0 ? updatedAt : prev.clearedUpdatedAtById[sessionId] ?? 0
  if (!hasUnread && !(stamp > 0 && prev.clearedUpdatedAtById[sessionId] !== stamp)) return prev

  const nextUnread = { ...prev.unreadCompletedIds }
  delete nextUnread[sessionId]
  const nextCleared = stamp > 0 ? { ...prev.clearedUpdatedAtById, [sessionId]: stamp } : prev.clearedUpdatedAtById
  return { ...prev, unreadCompletedIds: nextUnread, clearedUpdatedAtById: nextCleared }
}

export function getSessionAttentionLevel(
  session: SessionListItem, tracker: SessionAttentionTrackerState, activeSessionId: string | null,
  activeSessionBusy: boolean, activePendingApprovalCount: number, activePendingQuestionCount: number,
): SessionAttentionLevel {
  const isCurrent = activeSessionId === session.sessionId
  const rawState = resolveRawSessionRuntimeState(
    session, isCurrent, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount,
  )
  if (rawState !== "idle") return rawState
  return !isCurrent && tracker.unreadCompletedIds[session.sessionId] !== undefined ? "completed_unread" : "idle"
}

export function summarizeWorkspaceAttention(levels: SessionAttentionLevel[], workspaceBusy = false): WorkspaceAttentionSummary {
  let awaitingCount = 0
  let runningCount = 0
  let unreadCompletedCount = 0
  let highestLevel: SessionAttentionLevel = workspaceBusy ? "running" : "idle"
  for (const lv of levels) {
    if (lv === "awaiting_approval" || lv === "awaiting_question") awaitingCount += 1
    else if (lv === "running") runningCount += 1
    else if (lv === "completed_unread") unreadCompletedCount += 1
    if (ATTENTION_PRIORITY[lv] > ATTENTION_PRIORITY[highestLevel]) highestLevel = lv
  }
  return { awaitingCount, runningCount, unreadCompletedCount, highestLevel }
}

export function reconcileSessionRowRuntime(
  sessions: SessionListItem[],
  sessionId: string | null | undefined,
  busy: boolean,
  pendingApprovalCount = 0,
  pendingQuestionCount = 0,
): SessionListItem[] {
  const cleanSid = (sessionId || "").trim()
  if (!cleanSid || sessions.length === 0) return sessions
  const nextStatus: RawSessionRuntimeState =
    pendingApprovalCount > 0
      ? "awaiting_approval"
      : pendingQuestionCount > 0
        ? "awaiting_question"
        : busy
          ? "running"
          : "idle"
  let changed = false
  const next = sessions.map((row) => {
    if (row.sessionId !== cleanSid) return row
    if (Boolean(row.running) === busy && (row.status || "idle") === nextStatus) return row
    changed = true
    return { ...row, running: busy, status: nextStatus }
  })
  return changed ? next : sessions
}
