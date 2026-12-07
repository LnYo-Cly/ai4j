import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import {
  buildLocalPreviewTurn,
  buildNewPreviewBot,
  buildNewPreviewGroup,
  buildNewPreviewTask,
  buildPromotedTaskFromTurn,
  upsertPeerTrustGrant,
} from "@/lib/projectLedgerBuilders"
import {
  aggregateProjectWorkspace,
  computeSourceHealthAlerts,
  dispatchLiveDecisionAction,
  mergeLiveWithOverlays,
} from "@/lib/projectLedgerSource"
import type { ChatTurn, HarnessOverview, SessionListItem, SessionSnapshot } from "@/types"
import type {
  DecisionEnvelope,
  DelegationView,
  NextGenGroupTab,
  NextGenPrimaryNav,
  NextGenProjectTab,
  NextGenRailTab,
  NextGenRightDockBridge,
  NextGenRightTab,
  PreviewBotRecord,
  PreviewConversationTurn,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
  PreviewGroupChat,
  PreviewSessionItem,
  ProjectSyncBinding,
  TrustGrantRecord,
} from "@/types/nextGenPreview"
import { useNextGenCentersState } from "./useNextGenCentersState"

export interface UseNextGenPreviewStateInput {
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  sessions: SessionListItem[]
  activeSessionId: string | null
  liveTurns: ChatTurn[]
  harnessOverview: HarnessOverview | null
  harnessCtx: HarnessSubViewContext | null
  rightDock?: NextGenRightDockBridge | null
  onRefreshHarness?: () => Promise<void> | void
  onSwitchWorkspace: (workspacePath: string) => Promise<void> | void
  onResumeSession: (sessionId: string) => Promise<void> | void
  onNewSession: () => Promise<void> | void
  onSendLiveMessage: (text: string) => Promise<void> | void
  onToast: (message: string) => void
}

