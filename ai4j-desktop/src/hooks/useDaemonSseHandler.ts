import { useCallback, type Dispatch, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { applyInlineA2uiToTurns, extractInlineA2uiSurfaceMeta, extractStreamingA2uiMeta, removeInlineA2uiFromTurns } from "@/lib/a2uiTimeline"
import { shouldIgnoreSessionScopedSseEvent } from "@/lib/sessionEventGuard"
import { refreshPostCompactTelemetry, refreshPostTurnTelemetry } from "@/lib/sessionSync"
import {
  appendSteerToLatestAssistantTurn,
  applyToolStartedToTurns,
  applyToolUpdateToTurns,
  applyTrajectoryContextToTurns,
  applyTurnCompletedToTurns,
  applyTurnMediaToTurns,
  applyTurnRetryResetToTurns,
  extractDirectTurnUsage,
} from "@/lib/sseTurnReducers"
import { applyDrainedOverlaysToTurns, applyStreamingSegmentsToTurn } from "@/lib/streamingDeltaBuffer"
import {
  appendCompactTurnIfMissing,
  buildCompactTurn,
  extractCompactInfoFromEntry,
  extractCompactInfoFromRecord,
  extractContextBlockFromEntry,
  hhmm,
  stripMarkdownPreview,
} from "@/lib/trajectoryHydrator"
import type {
  AgentsSnapshot,
  DeliverableItem,
  HarnessOverview,
  JobsSnapshot,
  McpGatewaySnapshot,
  PendingApproval,
  PendingQuestion,
  PluginsPayload,
  RightDockTab,
  SessionListItem,
  SessionSnapshot,
  SessionStats,
  SettingsSnapshot,
  TeamBoardSnapshot,
  TrajectoryEntry,
  TurnMediaItem,
} from "@/types"
import type { KnowledgeCitationsEventPayload } from "@/types/knowledge"

export interface UseDaemonSseHandlerParams {
  client: DesktopDaemonClient
  t: TFunction
  session: AppSessionState
  workspaceName: string
  handleA2uiSseEvent: (event: string, data: Record<string, unknown>) => boolean
  handleKnowledgeTurnStarted: (turnId: string, sessionId: string | null) => void
  handleKnowledgeTurnFinished: (turnId: string | null) => void
  recordKnowledgeCitations: (payload: KnowledgeCitationsEventPayload, explicitTurnId: string | null) => void
  refreshGlobalInbox: () => Promise<void> | void
  sendDesktopNotification: (title: string, body: string) => void
  showToast: (msg: string) => void
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
}

export function useDaemonSseHandler(p: UseDaemonSseHandlerParams) {
  const {
    client, t, session, workspaceName, handleA2uiSseEvent, handleKnowledgeTurnStarted,
    handleKnowledgeTurnFinished, recordKnowledgeCitations, refreshGlobalInbox,
    sendDesktopNotification, showToast, setRightDockTab, setRightDockOpen,
  } = p
  const { streamingStore, refs, set, applyPlugins, applySnapshot, upsertTrajectoryEntry, clearTurnRetryIfActive } = session

  return useCallback(
    (event: string, data: Record<string, unknown>) => {
      if (shouldIgnoreSessionScopedSseEvent(event, data, refs.activeSessionIdRef.current)) return
      if (handleA2uiSseEvent(event, data)) {
        const streamMeta = event === "a2ui.streaming" ? extractStreamingA2uiMeta(data) : null
        const targetMeta = streamMeta ?? (event === "a2ui.surface" ? extractInlineA2uiSurfaceMeta(data) : null)
        if (targetMeta) {
          const drained = targetMeta.assistantTurnId
            ? new Map([[targetMeta.assistantTurnId, streamingStore.drainTurn(targetMeta.assistantTurnId)]])
            : streamingStore.drainAll()
          set.setTurns((prev) =>
            streamMeta?.state === "aborted"
              ? removeInlineA2uiFromTurns(prev, drained, targetMeta.surfaceId, targetMeta.rawTurnId)
              : applyInlineA2uiToTurns(prev, drained, targetMeta.surfaceId, targetMeta.rawTurnId),
          )
        }
        return
      }
      switch (event) {
        case "session.status":
        case "session.updated":
          refs.liveStatusSeqRef.current += 1
          applySnapshot(data as unknown as SessionSnapshot)
          break
        case "session.compacting":
          set.setCompacting(data.compacting !== undefined ? Boolean(data.compacting) : true)
          break
        case "session.compacted": {
          const drained = streamingStore.drainAll()
          set.setCompacting(false)
          if (data.session && typeof data.session === "object") {
            refs.liveStatusSeqRef.current += 1
            applySnapshot(data.session as SessionSnapshot)
          }
          const cpTurn = buildCompactTurn(extractCompactInfoFromRecord(data), hhmm())
          set.setTurns((prev) => appendCompactTurnIfMissing(applyDrainedOverlaysToTurns(prev, drained), cpTurn))
          const epoch = refs.connectEpochRef.current
          const dataEpoch = refs.sessionDataEpochRef.current
          void refreshPostCompactTelemetry(client, {
            isStale: () => refs.connectEpochRef.current !== epoch || refs.sessionDataEpochRef.current !== dataEpoch,
            setTrajectory: set.setTrajectory,
            setStats: set.setStats,
          })
          break
        }
        case "trajectory.entry": {
          const entryObj = (data.entry ?? (data.id ? data : null)) as TrajectoryEntry | null
          if (entryObj) {
            upsertTrajectoryEntry(entryObj)
            if (entryObj.kind === "compact") {
              const drained = streamingStore.drainAll()
              const stamp = entryObj.timestampMs
                ? new Date(entryObj.timestampMs).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
                : hhmm()
              set.setTurns((prev) =>
                appendCompactTurnIfMissing(
                  applyDrainedOverlaysToTurns(prev, drained),
                  buildCompactTurn(extractCompactInfoFromEntry(entryObj), stamp),
                ),
              )
            }
            const ctxBlock = extractContextBlockFromEntry(entryObj)
            if (ctxBlock) {
              const targetId = entryObj.turnId ? `${entryObj.turnId}-a` : ""
              const drained = targetId ? new Map([[targetId, streamingStore.drainTurn(targetId)]]) : streamingStore.drainAll()
              set.setTurns((prev) => applyTrajectoryContextToTurns(prev, drained, targetId, ctxBlock))
            }
          }
          if (data.stats) set.setStats(data.stats as SessionStats)
          break
        }
        case "plugins.updated":
          applyPlugins(data as unknown as PluginsPayload)
          void client.getSkills().then(set.setSkills).catch(() => {})
          break
        case "mcp.updated":
          set.setMcpGateway(data as unknown as McpGatewaySnapshot)
          break
        case "turn.started": {
          const drained = streamingStore.drainAll()
          const startedSessionId = data.sessionId ? String(data.sessionId) : null
          if (startedSessionId && startedSessionId !== refs.activeSessionIdRef.current) {
            refs.activeSessionIdRef.current = startedSessionId
            set.setActiveSessionId(startedSessionId)
          }
          const turnId = String(data.turnId || "")
          if (turnId) handleKnowledgeTurnStarted(`${turnId}-a`, startedSessionId)
          const text = String(data.input || "")
          refs.liveStatusSeqRef.current += 1
          set.setBusy(true)
          set.setCanRedo(false)
          set.setInterruptedTurn(null)
          set.setStats((cur) => {
            refs.turnStartStatsRef.current = {
              totalTokens: cur.totalTokens || 0,
              inputTokens: cur.inputTokens || 0,
              uncachedInputTokens: cur.uncachedInputTokens ?? Math.max(0, (cur.inputTokens || 0) - (cur.cacheReadTokens || 0)),
              cacheReadTokens: cur.cacheReadTokens || 0,
              outputTokens: cur.outputTokens || 0,
              startedAtMs: Date.now(),
            }
            return cur
          })
          const pending = refs.pendingOptRef.current
          if (pending) {
            refs.pendingOptRef.current = null
            set.setTurns((prev) =>
              applyDrainedOverlaysToTurns(prev, drained).map((item) =>
                item.id === pending.userId
                  ? { ...item, id: `${turnId}-u`, text }
                  : item.id === pending.assistantId
                    ? { ...item, id: `${turnId}-a`, timeline: item.timeline || [] }
                    : item,
              ),
            )
          } else {
            const stamp = hhmm()
            set.setTurns((prev) => [
              ...applyDrainedOverlaysToTurns(prev, drained),
              { id: `${turnId}-u`, role: "user", text, timestamp: stamp },
              { id: `${turnId}-a`, role: "assistant", text: "", thinking: "", tools: [], timeline: [], streaming: true, timestamp: stamp },
            ])
          }
          break
        }
        case "assistant.delta":
        case "thinking.delta":
        case "reasoning.delta": {
          const delta = String(data.delta ?? data.text ?? "")
          if (!delta) break
          clearTurnRetryIfActive()
          streamingStore.pushDelta(`${String(data.turnId || "")}-a`, event === "assistant.delta" ? "text" : "thinking", delta)
          break
        }
        case "turn.retry": {
          const turnId = String(data.turnId || "")
          const id = turnId ? `${turnId}-a` : ""
          const resetPartial = Boolean(data.resetPartial)
          set.setTurnRetry({
            turnId,
            attempt: Number(data.attempt || 1),
            maxRetries: Number(data.maxRetries || 4),
            delayMs: Number(data.delayMs || 0),
            reason: String(data.reason || "瞬时网络/限流波动"),
            resetPartial,
          })
          if (resetPartial && id) {
            streamingStore.clearTurn(id)
            set.setTurns((prev) => applyTurnRetryResetToTurns(prev, id))
          } else if (id) {
            const drained = streamingStore.drainTurn(id)
            if (drained.length > 0) set.setTurns((prev) => prev.map((item) => (item.id === id ? applyStreamingSegmentsToTurn(item, drained) : item)))
          }
          break
        }
        case "tool.started": {
          clearTurnRetryIfActive()
          const id = `${String(data.turnId || "")}-a`
          const drained = streamingStore.drainTurn(id)
          set.setTurns((prev) => applyToolStartedToTurns(prev, id, drained, data))
          break
        }
        case "tool.updated":
        case "tool.phase":
        case "tool.finished": {
          const id = `${String(data.turnId || "")}-a`
          const drained = streamingStore.drainTurn(id)
          set.setTurns((prev) => applyToolUpdateToTurns(prev, id, drained, data, event === "tool.finished"))
          break
        }
        case "turn.completed": {
          const id = `${String(data.turnId || "")}-a`
          handleKnowledgeTurnFinished(id)
          const drained = streamingStore.drainTurn(id)
          const finalOutput = typeof data.output === "string" ? data.output : ""
          const startSnap = refs.turnStartStatsRef.current
          refs.turnStartStatsRef.current = null
          const { directTurnUsage, usageModel, usageProvider, usageDuration } = extractDirectTurnUsage(
            data, startSnap, session.model, session.config?.activeProfile || session.config?.provider || undefined,
          )
          refs.liveStatusSeqRef.current += 1
          set.setBusy(false)
          clearTurnRetryIfActive()
          sendDesktopNotification(
            "AI4J Studio · 回复已完成",
            finalOutput ? stripMarkdownPreview(finalOutput).slice(0, 120) : `${workspaceName} 回合执行完成`,
          )
          set.setTurns((prev) => applyTurnCompletedToTurns(prev, id, drained, finalOutput, directTurnUsage))
          const epoch = refs.connectEpochRef.current
          const dataEpoch = refs.sessionDataEpochRef.current
          void refreshPostTurnTelemetry(client, {
            isStale: () => refs.connectEpochRef.current !== epoch || refs.sessionDataEpochRef.current !== dataEpoch,
            assistantTurnId: id,
            hasDirectTurnUsage: Boolean(directTurnUsage),
            startSnap, usageModel, usageProvider, usageDuration,
            setTrajectory: set.setTrajectory, setStats: set.setStats, setTurns: set.setTurns,
          })
          break
        }
        case "error":
        case "turn.failed": {
          const id = data.turnId ? `${String(data.turnId)}-a` : ""
          handleKnowledgeTurnFinished(id || null)
          const drained = id ? new Map([[id, streamingStore.drainTurn(id)]]) : streamingStore.drainAll()
          const msg = String(data.message || "执行失败")
          refs.pendingOptRef.current = null
          refs.liveStatusSeqRef.current += 1
          set.setBusy(false)
          clearTurnRetryIfActive()
          set.setTurns((prev) =>
            applyDrainedOverlaysToTurns(prev, drained).map((item) =>
              (id && item.id === id) || (!id && item.streaming)
                ? { ...item, streaming: false, error: msg, text: item.text || `错误：${msg}` }
                : item,
            ),
          )
          showToast(t("appWave3.execFailed", { msg }))
          sendDesktopNotification(t("appWave3.notifErrorTitle"), msg)
          break
        }
        case "approval.requested": {
          const item = data as unknown as PendingApproval
          set.setApprovals((prev) => (prev.some((a) => a.approvalId === item.approvalId) ? prev : [...prev, item]))
          sendDesktopNotification(`AI4J Studio · 需要权限确认 (${item.tool})`, item.command || `工具 ${item.tool} 正在等待您的审批`)
          break
        }
        case "approval.resolved":
          set.setApprovals((prev) => prev.filter((a) => a.approvalId !== String(data.approvalId || "")))
          break
        case "question.requested": {
          const item = data as unknown as PendingQuestion
          set.setQuestions((prev) => (prev.some((q) => q.questionId === item.questionId) ? prev : [...prev, item]))
          sendDesktopNotification(t("appWave3.notifAskTitle"), item.question || t("appWave3.notifAskFallback"))
          break
        }
        case "question.resolved":
          set.setQuestions((prev) => prev.filter((q) => q.questionId !== String(data.questionId || "")))
          break
        case "harness.updated": {
          const ov = data as unknown as HarnessOverview
          set.setHarnessOverview(ov)
          if (ov.activeGoal !== undefined) set.setActiveGoal(ov.activeGoal ?? null)
          if (ov.agents) set.setAgentsSnapshot(ov.agents)
          break
        }
        case "runtime.failover": {
          const from = String(data.fromRuntimeName ?? data.fromRuntimeId ?? data.from ?? "?")
          const to = String(data.toRuntimeName ?? data.toRuntimeId ?? data.to ?? "?")
          const reason = String(data.reason ?? data.healthState ?? data.error ?? "").trim() || t("computePool.failoverDefaultReason")
          showToast(t("computePool.failoverToast", { from, to, reason }))
          break
        }
        case "runtime.pool.exhausted":
          void client.getHarnessOverview().then(set.setHarnessOverview).catch(() => {})
          void refreshGlobalInbox()
          break
        case "agents.updated":
          set.setAgentsSnapshot(data as unknown as AgentsSnapshot)
          break
        case "team.board.updated": {
          const board = data as unknown as TeamBoardSnapshot
          set.setTeamBoard(board)
          set.setTeamCollaborationEnabled(Boolean(board.enabled))
          break
        }
        case "sessions.updated":
          if (Array.isArray(data.sessions)) set.setSessions(data.sessions as SessionListItem[])
          break
        case "jobs.updated":
          set.setJobs(data as unknown as JobsSnapshot)
          break
        case "settings.updated":
          set.setSettings(data as unknown as SettingsSnapshot)
          break
        case "knowledge.citations":
          recordKnowledgeCitations(
            data as unknown as KnowledgeCitationsEventPayload,
            typeof data.turnId === "string" && data.turnId ? `${data.turnId}-a` : null,
          )
          break
        case "deliverable.presented": {
          const item = data as unknown as DeliverableItem
          if (item.sessionId && (!refs.activeSessionIdRef.current || item.sessionId !== refs.activeSessionIdRef.current)) break
          set.setDeliverables((prev) => [item, ...prev.filter((d) => d.id !== item.id)])
          set.setSelectedDeliverable(item)
          setRightDockTab("deliverables")
          setRightDockOpen(true)
          showToast(item.kind === "plan" ? t("appWave3.planReady", { title: item.title }) : t("appWave3.deliverableReady", { title: item.title }))
          break
        }
        case "turn.media": {
          const targetId = data.turnId ? `${String(data.turnId)}-a` : ""
          const drained = targetId ? new Map([[targetId, streamingStore.drainTurn(targetId)]]) : streamingStore.drainAll()
          const mediaItem: TurnMediaItem = {
            id: String(data.id || `img-${Date.now()}`),
            kind: String(data.kind || "image"),
            name: String(data.name || "image"),
            path: data.path ? String(data.path) : undefined,
            mimeType: data.mimeType ? String(data.mimeType) : undefined,
            sizeBytes: typeof data.sizeBytes === "number" ? data.sizeBytes : undefined,
            dataUrl: data.dataUrl ? String(data.dataUrl) : undefined,
          }
          set.setTurns((prev) => applyTurnMediaToTurns(prev, drained, targetId, mediaItem))
          break
        }
        case "session.steered":
          set.setTurns((prev) => appendSteerToLatestAssistantTurn(prev, streamingStore, String(data.input ?? data.text ?? "")))
          showToast(t("appWave3.steerInjected"))
          break
      }
    },
    [
      applyPlugins, applySnapshot, clearTurnRetryIfActive, client, handleA2uiSseEvent,
      handleKnowledgeTurnFinished, handleKnowledgeTurnStarted, recordKnowledgeCitations,
      refs, refreshGlobalInbox, sendDesktopNotification, session.config?.activeProfile,
      session.config?.provider, session.model, set, setRightDockOpen, setRightDockTab,
      showToast, streamingStore, t, upsertTrajectoryEntry, workspaceName,
    ],
  )
}
