import { useCallback, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { splitContextInjections } from "@/components/ai/AgentBlocks"
import { normalizeModeKey } from "@/components/ai/ComposerParts"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { extractSessionPromptHistory, resetPromptHistory } from "@/lib/promptHistory"
import { mapResumeTurns, mergeHydratedAndLiveTurns } from "@/lib/sessionEventGuard"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { getActiveModelMeta } from "@/lib/studioGuards"
import { matchesWorkspacePath } from "@/lib/workbenchOverview"
import {
  appendCompactTurnIfMissing,
  buildCompactTurn,
  extractCompactInfoFromRecord,
  findModelDescriptor,
  formatModelWindowShort,
  hhmm,
  hydrateTurnsFromTrajectory,
} from "@/lib/trajectoryHydrator"
import { formatTokens } from "@/lib/utils"
import type {
  AgentMode,
  ApprovalMode,
  ModelDescriptor,
  NavPage,
  PastedTextChip,
  QuotedSnippet,
  RemoteNodeConnection,
  RewindMode,
  SideQuestionTurn,
  TypedBlock,
  WorkbenchTab,
} from "@/types"

export interface TurnActionTarget {
  turnId: string
  rawTurnId: string
  userText: string
}

export interface UseSessionActionsParams {
  client: DesktopDaemonClient
  t: TFunction
  connected: boolean
  session: AppSessionState
  goalDraft: string
  isNearBottomRef: MutableRefObject<boolean>
  chatBottomRef: MutableRefObject<HTMLDivElement | null>
  handleSendRef: MutableRefObject<(overrideText?: string) => Promise<void>>
  resetWorkspaceScopedState: (nextWorkspacePath?: string | null, nextWorkspaceName?: string) => void
  connectDaemon: () => Promise<void>
  hydrateA2uiFromResumeTurns: (turns: unknown) => void
  setComposerText: (nextText: string, caretPos?: "start" | "end") => void
  showToast: (msg: string) => void
  setNavPage: Dispatch<SetStateAction<NavPage>>
  setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setShowScrollDown: Dispatch<SetStateAction<boolean>>
  setQuotedSnippets: Dispatch<SetStateAction<QuotedSnippet[]>>
  setMentionedFiles: Dispatch<SetStateAction<string[]>>
  setPastedTexts: Dispatch<SetStateAction<PastedTextChip[]>>
  setAttachments: Dispatch<SetStateAction<TypedBlock[]>>
  setSideQuestionQuote: Dispatch<SetStateAction<QuotedSnippet | null>>
  setSideQuestionTurns: Dispatch<SetStateAction<SideQuestionTurn[]>>
  setExpandedCompactIds: Dispatch<SetStateAction<Record<string, boolean>>>
  setEffortMenuOpen: Dispatch<SetStateAction<boolean>>
  setTeamDisableConfirmOpen: Dispatch<SetStateAction<boolean>>
  setGoalEditing: Dispatch<SetStateAction<boolean>>
}

export function useSessionActions(p: UseSessionActionsParams) {
  const {
    client, t, connected, session, goalDraft, isNearBottomRef, chatBottomRef, handleSendRef,
    resetWorkspaceScopedState, connectDaemon, hydrateA2uiFromResumeTurns, setComposerText,
    showToast, setNavPage, setWorkbenchTab, setRightDockOpen, setShowScrollDown,
    setQuotedSnippets, setMentionedFiles, setPastedTexts, setAttachments,
    setSideQuestionQuote, setSideQuestionTurns, setExpandedCompactIds,
    setEffortMenuOpen, setTeamDisableConfirmOpen, setGoalEditing,
  } = p
  const { streamingStore, refs, set, applySnapshot } = session

  const [switchingWorkspacePath, setSwitchingWorkspacePath] = useState<string | null>(null)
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
  const modeSwitchSeqRef = useRef(0)

  const handleSaveGoal = useCallback(async () => {
    const title = goalDraft.trim()
    if (!title || !connected) { setGoalEditing(false); return }
    try { set.setActiveGoal((await client.manageActiveGoal({ operation: "set", title })).goal); setGoalEditing(false); showToast(t("appWave3.goalUpdated")) }
    catch (err) { showToast(err instanceof Error ? err.message : String(err)) }
  }, [client, connected, goalDraft, set, setGoalEditing, showToast, t])

  const handleToggleGoalPause = useCallback(async () => {
    if (!session.activeGoal || !connected) return
    try { set.setActiveGoal((await client.manageActiveGoal({ operation: session.activeGoal.status === "paused" ? "resume" : "pause" })).goal) }
    catch (err) { showToast(err instanceof Error ? err.message : String(err)) }
  }, [client, connected, session.activeGoal, set, showToast])

  const handleDeleteGoal = useCallback(async () => {
    if (!connected) return
    try { await client.manageActiveGoal({ operation: "clear" }); set.setActiveGoal(null); setGoalEditing(false); showToast(t("appWave3.goalCleared")) }
    catch (err) { showToast(err instanceof Error ? err.message : String(err)) }
  }, [client, connected, set, setGoalEditing, showToast, t])

  const handleCompact = useCallback(
    async (focus?: string) => {
      if (!connected) { showToast(t("appWave3.compactDisconnected")); return }
      if (session.compacting) return
      if (session.busy) { showToast(t("appWave3.compactBusy")); return }
      setNavPage("workbench")
      setWorkbenchTab("chat")
      set.setCompacting(true)
      set.setCompactElapsedSec(0)
      isNearBottomRef.current = true
      setShowScrollDown(false)
      window.requestAnimationFrame(() => chatBottomRef.current?.scrollIntoView({ behavior: "smooth" }))
      try {
        const res = await client.compactSession(focus)
        const cpInfo = extractCompactInfoFromRecord(res as unknown as Record<string, unknown>, res.summary || "", res.compactionId || "")
        set.setTurns((prev) => appendCompactTurnIfMissing(prev, buildCompactTurn(cpInfo, hhmm())))
        if (res.session) applySnapshot(res.session)
        void client.getTrajectory().then((traj) => {
          if (Array.isArray(traj.entries)) set.setTrajectory(traj.entries)
          if (traj.stats) set.setStats(traj.stats)
        }).catch(() => {})
        const savedPct = res.beforeTokens > 0 ? Math.max(0, Math.round((1 - res.afterTokens / res.beforeTokens) * 100)) : 0
        showToast(`上下文已压缩：${formatTokens(res.beforeTokens)} → ${formatTokens(res.afterTokens)} tok${savedPct > 0 ? `（-${savedPct}%）` : ""}`)
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err))
      } finally {
        set.setCompacting(false)
      }
    },
    [applySnapshot, chatBottomRef, client, connected, isNearBottomRef, session.busy, session.compacting, set, setNavPage, setShowScrollDown, setWorkbenchTab, showToast, t],
  )

  const handleRefreshModelMeta = useCallback(async () => {
    if (!connected) { showToast(t("appWave3.syncMetaDisconnected")); return }
    setRefreshingModelMeta(true)
    try {
      let matched: ModelDescriptor | null = null
      const baseUrl = session.config?.baseUrl?.trim()
      if (baseUrl) {
        const res = await client.fetchModels({ provider: session.config?.provider, baseUrl })
        if (Array.isArray(res.items) && res.items.length > 0) {
          set.setModelCatalog(res.items)
          matched = findModelDescriptor(res.items, session.model)
          if (matched) set.setActiveModelMeta(matched)
        }
      }
      const snap = await client.getSession().catch(() => null)
      if (snap) {
        applySnapshot(snap, { syncBusy: false })
        matched ??= getActiveModelMeta(snap)
      }
      const win = formatModelWindowShort(matched?.contextWindow || snap?.contextLimit || session.stats.contextLimit)
      const levels = matched?.reasoningLevels?.filter((l) => l && l.toLowerCase() !== "off" && l.toLowerCase() !== "none") ?? []
      const parts = [win, levels.length > 0 ? levels.join("/") : ""].filter(Boolean)
      showToast(t("appWave3.syncMetaOk", { detail: parts.length > 0 ? parts.join(" · ") : session.model }))
    } catch (err) {
      showToast(t("appWave3.syncMetaFailed", { msg: err instanceof Error ? err.message : String(err) }))
    } finally {
      setRefreshingModelMeta(false)
    }
  }, [applySnapshot, client, connected, session.config?.baseUrl, session.config?.provider, session.model, session.stats.contextLimit, set, showToast, t])

  const handleUpdateAutoCompact = useCallback(
    async (enabled: boolean, thresholdPercent: number) => {
      set.setAutoCompactEnabled(enabled)
      set.setAutoCompactThresholdPercent(thresholdPercent)
      if (!connected) return
      try {
        set.setSettings(await client.updateSettings("agent", { autoCompactEnabled: enabled, autoCompactPercent: thresholdPercent }))
        showToast(enabled ? t("appWave3.autoCompactSet", { pct: thresholdPercent }) : t("appWave3.autoCompactDisabled"))
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err))
      }
    },
    [client, connected, set, showToast, t],
  )

  const handleTogglePlanMode = async (enabled?: boolean) => {
    const target = enabled !== undefined ? enabled : !session.planMode
    set.setPlanMode(target)
    if (!connected) { showToast(target ? t("appWave3.planModeOn") : t("appWave3.planModeOff")); return }
    try {
      applySnapshot(await client.setPlanMode(target), { syncBusy: false })
      showToast(target ? t("appWave3.planModeOnCached") : t("appWave3.planModeOff"))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleApprovalModeChange = async (next: ApprovalMode) => {
    set.setApprovalMode(next)
    const label = t(`permissions.${next}.label`)
    if (!connected) { showToast(t("appWave3.permissionSwitched", { label })); return }
    try {
      applySnapshot(await client.setApprovalMode(next), { syncBusy: false })
      showToast(t("appWave3.permissionSwitched", { label }))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleDeleteSession = async (sessionId: string) => {
    if (!connected) return
    try {
      await client.deleteSession(sessionId)
      set.setSessions((prev) => prev.filter((s) => s.sessionId !== sessionId))
      if (session.activeSessionId === sessionId) {
        refs.sessionDataEpochRef.current += 1
        streamingStore.resetEpoch()
        set.setTurns([])
        set.setTrajectory([])
        set.setDeliverables([])
        set.setSelectedDeliverable(null)
        refs.activeSessionIdRef.current = null
        set.setActiveSessionId(null)
        resetPromptHistory(refs.promptHistoryStateRef.current)
      }
      showToast(t("appWave3.sessionDeleted"))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const commitTeamCollaboration = async (next: boolean) => {
    set.setTeamCollaborationEnabled(next)
    if (!connected) return
    try {
      const board = await client.setTeamEnabled(next)
      set.setTeamBoard(board)
      set.setTeamCollaborationEnabled(Boolean(board.enabled))
      showToast(board.enabled ? "已启用智能体团队协作（共享任务板工具已挂载）" : "已关闭智能体团队协作（已有共享任务记录已保留）")
    } catch (err) {
      set.setTeamCollaborationEnabled(!next)
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleToggleTeamCollaboration = async (next: boolean) => {
    if (!next && session.teamCollaborationEnabled && (session.turns.length > 0 || session.stats.turns > 0)) {
      setEffortMenuOpen(false)
      setTeamDisableConfirmOpen(true)
      return
    }
    await commitTeamCollaboration(next)
  }

  const handleSetReasoning = async (effort: string) => {
    const cleanEffort = effort.trim().toLowerCase()
    const normalized = !cleanEffort || cleanEffort === "default" ? "medium" : cleanEffort
    set.setReasoningEffort(normalized === "off" ? null : normalized)
    setEffortMenuOpen(false)
    try { localStorage.setItem("ai4j-studio-last-effort", normalized) } catch { /* ignore */ }
    if (!connected) return
    try {
      applySnapshot(await client.setReasoning(normalized), { syncBusy: false })
      showToast(normalized === "off" ? t("appWave3.reasoningOff") : t("appWave3.reasoningSet", { level: normalized }))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleSwitchNode = async (node: RemoteNodeConnection) => {
    refs.explicitNewSessionRef.current = false
    if (node.isLocal) client.setTarget(null)
    else client.setTarget(node.baseUrl, node.token)
    set.setActiveNodeId(node.id)
    resetWorkspaceScopedState(client.getWorkspace())
    await connectDaemon()
    showToast(t("appWave3.targetSwitched", { name: node.name }))
  }

  const handleSwitchWorkspace = async (workspacePath: string) => {
    if (switchingWorkspacePath) return
    refs.explicitNewSessionRef.current = false
    const isGeneral = isNoProjectWorkspace(workspacePath)
    const matched = session.workspaces.find((w) => w.workspace && w.workspace.toLowerCase() === workspacePath.toLowerCase())
    const fallbackName = isGeneral ? t("workspacePicker.noProject") : workspacePath.split(/[\\/]/).filter(Boolean).pop() || workspacePath
    if (isGeneral) setRightDockOpen(false)
    setSwitchingWorkspacePath(workspacePath)
    set.setHarnessLoading(true)
    set.setHarnessOverview(null)
    try {
      client.setWorkspace(workspacePath)
      resetWorkspaceScopedState(workspacePath, isGeneral ? fallbackName : matched?.workspaceName || fallbackName)
      await connectDaemon()
    } finally {
      setSwitchingWorkspacePath(null)
      set.setHarnessLoading(false)
    }
  }

  const handleNewSession = async () => {
    refs.explicitNewSessionRef.current = true
    const reqEpoch = ++refs.sessionDataEpochRef.current
    streamingStore.resetEpoch()
    refs.activeSessionIdRef.current = null
    set.setActiveSessionId(null); set.setBusy(false); set.setCompacting(false)
    resetPromptHistory(refs.promptHistoryStateRef.current)
    setNavPage("workbench"); setWorkbenchTab("chat")
    set.setTurns([]); set.setTrajectory([]); set.setDeliverables([]); set.setSelectedDeliverable(null)
    set.setFiles([]); set.setTodos([]); set.setQueuedPrompts([])
    setQuotedSnippets([]); setMentionedFiles([]); setPastedTexts([])
    setSideQuestionQuote(null); setSideQuestionTurns([]); setExpandedCompactIds({})
    set.setInterruptedTurn(null); set.setCanRedo(false)
    if (!connected) return
    try {
      const snap = await client.clearSession()
      if (refs.sessionDataEpochRef.current !== reqEpoch) return
      applySnapshot(snap)
      set.setSessions(await client.listSessions().catch(() => []))
    } catch (err) {
      if (refs.sessionDataEpochRef.current === reqEpoch) showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleResumeSession = async (sessionId: string) => {
    refs.explicitNewSessionRef.current = false
    setNavPage("workbench")
    setWorkbenchTab("chat")
    if (sessionId && sessionId === refs.activeSessionIdRef.current) return
    if (!connected) return
    const reqEpoch = ++refs.sessionDataEpochRef.current
    try {
      const res = await client.resumeSession(sessionId)
      if (refs.sessionDataEpochRef.current !== reqEpoch) return
      streamingStore.resetEpoch()
      resetPromptHistory(refs.promptHistoryStateRef.current)
      set.setDeliverables([])
      set.setSelectedDeliverable(null)
      if (res.session.interruptedTurn === undefined) set.setInterruptedTurn(null)
      applySnapshot(res.session)
      void client.listSessions().then((list) => {
        if (refs.sessionDataEpochRef.current === reqEpoch) set.setSessions(list)
      }).catch(() => {})
      void client.listCheckpoints().then((cp) => {
        if (refs.sessionDataEpochRef.current === reqEpoch) set.setCanRedo(Boolean(cp.canRedo))
      }).catch(() => {
        if (refs.sessionDataEpochRef.current === reqEpoch) set.setCanRedo(false)
      })
      const mapped = mapResumeTurns(res.turns, extractCompactInfoFromRecord)
      const traj = await client.getTrajectory().catch(() => null)
      if (refs.sessionDataEpochRef.current !== reqEpoch) return
      hydrateA2uiFromResumeTurns(res.turns)
      const nextTurns = traj
        ? mergeHydratedAndLiveTurns(hydrateTurnsFromTrajectory(traj.entries || []), mapped, (raw) => splitContextInjections(raw).cleanText)
        : mapped
      if (traj) {
        set.setTrajectory(traj.entries || [])
        if (traj.stats) set.setStats(traj.stats)
      }
      set.setTurns(nextTurns)
      resetPromptHistory(refs.promptHistoryStateRef.current, extractSessionPromptHistory(nextTurns, (raw) => splitContextInjections(raw).cleanText))
    } catch (err) {
      if (refs.sessionDataEpochRef.current !== reqEpoch) return
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleJumpToSession = async (sessionId: string, workspacePath?: string | null) => {
    const cleanSid = (sessionId || "").trim()
    if (!cleanSid) return
    if (workspacePath && session.activeWorkspacePath && !matchesWorkspacePath(workspacePath, session.activeWorkspacePath)) {
      await handleSwitchWorkspace(workspacePath)
    }
    await handleResumeSession(cleanSid)
  }

  const handleModeChange = async (nextMode: AgentMode) => {
    const targetKey = normalizeModeKey(nextMode)
    if (normalizeModeKey(session.mode) === targetKey) return
    const reqSeq = ++modeSwitchSeqRef.current
    set.setMode(targetKey)
    setModeSwitching(true)
    if (!connected) { setModeSwitching(false); return }
    try {
      const snap = await client.setMode(targetKey)
      if (modeSwitchSeqRef.current !== reqSeq) return
      applySnapshot(snap, { syncBusy: false })
      showToast(t("modes.switchedTo", { label: t(`modes.${targetKey}.label`) }))
    } catch (err) {
      if (modeSwitchSeqRef.current !== reqSeq) return
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      if (modeSwitchSeqRef.current === reqSeq) setModeSwitching(false)
    }
  }

  const handleUndo = async () => {
    if (!connected) return
    try {
      const res = await client.undoSession()
      if (res.session) applySnapshot(res.session)
      showToast(res.message || (res.undone ? t("appWave3.undoDone") : t("appWave3.undoNone")))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleConfirmRewind = async () => {
    const target = rewindDialogTarget
    if (!target) return
    if (!connected) { showToast(t("appWave3.rewindDisconnected")); setRewindDialogTarget(null); return }
    setRewinding(true)
    refs.sessionDataEpochRef.current += 1
    streamingStore.resetEpoch()
    try {
      const res = await client.rewindSession(target.rawTurnId, rewindMode)
      if (res.session) applySnapshot(res.session)
      set.setCanRedo(Boolean(res.canRedo))
      const [traj, sessList] = await Promise.all([client.getTrajectory().catch(() => null), client.listSessions().catch(() => null)])
      if (sessList) set.setSessions(sessList)
      if (traj) {
        set.setTrajectory(traj.entries || [])
        if (traj.stats) set.setStats(traj.stats)
        if (rewindMode !== "code_only") set.setTurns(hydrateTurnsFromTrajectory(traj.entries || []))
      } else if (rewindMode !== "code_only") {
        set.setTurns((prev) => {
          const idx = prev.findIndex((item) => item.id === target.turnId)
          return idx >= 0 ? prev.slice(0, idx) : prev
        })
      }
      if (res.restoredUserText) {
        setComposerText(res.restoredUserText, "end")
        refs.promptHistoryStateRef.current.index = -1
        if (Array.isArray(res.restoredAttachments) && res.restoredAttachments.length > 0) setAttachments(res.restoredAttachments)
      }
      setRewindDialogTarget(null)
      const fileCount = Array.isArray(res.restoredFiles) ? res.restoredFiles.length : 0
      showToast(fileCount > 0 ? `已撤回到该轮次（恢复 ${fileCount} 个文件）` : "已撤回到该轮次")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      setRewinding(false)
    }
  }

  const handleRedo = async () => {
    if (!connected || redoing) return
    setRedoing(true)
    refs.sessionDataEpochRef.current += 1
    streamingStore.resetEpoch()
    try {
      const res = await client.redoSession()
      if (res.session) applySnapshot(res.session)
      const [traj, sessList, cp] = await Promise.all([
        client.getTrajectory().catch(() => null),
        client.listSessions().catch(() => null),
        client.listCheckpoints().catch(() => null),
      ])
      if (sessList) set.setSessions(sessList)
      if (traj) {
        set.setTrajectory(traj.entries || [])
        if (traj.stats) set.setStats(traj.stats)
        set.setTurns(hydrateTurnsFromTrajectory(traj.entries || []))
      }
      set.setCanRedo(Boolean(cp?.canRedo))
      const fileCount = Array.isArray(res.restoredFiles) ? res.restoredFiles.length : 0
      showToast(res.redone ? (fileCount > 0 ? `已重做撤回的变更（恢复 ${fileCount} 个文件）` : "已重做撤回的变更") : "没有可重做的检查点")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      setRedoing(false)
    }
  }

  const handleConfirmFork = async () => {
    const target = forkDialogTarget
    if (!target) return
    if (!connected) { showToast(t("appWave3.forkDisconnected")); setForkDialogTarget(null); return }
    setForking(true)
    try {
      const res = await client.forkSession({ fromTurnId: target.rawTurnId, createWorktree: forkCreateWorktree, title: forkTitle.trim() || undefined })
      const [sessList, wsList] = await Promise.all([
        client.listSessions().catch(() => null),
        res.worktreePath ? client.listWorkspaces().catch(() => null) : Promise.resolve(null),
      ])
      if (sessList) set.setSessions(sessList)
      if (wsList) set.setWorkspaces(wsList)
      setForkDialogTarget(null)
      if (res.sessionId) await handleResumeSession(res.sessionId)
      else if (res.session) applySnapshot(res.session)
      showToast(res.worktreePath ? `已创建分叉会话并隔离 Worktree：${res.worktreePath}` : "已创建并切换至分叉会话")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      setForking(false)
    }
  }

  const handleDismissInterruptedTurn = async () => {
    set.setInterruptedTurn(null)
    if (connected) await client.dismissInterruptedTurn()
  }

  const handleContinueInterruptedTurn = async () => {
    if (!session.interruptedTurn) return
    const promptText = `请继续完成刚才中断的任务：${session.interruptedTurn.userText}`
    set.setInterruptedTurn(null)
    if (connected) void client.dismissInterruptedTurn()
    await handleSendRef.current(promptText)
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
    switchingWorkspacePath, modeSwitching, refreshingModelMeta, redoing,
    rewindDialogTarget, setRewindDialogTarget, rewindMode, setRewindMode, rewinding,
    forkDialogTarget, setForkDialogTarget, forkTitle, setForkTitle, forkCreateWorktree, setForkCreateWorktree, forking,
    handleSaveGoal, handleToggleGoalPause, handleDeleteGoal, handleCompact, handleRefreshModelMeta,
    handleUpdateAutoCompact, handleTogglePlanMode, handleApprovalModeChange, handleDeleteSession,
    commitTeamCollaboration, handleToggleTeamCollaboration, handleSetReasoning, handleSwitchNode,
    handleSwitchWorkspace, handleNewSession, handleResumeSession, handleJumpToSession, handleModeChange, handleUndo,
    handleConfirmRewind, handleRedo, handleConfirmFork, handleDismissInterruptedTurn,
    handleContinueInterruptedTurn, handleRequestRewind, handleRequestFork,
  }
}
