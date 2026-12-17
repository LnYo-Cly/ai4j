import { useCallback, type Dispatch, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { applyHarnessOverview, useLatestRef } from "@/hooks/hookUtils"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { applyInlineA2uiToTurns, extractInlineA2uiSurfaceMeta, extractStreamingA2uiMeta, removeInlineA2uiFromTurns } from "@/lib/a2uiTimeline"
import { hasPartialAssistantOutput } from "@/lib/promptRecovery"
import { reconcileSessionRowRuntime } from "@/lib/sessionAttention"
import { shouldIgnoreSessionScopedSseEvent } from "@/lib/sessionEventGuard"
import { refreshPostCompactTelemetry, refreshPostTurnTelemetry } from "@/lib/sessionSync"
import {
  appendSteerToLatestAssistantTurn, applyToolStartedToTurns, applyToolUpdateToTurns, applyTrajectoryContextToTurns,
  applyTurnCompletedToTurns, applyTurnMediaToTurns, applyTurnRetryResetToTurns, extractDirectTurnUsage,
} from "@/lib/sseTurnReducers"
import { applyDrainedOverlaysToTurns, applyStreamingSegmentsToTurn } from "@/lib/streamingDeltaBuffer"
import {
  appendCompactTurnIfMissing, buildCompactTurn, extractCompactInfoFromEntry,
  extractCompactInfoFromRecord, extractContextBlockFromEntry, hhmm, stripMarkdownPreview, stripTrailingDuplicateSteer,
} from "@/lib/trajectoryHydrator"
import type { PaneStore } from "@/panes/paneStore"
import { PRIMARY_CHAT_PANE_ID } from "@/panes/paneTypes"
import type {
  AgentsSnapshot, DeliverableItem, HarnessOverview, JobsSnapshot, McpGatewaySnapshot, PendingApproval,
  PendingQuestion, PluginsPayload, ProviderConfigSnapshot, RightDockTab, SessionListItem, SessionSnapshot, SessionStats,
  SettingsSnapshot, TeamBoardSnapshot, TrajectoryEntry, TurnMediaItem,
} from "@/types"
import type { KnowledgeCitationsEventPayload } from "@/types/knowledge"

export interface UseDaemonSseHandlerParams {
  client: DesktopDaemonClient, t: TFunction, session: AppSessionState, workspaceName: string
  paneStore?: PaneStore
  handleA2uiSseEvent: (event: string, data: Record<string, unknown>) => boolean
  handleKnowledgeTurnStarted: (turnId: string, sessionId: string | null) => void
  handleKnowledgeTurnFinished: (turnId: string | null) => void
  recordKnowledgeCitations: (payload: KnowledgeCitationsEventPayload, explicitTurnId: string | null) => void
  refreshGlobalInbox: () => Promise<void> | void, sendDesktopNotification: (title: string, body: string) => void
  showToast: (msg: string) => void, setRightDockTab: Dispatch<SetStateAction<RightDockTab>>, setRightDockOpen: Dispatch<SetStateAction<boolean>>
}
type SseData = Record<string, unknown>
const appendUnique = <T, K extends keyof T>(list: T[], item: T, key: K) => (list.some((x) => x[key] === item[key]) ? list : [...list, item])

export function useDaemonSseHandler(p: UseDaemonSseHandlerParams) {
  const latest = useLatestRef(p)
  return useCallback((event: string, data: SseData) => {
    const cur = latest.current
    const { client, t, session, showToast, sendDesktopNotification } = cur
    const { streamingStore, refs, set, patchState, applyPlugins, applySnapshot, upsertTrajectoryEntry, clearTurnRetryIfActive } = session
    if (shouldIgnoreSessionScopedSseEvent(event, data, refs.activeSessionIdRef.current)) {
      const bgSid = typeof data.sessionId === "string" ? data.sessionId.trim() : ""
      if (bgSid) {
        if ((event === "session.status" || event === "session.updated") && data.busy === false) {
          const apCount = Array.isArray(data.pendingApprovals) ? data.pendingApprovals.length : 0
          const qCount = Array.isArray(data.pendingQuestions) ? data.pendingQuestions.length : 0
          set.setSessions((prev) => reconcileSessionRowRuntime(prev, bgSid, false, apCount, qCount))
        } else if (event === "turn.completed" || event === "turn.failed" || event === "error") {
          set.setSessions((prev) => reconcileSessionRowRuntime(prev, bgSid, false))
        }
      }
      return
    }

    const drainMap = (id: string) => (id ? new Map([[id, streamingStore.drainTurn(id)]]) : streamingStore.drainAll())
    const makeEpochCheck = () => {
      const [ep, dep] = [refs.connectEpochRef.current, refs.sessionDataEpochRef.current]
      return () => refs.connectEpochRef.current !== ep || refs.sessionDataEpochRef.current !== dep
    }
    const appendCompact = (info: ReturnType<typeof extractCompactInfoFromRecord>, stamp: string) =>
      set.setTurns((prev) => appendCompactTurnIfMissing(applyDrainedOverlaysToTurns(prev, streamingStore.drainAll()), buildCompactTurn(info, stamp)))
    if (cur.handleA2uiSseEvent(event, data)) {
      const streamMeta = event === "a2ui.streaming" ? extractStreamingA2uiMeta(data) : null
      const meta = streamMeta ?? (event === "a2ui.surface" ? extractInlineA2uiSurfaceMeta(data) : null)
      if (meta) {
        const drained = drainMap(meta.assistantTurnId || "")
        set.setTurns((prev) => streamMeta?.state === "aborted"
          ? removeInlineA2uiFromTurns(prev, drained, meta.surfaceId, meta.rawTurnId)
          : applyInlineA2uiToTurns(prev, drained, meta.surfaceId, meta.rawTurnId))
      }
      return
    }
    const onDelta = (d: SseData) => {
      const delta = String(d.delta ?? d.text ?? "")
      if (!delta) return
      clearTurnRetryIfActive()
      streamingStore.pushDelta(`${String(d.turnId || "")}-a`, event === "assistant.delta" ? "text" : "thinking", delta)
      const workerId = typeof d.workerId === "string" && d.workerId.trim()
        ? d.workerId.trim()
        : typeof d.agentId === "string" && d.agentId.trim()
          ? d.agentId.trim()
          : null
      const targetPaneId = workerId ? `worker:${workerId}` : PRIMARY_CHAT_PANE_ID
      const sid = typeof d.sessionId === "string" && d.sessionId.trim() ? d.sessionId.trim() : refs.activeSessionIdRef.current
      cur.paneStore?.publishPaneDelta(targetPaneId, delta, {
        sessionId: sid,
        status: "streaming",
        meta: { event, turnId: String(d.turnId || "") },
      })
    }
    const onWorkerDelta = (d: SseData) => {
      const delta = String(d.delta ?? d.text ?? "")
      const workerId = String(d.workerId ?? d.agentId ?? d.id ?? "").trim()
      if (!delta || !workerId) return
      const sid = typeof d.sessionId === "string" && d.sessionId.trim() ? d.sessionId.trim() : refs.activeSessionIdRef.current
      cur.paneStore?.publishPaneDelta(`worker:${workerId}`, delta, {
        sessionId: sid,
        status: "streaming",
        meta: { event, workerId },
      })
    }
    const onToolUpdate = (d: SseData) => {
      const id = `${String(d.turnId || "")}-a`
      set.setTurns((prev) => applyToolUpdateToTurns(prev, id, streamingStore.drainTurn(id), d, event === "tool.finished"))
    }
    const settleOrphanStreamingTurns = () => {
      const drained = streamingStore.drainAll()
      set.setTurns((prev) => {
        const base = drained.size > 0 ? applyDrainedOverlaysToTurns(prev, drained) : prev
        if (!base.some((item) => item.role === "assistant" && item.streaming)) return base
        return base.map((item) => (item.role === "assistant" && item.streaming ? { ...item, streaming: false } : item))
      })
    }
    const onSessionSnap = (d: SseData) => {
      refs.liveStatusSeqRef.current += 1
      applySnapshot(d as unknown as SessionSnapshot)
      const snapSid = typeof d.sessionId === "string" && d.sessionId.trim() ? d.sessionId.trim() : refs.activeSessionIdRef.current
      const apCount = Array.isArray(d.pendingApprovals) ? d.pendingApprovals.length : 0
      const qCount = Array.isArray(d.pendingQuestions) ? d.pendingQuestions.length : 0
      if (d.busy === false) {
        refs.pendingOptRef.current = null
        clearTurnRetryIfActive()
        settleOrphanStreamingTurns()
        if (cur.paneStore?.getPanePayload(PRIMARY_CHAT_PANE_ID).status === "streaming") {
          cur.paneStore.setPanePayload(PRIMARY_CHAT_PANE_ID, { status: "done", sessionId: snapSid })
        }
        if (snapSid) set.setSessions((prev) => reconcileSessionRowRuntime(prev, snapSid, false, apCount, qCount))
      } else if (d.busy === true && snapSid) {
        set.setSessions((prev) => reconcileSessionRowRuntime(prev, snapSid, true, apCount, qCount))
      }
    }
    const onTurnFail = (d: SseData) => {
      const [id, msg] = [d.turnId ? `${String(d.turnId)}-a` : "", String(d.message || "执行失败")]
      const failSid = typeof d.sessionId === "string" && d.sessionId.trim() ? d.sessionId.trim() : refs.activeSessionIdRef.current
      cur.handleKnowledgeTurnFinished(id || null)
      refs.pendingOptRef.current = null
      refs.liveStatusSeqRef.current += 1
      set.setBusy(false)
      if (failSid) set.setSessions((prev) => reconcileSessionRowRuntime(prev, failSid, false))
      clearTurnRetryIfActive()
      cur.paneStore?.setPanePayload(PRIMARY_CHAT_PANE_ID, { status: "error", sessionId: refs.activeSessionIdRef.current })
      set.setTurns((prev) => applyDrainedOverlaysToTurns(prev, drainMap(id)).map((item) => {
        if (!((id && item.id === id) || (!id && item.streaming))) return item
        const partial = hasPartialAssistantOutput(item)
        return {
          ...item,
          streaming: false,
          reconciling: false,
          error: msg,
          failureKind: partial ? "partial_interrupted" : "not_accepted",
          serverAccepted: true,
          text: item.text || "",
        }
      }))
      showToast(t("appWave3.execFailed", { msg }))
      sendDesktopNotification(t("appWave3.notifErrorTitle"), msg)
    }
    const handlers: Record<string, (d: SseData) => void> = {
      "session.status": onSessionSnap, "session.updated": onSessionSnap,
      "session.compacting": (d) => set.setCompacting(d.compacting !== undefined ? Boolean(d.compacting) : true),
      "session.compacted": (d) => {
        set.setCompacting(false)
        if (d.session && typeof d.session === "object") onSessionSnap(d.session as SseData)
        appendCompact(extractCompactInfoFromRecord(d), hhmm())
        void refreshPostCompactTelemetry(client, { isStale: makeEpochCheck(), setTrajectory: set.setTrajectory, setStats: set.setStats })
      },
      "trajectory.entry": (d) => {
        const entry = (d.entry ?? (d.id ? d : null)) as TrajectoryEntry | null
        if (entry) {
          upsertTrajectoryEntry(entry)
          if (entry.kind === "compact") appendCompact(extractCompactInfoFromEntry(entry), entry.timestampMs ? new Date(entry.timestampMs).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }) : hhmm())
          const ctxBlock = extractContextBlockFromEntry(entry)
          if (ctxBlock) {
            const targetId = entry.turnId ? `${entry.turnId}-a` : ""
            set.setTurns((prev) => applyTrajectoryContextToTurns(prev, drainMap(targetId), targetId, ctxBlock))
          }
        }
        if (d.stats) set.setStats(d.stats as SessionStats)
      },
      "plugins.updated": (d) => {
        applyPlugins(d as unknown as PluginsPayload)
        void client.getSkills().then(set.setSkills).catch(() => {})
      },
      "mcp.updated": (d) => set.setMcpGateway(d as unknown as McpGatewaySnapshot),
      "turn.started": (d) => {
        const [drained, startedSid, turnId, text] = [streamingStore.drainAll(), d.sessionId ? String(d.sessionId) : null, String(d.turnId || ""), String(d.input || "")]
        if (turnId) cur.handleKnowledgeTurnStarted(`${turnId}-a`, startedSid)
        refs.liveStatusSeqRef.current += 1
        if (startedSid && startedSid !== refs.activeSessionIdRef.current) refs.activeSessionIdRef.current = startedSid
        cur.paneStore?.setPanePayload(PRIMARY_CHAT_PANE_ID, { text: "", status: "streaming", sessionId: startedSid ?? refs.activeSessionIdRef.current })
        patchState({ busy: true, canRedo: false, interruptedTurn: null, ...(startedSid ? { activeSessionId: startedSid } : {}) })
        set.setStats((cs) => {
          refs.turnStartStatsRef.current = {
            totalTokens: cs.totalTokens || 0, inputTokens: cs.inputTokens || 0, cacheReadTokens: cs.cacheReadTokens || 0,
            uncachedInputTokens: cs.uncachedInputTokens ?? Math.max(0, (cs.inputTokens || 0) - (cs.cacheReadTokens || 0)),
            outputTokens: cs.outputTokens || 0, startedAtMs: Date.now(),
          }
          return cs
        })
        const pending = refs.pendingOptRef.current
        if (pending) {
          refs.pendingOptRef.current = null
          set.setTurns((prev) => applyDrainedOverlaysToTurns(prev, drained).map((item) =>
            item.id === pending.userId ? { ...item, id: `${turnId}-u`, text }
              : item.id === pending.assistantId ? { ...item, id: `${turnId}-a`, timeline: item.timeline || [] } : item))
        } else {
          const stamp = hhmm()
          const startedAtts = Array.isArray(d.attachments) && d.attachments.length > 0 ? (d.attachments as import("@/types").TypedBlock[]) : undefined
          set.setTurns((prev) => [
            ...stripTrailingDuplicateSteer(applyDrainedOverlaysToTurns(prev, drained), text),
            { id: `${turnId}-u`, role: "user", text, ...(startedAtts ? { attachments: startedAtts } : {}), timestamp: stamp },
            { id: `${turnId}-a`, role: "assistant", text: "", thinking: "", tools: [], timeline: [], streaming: true, timestamp: stamp },
          ])
        }
      },
      "assistant.delta": onDelta, "thinking.delta": onDelta, "reasoning.delta": onDelta,
      "worker.delta": onWorkerDelta, "agent.delta": onWorkerDelta,
      "turn.retry": (d) => {
        const [turnId, resetPartial] = [String(d.turnId || ""), Boolean(d.resetPartial)]
        const id = turnId ? `${turnId}-a` : ""
        set.setTurnRetry({ turnId, attempt: Number(d.attempt || 1), maxRetries: Number(d.maxRetries || 4), delayMs: Number(d.delayMs || 0), reason: String(d.reason || "瞬时网络/限流波动"), resetPartial })
        if (!id) return
        if (resetPartial) {
          streamingStore.clearTurn(id)
          set.setTurns((prev) => applyTurnRetryResetToTurns(prev, id))
        } else {
          const drained = streamingStore.drainTurn(id)
          if (drained.length > 0) set.setTurns((prev) => prev.map((item) => (item.id === id ? applyStreamingSegmentsToTurn(item, drained) : item)))
        }
      },
      "tool.started": (d) => {
        clearTurnRetryIfActive()
        const id = `${String(d.turnId || "")}-a`
        set.setTurns((prev) => applyToolStartedToTurns(prev, id, streamingStore.drainTurn(id), d))
      },
      "tool.updated": onToolUpdate, "tool.phase": onToolUpdate, "tool.finished": onToolUpdate,
      "turn.completed": (d) => {
        const rawTurnId = String(d.turnId || "").trim()
        const id = rawTurnId ? `${rawTurnId}-a` : ""
        const doneSid = typeof d.sessionId === "string" && d.sessionId.trim() ? d.sessionId.trim() : refs.activeSessionIdRef.current
        cur.handleKnowledgeTurnFinished(id || null)
        const [drained, finalOutput, startSnap] = [id ? streamingStore.drainTurn(id) : [], typeof d.output === "string" ? d.output : "", refs.turnStartStatsRef.current]
        refs.turnStartStatsRef.current = null
        refs.pendingOptRef.current = null
        const { directTurnUsage, usageModel, usageProvider, usageDuration } = extractDirectTurnUsage(d, startSnap, session.model, session.config?.activeProfile || session.config?.provider || undefined)
        refs.liveStatusSeqRef.current += 1
        set.setBusy(false)
        if (doneSid) set.setSessions((prev) => reconcileSessionRowRuntime(prev, doneSid, false))
        clearTurnRetryIfActive()
        cur.paneStore?.setPanePayload(PRIMARY_CHAT_PANE_ID, { status: "done", sessionId: doneSid })
        sendDesktopNotification("AI4J Studio 回复已完成", finalOutput ? stripMarkdownPreview(finalOutput).slice(0, 120) : `${cur.workspaceName} 回合执行完成`)
        set.setTurns((prev) => {
          const base = id ? applyTurnCompletedToTurns(prev, id, drained, finalOutput, directTurnUsage) : applyDrainedOverlaysToTurns(prev, streamingStore.drainAll())
          if (!d.cancelled && id && base.some((t) => t.id === id)) return base
          return base.some((t) => t.role === "assistant" && t.streaming)
            ? base.map((t) => (t.role === "assistant" && t.streaming ? { ...t, streaming: false, text: t.text || finalOutput, turnUsage: directTurnUsage ?? t.turnUsage } : t))
            : base
        })
        void refreshPostTurnTelemetry(client, {
          isStale: makeEpochCheck(), assistantTurnId: id, hasDirectTurnUsage: Boolean(directTurnUsage),
          startSnap, usageModel, usageProvider, usageDuration, setTrajectory: set.setTrajectory, setStats: set.setStats, setTurns: set.setTurns,
        })
      },
      error: onTurnFail, "turn.failed": onTurnFail,
      "approval.requested": (d) => {
        const item = d as unknown as PendingApproval
        set.setApprovals((prev) => appendUnique(prev, item, "approvalId"))
        sendDesktopNotification(`AI4J Studio 需要权限确认 (${item.tool})`, item.command || `工具 ${item.tool} 正在等待您的审批`)
      },
      "approval.resolved": (d) => set.setApprovals((prev) => prev.filter((a) => a.approvalId !== String(d.approvalId || ""))),
      "question.requested": (d) => {
        const item = d as unknown as PendingQuestion
        set.setQuestions((prev) => appendUnique(prev, item, "questionId"))
        sendDesktopNotification(t("appWave3.notifAskTitle"), item.question || t("appWave3.notifAskFallback"))
      },
      "question.resolved": (d) => set.setQuestions((prev) => prev.filter((q) => q.questionId !== String(d.questionId || ""))),
      "harness.updated": (d) => applyHarnessOverview(d as unknown as HarnessOverview, session),
      "runtime.failover": (d) => showToast(t("computePool.failoverToast", {
        from: String(d.fromRuntimeName ?? d.fromRuntimeId ?? d.from ?? "?"), to: String(d.toRuntimeName ?? d.toRuntimeId ?? d.to ?? "?"),
        reason: String(d.reason ?? d.healthState ?? d.error ?? "").trim() || t("computePool.failoverDefaultReason"),
      })),
      "runtime.pool.exhausted": () => {
        void client.getHarnessOverview().then(set.setHarnessOverview).catch(() => {})
        void cur.refreshGlobalInbox()
      },
      "agents.updated": (d) => {
        const snap = d as unknown as AgentsSnapshot
        set.setAgentsSnapshot(snap)
        if (cur.paneStore && Array.isArray(snap?.activities)) {
          for (const act of snap.activities) {
            if (!act?.id || typeof act.liveOutput !== "string" || !act.liveOutput) continue
            const paneId = `worker:${act.id}`
            const prev = cur.paneStore.getPanePayload(paneId)
            const st = (act.status || "").toLowerCase()
            const status = st === "running" ? "streaming" : st === "failed" || st === "error" ? "error" : "done"
            if (act.liveOutput.startsWith(prev.text) && act.liveOutput.length > prev.text.length) {
              cur.paneStore.publishPaneDelta(paneId, act.liveOutput.slice(prev.text.length), { status })
            } else if (act.liveOutput !== prev.text || prev.status !== status) {
              cur.paneStore.setPanePayload(paneId, { text: act.liveOutput, status })
            }
          }
        }
      },
      "team.board.updated": (d) => patchState({ teamBoard: d as unknown as TeamBoardSnapshot, teamCollaborationEnabled: Boolean(d.enabled) }),
      "sessions.updated": (d) => { if (Array.isArray(d.sessions)) set.setSessions(d.sessions as SessionListItem[]) },
      "jobs.updated": (d) => set.setJobs(d as unknown as JobsSnapshot),
      "settings.updated": (d) => set.setSettings(d as unknown as SettingsSnapshot),
      "config.updated": (d) => {
        const nextCfg = d.config as ProviderConfigSnapshot | undefined
        if (nextCfg) { set.setConfig(nextCfg); if (nextCfg.configured === false || !nextCfg.profiles?.length) { set.setModelCatalog([]); set.setActiveModelMeta(null) } }
        if (d.session && typeof d.session === "object") onSessionSnap(d.session as SseData)
      },
      "knowledge.citations": (d) => cur.recordKnowledgeCitations(d as unknown as KnowledgeCitationsEventPayload, typeof d.turnId === "string" && d.turnId ? `${d.turnId}-a` : null),
      "deliverable.presented": (d) => {
        const item = d as unknown as DeliverableItem
        if (item.sessionId && (!refs.activeSessionIdRef.current || item.sessionId !== refs.activeSessionIdRef.current)) return
        set.setDeliverables((prev) => [item, ...prev.filter((x) => x.id !== item.id)])
        set.setSelectedDeliverable(item)
        cur.setRightDockTab("deliverables")
        cur.setRightDockOpen(true)
        showToast(t(item.kind === "plan" ? "appWave3.planReady" : "appWave3.deliverableReady", { title: item.title }))
      },
      "turn.media": (d) => {
        const targetId = d.turnId ? `${String(d.turnId)}-a` : ""
        const mediaItem: TurnMediaItem = {
          id: String(d.id || `img-${Date.now()}`), kind: String(d.kind || "image"), name: String(d.name || "image"),
          path: d.path ? String(d.path) : undefined, mimeType: d.mimeType ? String(d.mimeType) : undefined,
          sizeBytes: typeof d.sizeBytes === "number" ? d.sizeBytes : undefined, dataUrl: d.dataUrl ? String(d.dataUrl) : undefined,
        }
        set.setTurns((prev) => applyTurnMediaToTurns(prev, drainMap(targetId), targetId, mediaItem))
      },
      "session.steered": (d) => {
        set.setTurns((prev) => appendSteerToLatestAssistantTurn(prev, streamingStore, String(d.input ?? d.text ?? "")))
        showToast(t("appWave3.steerInjected"))
      },
    }
    handlers[event]?.(data)
  }, [latest])
}
