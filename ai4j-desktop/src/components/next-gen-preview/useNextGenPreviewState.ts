import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  aggregateProjectWorkspace,
  computeSourceHealthAlerts,
} from "@/lib/projectLedgerSource"
import type { ChatTurn, HarnessOverview, SessionListItem, SessionSnapshot } from "@/types"
import type {
  DecisionEnvelope,
  DelegationView,
  NextGenGroupTab,
  NextGenPrimaryNav,
  NextGenProjectTab,
  NextGenRailTab,
  NextGenRightTab,
  PreviewBotRecord,
  PreviewConversationTurn,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
  PreviewGroupChat,
  PreviewProjectRecord,
  ProjectSyncBinding,
  TrustGrantRecord,
} from "@/types/nextGenPreview"

export interface UseNextGenPreviewStateInput {
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  sessions: SessionListItem[]
  activeSessionId: string | null
  liveTurns: ChatTurn[]
  harnessOverview: HarnessOverview | null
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

  const [projects, setProjects] = useState<PreviewProjectRecord[]>(baseData.projects)
  const [delegations, setDelegations] = useState<DelegationView[]>(baseData.delegations)
  const [decisions, setDecisions] = useState<DecisionEnvelope[]>(baseData.decisions)
  const [turns, setTurns] = useState<PreviewConversationTurn[]>(baseData.turns)
  const [bots, setBots] = useState<PreviewBotRecord[]>(baseData.bots)
  const [groups, setGroups] = useState<PreviewGroupChat[]>(baseData.groups)
  const [trustGrants, setTrustGrants] = useState<TrustGrantRecord[]>(baseData.trustGrants)
  const [hostAcceptEnabled, setHostAcceptEnabled] = useState(true)

  useEffect(() => {
    setProjects((prev) => {
      const overrides = new Map(prev.map((p) => [p.id, p.sync]))
      return baseData.projects.map((p) => ({
        ...p,
        sync: overrides.get(p.id) ?? p.sync,
      }))
    })
  }, [baseData.projects])

  const defaultProject =
    input.liveTurns.length > 0
      ? baseData.projects[0]
      : (baseData.projects.find((p) => p.id === "proj-payment-core") ?? baseData.projects[0])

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
  const [drawerTab, setDrawerTab] = useState<NextGenRightTab>("evidence")
  const [drawerArtifacts, setDrawerArtifacts] = useState<PreviewEvidenceArtifact[]>([])
  const [activeEvidenceId, setActiveEvidenceId] = useState<string | null>(null)
  const [drawerDiffFiles, setDrawerDiffFiles] = useState<PreviewDiffFile[]>([])
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(null)
  const [fullscreenArtifact, setFullscreenArtifact] = useState<PreviewEvidenceArtifact | null>(null)
  const [editingSyncProjectId, setEditingSyncProjectId] = useState<string | null>(null)
  const [createGroupOpen, setCreateGroupOpen] = useState(false)
  const [createTaskOpen, setCreateTaskOpen] = useState(false)

  const healthAlerts = useMemo(() => computeSourceHealthAlerts(projects), [projects])
  const pendingDecisionCount = useMemo(
    () => decisions.filter((d) => d.status === "pending").length,
    [decisions],
  )
  const decisionsById = useMemo(() => {
    const map: Record<string, DecisionEnvelope> = {}
    for (const d of decisions) map[d.id] = d
    return map
  }, [decisions])

  const projectsWithUnread = useMemo(
    () =>
      projects.map((p) => ({
        ...p,
        unreadDecisions: decisions.filter((d) => d.projectId === p.id && d.status === "pending")
          .length,
      })),
    [projects, decisions],
  )

  const activeProject =
    projectsWithUnread.find((p) => p.id === selectedProjectId) ?? projectsWithUnread[0] ?? null
  const activeBot = bots.find((b) => b.id === selectedBotId) ?? null
  const activeGroup = groups.find((g) => g.id === selectedGroupId) ?? null
  const selectedTask = delegations.find((d) => d.id === selectedTaskId) ?? null
  const editingSyncProject = projects.find((p) => p.id === editingSyncProjectId) ?? null

  const activeSessionTurns = useMemo(
    () =>
      turns.filter(
        (turn) =>
          turn.projectId === (activeProject?.id ?? "") &&
          (!selectedSessionId || turn.sessionId === selectedSessionId),
      ),
    [turns, activeProject?.id, selectedSessionId],
  )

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
    setDrawerTab("code")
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