export function useNextGenPreviewState(input: UseNextGenPreviewStateInput) {
  const { t } = useTranslation()
  const baseData = useMemo(
    () =>
      aggregateProjectWorkspace({
        workspaceName: input.workspaceName,
        activeWorkspacePath: input.activeWorkspacePath,
        workspaces: input.workspaces,
        sessions: input.sessions,
        activeSessionId: input.activeSessionId,
        liveTurns: input.liveTurns,
        harnessOverview: input.harnessOverview,
        includePreviewScenarios: true,
      }),
    [
      input.workspaceName,
      input.activeWorkspacePath,
      input.workspaces,
      input.sessions,
      input.activeSessionId,
      input.liveTurns,
      input.harnessOverview,
    ],
  )

  const [projectSyncOverrides, setProjectSyncOverrides] = useState<
    Record<string, ProjectSyncBinding>
  >({})
  const [localSessionsByProject, setLocalSessionsByProject] = useState<
    Record<string, PreviewSessionItem[]>
  >({})
  const [localDelegations, setLocalDelegations] = useState<DelegationView[]>([])
  const [delegationOverrides, setDelegationOverrides] = useState<
    Record<string, Partial<DelegationView>>
  >({})
  const [decisionStatusOverrides, setDecisionStatusOverrides] = useState<
    Record<string, DecisionEnvelope["status"]>
  >({})
  const [localTurns, setLocalTurns] = useState<PreviewConversationTurn[]>([])
  const [l0TurnOverrides, setL0TurnOverrides] = useState<
    Record<string, { undone?: boolean; promotedTaskId?: string }>
  >({})
  const [bots, setBots] = useState<PreviewBotRecord[]>(baseData.bots)
  const [groups, setGroups] = useState<PreviewGroupChat[]>(baseData.groups)
  const [trustGrants, setTrustGrants] = useState<TrustGrantRecord[]>(baseData.trustGrants)
  const [hostAcceptEnabled, setHostAcceptEnabled] = useState(true)
  const busyDecisionRef = useRef<Set<string>>(new Set())

  const merged = useMemo(
    () =>
      mergeLiveWithOverlays(baseData, {
        projectSyncOverrides,
        localSessionsByProject,
        localDelegations,
        delegationOverrides,
        decisionStatusOverrides,
        localTurns,
        l0TurnOverrides,
      }),
    [
      baseData,
      projectSyncOverrides,
      localSessionsByProject,
      localDelegations,
      delegationOverrides,
      decisionStatusOverrides,
      localTurns,
      l0TurnOverrides,
    ],
  )

  const { projects: projectsWithUnread, delegations, decisions, turns } = merged
  const defaultProject =
    input.activeWorkspacePath || input.liveTurns.length > 0
      ? projectsWithUnread[0]
      : (projectsWithUnread.find((p) => p.id === "proj-payment-core") ?? projectsWithUnread[0])

  const userPinnedProjectRef = useRef(false)
  const [sidebarOpen, setSidebarOpen] = useState(true)
  const [primaryNav, setPrimaryNav] = useState<NextGenPrimaryNav>("project")
  const [railTab, setRailTab] = useState<NextGenRailTab>("projects")
  const [selectedProjectId, setSelectedProjectId] = useState<string>(defaultProject?.id ?? "")
  const [selectedSessionId, setSelectedSessionId] = useState<string>(
    defaultProject?.sessions[0]?.sessionId ?? "",
  )
  const [projectTab, setProjectTab] = useState<NextGenProjectTab>("chat")
  const [selectedBotId, setSelectedBotId] = useState<string | null>(baseData.bots[0]?.id ?? null)
  const [creatingBot, setCreatingBot] = useState(false)
  const [selectedGroupId, setSelectedGroupId] = useState<string | null>(
    baseData.groups[0]?.id ?? null,
  )
  const [groupTab, setGroupTab] = useState<NextGenGroupTab>("chat")
  const [composerDraft, setComposerDraft] = useState("")

  const [drawerOpen, setDrawerOpen] = useState(false)
  const [drawerTab, setDrawerTab] = useState<NextGenRightTab>("changes")
  const [drawerArtifacts, setDrawerArtifacts] = useState<PreviewEvidenceArtifact[]>([])
  const [activeEvidenceId, setActiveEvidenceId] = useState<string | null>(null)
  const [drawerDiffFiles, setDrawerDiffFiles] = useState<PreviewDiffFile[]>([])
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(null)
  const [fullscreenArtifact, setFullscreenArtifact] = useState<PreviewEvidenceArtifact | null>(null)
  const [editingSyncProjectId, setEditingSyncProjectId] = useState<string | null>(null)
  const [createGroupOpen, setCreateGroupOpen] = useState(false)
  const [createTaskOpen, setCreateTaskOpen] = useState(false)

  useEffect(() => {
    const primaryLive = projectsWithUnread[0]
    if (!primaryLive?.live) return
    if (!userPinnedProjectRef.current && input.liveTurns.length > 0 && selectedProjectId !== primaryLive.id) {
      setSelectedProjectId(primaryLive.id)
      setSelectedSessionId(input.activeSessionId || primaryLive.sessions[0]?.sessionId || "")
    }
  }, [input.liveTurns.length, input.activeSessionId, projectsWithUnread, selectedProjectId])

  useEffect(() => {
    const currentProj = projectsWithUnread.find((p) => p.id === selectedProjectId)
    if (!currentProj?.live) return
    const liveSid = input.activeSessionId || currentProj.sessions[0]?.sessionId || ""
    if (liveSid && liveSid !== selectedSessionId) {
      setSelectedSessionId(liveSid)
    }
  }, [input.activeSessionId, projectsWithUnread, selectedProjectId, selectedSessionId])

  const healthAlerts = useMemo(
    () => computeSourceHealthAlerts(projectsWithUnread),
    [projectsWithUnread],
  )
  const pendingDecisionCount = useMemo(
    () => decisions.filter((d) => d.status === "pending").length,
    [decisions],
  )
  const decisionsById = useMemo(() => {
    const map: Record<string, DecisionEnvelope> = {}
    for (const d of decisions) map[d.id] = d
    return map
  }, [decisions])

  const activeProject =
    projectsWithUnread.find((p) => p.id === selectedProjectId) ?? projectsWithUnread[0] ?? null
  const activeBot = bots.find((b) => b.id === selectedBotId) ?? null
  const activeGroup = groups.find((g) => g.id === selectedGroupId) ?? null
  const selectedTask = delegations.find((d) => d.id === selectedTaskId) ?? null
  const editingSyncProject =
    projectsWithUnread.find((p) => p.id === editingSyncProjectId) ?? null

  const activeSessionTurns = useMemo(() => {
    if (!activeProject) return []
    if (activeProject.live) {
      return turns.filter((turn) => turn.projectId === activeProject.id)
    }
    return turns.filter(
      (turn) =>
        turn.projectId === activeProject.id &&
        (!selectedSessionId || turn.sessionId === selectedSessionId),
    )
  }, [turns, activeProject, selectedSessionId])

  const openEvidenceInDrawer = (
    artifact: PreviewEvidenceArtifact,
    all: PreviewEvidenceArtifact[],
  ) => {
    setDrawerArtifacts(all.length > 0 ? all : [artifact])
    setActiveEvidenceId(artifact.id)
    setDrawerTab("evidence")
    setDrawerOpen(true)
  }

  const openCodeDiffInDrawer = (files: PreviewDiffFile[]) => {
    setDrawerDiffFiles(files)
    setDrawerTab("changes")
    setDrawerOpen(true)
  }

  const openTaskInDrawer = (task: DelegationView) => {
    setSelectedTaskId(task.id)
    if (task.evidenceArtifacts.length > 0) {
      setDrawerArtifacts(task.evidenceArtifacts)
      setActiveEvidenceId(task.evidenceArtifacts[0].id)
    }
    if (task.diffFiles.length > 0) setDrawerDiffFiles(task.diffFiles)
    setDrawerTab("task")
    setDrawerOpen(true)
  }

  const runLiveDecision = (
    decision: DecisionEnvelope,
    action: "approve" | "reject",
    replyText?: string,
  ) => {
    if (busyDecisionRef.current.has(decision.id)) return
    busyDecisionRef.current.add(decision.id)
    void dispatchLiveDecisionAction(decision, action, input.harnessCtx?.client, { replyText })
      .then(async () => {
        const nextStatus = action === "approve" ? "approved" : "rejected"
        setDecisionStatusOverrides((prev) => ({ ...prev, [decision.id]: nextStatus }))
        if (action === "approve" && decision.taskId) {
          setDelegationOverrides((prev) => ({
            ...prev,
            [decision.taskId!]: {
              status: decision.kind === "premise_challenge" ? "active" : "done",
              premiseChallenge: null,
            },
          }))
        }
        await input.onRefreshHarness?.()
        const badgeKey =
          action === "approve"
            ? "nextGenPreview.evidenceCard.approvedBadge"
            : "nextGenPreview.evidenceCard.rejectedBadge"
        input.onToast(`${t(badgeKey)} · ${decision.title}`)
      })
      .catch((err) => {
        input.onToast(err instanceof Error ? err.message : String(err))
      })
      .finally(() => {
        busyDecisionRef.current.delete(decision.id)
      })
  }

  const handleApproveDecision = (
    decision: DecisionEnvelope,
    opts?: { autoAllowPeerReadOnly?: boolean; replyText?: string },
  ) => {
    if (decision.liveRef) {
      runLiveDecision(decision, "approve", opts?.replyText)
      return
    }
    setDecisionStatusOverrides((prev) => ({ ...prev, [decision.id]: "approved" }))
    if (decision.taskId) {
      setDelegationOverrides((prev) => ({
        ...prev,
        [decision.taskId!]: {
          status: decision.kind === "premise_challenge" ? "active" : "done",
          premiseChallenge: null,
        },
      }))
    }
    if (decision.kind === "peer_trust" && opts?.autoAllowPeerReadOnly && decision.peerRequest) {
      setTrustGrants((prev) => upsertPeerTrustGrant(prev, decision.peerRequest!))
    }
    input.onToast(`${t("nextGenPreview.evidenceCard.approvedBadge")} · ${decision.title}`)
  }

  const handleRejectDecision = (decision: DecisionEnvelope) => {
    if (decision.liveRef) {
      runLiveDecision(decision, "reject")
      return
    }
    setDecisionStatusOverrides((prev) => ({ ...prev, [decision.id]: "rejected" }))
    input.onToast(`${t("nextGenPreview.evidenceCard.rejectedBadge")} · ${decision.title}`)
  }

  const handleFlywheelRework = (decision: DecisionEnvelope) => {
    setDecisionStatusOverrides((prev) => ({ ...prev, [decision.id]: "rework_requested" }))
    if (decision.taskId) {
      setDelegationOverrides((prev) => ({ ...prev, [decision.taskId!]: { status: "active" } }))
    }
    const targetProject =
      projectsWithUnread.find((p) => p.id === decision.projectId) ?? activeProject
    if (targetProject) {
      userPinnedProjectRef.current = true
      setSelectedProjectId(targetProject.id)
      setSelectedSessionId(targetProject.sessions[0]?.sessionId ?? "")
    }
    setPrimaryNav("project")
    setProjectTab("chat")
    setComposerDraft(
      t("nextGenPreview.chat.flywheelPrefix", { id: decision.taskId || decision.title }),
    )
    input.onToast(t("nextGenPreview.evidenceCard.reworkBadge"))
  }

  const handleSendChat = (text: string) => {
    if (!activeProject) return
    if (activeProject.live) {
      void input.onSendLiveMessage(text)
      return
    }
    const sid = selectedSessionId || activeProject.sessions[0]?.sessionId || "sess-main"
    setLocalTurns((prev) => [...prev, buildLocalPreviewTurn(activeProject, sid, text)])
  }

  const handleSelectProjectSession = (projId: string, sessId: string) => {
    userPinnedProjectRef.current = true
    const proj = projectsWithUnread.find((p) => p.id === projId)
    if (proj?.live && proj.path && proj.path !== input.activeWorkspacePath) {
      void input.onSwitchWorkspace(proj.path)
    }
    const sess = proj?.sessions.find((s) => s.sessionId === sessId)
    if (sess?.live && sess.sessionId && !sess.sessionId.startsWith("sess-default-")) {
      void input.onResumeSession(sess.sessionId)
    }
    setSelectedProjectId(projId)
    setSelectedSessionId(sessId)
    setPrimaryNav("project")
    setCreatingBot(false)
  }

  const handleCreateSession = (projectId: string) => {
    userPinnedProjectRef.current = true
    const target = projectsWithUnread.find((p) => p.id === projectId)
    setSelectedProjectId(projectId)
    setPrimaryNav("project")
    setProjectTab("chat")
    if (target?.live) {
      if (target.path && target.path !== input.activeWorkspacePath) {
        void Promise.resolve(input.onSwitchWorkspace(target.path)).then(() => input.onNewSession())
      } else {
        void input.onNewSession()
      }
      return
    }
    const sid = `sess-${Date.now()}`
    const count = target?.sessions.length ?? 0
    setLocalSessionsByProject((prev) => ({
      ...prev,
      [projectId]: [
        {
          sessionId: sid,
          projectId,
          title: `${t("nextGenPreview.nav.newSession")} ${count + 1}`,
          updatedAt: "刚刚",
          active: true,
        },
        ...(prev[projectId] ?? []).map((s) => ({ ...s, active: false })),
      ],
    }))
    setSelectedSessionId(sid)
  }

  const handleSaveProjectSync = (projId: string, nextSync: ProjectSyncBinding) => {
    setProjectSyncOverrides((prev) => ({ ...prev, [projId]: nextSync }))
  }

  const centers = useNextGenCentersState({
    harnessCtx: input.harnessCtx,
    harnessOverview: input.harnessOverview,
    onRefreshHarness: input.onRefreshHarness,
    onSyncOverride: handleSaveProjectSync,
    onOpenBindModal: (pid) => setEditingSyncProjectId(pid),
    onToast: input.onToast,
  })

  const handleCloseDrawer = () => {
    setDrawerOpen(false)
    input.rightDock?.setOpen(false)
  }

  const handleReconnectSource = (sourceId: string) => {
    setProjectSyncOverrides((prev) => {
      const next = { ...prev }
      for (const project of projectsWithUnread) {
        if (`${project.sync.hubUrl}|${project.sync.health}` === sourceId) {
          next[project.id] = { ...project.sync, health: "online", healthDetail: undefined }
        }
      }
      return next
    })
    input.onToast(t("nextGenPreview.header.syncHubOnline"))
  }

  const handleUndoL0Edit = (turnId: string) => {
    setL0TurnOverrides((prev) => ({ ...prev, [turnId]: { ...prev[turnId], undone: true } }))
    input.onToast(t("nextGenPreview.chat.l0Undone"))
  }

  const handlePromoteL0ToTask = (turnId: string) => {
    const newTaskId = `T-${Math.floor(220 + Math.random() * 70)}`
    const targetTurn = turns.find((item) => item.id === turnId)
    setL0TurnOverrides((prev) => ({
      ...prev,
      [turnId]: { ...prev[turnId], promotedTaskId: newTaskId },
    }))
    if (activeProject && targetTurn) {
      setLocalDelegations((prev) => [
        buildPromotedTaskFromTurn(newTaskId, activeProject, targetTurn.userText),
        ...prev,
      ])
    }
    input.onToast(t("nextGenPreview.chat.l0Promoted", { id: newTaskId }))
  }

  const handleCreateBot = (draft: {
    name: string
    roleTitle: string
    summary: string
    boundProjectId: string | null
    patrolSchedule: string
  }) => {
    const proj = projectsWithUnread.find((p) => p.id === draft.boundProjectId)
    const newBot = buildNewPreviewBot(draft, proj)
    setBots((prev) => [newBot, ...prev])
    setSelectedBotId(newBot.id)
    setCreatingBot(false)
    input.onToast(`${newBot.name} 已启用`)
  }

  const handleCreateGroup = ({ name, projectId }: { name: string; projectId: string }) => {
    const proj = projectsWithUnread.find((p) => p.id === projectId) ?? projectsWithUnread[0]
    const created = buildNewPreviewGroup(name, proj, bots[0])
    setGroups((prev) => [created, ...prev])
    setSelectedGroupId(created.id)
    setPrimaryNav("group")
    setGroupTab("chat")
  }

  const handleCreateTask = ({ title, contractSummary }: { title: string; contractSummary: string }) => {
    if (!activeProject) return
    const created = buildNewPreviewTask(activeProject, title, contractSummary)
    setLocalDelegations((prev) => [created, ...prev])
    input.onToast(`${created.id} 已加入待启动`)
  }

  const handleSendGroupMessage = (groupId: string, content: string) => {
    setGroups((prev) =>
      prev.map((g) =>
        g.id === groupId
          ? {
              ...g,
              messages: [
                ...g.messages,
                {
                  id: `gm-${Date.now()}`,
                  senderName: "我",
                  senderKind: "human",
                  senderRole: "项目负责人",
                  timestamp: new Date().toTimeString().slice(0, 5),
                  content,
                },
              ],
            }
          : g,
      ),
    )
  }

  return {
    baseData,
    projectsWithUnread,
    delegations,
    decisions,
    decisionsById,
    bots,
    groups,
    trustGrants,
    hostAcceptEnabled,
    setHostAcceptEnabled,
    setTrustGrants,
    setBots,
    sidebarOpen,
    setSidebarOpen,
    primaryNav,
    setPrimaryNav,
    railTab,
    setRailTab,
    selectedSessionId,
    projectTab,
    setProjectTab,
    selectedBotId,
    setSelectedBotId,
    creatingBot,
    setCreatingBot,
    selectedGroupId,
    setSelectedGroupId,
    groupTab,
    setGroupTab,
    composerDraft,
    setComposerDraft,
    drawerOpen,
    setDrawerOpen,
    handleCloseDrawer,
    drawerTab,
    setDrawerTab,
    drawerArtifacts,
    activeEvidenceId,
    setActiveEvidenceId,
    drawerDiffFiles,
    selectedTaskId,
    selectedTask,
    fullscreenArtifact,
    setFullscreenArtifact,
    editingSyncProject,
    setEditingSyncProjectId,
    createGroupOpen,
    setCreateGroupOpen,
    createTaskOpen,
    setCreateTaskOpen,
    healthAlerts,
    pendingDecisionCount,
    activeProject,
    activeBot,
    activeGroup,
    activeSessionTurns,
    openEvidenceInDrawer,
    openCodeDiffInDrawer,
    openTaskInDrawer,
    centers,
    handleApproveDecision,
    handleRejectDecision,
    handleFlywheelRework,
    handleSendChat,
    handleSelectProjectSession,
    handleCreateSession,
    handleSaveProjectSync,
    handleReconnectSource,
    handleUndoL0Edit,
    handlePromoteL0ToTask,
    handleCreateBot,
    handleCreateGroup,
    handleCreateTask,
    handleSendGroupMessage,
  }
}
