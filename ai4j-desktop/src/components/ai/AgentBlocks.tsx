import {
  Bot,
  Brain,
  ChevronRight,
  ChevronUp,
  Code2,
  Cpu,
  FileText,
  Layers,
  Loader2,
  Puzzle,
  ShieldCheck,
  Sparkles,
  Terminal,
  Users,
  Wrench,
  XCircle,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Shimmer } from "@/components/ai/Shimmer"
import { TodoToolCard } from "@/components/ai/TodoToolCard"
import { BuiltInToolDetailCard } from "@/components/ai/tools/BuiltInToolCards"
import { TerminalToolCard } from "@/components/ai/tools/TerminalToolCard"
import {
  computeDiffStats,
  detectLanguage,
  ExpandedAgentRosterCard,
  parseJsonSafe,
  tryParseSubagentRoster,
  UnifiedDiffView,
} from "@/components/ai/UnifiedDiffView"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { isTodoToolVerb } from "@/lib/todoHelpers"
import { formatPluginCollapsedSubtitle } from "@/lib/pluginToolParser"
import { classifyToolArchetype } from "@/lib/toolParsers"
import { cn, formatDuration } from "@/lib/utils"
import { isWebToolVerb } from "@/lib/webSearchParser"
import type { ChatToolCall } from "@/types"

export { UnifiedDiffView }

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
  const { t } = useTranslation()
  const [open, setOpen] = useState(defaultOpen)
  return (
    <div className="my-0.5">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="group flex w-full items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
      >
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        ) : (
          <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        )}
        <Layers className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <span className="shrink-0 font-medium text-[var(--ai4j-text-muted)]">
          {t("agentBlocks.contextInjection")}
        </span>
        <span className="shrink-0 text-[var(--ai4j-border-strong)]">·</span>
        <span className="truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{block.source}</span>
      </button>

      {open && (
        <div className="mt-1 mb-2 ml-5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5 text-[12px] leading-relaxed">
          {block.supersedes && (
            <div className="mb-1 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
              {t("agentBlocks.supersedesSnapshot")}
            </div>
          )}
          <div className="mb-1 font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{block.source}</div>
          <pre className="max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[12px] text-[var(--ai4j-text-secondary)]">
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
  const { t } = useTranslation()
  const [open, setOpen] = useState(processMode === "expanded")
  if (!text.trim()) return null

  return (
    <div className="my-0.5">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="group flex w-full items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
      >
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        ) : (
          <Brain
            className={cn(
              "h-3.5 w-3.5 shrink-0",
              streaming ? "animate-pulse text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]",
            )}
          />
        )}
        {streaming ? (
          <>
            <Shimmer className="shrink-0 font-medium">{t("thoughtChain.thinkingLive")}</Shimmer>
            <span className="shrink-0 text-[var(--ai4j-border-strong)]">·</span>
            <Shimmer duration={2.4} className="min-w-0 flex-1 truncate">
              {firstLine(text, 160)}
            </Shimmer>
          </>
        ) : (
          <>
            <span className="shrink-0 font-medium text-[var(--ai4j-text-muted)]">{t("thoughtChain.thinkingContent")}</span>
            <span className="shrink-0 text-[var(--ai4j-border-strong)]">·</span>
            <span className="min-w-0 flex-1 truncate text-[var(--ai4j-text-dim)]">
              {firstLine(text, 160)}
            </span>
          </>
        )}
      </button>
      {open && (
        <div className="mt-1 mb-2 ml-5 border-l-2 border-[var(--ai4j-border-default)] pl-3 text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
          <MarkdownRenderer
            content={text}
            streaming={streaming}
            className="text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)] [&_p]:my-1 [&_strong]:font-semibold [&_strong]:text-[var(--ai4j-text-primary)]"
          />
        </div>
      )}
    </div>
  )
}

function localizedVerb(verb: string, rawName: string | undefined, t: (k: string) => string): string {
  const cls = classifyToolArchetype(verb, rawName)
  if (cls.verbKey) return t(cls.verbKey)
  return verb
}

