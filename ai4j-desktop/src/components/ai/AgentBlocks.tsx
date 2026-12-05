import {
  Bot,
  Brain,
  Check,
  ChevronRight,
  ChevronUp,
  Code2,
  Columns2,
  Copy,
  Cpu,
  ExternalLink,
  FileText,
  Layers,
  Loader2,
  Rows2,
  ShieldCheck,
  Sparkles,
  Terminal,
  Users,
  WrapText,
  Wrench,
  XCircle,
} from "lucide-react"
import { useMemo, useState } from "react"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { Shimmer } from "@/components/ai/Shimmer"
import { TodoToolCard } from "@/components/ai/TodoToolCard"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { isTodoToolVerb } from "@/lib/todoHelpers"
import { cn, formatDuration } from "@/lib/utils"
import { isWebToolVerb } from "@/lib/webSearchParser"
import type { ChatToolCall } from "@/types"

function firstLine(text: string, max = 140): string {
  const flat = text.replace(/\r/g, "").replace(/\s+/g, " ").trim()
  return flat.length <= max ? flat : `${flat.slice(0, max - 1)}…`
}

export type ChatProcessMode = "concise" | "standard" | "detailed" | "expanded"

export interface ParsedContextBlock {
  source: string
  body: string
  supersedes: boolean
}

/** Extracts `<context source="...">...</context>` blocks so they render as quiet collapsible panels. */
export function splitContextInjections(rawText: string): {
  contexts: ParsedContextBlock[]
  cleanText: string
} {
  if (!rawText || !rawText.includes("<context")) {
    return { contexts: [], cleanText: rawText }
  }
  const contexts: ParsedContextBlock[] = []
  const cleaned = rawText
    .replace(/<context(?:\s+source=["']([^"']+)["'])?[^>]*>([\s\S]*?)<\/context>/gi, (_m, src, inner) => {
      const source = String(src || "context").trim()
      const body = String(inner || "").trim()
      if (body) {
        const lower = source.toLowerCase()
        contexts.push({
          source,
          body,
          supersedes: lower.includes("time") || lower.includes("mode") || lower.includes("snapshot"),
        })
      }
      return ""
    })
    .replace(/<context(?:\s+source=["']([^"']+)["'])?[^>]*>([\s\S]*)$/i, (_m, src, inner) => {
      const source = String(src || "context").trim()
      const body = String(inner || "").trim()
      if (body) {
        const lower = source.toLowerCase()
        contexts.push({
          source,
          body: `${body}…`,
          supersedes: lower.includes("time") || lower.includes("mode") || lower.includes("snapshot"),
        })
      }
      return ""
    })
    .trim()
  return { contexts, cleanText: cleaned }
}

export function ContextInjectionBlock({
  block,
  defaultOpen = false,
}: {
  block: ParsedContextBlock
  defaultOpen?: boolean
}) {
  const [open, setOpen] = useState(defaultOpen)
  return (
    <div className="my-0.5">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="group flex w-full items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] text-zinc-500 transition-colors hover:bg-zinc-100/75 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-200 cursor-pointer"
      >
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        ) : (
          <ChevronRight className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        )}
        <Layers className="h-3.5 w-3.5 shrink-0 text-zinc-400/90" />
        <span className="shrink-0 font-medium text-zinc-500 dark:text-zinc-400">上下文注入</span>
        <span className="shrink-0 text-zinc-300 dark:text-zinc-600">·</span>
        <span className="truncate font-mono text-[12px] text-zinc-400 dark:text-zinc-500">{block.source}</span>
      </button>

      {open && (
        <div className="mt-1 mb-2 ml-5 rounded-xl bg-[#F7F8FA] px-3.5 py-2.5 text-[12px] leading-relaxed dark:bg-zinc-900/75">
          {block.supersedes && (
            <div className="mb-1 text-[11px] font-medium text-zinc-400 dark:text-zinc-500">取代先前的快照</div>
          )}
          <div className="mb-1 font-mono text-[11.5px] text-zinc-400 dark:text-zinc-500">{block.source}</div>
          <pre className="max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[12px] text-zinc-700 dark:text-zinc-300">
            {block.body}
          </pre>
        </div>
      )}
    </div>
  )
}

