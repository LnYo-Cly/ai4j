import type { DesktopDaemonClient } from "@/api/client"
import i18n from "@/i18n"
import type { HarnessOverview, ProviderConfigSnapshot, RemoteNodeConnection, SessionSnapshot } from "@/types"

export type HarnessNavId =
  | "overview" | "center" | "work" | "live" | "approvals"
  | "ledger" | "duty" | "agentSquad" | "providers" | "presets" | "topology" | "docsync" | "system"

const VERTICAL_PAIRS: Record<string, [string, string]> = {
  coding: ["研发", "Coding"], standard: ["研发", "Coding"], fix: ["修复", "Fix"],
  docs: ["文档", "Docs"], work: ["工作", "Work"], chore: ["工程", "Chore"],
  "software/coding": ["软件研发", "Software Coding"], "office/collab": ["协同办公", "Office Collaboration"],
  research: ["调研", "Research"], ops: ["运维", "Ops"], support: ["支持", "Support"],
  finance: ["风控", "Finance"], writing: ["写作", "Writing"], data: ["数据", "Data"], general: ["通用", "General"],
}

export const VERTICAL_LABELS: Record<string, string> = Object.fromEntries(
  Object.entries(VERTICAL_PAIRS).map(([k, [zh]]) => [k, zh]),
)

export function formatVerticalLabel(key?: string | null): string {
  const k = key || "general"
  const pair = VERTICAL_PAIRS[k]
  return pair ? pair[i18n.language?.startsWith("en") ? 1 : 0] : k
}

const CAPABILITY_ZH: Record<string, string> = {
  steer: "在线纠偏", resume: "断点续跑", streamingoutput: "流式输出", streaming: "流式输出",
  independentsandbox: "独立沙箱", sandbox: "沙箱隔离", modelselection: "模型切换",
  commandinterception: "命令拦截", permissionvocabulary: "权限分级", configurationisolation: "配置隔离",
  structuredoutput: "结构化输出", tooluse: "工具调用", tools: "工具调用", subagents: "子智能体",
  subagent: "子智能体", fileediting: "文件编辑", fileops: "文件操作", shellexecution: "终端执行",
  shell: "终端执行", workspaceaware: "工作区感知", mcp: "MCP 协议", acp: "ACP 协议", a2a: "A2A 协议",
  gitworktree: "Worktree 隔离", sessionpersistence: "会话持久化", sessionresume: "会话恢复",
  tokenusage: "用量统计", vision: "视觉理解", websearch: "联网检索", planmode: "规划模式",
  approvalhooks: "审批钩子", customprompts: "自定义指令", multiturn: "多轮对话",
  backgroundexecution: "后台执行", contextcompaction: "上下文压缩", diffpreview: "差异预览",
  codesearch: "代码检索", authentication: "身份认证", effort: "推理强度", reasoningeffort: "推理强度",
  reasoning: "深度推理", hooks: "生命周期钩子", interrupt: "运行中断", cancel: "取消执行",
  attachments: "附件输入",
}

const humanizeCap = (raw: string) =>
  raw.replace(/^runtime:/i, "").replace(/([a-z0-9])([A-Z])/g, "$1 $2").replace(/[_-]+/g, " ")

export function formatCapabilityLabel(cap: string): string {
  const trimmed = cap.trim()
  if (!trimmed) return trimmed
  if (i18n.language?.startsWith("en")) return humanizeCap(trimmed).replace(/\b\w/g, (c) => c.toUpperCase())
  return CAPABILITY_ZH[trimmed.toLowerCase()] || humanizeCap(trimmed)
}

export function formatShortId(rawId: string): string {
  return `#${rawId.replace(/^(task|work|exec|sub|dec|esc)_/i, "").slice(0, 8)}`
}

export function formatProfileChip(raw: string): string {
  const parts = raw.split(/[·/]/u).map((p) => p.trim()).filter(Boolean)
  return parts.length === 2 && parts[0].toLowerCase() === parts[1].toLowerCase() ? parts[0] : parts.join(" / ") || raw
}

type StatusVariant = "default" | "blue" | "emerald" | "amber" | "rose" | "violet"
const STATUS_MAP: Record<string, [string, StatusVariant, string]> = {
  ACTIVE: ["common.inProgress", "blue", "bg-blue-500"],
  IN_REVIEW: ["common.inReview", "amber", "bg-amber-500"],
  DONE: ["common.completed", "emerald", "bg-emerald-500"],
  BLOCKED: ["common.blocked", "rose", "bg-rose-500"],
  WAITING: ["common.waiting", "violet", "bg-violet-500"],
  CANCELLED: ["common.cancelled", "default", "bg-zinc-400"],
}

export function statusMeta(status: string): { label: string; variant: StatusVariant; dot: string } {
  const [key, variant, dot] = STATUS_MAP[status] ?? ["common.planned", "default", "bg-zinc-400"]
  return { label: i18n.t(key), variant, dot }
}

const HEALTH_META: Record<string, [string, string]> = {
  ready: ["bg-emerald-500", "common.ready"], online: ["bg-emerald-500", "common.ready"],
  partial: ["bg-amber-400", "common.partial"], unknown: ["bg-amber-400", "common.unknown"],
  offline: ["bg-rose-500", "common.offline"], error: ["bg-rose-500", "common.offline"], unavailable: ["bg-rose-500", "common.offline"],
}

export const healthDot = (health: string): string => HEALTH_META[health]?.[0] ?? "bg-rose-500"
export const healthLabel = (health?: string | null): string => i18n.t(HEALTH_META[(health || "").toLowerCase()]?.[1] ?? "common.unknown")

const ACTIVITY_KEYS: Record<string, string> = {
  running: "common.running", active: "common.running", in_progress: "common.running",
  completed: "common.completed", succeeded: "common.completed", done: "common.completed",
  failed: "common.failed", error: "common.failed",
  waiting: "common.waiting", pending: "common.waiting", cancelled: "common.cancelled",
}

export const activityStatusLabel = (status?: string | null): string => i18n.t(ACTIVITY_KEYS[(status || "").toLowerCase()] ?? "common.ready")

export const formatShortVersion = (raw?: string | null): string | null =>
  raw ? (raw.match(/\d+\.\d+(?:\.\d+)?(?:-[\w.-]+)?/)?.[0] ?? (raw.split(" ")[0] || raw)) : null

export interface HarnessSubViewContext {
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  activeNodeId: string
  workspaceName?: string
  providerConfig?: ProviderConfigSnapshot | null
  activeModel?: string
  activeRuntimeId?: string | null
  activeRuntimeModel?: string | null
  busyAction: string | null
  runAction: (key: string, fn: () => Promise<void>, successMsg?: string) => Promise<void>
  onSessionSnapshot?: (snap: SessionSnapshot) => void
  onRefreshOverview?: () => Promise<void> | void
  onNavigate: (nav: HarnessNavId, opts?: { taskId?: string; agentId?: string; workSubTab?: "board" | "list" | "works" | "todos" | "progress" }) => void
  onSwitchToHarnessChat: (taskPrompt?: string) => void
  onOpenModels?: () => void
  onOpenAgents?: () => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDiff?: boolean }) => void
  onOpenInLivePreview?: (target: string) => void
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void> | void
  onOpenRuntimeModal: (prefill?: { runtimeType?: "ai4j-sdk" | "acp" | "a2a"; name?: string; command?: string; args?: string }) => void
  onOpenNodeModal: () => void
  onToast: (msg: string) => void
}
