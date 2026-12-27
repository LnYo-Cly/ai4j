import { interruptionForSession } from "@/lib/interruptedTurn"
import { useCallback, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { splitContextInjections } from "@/lib/contextInjections"
import { normalizeModeKey } from "@/components/ai/ComposerParts"
import { fetchAndSyncModelCatalog, hydrateResumedSession, runWithToast, toErrMsg, useLatestRef, writeStorage } from "@/hooks/hookUtils"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { ConnectDaemonOptions } from "@/hooks/useDaemonConnection"
import { normalizeTreeWorkspaceKey } from "@/hooks/useWorkspaceTreeSessions"
import { resetPromptHistory } from "@/lib/promptHistory"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { getActiveModelMeta } from "@/lib/studioGuards"
import { appendCompactTurnIfMissing, buildCompactTurn, extractCompactInfoFromRecord, formatModelWindowShort, hhmm, hydrateTurnsFromTrajectory } from "@/lib/trajectoryHydrator"
import { formatTokens } from "@/lib/utils"
import type { AgentMode, ApprovalMode, ChatTurn, NavPage, PastedTextChip, QuotedSnippet, RemoteNodeConnection, RewindMode, SessionSnapshot, SideQuestionTurn, TypedBlock, WorkbenchTab } from "@/types"

export interface TurnActionTarget { turnId: string, rawTurnId: string, userText: string }
type SetState<T> = Dispatch<SetStateAction<T>>
export interface UseSessionActionsParams {
  client: DesktopDaemonClient, t: TFunction, connected: boolean, session: AppSessionState, goalDraft: string
  isNearBottomRef: MutableRefObject<boolean>, chatBottomRef: MutableRefObject<HTMLDivElement | null>
  handleSendRef: MutableRefObject<(overrideText?: string) => Promise<void>>
  resetWorkspaceScopedState: (nextWorkspacePath?: string | null, nextWorkspaceName?: string) => void
  connectDaemon: (opts?: ConnectDaemonOptions) => Promise<void>, hydrateA2uiFromResumeTurns: (turns: unknown) => void
  setComposerText: (nextText: string, caretPos?: "start" | "end") => void, showToast: (msg: string) => void
  setNavPage: SetState<NavPage>, setWorkbenchTab: SetState<WorkbenchTab>, setRightDockOpen: SetState<boolean>
  setShowScrollDown: SetState<boolean>, setQuotedSnippets: SetState<QuotedSnippet[]>, setMentionedFiles: SetState<string[]>
  setPastedTexts: SetState<PastedTextChip[]>, setAttachments: SetState<TypedBlock[]>, setSideQuestionQuote: SetState<QuotedSnippet | null>
  setSideQuestionTurns: SetState<SideQuestionTurn[]>, setExpandedCompactIds: SetState<Record<string, boolean>>
  setEffortMenuOpen: SetState<boolean>, setTeamDisableConfirmOpen: SetState<boolean>, setGoalEditing: SetState<boolean>
  onFocusChatPane?: () => void
}

const cleanInjectedText = (raw: string) => splitContextInjections(raw).cleanText
const restoredCountToast = (files: unknown, base: string) => (Array.isArray(files) && files.length > 0 ? `${base}（恢复 ${files.length} 个文件）` : base)
const sliceTurnsBefore = (turns: ChatTurn[], turnId: string) => {
  const idx = turns.findIndex((item) => item.id === turnId)
  return idx >= 0 ? turns.slice(0, idx) : turns
}

export function useSessionActions(p: UseSessionActionsParams) {
  const latest = useLatestRef(p)
  const { client, t, connected, session, showToast } = p
  const { streamingStore, refs, set, patchState, applySnapshot } = session
  const [switchingWorkspacePath, setSwitchingWorkspacePath] = useState<string | null>(null)
  const switchingWsRef = useRef(switchingWorkspacePath)
  switchingWsRef.current = switchingWorkspacePath
  const [approvalSwitching, setApprovalSwitching] = useState(false)
  const [modeSwitching, setModeSwitching] = useState(false)
  const [refreshingModelMeta, setRefreshingModelMeta] = useState(false)
  const [redoing, setRedoing] = useState(false)
  const [rewindDialogTarget, setRewindDialogTarget] = useState<TurnActionTarget | null>(null)
  const [rewindMode, setRewindMode] = useState<RewindMode>("both")
  const [rewinding, setRewinding] = useState(false)
  const [forkDialogTarget, setForkDialogTarget] = useState<TurnActionTarget | null>(null)
  const [forkTitle, setForkTitle] = useState("")
  const [forkCreateWorktree, setForkCreateWorktree] = useState(false)
  const [forking, setForking] = useState(false)
  const approvalSwitchSeqRef = useRef(0)
  const modeSwitchSeqRef = useRef(0)

  const openChat = () => {
    p.setNavPage("workbench")
    p.setWorkbenchTab("chat")
    p.onFocusChatPane?.()
  }
  const bumpEpoch = () => {
    streamingStore.resetEpoch()
    return ++refs.sessionDataEpochRef.current
  }
  const clearActiveSessionData = (extra?: Parameters<typeof patchState>[0]) => {
    refs.activeSessionIdRef.current = null
    patchState({ activeSessionId: null, turns: [], trajectory: [], deliverables: [], selectedDeliverable: null, ...extra })
    resetPromptHistory(refs.promptHistoryStateRef.current)
  }
  const withBusy = async (setFlag: (v: boolean) => void, fn: () => Promise<void>, fmtErr?: (msg: string) => string) => {
    setFlag(true)
    try { await fn() } catch (err) { showToast(fmtErr ? fmtErr(toErrMsg(err)) : toErrMsg(err)) } finally { setFlag(false) }
  }
  const syncRemoteSnap = async (call: () => Promise<SessionSnapshot>, onlineToast: string, offlineToast?: string) => {
    if (!connected) return void (offlineToast && showToast(offlineToast))
    await runWithToast(async () => {
      applySnapshot(await call(), { syncBusy: false })
      showToast(onlineToast)
    }, showToast)
  }
  const syncAfterCheckpoint = async (hydrateTurns: boolean) => {
    const [traj, sessList] = await Promise.all([client.getTrajectory().catch(() => null), client.listSessions().catch(() => null)])
    patchState({
      ...(sessList ? { sessions: sessList } : {}),
      ...(traj ? { trajectory: traj.entries || [], ...(traj.stats ? { stats: traj.stats } : {}), ...(hydrateTurns ? { turns: hydrateTurnsFromTrajectory(traj.entries || []) } : {}) } : {}),
    })
    return traj
  }
  const runDialogAction = async (
    target: TurnActionTarget | null, disconnKey: string, clear: () => void,
    setBusy: (v: boolean) => void, fn: (target: TurnActionTarget) => Promise<void>,
  ) => {
    if (!target) return
    if (!connected) {
      showToast(t(disconnKey))
      return clear()
    }
    await withBusy(setBusy, () => fn(target))
  }
  const runGoalOp = async (op: "set" | "pause" | "resume" | "clear", title?: string, toastKey?: string) => {
    if (!connected) return
    await runWithToast(async () => {
      const res = await client.manageActiveGoal({ operation: op, ...(title ? { title } : {}) })
      set.setActiveGoal(op === "clear" ? null : res.goal)
      if (op === "set" || op === "clear") p.setGoalEditing(false)
      if (toastKey) showToast(t(toastKey))
    }, showToast)
  }
  const handleSaveGoal = () => (!p.goalDraft.trim() || !connected ? Promise.resolve(p.setGoalEditing(false)) : runGoalOp("set", p.goalDraft.trim(), "appWave3.goalUpdated"))
  const handleToggleGoalPause = () => (session.activeGoal && connected ? runGoalOp(session.activeGoal.status === "paused" ? "resume" : "pause") : Promise.resolve())
  const handleDeleteGoal = () => runGoalOp("clear", undefined, "appWave3.goalCleared")
  const handleCompact = async (focus?: string) => {
    if (!connected) return showToast(t("appWave3.compactDisconnected"))
    if (session.compacting) return
    if (session.busy) return showToast(t("appWave3.compactBusy"))
    openChat()
    patchState({ compacting: true, compactElapsedSec: 0 })
    p.isNearBottomRef.current = true
    p.setShowScrollDown(false)
    window.requestAnimationFrame(() => p.chatBottomRef.current?.scrollIntoView({ behavior: "smooth" }))
    await withBusy(set.setCompacting, async () => {
      const res = await client.compactSession(focus)
      const cpInfo = extractCompactInfoFromRecord(res as unknown as Record<string, unknown>, res.summary || "", res.compactionId || "")
      set.setTurns((prev) => appendCompactTurnIfMissing(prev, buildCompactTurn(cpInfo, hhmm())))
      if (res.session) applySnapshot(res.session)
      void client.getTrajectory().then((traj) => patchState({ ...(Array.isArray(traj.entries) ? { trajectory: traj.entries } : {}), ...(traj.stats ? { stats: traj.stats } : {}) })).catch(() => {})
      const pct = res.beforeTokens > 0 ? Math.max(0, Math.round((1 - res.afterTokens / res.beforeTokens) * 100)) : 0
      showToast(`上下文已压缩：${formatTokens(res.beforeTokens)} → ${formatTokens(res.afterTokens)} tok${pct > 0 ? `（-${pct}%）` : ""}`)
    })
  }
  const handleRefreshModelMeta = async () => {
    if (!connected) return showToast(t("appWave3.syncMetaDisconnected"))
    await withBusy(setRefreshingModelMeta, async () => {
      const baseUrl = session.config?.baseUrl?.trim()
      let matched = baseUrl ? await fetchAndSyncModelCatalog(client, session.config?.provider, baseUrl, session.model, session, undefined, session.config?.activeProfile) : null
      const snap = await client.getSession().catch(() => null)
      if (snap) {
        applySnapshot(snap, { syncBusy: false })
        matched ??= getActiveModelMeta(snap)
      }
      const win = formatModelWindowShort(matched?.contextWindow || snap?.contextLimit || session.stats.contextLimit)
      const levels = matched?.reasoningLevels?.filter((l) => l && !["off", "none"].includes(l.toLowerCase())) ?? []
      showToast(t("appWave3.syncMetaOk", { detail: [win, levels.join("/")].filter(Boolean).join(" / ") || session.model }))
    }, (msg) => t("appWave3.syncMetaFailed", { msg }))
  }
  const handleUpdateAutoCompact = async (enabled: boolean, thresholdPercent: number) => {
    patchState({ autoCompactEnabled: enabled, autoCompactThresholdPercent: thresholdPercent })
    if (connected) await runWithToast(async () => {
      set.setSettings(await client.updateSettings("agent", { autoCompactEnabled: enabled, autoCompactPercent: thresholdPercent }))
      showToast(enabled ? t("appWave3.autoCompactSet", { pct: thresholdPercent }) : t("appWave3.autoCompactDisabled"))
    }, showToast)
  }
  const handleTogglePlanMode = async (enabled?: boolean) => {
    const target = enabled ?? !session.planMode
    set.setPlanMode(target)
    await syncRemoteSnap(() => client.setPlanMode(target), t(target ? "appWave3.planModeOnCached" : "appWave3.planModeOff"), t(target ? "appWave3.planModeOn" : "appWave3.planModeOff"))
  }
  const handleApprovalModeChange = async (next: ApprovalMode) => {
    if (approvalSwitching || next === session.approvalMode) return
    if (!connected) return void showToast(t("appWave3.permissionSwitchDisconnected"))
    const reqSeq = ++approvalSwitchSeqRef.current
    setApprovalSwitching(true)
    try {
      const snap = await client.setApprovalMode(next)
      if (approvalSwitchSeqRef.current !== reqSeq) return
      if (!snap || typeof snap !== "object") throw new Error("Invalid session snapshot")
      applySnapshot(snap, { syncBusy: false })
      const rawConfirmed = String(snap.approvalMode || next).toLowerCase()
      const confirmed: ApprovalMode =
        rawConfirmed === "manual" || rawConfirmed === "read_only" || rawConfirmed === "readonly" ? "manual"
          : rawConfirmed === "auto" || rawConfirmed === "full" || rawConfirmed === "full_access" ? "auto" : "safe"
      showToast(t("appWave3.permissionSwitched", { label: t(`permissions.${confirmed}.label`) }))
    } catch (err) {
      if (approvalSwitchSeqRef.current === reqSeq) {
        showToast(t("appWave3.permissionSwitchFailed", { msg: toErrMsg(err) }))
      }
    } finally {
      if (approvalSwitchSeqRef.current === reqSeq) setApprovalSwitching(false)
    }
  }
  const handleSetReasoning = async (effort: string) => {
    const clean = effort.trim().toLowerCase()
    const normalized = !clean || clean === "default" ? "medium" : clean
    set.setReasoningEffort(normalized === "off" ? null : normalized)
    p.setEffortMenuOpen(false)
    writeStorage("ai4j-studio-last-effort", normalized)
    await syncRemoteSnap(() => client.setReasoning(normalized), normalized === "off" ? t("appWave3.reasoningOff") : t("appWave3.reasoningSet", { level: normalized }))
  }
  const handleDeleteSession = async (sessionId: string) => {
    if (!connected) return
    await runWithToast(async () => {
      await client.deleteSession(sessionId)
      set.setSessions((prev) => prev.filter((s) => s.sessionId !== sessionId))
      if (session.activeSessionId === sessionId) {
        bumpEpoch()
        clearActiveSessionData()
      }
      showToast(t("appWave3.sessionDeleted"))
    }, showToast)
  }
  const commitTeamCollaboration = async (next: boolean) => {
    set.setTeamCollaborationEnabled(next)
    if (!connected) return
    try {
      const board = await client.setTeamEnabled(next)
      patchState({ teamBoard: board, teamCollaborationEnabled: Boolean(board.enabled) })
      showToast(board.enabled ? "已启用智能体团队协作（共享任务板工具已挂载）" : "已关闭智能体团队协作（已有共享任务记录已保留）")
    } catch (err) {
      set.setTeamCollaborationEnabled(!next)
      showToast(toErrMsg(err))
    }
  }
  const handleToggleTeamCollaboration = async (next: boolean) => {
    if (!next && session.teamCollaborationEnabled && (session.turns.length > 0 || session.stats.turns > 0)) {
      p.setEffortMenuOpen(false)
      return p.setTeamDisableConfirmOpen(true)
    }
    await commitTeamCollaboration(next)
  }
  const handleSwitchNode = useCallback(async (node: RemoteNodeConnection) => {
    const cur = latest.current
    cur.session.refs.explicitNewSessionRef.current = false
    cur.client.setTarget(node.isLocal ? null : node.baseUrl, node.isLocal ? undefined : node.token)
    cur.session.set.setActiveNodeId(node.id)
    cur.resetWorkspaceScopedState(cur.client.getWorkspace())
    await cur.connectDaemon()
    cur.showToast(cur.t("appWave3.targetSwitched", { name: node.name }))
  }, [latest])
  const handleSwitchWorkspace = useCallback(async (workspacePath: string, opts?: { freshSession?: boolean; skipAutoHydrate?: boolean }) => {
    if (switchingWsRef.current) return
    const cur = latest.current
    const freshSession = opts?.freshSession ?? !opts?.skipAutoHydrate
    cur.session.refs.explicitNewSessionRef.current = freshSession
    const isGeneral = isNoProjectWorkspace(workspacePath)
    const matched = cur.session.workspaces.find((w) => w.workspace?.toLowerCase() === workspacePath.toLowerCase())
    const fallbackName = isGeneral ? cur.t("workspacePicker.noProject") : workspacePath.split(/[\\/]/).filter(Boolean).pop() || workspacePath
    if (isGeneral) cur.setRightDockOpen(false)
    setSwitchingWorkspacePath(workspacePath)
    cur.session.patchState({ harnessLoading: true, harnessOverview: null })
    try {
      cur.client.setWorkspace(workspacePath)
      cur.resetWorkspaceScopedState(workspacePath, isGeneral ? fallbackName : matched?.workspaceName || fallbackName)
      await cur.connectDaemon({ freshSession, skipAutoHydrate: opts?.skipAutoHydrate })
    } finally {
      setSwitchingWorkspacePath(null)
      cur.session.set.setHarnessLoading(false)
    }
  }, [latest])
  const handleNewSession = async () => {
    refs.explicitNewSessionRef.current = true
    const reqEpoch = bumpEpoch()
    clearActiveSessionData({ busy: false, compacting: false, files: [], todos: [], queuedPrompts: [], interruptedTurn: null, canRedo: false })
    openChat()
    p.setQuotedSnippets([])
    p.setMentionedFiles([])
    p.setPastedTexts([])
    p.setSideQuestionQuote(null)
    p.setSideQuestionTurns([])
    p.setExpandedCompactIds({})
    if (!connected) return
    try {
      const snap = await client.clearSession()
      if (refs.sessionDataEpochRef.current !== reqEpoch) return
      applySnapshot(snap)
      set.setSessions(await client.listSessions().catch(() => []))
    } catch (err) { if (refs.sessionDataEpochRef.current === reqEpoch) showToast(toErrMsg(err)) }
  }
  const handleResumeSession = useCallback(async (sessionId: string) => {
    const cur = latest.current
    cur.session.refs.explicitNewSessionRef.current = false
    cur.setNavPage("workbench")
    cur.setWorkbenchTab("chat")
    cur.onFocusChatPane?.()
    if ((sessionId && sessionId === cur.session.refs.activeSessionIdRef.current) || !cur.connected) return
    const reqEpoch = ++cur.session.refs.sessionDataEpochRef.current
    const isStale = () => cur.session.refs.sessionDataEpochRef.current !== reqEpoch
    try {
      await hydrateResumedSession({ client: cur.client, session: cur.session, sessionId, isStale, hydrateA2ui: cur.hydrateA2uiFromResumeTurns, cleanText: cleanInjectedText, syncCheckpoints: true })
    } catch (err) { if (!isStale()) cur.showToast(toErrMsg(err)) }
  }, [latest])
  const handleJumpToSession = useCallback(async (sessionId: string, workspacePath?: string | null) => {
    const cleanSid = (sessionId || "").trim()
    if (!cleanSid) return
    const cur = latest.current
    const targetKey = normalizeTreeWorkspaceKey(workspacePath)
    const currentKey = normalizeTreeWorkspaceKey(cur.session.activeWorkspacePath)
    if (workspacePath && targetKey && targetKey !== currentKey) {
      await handleSwitchWorkspace(workspacePath, { skipAutoHydrate: true })
    }
    await handleResumeSession(cleanSid)
  }, [handleResumeSession, handleSwitchWorkspace, latest])
  const handleModeChange = async (nextMode: AgentMode) => {
    const targetKey = normalizeModeKey(nextMode)
    if (modeSwitching || normalizeModeKey(session.mode) === targetKey) return
    if (!connected) return void showToast(t("appWave3.modeSwitchDisconnected"))
    const reqSeq = ++modeSwitchSeqRef.current
    setModeSwitching(true)
    try {
      const snap = await client.setMode(targetKey)
      if (modeSwitchSeqRef.current !== reqSeq) return
      if (!snap || typeof snap !== "object") throw new Error("Invalid session snapshot")
      applySnapshot(snap, { syncBusy: false })
      const confirmedKey = normalizeModeKey((snap.mode || targetKey) as AgentMode)
      showToast(t("modes.switchedTo", { label: t(`modes.${confirmedKey}.label`) }))
    } catch (err) {
      if (modeSwitchSeqRef.current === reqSeq) {
        showToast(t("appWave3.modeSwitchFailed", { msg: toErrMsg(err) }))
      }
    } finally {
      if (modeSwitchSeqRef.current === reqSeq) setModeSwitching(false)
    }
  }
  const handleUndo = async () => {
    if (connected) await runWithToast(async () => {
      const res = await client.undoSession()
      if (res.session) applySnapshot(res.session)
      showToast(res.message || t(res.undone ? "appWave3.undoDone" : "appWave3.undoNone"))
    }, showToast)
  }
  const handleConfirmRewind = () => runDialogAction(rewindDialogTarget, "appWave3.rewindDisconnected", () => setRewindDialogTarget(null), setRewinding, async (target) => {
    bumpEpoch()
    const res = await client.rewindSession(target.rawTurnId, rewindMode)
    if (res.session) applySnapshot(res.session)
    set.setCanRedo(Boolean(res.canRedo))
    const traj = await syncAfterCheckpoint(rewindMode !== "code_only")
    if (!traj && rewindMode !== "code_only") set.setTurns((prev) => sliceTurnsBefore(prev, target.turnId))
    if (res.restoredUserText) {
      p.setComposerText(res.restoredUserText, "end")
      refs.promptHistoryStateRef.current.index = -1
      if (Array.isArray(res.restoredAttachments) && res.restoredAttachments.length > 0) p.setAttachments(res.restoredAttachments)
    }
    setRewindDialogTarget(null)
    showToast(restoredCountToast(res.restoredFiles, "已撤回到该轮次"))
  })
  const handleRedo = async () => {
    if (!connected || redoing) return
    bumpEpoch()
    await withBusy(setRedoing, async () => {
      const res = await client.redoSession()
      if (res.session) applySnapshot(res.session)
      const [, cp] = await Promise.all([syncAfterCheckpoint(true), client.listCheckpoints().catch(() => null)])
      set.setCanRedo(Boolean(cp?.canRedo))
      showToast(res.redone ? restoredCountToast(res.restoredFiles, "已重做撤回的变更") : "没有可重做的检查点")
    })
  }
  const handleConfirmFork = () => runDialogAction(forkDialogTarget, "appWave3.forkDisconnected", () => setForkDialogTarget(null), setForking, async (target) => {
    const res = await client.forkSession({ fromTurnId: target.rawTurnId, createWorktree: forkCreateWorktree, title: forkTitle.trim() || undefined })
    const [sessList, wsList] = await Promise.all([
      client.listSessions().catch(() => null), res.worktreePath ? client.listWorkspaces().catch(() => null) : Promise.resolve(null),
    ])
    patchState({ ...(sessList ? { sessions: sessList } : {}), ...(wsList ? { workspaces: wsList } : {}) })
    setForkDialogTarget(null)
    if (res.sessionId) await handleResumeSession(res.sessionId)
    else if (res.session) applySnapshot(res.session)
    showToast(res.worktreePath ? `已创建分叉会话并隔离 Worktree：${res.worktreePath}` : "已创建并切换至分叉会话")
  })
  const handleDismissInterruptedTurn = async () => {
    const marker = interruptionForSession(refs.activeSessionIdRef.current, session.interruptedTurn)
    if (!marker) return
    set.setInterruptedTurn(null)
    if (connected) await client.dismissInterruptedTurn(marker.sessionId, marker.turnId)
  }
  const handleContinueInterruptedTurn = async () => {
    const marker = interruptionForSession(refs.activeSessionIdRef.current, session.interruptedTurn)
    if (!marker || !connected) return
    const promptText = `请继续完成刚才中断的任务：${marker.userText}`
    set.setInterruptedTurn(null)
    void client.dismissInterruptedTurn(marker.sessionId, marker.turnId)
    await p.handleSendRef.current(promptText)
  }
  const handleRequestRewind = useCallback((target: TurnActionTarget) => {
    setRewindMode("both")
    setRewindDialogTarget(target)
  }, [])
  const handleRequestFork = useCallback((target: TurnActionTarget) => {
    setForkTitle("")
    setForkCreateWorktree(false)
    setForkDialogTarget(target)
  }, [])

  return {
    switchingWorkspacePath, approvalSwitching, modeSwitching, refreshingModelMeta, redoing, rewindDialogTarget, setRewindDialogTarget,
    rewindMode, setRewindMode, rewinding, forkDialogTarget, setForkDialogTarget, forkTitle, setForkTitle,
    forkCreateWorktree, setForkCreateWorktree, forking, handleSaveGoal, handleToggleGoalPause, handleDeleteGoal,
    handleCompact, handleRefreshModelMeta, handleUpdateAutoCompact, handleTogglePlanMode, handleApprovalModeChange,
    handleDeleteSession, commitTeamCollaboration, handleToggleTeamCollaboration, handleSetReasoning, handleSwitchNode,
    handleSwitchWorkspace, handleNewSession, handleResumeSession, handleJumpToSession, handleModeChange, handleUndo,
    handleConfirmRewind, handleRedo, handleConfirmFork, handleDismissInterruptedTurn, handleContinueInterruptedTurn,
    handleRequestRewind, handleRequestFork,
  }
}
