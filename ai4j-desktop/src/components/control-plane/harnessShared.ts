import type { DesktopDaemonClient } from "@/api/client"
import i18n from "@/i18n"
import type { HarnessOverview, ProviderConfigSnapshot, RemoteNodeConnection } from "@/types"

export type HarnessNavId =
  | "overview"
  | "center"
  | "work"
  | "live"
  | "approvals"
  | "ledger"
  | "agentSquad"
  | "providers"
  | "presets"
  | "system"

export const VERTICAL_LABELS: Record<string, string> = {
  coding: "研发",
  standard: "研发",
  fix: "修复",
  docs: "文档",
  work: "工作",
  chore: "工程",
  "software/coding": "软件研发",
  "office/collab": "协同办公",
  research: "调研",
  ops: "运维",
  support: "支持",
  finance: "风控",
  writing: "写作",
  data: "数据",
  general: "通用",
}

const VERTICAL_LABELS_EN: Record<string, string> = {
  coding: "Coding",
  standard: "Coding",
  fix: "Fix",
  docs: "Docs",
  work: "Work",
  chore: "Chore",
  "software/coding": "Software Coding",
  "office/collab": "Office Collaboration",
  research: "Research",
  ops: "Ops",
  support: "Support",
  finance: "Finance",
  writing: "Writing",
  data: "Data",
  general: "General",
}

export function formatVerticalLabel(key?: string | null): string {
  const k = key || "general"
  if (i18n.language?.startsWith("en")) {
    return VERTICAL_LABELS_EN[k] || k
  }
  return VERTICAL_LABELS[k] || k
}

const CAPABILITY_LABELS_ZH: Record<string, string> = {
  steer: "在线纠偏",
  resume: "断点续跑",
  streamingOutput: "流式输出",
  streaming: "流式输出",
  independentSandbox: "独立沙箱",
  sandbox: "沙箱隔离",
  modelSelection: "模型切换",
  commandInterception: "命令拦截",
  permissionVocabulary: "权限分级",
  configurationIsolation: "配置隔离",
  structuredOutput: "结构化输出",
  toolUse: "工具调用",
  tools: "工具调用",
  subagents: "子智能体",
  subagent: "子智能体",
  fileEditing: "文件编辑",
  fileOps: "文件操作",
  shellExecution: "终端执行",
  shell: "终端执行",
  workspaceAware: "工作区感知",
  mcp: "MCP 协议",
  acp: "ACP 协议",
  a2a: "A2A 协议",
  gitWorktree: "Worktree 隔离",
  sessionPersistence: "会话持久化",
  sessionResume: "会话恢复",
  tokenUsage: "用量统计",
  costTracking: "成本统计",
  vision: "视觉理解",
  webSearch: "联网检索",
  planMode: "规划模式",
  approvalHooks: "审批钩子",
  customPrompts: "自定义指令",
  multiTurn: "多轮对话",
  backgroundExecution: "后台执行",
  contextCompaction: "上下文压缩",
  diffPreview: "差异预览",
  codeSearch: "代码检索",
  authentication: "身份认证",
  effort: "推理强度",
  reasoningEffort: "推理强度",
  reasoning: "深度推理",
  hooks: "生命周期钩子",
  interrupt: "运行中断",
  cancel: "取消执行",
  attachments: "附件输入",
}

export function formatCapabilityLabel(cap: string): string {
  const trimmed = cap.trim()
  if (!trimmed) return trimmed
  if (i18n.language?.startsWith("en")) {
    return trimmed
      .replace(/^runtime:/i, "")
      .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
      .replace(/[_-]+/g, " ")
      .replace(/\b\w/g, (c) => c.toUpperCase())
  }
  if (CAPABILITY_LABELS_ZH[trimmed]) return CAPABILITY_LABELS_ZH[trimmed]
  const lower = trimmed.toLowerCase()
  for (const [k, v] of Object.entries(CAPABILITY_LABELS_ZH)) {
    if (k.toLowerCase() === lower) return v
  }
  return trimmed
    .replace(/^runtime:/i, "")
    .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
    .replace(/[_-]+/g, " ")
}