export function ReasoningBlock({
  text,
  streaming,
  processMode = "concise",
}: {
  text: string
  streaming?: boolean
  processMode?: ChatProcessMode
}) {
  const [open, setOpen] = useState(processMode === "expanded")
  if (!text.trim()) return null

  return (
    <div className="my-0.5">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="group flex w-full items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] text-zinc-500 transition-colors hover:bg-zinc-100/70 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800/50 dark:hover:text-zinc-200 cursor-pointer"
      >
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        ) : (
          <Brain
            className={cn(
              "h-3.5 w-3.5 shrink-0",
              streaming ? "animate-pulse text-blue-500" : "text-zinc-400",
            )}
          />
        )}
        {streaming ? (
          <>
            <Shimmer className="shrink-0 font-medium">思考中</Shimmer>
            <span className="shrink-0 text-zinc-300 dark:text-zinc-600">·</span>
            <Shimmer duration={2.4} className="min-w-0 flex-1 truncate">
              {firstLine(text, 160)}
            </Shimmer>
          </>
        ) : (
          <>
            <span className="shrink-0 font-medium text-zinc-500 dark:text-zinc-400">思考</span>
            <span className="shrink-0 text-zinc-300 dark:text-zinc-600">·</span>
            <span className="min-w-0 flex-1 truncate text-zinc-400 dark:text-zinc-500">
              {firstLine(text, 160)}
            </span>
          </>
        )}
      </button>
      {open && (
        <div className="mt-1 mb-2 ml-5 border-l-2 border-zinc-200/90 pl-3 text-[12.5px] leading-relaxed text-zinc-500 dark:border-zinc-700/80 dark:text-zinc-400">
          <MarkdownRenderer content={text} streaming={streaming} className="text-[12.5px] leading-relaxed text-zinc-500 dark:text-zinc-400 [&_p]:my-1 [&_strong]:font-semibold [&_strong]:text-zinc-700 dark:[&_strong]:text-zinc-200" />
        </div>
      )}
    </div>
  )
}

function localizedVerb(verb: string): string {
  const lower = (verb || "").toLowerCase()
  if (lower === "bash" || lower === "shell" || lower === "run_command") return "运行命令"
  if (lower === "read" || lower === "read_file") return "分析"
  if (lower === "write" || lower === "write_file") return "写入"
  if (lower === "edit" || lower === "edit_file" || lower === "apply_patch") return "编辑"
  if (lower === "grep" || lower === "search") return "检索"
  if (lower === "glob") return "查找文件"
  if (lower === "runcode" || lower === "run_code") return "执行脚本"
  if (lower === "skill") return "加载技能"
  if (lower === "jobstart") return "启动后台任务"
  if (lower === "joblist") return "查看后台任务"
  if (lower === "jobout") return "读取任务输出"
  if (lower === "jobkill") return "终止任务"
  if (lower === "webfetch" || lower === "web_fetch") return "抓取网页"
  if (lower === "websearch" || lower === "web_search") return "联网搜索"
  if (lower === "readimg" || lower === "read_image") return "读取图片"
  if (lower === "present") return "交付产物"
  if (lower === "worktree") return "Git 隔离树"
  if (lower === "exitplan") return "提交计划审阅"
  if (lower === "goal" || lower === "harnessgoal") return "更新目标"
  if (lower === "inspect") return "运行态自省"
  if (lower === "pluginmgr") return "插件管理"
  if (lower === "subagent" || lower === "agent_list") return "查看子智能体"
  if (lower === "teamrun") return "Team 小队"
  if (lower === "worker") return "派发 Worker"
  if (lower === "reviewer") return "独立评审"
  if (lower.startsWith("harness")) return verb
  return verb
}