  const handleApproveDecision = (
    decision: DecisionEnvelope,
    opts?: { autoAllowPeerReadOnly?: boolean },
  ) => {
    setDecisions((prev) =>
      prev.map((d) => (d.id === decision.id ? { ...d, status: "approved" } : d)),
    )
    if (decision.taskId) {
      setDelegations((prev) =>
        prev.map((task) =>
          task.id === decision.taskId
            ? {
                ...task,
                status: decision.kind === "premise_challenge" ? "active" : "done",
                premiseChallenge: null,
              }
            : task,
        ),
      )
    }
    if (decision.kind === "peer_trust" && opts?.autoAllowPeerReadOnly && decision.peerRequest) {
      const req = decision.peerRequest
      setTrustGrants((prev) =>
        prev.some((g) => g.peerBot === req.requesterBot)
          ? prev.map((g) =>
              g.peerBot === req.requesterBot ? { ...g, readOnlyAutoAllow: true } : g,
            )
          : [
              {
                id: `grant-${Date.now()}`,
                peerName: req.requesterName,
                peerBot: req.requesterBot,
                projectName: req.targetProjectName,
                readOnlyAutoAllow: true,
                writePolicy: "always_ask",
                lastUsedAt: "刚刚",
              },
              ...prev,
            ],
      )
    }
    input.onToast(`${t("nextGenPreview.evidenceCard.approvedBadge")} · ${decision.title}`)
  }

  const handleRejectDecision = (decision: DecisionEnvelope) => {
    setDecisions((prev) =>
      prev.map((d) => (d.id === decision.id ? { ...d, status: "rejected" } : d)),
    )
    input.onToast(`${t("nextGenPreview.evidenceCard.rejectedBadge")} · ${decision.title}`)
  }

