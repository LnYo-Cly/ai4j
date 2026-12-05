import { useCallback, useEffect, useMemo, useState } from "react"
import {
  createInitialSessionAttentionState,
  getSessionAttentionLevel,
  markSessionAttentionRead,
  reconcileSessionAttention,
  summarizeWorkspaceAttention,
  type SessionAttentionLevel,
  type SessionAttentionTrackerState,
  type WorkspaceAttentionSummary,
} from "@/lib/sessionAttention"
import type { SessionListItem } from "@/types"

export interface UseSessionAttentionArgs {
  sessions: SessionListItem[]
  activeSessionId: string | null
  activeSessionBusy: boolean
  activePendingApprovalCount: number
  activePendingQuestionCount: number
}

export interface UseSessionAttentionResult {
  getLevel: (session: SessionListItem) => SessionAttentionLevel
  markRead: (sessionId: string, updatedAt?: number) => void
  workspaceSummary: WorkspaceAttentionSummary
  unreadCount: number
}

/**
 * Tracks multi-session attention states (`awaiting_approval` > `running` > `completed_unread` > `idle`),
 * deterministically clearing unread badges when the user focuses/selects a session without
 * re-lighting on repeated snapshots.
 */
export function useSessionAttention({
  sessions,
  activeSessionId,
  activeSessionBusy,
  activePendingApprovalCount,
  activePendingQuestionCount,
}: UseSessionAttentionArgs): UseSessionAttentionResult {
  const [tracker, setTracker] = useState<SessionAttentionTrackerState>(() =>
    createInitialSessionAttentionState(),
  )

  useEffect(() => {
    setTracker((prev) =>
      reconcileSessionAttention(prev, {
        sessions,
        activeSessionId,
        activeSessionBusy,
        activePendingApprovalCount,
        activePendingQuestionCount,
      }),
    )
  }, [
    sessions,
    activeSessionId,
    activeSessionBusy,
    activePendingApprovalCount,
    activePendingQuestionCount,
  ])

  const markRead = useCallback((sessionId: string, updatedAt?: number) => {
    setTracker((prev) => markSessionAttentionRead(prev, sessionId, updatedAt))
  }, [])

  // Also ensure active session stays cleared when window regains focus
  useEffect(() => {
    if (!activeSessionId || typeof window === "undefined") return
    const onFocus = () => {
      const active = sessions.find((s) => s.sessionId === activeSessionId)
      setTracker((prev) => markSessionAttentionRead(prev, activeSessionId, active?.updatedAt))
    }
    window.addEventListener("focus", onFocus)
    return () => window.removeEventListener("focus", onFocus)
  }, [activeSessionId, sessions])

  const getLevel = useCallback(
    (session: SessionListItem): SessionAttentionLevel =>
      getSessionAttentionLevel(
        session,
        tracker,
        activeSessionId,
        activeSessionBusy,
        activePendingApprovalCount,
        activePendingQuestionCount,
      ),
    [
      tracker,
      activeSessionId,
      activeSessionBusy,
      activePendingApprovalCount,
      activePendingQuestionCount,
    ],
  )

  const workspaceSummary = useMemo(() => {
    const levels = sessions.map((s) =>
      getSessionAttentionLevel(
        s,
        tracker,
        activeSessionId,
        activeSessionBusy,
        activePendingApprovalCount,
        activePendingQuestionCount,
      ),
    )
    return summarizeWorkspaceAttention(levels, activeSessionBusy)
  }, [
    sessions,
    tracker,
    activeSessionId,
    activeSessionBusy,
    activePendingApprovalCount,
    activePendingQuestionCount,
  ])

  return {
    getLevel,
    markRead,
    workspaceSummary,
    unreadCount: Object.keys(tracker.unreadCompletedIds).length,
  }
}