function detectLanguage(path?: string): string {
  if (!path) return "diff"
  const ext = path.split(".").pop()?.toLowerCase() || ""
  const map: Record<string, string> = {
    java: "java",
    py: "python",
    ts: "typescript",
    tsx: "tsx",
    js: "javascript",
    jsx: "jsx",
    json: "json",
    md: "markdown",
    yml: "yaml",
    yaml: "yaml",
    xml: "xml",
    html: "html",
    css: "css",
    sh: "bash",
    ps1: "powershell",
    sql: "sql",
    go: "go",
    rs: "rust",
  }
  return map[ext] || "diff"
}

function FileTypeBadge({ path }: { path?: string }) {
  return <WorkspaceFileIcon fileName={path} className="h-3.5 w-3.5 shrink-0" />
}

function ToolIcon({ verb, target }: { verb: string; target?: string }) {
  const lower = (verb || "").toLowerCase()
  if (lower === "subagent" || lower === "agent_list") {
    return <Bot className="h-3.5 w-3.5 shrink-0 text-violet-500 dark:text-violet-400" />
  }
  if (lower === "teamrun") {
    return <Users className="h-3.5 w-3.5 shrink-0 text-blue-500 dark:text-blue-400" />
  }
  if (lower === "worker" || lower === "reviewer") {
    return <Cpu className="h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400" />
  }
  if (lower.startsWith("harness")) {
    return <ShieldCheck className="h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400" />
  }
  if (lower.includes("runcode") || lower.includes("run_code") || lower.includes("ptc")) {
    return <Code2 className="h-3.5 w-3.5 shrink-0 text-indigo-500 dark:text-indigo-400" />
  }
  if (lower.includes("bash") || lower.includes("shell") || lower.includes("run") || lower.includes("exec")) {
    return <Terminal className="h-3.5 w-3.5 shrink-0 text-zinc-400 dark:text-zinc-500" />
  }
  if (lower.includes("skill")) {
    return <Sparkles className="h-3.5 w-3.5 shrink-0 text-violet-500 dark:text-violet-400" />
  }
  if (lower.includes("read") || lower.includes("write") || lower.includes("edit") || lower.includes("patch")) {
    return target ? <FileTypeBadge path={target} /> : <FileText className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
  }
  return <Wrench className="h-3.5 w-3.5 shrink-0 text-zinc-400 dark:text-zinc-500" />
}

function parseJsonSafe(raw?: string): Record<string, unknown> | null {
  if (!raw) return null
  const trimmed = raw.trim()
  if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
  try {
    const parsed = JSON.parse(trimmed)
    return parsed && typeof parsed === "object" ? (parsed as Record<string, unknown>) : null
  } catch {
    return null
  }
}

function computeDiffStats(patch?: string): { added: number; removed: number; sizeLabel?: string } {
  if (!patch) return { added: 0, removed: 0 }
  let added = 0
  let removed = 0
  for (const line of patch.split(/\r?\n/)) {
    if (line.startsWith("+") && !line.startsWith("+++")) added++
    else if (line.startsWith("-") && !line.startsWith("---")) removed++
  }
  const bytes = new Blob([patch]).size
  const sizeLabel = bytes >= 1024 ? `${Math.max(1, Math.round(bytes / 1024))}KB` : `${bytes}B`
  return { added, removed, sizeLabel }
}

/**
 * Pierre Diffs powered expanded Diff card:
 * - Shiki syntax highlighting + collapsible `+10` context lines + unified/split switch + wrap + copy
 */
