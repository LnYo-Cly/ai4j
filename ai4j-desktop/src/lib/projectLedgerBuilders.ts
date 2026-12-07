import type {
  DelegationView,
  PreviewBotRecord,
  PreviewConversationTurn,
  PreviewGroupChat,
  PreviewProjectRecord,
  TrustGrantRecord,
} from "@/types/nextGenPreview"

export function buildLocalPreviewTurn(
  project: PreviewProjectRecord,
  sessionId: string,
  text: string,
): PreviewConversationTurn {
  return {
    id: `turn-${Date.now()}`,
    projectId: project.id,
    sessionId,
    userText: text,
    timestamp: new Date().toTimeString().slice(0, 5),
    completed: false,
    stepCount: 3,
    durationSec: 2,
    thinkingSummary: "已接收需求并记录至当前项目会话上下文；执行与校验过程默认折叠。",
    actionRail: [
      { kind: "read", label: `读取项目上下文 (${project.name})`, detail: "校验当前分支与契约" },
      { kind: "verify", label: "记录目标到当前会话", detail: "准备下一步执行或派发" },
    ],
    conclusion: `已记录你的目标：「${text}」。后续执行轨迹将保持折叠，关键证据与拍板卡会直接呈现在此。`,
  }
}

export function buildPromotedTaskFromTurn(
  taskId: string,
  project: PreviewProjectRecord,
  userText: string,
): DelegationView {
  return {
    id: taskId,
    projectId: project.id,
    projectName: project.name,
    title: userText.slice(0, 48),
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
    contractSummary: userText,
    reviewSummary: "由 L0 轻量直改升级为正式契约任务。",
    evidenceArtifacts: [],
    diffFiles: [],
  }
}

export function buildNewPreviewTask(
  project: PreviewProjectRecord,
  title: string,
  contractSummary: string,
): DelegationView {
  return {
    id: `T-${Math.floor(230 + Math.random() * 60)}`,
    projectId: project.id,
    projectName: project.name,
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
}

export function buildNewPreviewBot(
  draft: {
    name: string
    roleTitle: string
    summary: string
    boundProjectId: string | null
    patrolSchedule: string
  },
  boundProject: PreviewProjectRecord | undefined,
): PreviewBotRecord {
  return {
    id: `bot-${Date.now()}`,
    name: draft.name,
    roleTitle: draft.roleTitle,
    summary: draft.summary,
    boundProjectId: boundProject ? boundProject.id : null,
    boundProjectName: boundProject ? boundProject.name : null,
    sleepState: "sleeping_0_token",
    patrolSchedule: draft.patrolSchedule,
    dreamEnabled: false,
    quietHours: "23:00 – 08:00",
    feishuBound: false,
    dailyBudgetUsd: 5,
    spentTodayUsd: 0,
    trustSummary: boundProject ? "仅限单项目只读沙箱，写操作必经审批" : "个人私有作用域",
    agentJsonPreview: JSON.stringify(
      { schema: "agent-declaration/v1", name: draft.name, boundProject: boundProject?.name ?? null },
      null,
      2,
    ),
    recentActivity: [
      { id: `act-${Date.now()}`, time: "刚刚", summary: "Bot 已上线并进入 0-token 休眠" },
    ],
  }
}

export function buildNewPreviewGroup(
  name: string,
  project: PreviewProjectRecord | undefined,
  defaultBot: PreviewBotRecord | undefined,
): PreviewGroupChat {
  return {
    id: `grp-${Date.now()}`,
    name,
    description: `${project?.name ?? ""} 跨团队人 + Bot 协同群`,
    projectId: project?.id ?? "",
    projectName: project?.name ?? "",
    members: [
      { id: "m-me", name: "我", kind: "human", role: "群主", online: true },
      ...(defaultBot
        ? [{ id: defaultBot.id, name: defaultBot.name, kind: "bot" as const, role: "项目 Bot", online: true }]
        : []),
    ],
    messages: [],
    linkedTaskIds: [],
  }
}

export function upsertPeerTrustGrant(
  prev: TrustGrantRecord[],
  req: { requesterName: string; requesterBot: string; targetProjectName: string },
): TrustGrantRecord[] {
  if (prev.some((g) => g.peerBot === req.requesterBot)) {
    return prev.map((g) =>
      g.peerBot === req.requesterBot ? { ...g, readOnlyAutoAllow: true } : g,
    )
  }
  return [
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
  ]
}
