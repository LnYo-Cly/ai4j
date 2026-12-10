import { useCallback, useEffect, useMemo, useState } from "react"
import { useWindowListener } from "@/hooks/hookUtils"
import {
  createInitialSessionAttentionState, getSessionAttentionLevel, markSessionAttentionRead,
  reconcileSessionAttention, summarizeWorkspaceAttention,
  type SessionAttentionLevel, type SessionAttentionTrackerState, type WorkspaceAttentionSummary,
} from "@/lib/sessionAttention"
import type { SessionListItem } from "@/types"

export interface UseSessionAttentionArgs {
  sessions: SessionListItem[], activeSessionId: string | null, activeSessionBusy: boolean
  activePendingApprovalCount: number, activePendingQuestionCount: number
}
export interface UseSessionAttentionResult {
  getLevel: (session: SessionListItem) => SessionAttentionLevel
  markRead: (sessionId: string, updatedAt?: number) => void
  workspaceSummary: WorkspaceAttentionSummary, unreadCount: number
}

export function useSessionAttention({
  sessions, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount,
}: UseSessionAttentionArgs): UseSessionAttentionResult {
  const [tracker, setTracker] = useState<SessionAttentionTrackerState>(createInitialSessionAttentionState)

  useEffect(() => {
    setTracker((prev) => reconcileSessionAttention(prev, {
      sessions, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount,
    }))
  }, [sessions, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount])

  const markRead = useCallback((sessionId: string, updatedAt?: number) => setTracker((prev) => markSessionAttentionRead(prev, sessionId, updatedAt)), [])
  useWindowListener("focus", () => {
    if (activeSessionId) markRead(activeSessionId, sessions.find((s) => s.sessionId === activeSessionId)?.updatedAt)
  }, Boolean(activeSessionId))

  const getLevel = useCallback(
    (session: SessionListItem): SessionAttentionLevel =>
      getSessionAttentionLevel(session, tracker, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount),
    [tracker, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount],
  )
  const workspaceSummary = useMemo(() => summarizeWorkspaceAttention(sessions.map(getLevel), activeSessionBusy), [sessions, getLevel, activeSessionBusy])

  return { getLevel, markRead, workspaceSummary, unreadCount: Object.keys(tracker.unreadCompletedIds).length }
}