  const handleFlywheelRework = (decision: DecisionEnvelope) => {
    setDecisions((prev) =>
      prev.map((d) => (d.id === decision.id ? { ...d, status: "rework_requested" } : d)),
    )
    if (decision.taskId) {
      setDelegations((prev) =>
        prev.map((task) => (task.id === decision.taskId ? { ...task, status: "active" } : task)),
      )
    }
    const targetProject = projects.find((p) => p.id === decision.projectId) ?? activeProject
    if (targetProject) {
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
    if (activeProject.live) void input.onSendLiveMessage(text)
    const sid = selectedSessionId || activeProject.sessions[0]?.sessionId || "sess-main"
    const newTurn: PreviewConversationTurn = {
      id: `turn-${Date.now()}`,
      projectId: activeProject.id,
      sessionId: sid,
      userText: text,
      timestamp: new Date().toTimeString().slice(0, 5),
      completed: false,
      stepCount: 3,
      durationSec: 2,
      thinkingSummary: "已接收需求并记录至当前项目会话上下文；执行与校验过程默认折叠。",
      actionRail: [
        { kind: "read", label: `读取项目上下文 (${activeProject.name})`, detail: "校验当前分支与契约" },
        { kind: "verify", label: "记录目标到当前会话", detail: "准备下一步执行或派发" },
      ],
      conclusion: `已记录你的目标：「${text}」。后续执行轨迹将保持折叠，关键证据与拍板卡会直接呈现在此。`,
    }
    setTurns((prev) => [
      ...prev.map((item) =>
        item.projectId === activeProject.id && item.sessionId === sid
          ? { ...item, completed: true }
          : item,
      ),
      newTurn,
    ])
  }

  const handleSelectProjectSession = (projId: string, sessId: string) => {
    const proj = projects.find((p) => p.id === projId)
    if (proj?.live && proj.path && proj.path !== input.activeWorkspacePath) {
      void input.onSwitchWorkspace(proj.path)
    }
    const sess = proj?.sessions.find((s) => s.sessionId === sessId)
    if (sess?.live) void input.onResumeSession(sess.sessionId)
    setSelectedProjectId(projId)
    setSelectedSessionId(sessId)
    setPrimaryNav("project")
    setCreatingBot(false)
  }

  const handleCreateSession = (projectId: string) => {
    const target = projects.find((p) => p.id === projectId)
    if (target?.live) void input.onNewSession()
    const sid = `sess-${Date.now()}`
    setProjects((prev) =>
      prev.map((p) =>
        p.id === projectId
          ? {
              ...p,
              sessions: [
                {
                  sessionId: sid,
                  projectId,
                  title: `${t("nextGenPreview.nav.newSession")} ${p.sessions.length + 1}`,
                  updatedAt: "刚刚",
                  active: true,
                },
                ...p.sessions.map((s) => ({ ...s, active: false })),
              ],
            }
          : p,
      ),
    )
    setSelectedProjectId(projectId)
    setSelectedSessionId(sid)
    setPrimaryNav("project")
    setProjectTab("chat")
  }

  const handleSaveProjectSync = (projId: string, nextSync: ProjectSyncBinding) => {
    setProjects((prev) => prev.map((p) => (p.id === projId ? { ...p, sync: nextSync } : p)))
    input.onToast(t("nextGenPreview.modals.save"))
  }

  const handleReconnectSource = (sourceId: string) => {
    setProjects((prev) =>
      prev.map((p) =>
        `${p.sync.hubUrl}|${p.sync.health}` === sourceId
          ? { ...p, sync: { ...p.sync, health: "online", healthDetail: undefined } }
          : p,
      ),
    )
    input.onToast(t("nextGenPreview.header.syncHubOnline"))
  }

  const handleUndoL0Edit = (turnId: string) => {
    setTurns((prev) =>
      prev.map((turn) =>
        turn.id === turnId && turn.l0QuickEdit
          ? { ...turn, l0QuickEdit: { ...turn.l0QuickEdit, undone: true } }
          : turn,
      ),
    )
    input.onToast(t("nextGenPreview.chat.l0Undone"))
  }

  const handlePromoteL0ToTask = (turnId: string) => {
    const newTaskId = `T-${Math.floor(220 + Math.random() * 70)}`
    const targetTurn = turns.find((item) => item.id === turnId)
    setTurns((prev) =>
      prev.map((turn) =>
        turn.id === turnId && turn.l0QuickEdit
          ? { ...turn, l0QuickEdit: { ...turn.l0QuickEdit, promotedTaskId: newTaskId } }
          : turn,
      ),
    )
    if (activeProject && targetTurn) {
      setDelegations((prev) => [
        {
          id: newTaskId,
          projectId: activeProject.id,
          projectName: activeProject.name,
          title: targetTurn.userText.slice(0, 48),
          status: "planned",
          ownership: "mine",
          accountableCeo: "我 (Main CEO)",
          executorIdentity: "未分配",
          executorRuntime: "待启动",
          updatedAt: "刚刚",
          commitsCount: 0,
          changedFilesCount: 1,
          testsPassed: 0,
          testsTotal: 0,
          contractSummary: targetTurn.userText,
          reviewSummary: "由 L0 轻量直改升级为正式契约任务。",
          evidenceArtifacts: [],
          diffFiles: [],
        },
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
    const proj = projects.find((p) => p.id === draft.boundProjectId)
    const newBot: PreviewBotRecord = {
      id: `bot-${Date.now()}`,
      name: draft.name,
      roleTitle: draft.roleTitle,
      summary: draft.summary,
      boundProjectId: proj ? proj.id : null,
      boundProjectName: proj ? proj.name : null,
      sleepState: "sleeping_0_token",
      patrolSchedule: draft.patrolSchedule,
      dreamEnabled: false,
      quietHours: "23:00 – 08:00",
      feishuBound: false,
      dailyBudgetUsd: 5,
      spentTodayUsd: 0,
      trustSummary: proj ? "仅限单项目只读沙箱，写操作必经审批" : "个人私有作用域",
      agentJsonPreview: JSON.stringify(
        { schema: "agent-declaration/v1", name: draft.name, boundProject: proj?.name ?? null },
        null,
        2,
      ),
      recentActivity: [
        { id: `act-${Date.now()}`, time: "刚刚", summary: "Bot 已上线并进入 0-token 休眠" },
      ],
    }
    setBots((prev) => [newBot, ...prev])
    setSelectedBotId(newBot.id)
    setCreatingBot(false)
    input.onToast(`${newBot.name} 已启用`)
  }

  const handleCreateGroup = ({ name, projectId }: { name: string; projectId: string }) => {
    const proj = projects.find((p) => p.id === projectId) ?? projects[0]
    const created: PreviewGroupChat = {
      id: `grp-${Date.now()}`,
      name,
      description: `${proj?.name ?? ""} 跨团队人 + Bot 协同群`,
      projectId: proj?.id ?? "",
      projectName: proj?.name ?? "",
      members: [
        { id: "m-me", name: "我", kind: "human", role: "群主", online: true },
        ...(bots[0]
          ? [{ id: bots[0].id, name: bots[0].name, kind: "bot" as const, role: "项目 Bot", online: true }]
          : []),
      ],
      messages: [],
      linkedTaskIds: [],
    }
    setGroups((prev) => [created, ...prev])
    setSelectedGroupId(created.id)
    setPrimaryNav("group")
    setGroupTab("chat")
  }

  const handleCreateTask = ({ title, contractSummary }: { title: string; contractSummary: string }) => {
    if (!activeProject) return
    const created: DelegationView = {
      id: `T-${Math.floor(230 + Math.random() * 60)}`,
      projectId: activeProject.id,
      projectName: activeProject.name,
      title,
      status: "planned",
      ownership: "mine",
      accountableCeo: "我 (Main CEO)",
      executorIdentity: "未分配",
      executorRuntime: "待启动",
      updatedAt: "刚刚",
      commitsCount: 0,
      changedFilesCount: 0,
      testsPassed: 0,
      testsTotal: 0,
      contractSummary,
      reviewSummary: "尚未启动。",
      evidenceArtifacts: [],
      diffFiles: [],
    }
    setDelegations((prev) => [created, ...prev])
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