export function formatShortId(rawId: string): string {
  const clean = rawId.replace(/^(task|work|exec|sub|dec|esc)_/i, "")
  return `#${clean.slice(0, 8)}`
}

export function formatProfileChip(raw: string): string {
  const parts = raw
    .split("·")
    .map((p) => p.trim())
    .filter(Boolean)
  if (parts.length === 2 && parts[0].toLowerCase() === parts[1].toLowerCase()) {
    return parts[0]
  }
  return parts.join(" · ") || raw
}

export function statusMeta(status: string): {
  label: string
  variant: "default" | "blue" | "emerald" | "amber" | "rose" | "violet"
  dot: string
} {
  switch (status) {
    case "ACTIVE":
      return { label: i18n.t("common.inProgress"), variant: "blue", dot: "bg-blue-500" }
    case "IN_REVIEW":
      return { label: i18n.t("common.inReview"), variant: "amber", dot: "bg-amber-500" }
    case "DONE":
      return { label: i18n.t("common.completed"), variant: "emerald", dot: "bg-emerald-500" }
    case "BLOCKED":
      return { label: i18n.t("common.blocked"), variant: "rose", dot: "bg-rose-500" }
    case "WAITING":
      return { label: i18n.t("common.waiting"), variant: "violet", dot: "bg-violet-500" }
    case "CANCELLED":
      return { label: i18n.t("common.cancelled"), variant: "default", dot: "bg-zinc-400" }
    default:
      return { label: i18n.t("common.planned"), variant: "default", dot: "bg-zinc-400" }
  }
}

export function healthDot(health: string): string {
  if (health === "ready" || health === "online") return "bg-emerald-500"
  if (health === "partial" || health === "unknown") return "bg-amber-400"
  return "bg-rose-500"
}

export function healthLabel(health?: string | null): string {
  const h = (health || "").toLowerCase()
  if (h === "ready" || h === "online") return i18n.t("common.ready")
  if (h === "partial") return i18n.t("common.partial")
  if (h === "offline" || h === "error" || h === "unavailable") return i18n.t("common.offline")
  return i18n.t("common.unknown")
}

export function activityStatusLabel(status?: string | null): string {
  const s = (status || "").toLowerCase()
  if (s === "running" || s === "active" || s === "in_progress") return i18n.t("common.running")
  if (s === "completed" || s === "succeeded" || s === "done") return i18n.t("common.completed")
  if (s === "failed" || s === "error") return i18n.t("common.failed")
  if (s === "waiting" || s === "pending") return i18n.t("common.waiting")
  if (s === "cancelled") return i18n.t("common.cancelled")
  return i18n.t("common.ready")
}

export function formatShortVersion(raw?: string | null): string | null {
  if (!raw) return null
  const match = raw.match(/\d+\.\d+(?:\.\d+)?(?:-[\w.-]+)?/)
  if (match) return match[0]
  return raw.split(" ")[0] || raw
}

export interface HarnessSubViewContext {
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  activeNodeId: string
  workspaceName?: string
  providerConfig?: ProviderConfigSnapshot | null
  activeModel?: string
  busyAction: string | null
  runAction: (key: string, fn: () => Promise<void>, successMsg?: string) => Promise<void>
  onNavigate: (
    nav: HarnessNavId,
    opts?: {
      taskId?: string
      agentId?: string
      workSubTab?: "board" | "list" | "works" | "todos" | "progress"
    },
  ) => void
  onSwitchToHarnessChat: (taskPrompt?: string) => void
  onOpenModels?: () => void
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; preferDiff?: boolean },
  ) => void
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void> | void
  onOpenRuntimeModal: (prefill?: {
    runtimeType?: "ai4j-sdk" | "acp" | "a2a"
    name?: string
    command?: string
    args?: string
  }) => void
  onOpenNodeModal: () => void
  onToast: (msg: string) => void
}