export function UnifiedDiffView({
  file,
  patch,
  onOpenInDock,
}: {
  file?: string
  patch: string
  onOpenInDock?: () => void
}) {
  const [wrapLines, setWrapLines] = useState(false)
  const [diffStyle, setDiffStyle] = useState<"unified" | "split">("unified")
  const [copied, setCopied] = useState(false)
  const lang = detectLanguage(file)
  const parsedFile = file ? parseFileRef(file) : null

  const handleCopy = () => {
    void navigator.clipboard?.writeText(patch)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }

  return (
    <div className="overflow-hidden rounded-xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800 dark:bg-[#0C0C0E]">
      {/* File + Diff Mode + Wrap + Copy Utility Bar */}
      <div className="flex items-center justify-between gap-2 border-b border-zinc-200/70 bg-[#FAFAFB] px-3 py-1.5 text-[11.5px] text-zinc-500 dark:border-zinc-800/80 dark:bg-[#161619] dark:text-zinc-400">
        <div className="flex min-w-0 items-center gap-1.5">
          <WorkspaceFileIcon fileName={parsedFile?.basename} lang={lang} className="h-3.5 w-3.5" />
          <span className="truncate font-mono text-zinc-700 dark:text-zinc-200">
            {file || lang}
          </span>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          {onOpenInDock && (
            <button
              type="button"
              onClick={onOpenInDock}
              title="在右侧工作台全览 Diff"
              className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <ExternalLink className="h-3 w-3" />
              <span>审阅</span>
            </button>
          )}
          <button
            type="button"
            onClick={() => setDiffStyle((s) => (s === "unified" ? "split" : "unified"))}
            title={diffStyle === "unified" ? "切换双栏对比" : "切换单栏对比"}
            className="rounded p-1 text-zinc-400 transition-colors hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            {diffStyle === "unified" ? (
              <Columns2 className="h-3.5 w-3.5" />
            ) : (
              <Rows2 className="h-3.5 w-3.5" />
            )}
          </button>
          <button
            type="button"
            onClick={() => setWrapLines((v) => !v)}
            title={wrapLines ? "取消自动换行" : "切换自动换行"}
            className={cn(
              "rounded p-1 transition-colors cursor-pointer",
              wrapLines
                ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
                : "text-zinc-400 hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800",
            )}
          >
            <WrapText className="h-3.5 w-3.5" />
          </button>
          <button
            type="button"
            onClick={handleCopy}
            title="复制 Diff"
            className="rounded p-1 text-zinc-400 transition-colors hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
          >
            {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
          </button>
        </div>
      </div>

      <div className="max-h-80 overflow-auto">
        <PierreDiffSurface
          patch={patch}
          fileName={file}
          diffStyle={diffStyle}
          wrap={wrapLines}
        />
      </div>
    </div>
  )
}

/**
 * DeepSeek Harness style expanded 2-Zone Terminal Card (Image 5):
 * - Top muted command zone: status dot + cwd basename + `$` prefixed lines + Copy
 * - Bottom white stdout/stderr zone: max-h scrollable output
 */