function ToolIcon({ verb, rawName, target }: { verb: string; rawName?: string; target?: string }) {
  if (classifyToolArchetype(verb, rawName).archetype === "plugin") {
    return <Puzzle className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
  }
  const lower = (verb || "").toLowerCase()
  if (lower === "subagent" || lower === "agent_list") {
    return <Bot className="h-3.5 w-3.5 shrink-0 text-violet-500 dark:text-violet-400" />
  }
  if (lower === "teamrun") {
    return <Users className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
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
    return <Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
  }
  if (lower.includes("skill")) {
    return <Sparkles className="h-3.5 w-3.5 shrink-0 text-violet-500 dark:text-violet-400" />
  }
  if (lower.includes("read") || lower.includes("write") || lower.includes("edit") || lower.includes("patch")) {
    return target ? (
      <WorkspaceFileIcon fileName={target} className="h-3.5 w-3.5 shrink-0" />
    ) : (
      <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
    )
  }
  return <Wrench className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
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
  const { t } = useTranslation()
  const [open, setOpen] = useState(processMode === "expanded")

  const lowerVerb = (tool.verb || "").toLowerCase()
  const parsedArgs = useMemo(() => parseJsonSafe(tool.arguments), [tool.arguments])
  const rosterRows = useMemo(() => tryParseSubagentRoster(tool.rawOutput), [tool.rawOutput])
  const diffStats = useMemo(() => computeDiffStats(tool.diff?.patch), [tool.diff?.patch])

  const isTerminalTool =
    lowerVerb === "bash" || lowerVerb === "shell" || lowerVerb === "run_command" || lowerVerb === "jobstart"
  const isDiffTool =
    Boolean(tool.diff?.patch) || lowerVerb === "edit" || lowerVerb === "edit_file" || lowerVerb === "apply_patch"
  const isFileTool =
    isDiffTool ||
    lowerVerb === "read" ||
    lowerVerb === "read_file" ||
    lowerVerb === "write" ||
    lowerVerb === "write_file"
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
  const label = localizedVerb(tool.verb, tool.rawName, t)

  const headerSubtitle = (() => {
    if (classifyToolArchetype(tool.verb, tool.rawName).archetype === "plugin") {
      return formatPluginCollapsedSubtitle(tool) || tool.target || tool.summary || ""
    }
    if (isTerminalTool) {
      return commandDesc || firstLine(commandText || tool.target || tool.summary || "", 120)
    }
    if (rosterRows) {
      return t("agentBlocks.agentCount", { count: rosterRows.length })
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
            ? "bg-rose-500/10 text-rose-700 hover:bg-rose-500/15 dark:text-rose-300"
            : "hover:bg-[var(--ai4j-alpha-subtle)]",
          hasDetails && "cursor-pointer",
        )}
      >
        {hasDetails ? (
          open ? (
            <ChevronUp className={cn("h-3.5 w-3.5 shrink-0", isError ? "text-rose-500" : "text-[var(--ai4j-text-dim)]")} />
          ) : (
            <ChevronRight
              className={cn(
                "h-3.5 w-3.5 shrink-0 transition-transform",
                isError ? "text-rose-500" : "text-[var(--ai4j-text-dim)]",
              )}
            />
          )
        ) : (
          <span className="w-3.5 shrink-0" />
        )}

        {isFileTool && parsedFileInfo ? (
          <>
            {tool.status === "running" ? (
              <Shimmer className="shrink-0 font-normal">{label}</Shimmer>
            ) : (
              <span
                className={cn(
                  "shrink-0",
                  isError ? "font-medium text-rose-700 dark:text-rose-300" : "text-[var(--ai4j-text-muted)]",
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
                title={t("agentBlocks.openInDockTip", {
                  target: `${parsedFileInfo.path}${lineBounds.label ? ` ${lineBounds.label}` : ""}`,
                })}
                className={cn(
                  "min-w-0 truncate text-[12.5px] font-medium transition-colors hover:underline cursor-pointer",
                  isError
                    ? "text-rose-700 dark:text-rose-300"
                    : "text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)]",
                )}
              >
                {parsedFileInfo.basename}
              </button>
            ) : (
              <span className="min-w-0 truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                {parsedFileInfo.basename}
              </span>
            )}
          </>
        ) : (
          <>
            {!isTerminalTool && <ToolIcon verb={tool.verb} rawName={tool.rawName} target={filePath} />}
            {tool.status === "running" ? (
              <Shimmer className="shrink-0 font-medium">{label}</Shimmer>
            ) : (
              <span
                className={cn(
                  "shrink-0 font-medium",
                  isError
                    ? "text-rose-700 dark:text-rose-300"
                    : isAgentTool
                      ? "text-[var(--ai4j-text-primary)]"
                      : "text-[var(--ai4j-text-secondary)]",
                )}
              >
                {label}
              </span>
            )}
            {headerSubtitle && (
              <>
                <span className={cn("shrink-0", isError ? "text-rose-400" : "text-[var(--ai4j-border-strong)]")}>·</span>
                <span
                  className={cn(
                    "min-w-0 truncate font-mono text-[12px]",
                    isError ? "text-rose-700 dark:text-rose-300" : "text-[var(--ai4j-text-muted)]",
                  )}
                >
                  {headerSubtitle}
                </span>
              </>
            )}
          </>
        )}

        {lineBounds.label && (
          <span className={cn("shrink-0 font-mono text-[11.5px]", isError ? "text-rose-500" : "text-[var(--ai4j-text-dim)]")}>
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
          <span className="inline-flex shrink-0 items-center gap-1 text-[11px] text-[var(--ai4j-accent)]">
            <Loader2 className="h-3 w-3 animate-spin" />
            {tool.status === "awaiting_approval" ? (
              <span>{t("agentBlocks.awaitingApproval")}</span>
            ) : (
              <Shimmer variant="blue" duration={1.8}>
                {t("agentBlocks.running")}
              </Shimmer>
            )}
          </span>
        ) : isError ? (
          <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
        ) : null}

        {tool.durationMs > 0 && (
          <span className={cn("shrink-0 font-mono text-[11px]", isError ? "text-rose-600 dark:text-rose-400" : "text-[var(--ai4j-text-dim)]")}>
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
            <TerminalToolCard
              command={commandText}
              cwd={commandCwd}
              output={tool.rawOutput || tool.summary}
              summary={tool.summary}
              status={tool.status}
            />
          ) : rosterRows ? (
            <ExpandedAgentRosterCard rows={rosterRows} />
          ) : (
            <BuiltInToolDetailCard
              tool={tool}
              filePath={parsedFileInfo?.path || filePath}
              startLine={lineBounds.startLine}
              language={detectLanguage(parsedFileInfo?.path || filePath)}
              onOpenFile={onOpenFile}
            />
          )}
        </div>
      )}
    </div>
  )
}