function ExpandedTerminalCard({
  command,
  cwd,
  output,
  status,
}: {
  command: string
  cwd?: string
  output?: string
  status: ChatToolCall["status"]
}) {
  const [copied, setCopied] = useState(false)
  const cwdBase = cwd ? cwd.split(/[\\/]/).filter(Boolean).pop() || cwd : undefined
  const cmdLines = command.replace(/\r/g, "").split("\n")

  const handleCopy = () => {
    void navigator.clipboard?.writeText(command)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }

  return (
    <div className="overflow-hidden rounded-xl border border-zinc-200/85 bg-white shadow-2xs dark:border-zinc-800 dark:bg-[#0C0C0E]">
      {/* Top Command Zone */}
      <div className="bg-[#F7F8FA] px-3.5 py-2.5 dark:bg-zinc-900/75">
        <div className="flex items-start justify-between gap-2">
          <div className="flex min-w-0 flex-1 items-start gap-2 font-mono text-[12px]">
            <span
              className={cn(
                "mt-1.5 h-2 w-2 shrink-0 rounded-full",
                status === "error"
                  ? "bg-rose-500"
                  : status === "running" || status === "awaiting_approval"
                    ? "animate-pulse bg-blue-500"
                    : "bg-emerald-500",
              )}
            />
            {cwdBase && (
              <span className="shrink-0 font-sans text-[12px] text-zinc-500 dark:text-zinc-400">{cwdBase}</span>
            )}
            <span className="min-w-0 flex-1 break-all text-zinc-800 dark:text-zinc-200">{cmdLines[0]}</span>
          </div>
          <button
            type="button"
            onClick={handleCopy}
            className="shrink-0 rounded px-1.5 py-0.5 text-[11.5px] text-zinc-400 transition-colors hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            {copied ? "已复制" : "复制"}
          </button>
        </div>

        {cmdLines.length > 1 && (
          <div className="mt-1.5 max-h-40 space-y-0.5 overflow-auto pl-0.5 font-mono text-[12px] leading-[1.55] text-zinc-700 dark:text-zinc-300">
            {cmdLines.slice(1).map((line, i) => (
              <div key={i} className="flex gap-2 whitespace-pre-wrap break-all">
                <span className="select-none text-zinc-400">$</span>
                <span>{line}</span>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Bottom White Output Zone */}
      {output && output.trim() && (
        <div className="border-t border-zinc-200/75 bg-white px-3.5 py-2.5 dark:border-zinc-800 dark:bg-[#0C0C0E]">
          <pre
            className={cn(
              "max-h-64 overflow-auto whitespace-pre-wrap break-words font-mono text-[12px] leading-[1.6]",
              status === "error" ? "text-rose-600 dark:text-rose-400" : "text-zinc-700 dark:text-zinc-300",
            )}
          >
            {output.trim()}
          </pre>
        </div>
      )}
    </div>
  )
}

interface RosterRow {
  title: string
  subtitle: string
  status: "running" | "idle" | "completed" | "error"
  statusLabel: string
}

function tryParseSubagentRoster(raw?: string): RosterRow[] | null {
  if (!raw) return null
  const parsed = parseJsonSafe(raw)
  if (!parsed) return null
  const arr = Array.isArray(parsed)
    ? parsed
    : Array.isArray(parsed.agents)
      ? parsed.agents
      : Array.isArray(parsed.activities)
        ? parsed.activities
        : Array.isArray(parsed.subagents)
          ? parsed.subagents
          : Array.isArray(parsed.members)
            ? parsed.members
            : null
  if (!arr || arr.length === 0) return null
  const rows: RosterRow[] = []
  for (const item of arr) {
    if (!item || typeof item !== "object") continue
    const obj = item as Record<string, unknown>
    const title = String(obj.task || obj.summary || obj.role || obj.name || obj.title || obj.id || "agent")
    const subtitle = String(obj.id || obj.agentId || obj.name || obj.role || "")
    const rawSt = String(obj.status || obj.state || "idle").toLowerCase()
    let status: RosterRow["status"] = "idle"
    let statusLabel = "未运行"
    if (rawSt === "running" || rawSt === "active" || rawSt === "in_progress") {
      status = "running"
      statusLabel = "运行中"
    } else if (rawSt === "completed" || rawSt === "done" || rawSt === "success") {
      status = "completed"
      statusLabel = "已完成"
    } else if (rawSt === "error" || rawSt === "failed") {
      status = "error"
      statusLabel = "失败"
    }
    rows.push({ title, subtitle, status, statusLabel })
  }
  return rows.length > 0 ? rows : null
}

/**
 * DeepSeek Harness style expanded Subagent Roster Card (Image 2):
 * Clean divided rows: task title + monospace id/role subtitle + right colored status dot.
 */
function ExpandedAgentRosterCard({ rows }: { rows: RosterRow[] }) {
  return (
    <div className="overflow-hidden rounded-xl border border-zinc-200/85 bg-[#FAFAFC] dark:border-zinc-800 dark:bg-zinc-900/60">
      <div className="border-b border-zinc-200/70 px-3.5 py-2 text-[11.5px] font-medium text-zinc-400 dark:border-zinc-800">
        调用结果
      </div>
      <div className="max-h-72 divide-y divide-zinc-200/70 overflow-auto dark:divide-zinc-800/80">
        {rows.map((r, i) => (
          <div
            key={`${r.subtitle}-${i}`}
            className="flex items-center justify-between gap-3 bg-white/80 px-3.5 py-2.5 dark:bg-[#0C0C0E]/80"
          >
            <div className="min-w-0 flex-1">
              <div className="truncate text-[13px] font-medium text-zinc-800 dark:text-zinc-100">{r.title}</div>
              {r.subtitle && r.subtitle !== r.title && (
                <div className="mt-0.5 truncate font-mono text-[11.5px] text-zinc-400 dark:text-zinc-500">
                  {r.subtitle}
                </div>
              )}
            </div>
            <span
              className={cn(
                "inline-flex shrink-0 items-center gap-1.5 text-[12px] font-medium",
                r.status === "running"
                  ? "text-blue-600 dark:text-blue-400"
                  : r.status === "completed"
                    ? "text-emerald-600 dark:text-emerald-400"
                    : r.status === "error"
                      ? "text-rose-600 dark:text-rose-400"
                      : "text-amber-500 dark:text-amber-400",
              )}
            >
              <span
                className={cn(
                  "h-1.5 w-1.5 rounded-full",
                  r.status === "running"
                    ? "animate-pulse bg-blue-500"
                    : r.status === "completed"
                      ? "bg-emerald-500"
                      : r.status === "error"
                        ? "bg-rose-500"
                        : "bg-amber-500",
                )}
              />
              <span>{r.statusLabel}</span>
            </span>
          </div>
        ))}
      </div>
    </div>
  )
}

export function ToolCallCard({
  tool,
  processMode = "concise",
  onOpenFile,
}: {
  tool: ChatToolCall
  processMode?: ChatProcessMode
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
}) {
  const [open, setOpen] = useState(processMode === "expanded")

  const lowerVerb = (tool.verb || "").toLowerCase()
  const parsedArgs = useMemo(() => parseJsonSafe(tool.arguments), [tool.arguments])
  const rosterRows = useMemo(() => tryParseSubagentRoster(tool.rawOutput), [tool.rawOutput])
  const diffStats = useMemo(() => computeDiffStats(tool.diff?.patch), [tool.diff?.patch])

  const isTerminalTool =
    lowerVerb === "bash" || lowerVerb === "shell" || lowerVerb === "run_command" || lowerVerb === "jobstart"
  const isDiffTool = Boolean(tool.diff?.patch) || lowerVerb === "edit" || lowerVerb === "edit_file" || lowerVerb === "apply_patch"
  const isFileTool =
    isDiffTool || lowerVerb === "read" || lowerVerb === "read_file" || lowerVerb === "write" || lowerVerb === "write_file"
  const isAgentTool = ["subagent", "agent_list", "teamrun", "worker", "reviewer"].includes(lowerVerb)

  const commandText =
    (typeof parsedArgs?.command === "string" && parsedArgs.command) ||
    (typeof parsedArgs?.cmd === "string" && parsedArgs.cmd) ||
    (isTerminalTool ? tool.target || "" : "")
  const commandDesc =
    (typeof parsedArgs?.description === "string" && parsedArgs.description) ||
    (typeof parsedArgs?.toolSummary === "string" && parsedArgs.toolSummary) ||
    ""
  const commandCwd = typeof parsedArgs?.cwd === "string" ? parsedArgs.cwd : undefined

  const filePath =
    tool.diff?.file ||
    (typeof parsedArgs?.path === "string" && parsedArgs.path) ||
    (typeof parsedArgs?.file_path === "string" && parsedArgs.file_path) ||
    (isFileTool ? tool.target : undefined)

  const parsedFileInfo = useMemo(() => (filePath ? parseFileRef(filePath) : null), [filePath])

  const lineBounds = useMemo(() => {
    const rawStart = parsedArgs?.start_line ?? parsedArgs?.startLine ?? parsedArgs?.StartLine ?? parsedArgs?.offset
    const rawEnd = parsedArgs?.end_line ?? parsedArgs?.endLine ?? parsedArgs?.EndLine
    const startLine = typeof rawStart === "number" ? rawStart : undefined
    const endLine = typeof rawEnd === "number" ? rawEnd : undefined
    const label =
      startLine !== undefined && endLine !== undefined
        ? `#L${startLine}-${endLine}`
        : startLine !== undefined
          ? `#L${startLine}`
          : ""
    return { startLine, endLine, label }
  }, [parsedArgs])

  const hasDetails = Boolean(tool.rawOutput || tool.arguments || tool.summary || tool.diff?.patch || commandText)
  const label = localizedVerb(tool.verb)

  const headerSubtitle = (() => {
    if (isTerminalTool) {
      return commandDesc || firstLine(commandText || tool.target || tool.summary || "", 120)
    }
    if (rosterRows) {
      return `${rosterRows.length} 个智能体`
    }
    if (parsedFileInfo) {
      return parsedFileInfo.basename
    }
    return tool.target || tool.summary || ""
  })()

  const isError = tool.status === "error"
  if (isWebToolVerb(tool.verb)) return <WebSearchToolCard tool={tool} processMode={processMode} />
  if (isTodoToolVerb(tool.verb)) return <TodoToolCard tool={tool} processMode={processMode} />
  return (
    <div className="my-0.5">
      <div
        role={hasDetails ? "button" : undefined}
        tabIndex={hasDetails ? 0 : undefined}
        onClick={() => hasDetails && setOpen((v) => !v)}
        onKeyDown={(e) => {
          if (hasDetails && (e.key === "Enter" || e.key === " ")) {
            e.preventDefault()
            setOpen((v) => !v)
          }
        }}
        className={cn(
          "group flex w-full items-center gap-1.5 rounded-md px-1.5 py-[3.5px] text-left text-[12.5px] transition-colors",
          isError
            ? "bg-rose-50/90 text-rose-700 hover:bg-rose-100/80 dark:bg-rose-500/12 dark:text-rose-300 dark:hover:bg-rose-500/16"
            : "hover:bg-zinc-100/75 dark:hover:bg-zinc-800/55",
          hasDetails && "cursor-pointer",
        )}
      >
        {hasDetails ? (
          open ? (
            <ChevronUp className={cn("h-3.5 w-3.5 shrink-0", isError ? "text-rose-500" : "text-zinc-400")} />
          ) : (
            <ChevronRight
              className={cn(
                "h-3.5 w-3.5 shrink-0 transition-transform",
                isError ? "text-rose-500" : "text-zinc-400/75",
              )}
            />
          )
        ) : (
          <span className="w-3.5 shrink-0" />
        )}

        {/* Image 4 rhythm for file tools: Verb -> File Icon -> Basename -> #L120-175 or +9 -0 */}
        {isFileTool && parsedFileInfo ? (
          <>
            {tool.status === "running" ? (
              <Shimmer className="shrink-0 font-normal">{label}</Shimmer>
            ) : (
              <span
                className={cn(
                  "shrink-0",
                  isError ? "font-medium text-rose-700 dark:text-rose-300" : "text-zinc-500 dark:text-zinc-400",
                )}
              >
                {label}
              </span>
            )}
            <WorkspaceFileIcon fileName={parsedFileInfo.basename} className="h-3.5 w-3.5 shrink-0" />
            {onOpenFile ? (
              <button
                type="button"
                onClick={(e) => {
                  e.stopPropagation()
                  onOpenFile(parsedFileInfo.path, {
                    startLine: lineBounds.startLine,
                    endLine: lineBounds.endLine,
                    diffPatch: tool.diff?.patch,
                    preferDiff: Boolean(tool.diff?.patch),
                  })
                }}
                title={`在右侧工作台打开 ${parsedFileInfo.path}${lineBounds.label ? ` ${lineBounds.label}` : ""}`}
                className={cn(
                  "min-w-0 truncate text-[12.5px] font-medium transition-colors hover:underline cursor-pointer",
                  isError
                    ? "text-rose-700 dark:text-rose-300"
                    : "text-zinc-800 hover:text-blue-600 dark:text-zinc-200 dark:hover:text-blue-400",
                )}
              >
                {parsedFileInfo.basename}
              </button>
            ) : (
              <span className="min-w-0 truncate text-[12.5px] font-medium text-zinc-800 dark:text-zinc-200">
                {parsedFileInfo.basename}
              </span>
            )}
          </>
        ) : (
          <>
            {!isTerminalTool && <ToolIcon verb={tool.verb} target={filePath} />}
            {tool.status === "running" ? (
              <Shimmer className="shrink-0 font-medium">{label}</Shimmer>
            ) : (
              <span
                className={cn(
                  "shrink-0 font-medium",
                  isError
                    ? "text-rose-700 dark:text-rose-300"
                    : isAgentTool
                      ? "text-zinc-800 dark:text-zinc-200"
                      : "text-zinc-600 dark:text-zinc-300",
                )}
              >
                {label}
              </span>
            )}
            {headerSubtitle && (
              <>
                <span className={cn("shrink-0", isError ? "text-rose-300 dark:text-rose-700" : "text-zinc-300 dark:text-zinc-600")}>·</span>
                <span
                  className={cn(
                    "min-w-0 truncate font-mono text-[12px]",
                    isError ? "text-rose-700 dark:text-rose-300" : "text-zinc-500 dark:text-zinc-400",
                  )}
                >
                  {headerSubtitle}
                </span>
              </>
            )}
          </>
        )}

        {lineBounds.label && (
          <span className={cn("shrink-0 font-mono text-[11.5px]", isError ? "text-rose-500" : "text-zinc-400 dark:text-zinc-500")}>
            {lineBounds.label}
          </span>
        )}

        {(diffStats.added > 0 || diffStats.removed > 0) && (
          <span className="inline-flex shrink-0 items-center gap-1 font-mono text-[11.5px] font-medium tabular-nums">
            <span className="text-emerald-600 dark:text-emerald-400">+{diffStats.added}</span>
            <span className="text-rose-500 dark:text-rose-400">-{diffStats.removed}</span>
          </span>
        )}

        <span className="min-w-2 flex-1" />

        {tool.status === "running" || tool.status === "awaiting_approval" ? (
          <span className="inline-flex shrink-0 items-center gap-1 text-[11px] text-blue-600 dark:text-blue-400">
            <Loader2 className="h-3 w-3 animate-spin" />
            {tool.status === "awaiting_approval" ? (
              <span>待确认</span>
            ) : (
              <Shimmer variant="blue" duration={1.8}>运行中</Shimmer>
            )}
          </span>
        ) : isError ? (
          <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
        ) : null}

        {tool.durationMs > 0 && (
          <span className={cn("shrink-0 font-mono text-[11px]", isError ? "text-rose-600 dark:text-rose-400" : "text-zinc-400")}>
            {formatDuration(tool.durationMs)}
          </span>
        )}
      </div>

      {/* Expanded State: Bespoke Studio Card per Tool Archetype */}
      {open && hasDetails && (
        <div className="mt-1.5 mb-2.5 ml-5">
          {tool.diff?.patch ? (
            <UnifiedDiffView
              file={filePath}
              patch={tool.diff.patch}
              onOpenInDock={
                parsedFileInfo && onOpenFile
                  ? () =>
                      onOpenFile(parsedFileInfo.path, {
                        diffPatch: tool.diff?.patch,
                        preferDiff: true,
                      })
                  : undefined
              }
            />
          ) : isTerminalTool && commandText ? (
            <ExpandedTerminalCard
              command={commandText}
              cwd={commandCwd}
              output={tool.rawOutput || tool.summary}
              status={tool.status}
            />
          ) : rosterRows ? (
            <ExpandedAgentRosterCard rows={rosterRows} />
          ) : (
            <div className="space-y-2 rounded-xl border border-zinc-200/80 bg-[#F7F8FA] px-3.5 py-2.5 font-mono text-[11.5px] leading-relaxed text-zinc-600 dark:border-zinc-800 dark:bg-zinc-900/65 dark:text-zinc-300">
              {tool.arguments && <div className="break-all text-zinc-400">{tool.arguments}</div>}
              {tool.summary && tool.status !== "running" && (
                <div
                  className={
                    tool.status === "error"
                      ? "text-rose-600 dark:text-rose-400"
                      : "text-zinc-700 dark:text-zinc-200"
                  }
                >
                  {tool.summary}
                </div>
              )}
              {tool.rawOutput && tool.rawOutput !== tool.summary && (
                <pre className="max-h-60 overflow-auto whitespace-pre-wrap break-words border-t border-zinc-200/70 pt-2 text-[11.5px] text-zinc-600 dark:border-zinc-800 dark:text-zinc-300">
                  {tool.rawOutput}
                </pre>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  )
}
