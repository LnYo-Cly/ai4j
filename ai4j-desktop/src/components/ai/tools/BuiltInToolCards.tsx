import {
  BookOpen, ChevronDown, ChevronUp, Code2, ExternalLink, FileSearch,
  FolderSearch, Globe, Image as ImageIcon, Layers, Plug, Sparkles,
} from "lucide-react"
import { type ReactNode, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { PierreCodeSurface } from "@/components/ai/PierreCodeViewer"
import { PluginToolCard } from "@/components/ai/tools/PluginToolCard"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { classifyToolArchetype, extractReadCodeSnippet, parseGlobFiles, parseGrepHits, parseKeyValueArgs, stripAnsi } from "@/lib/toolParsers"
import { cn } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

interface BuiltInToolDetailProps {
  tool: ChatToolCall
  filePath?: string
  startLine?: number
  language?: string
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
}
const ARCHETYPE_ICONS = { web_fetch: Globe, kb: BookOpen, image: ImageIcon, mcp: Plug, workflow: Sparkles } as const
const tryJsonObject = (raw?: string | null): Record<string, unknown> | null => {
  if (!raw || !raw.trim().startsWith("{")) return null
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : null
  } catch {
    return null
  }
}

const CardShell = ({ left, right, className, children }: { left?: ReactNode; right?: ReactNode; className?: string; children: ReactNode }) => (
  <div className={cn("overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]", className)}>
    {left && (
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px]">
        <span className="flex min-w-0 items-center gap-1.5 font-mono text-[var(--ai4j-text-secondary)]">{left}</span>
        {right}
      </div>
    )}
    {children}
  </div>
)

export function BuiltInToolDetailCard({ tool, filePath, startLine, language = "text", onOpenFile }: BuiltInToolDetailProps) {
  const { t } = useTranslation()
  const [expandedAll, setExpandedAll] = useState(false)
  const classification = useMemo(() => classifyToolArchetype(tool.verb, tool.rawName), [tool.verb, tool.rawName])
  const parsedArgs = useMemo(() => tryJsonObject(tool.arguments), [tool.arguments])
  const kvArgs = useMemo(() => parseKeyValueArgs(tool.arguments), [tool.arguments])
  const cleanOutput = useMemo(() => stripAnsi(tool.rawOutput || tool.summary || ""), [tool.rawOutput, tool.summary])
  const emptyBox = <div className="px-3 py-2 text-[11.5px] text-[var(--ai4j-text-muted)]">{cleanOutput || t("common.empty")}</div>

  if (classification.archetype === "plugin") {
    return <PluginToolCard tool={tool} pluginId={classification.pluginId} pluginTool={classification.pluginTool} onOpenFile={onOpenFile} />
  }
  if (classification.archetype === "read") {
    const targetPath = filePath || (parsedArgs?.path ? String(parsedArgs.path) : "")
    const { code, startLine: detectedStart } = extractReadCodeSnippet(tool.rawOutput)
    const effectiveStart = startLine ?? (typeof parsedArgs?.startLine === "number" ? parsedArgs.startLine : detectedStart)
    const lines = code ? code.split("\n") : []
    const previewCode = !expandedAll && lines.length > 24 ? lines.slice(0, 24).join("\n") : code
    return (
      <CardShell
        left={<><WorkspaceFileIcon fileName={targetPath} className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{targetPath || tool.target}</span>{lines.length > 0 && <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">L{effectiveStart}–{effectiveStart + lines.length - 1}</span>}</>}
        right={targetPath && onOpenFile ? <button type="button" onClick={() => onOpenFile(targetPath, { startLine: effectiveStart })} className="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]"><span>{t("tools.openAtLine")}</span><ExternalLink className="h-3 w-3" /></button> : null}
      >
        {previewCode ? (
          <>
            <div className="max-h-72 overflow-auto"><PierreCodeSurface code={previewCode} lang={language} fileName={targetPath || undefined} /></div>
            {lines.length > 24 && (
              <button type="button" onClick={() => setExpandedAll((v) => !v)} className="flex w-full cursor-pointer items-center justify-center gap-1 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] py-1.5 text-[11px] font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]">
                {expandedAll ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
                <span>{expandedAll ? t("chatModern.collapseLines") : t("chatModern.expandLines", { count: lines.length })}</span>
              </button>
            )}
          </>
        ) : emptyBox}
      </CardShell>
    )
  }
  if (classification.archetype === "grep") {
    const groups = parseGrepHits(tool.rawOutput)
    const totalHits = groups.reduce((acc, g) => acc + g.hits.length, 0)
    return (
      <CardShell
        left={<><FileSearch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /><span className="truncate">{parsedArgs?.pattern ? String(parsedArgs.pattern) : tool.target}</span></>}
        right={totalHits > 0 ? <span className="shrink-0 font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-muted)]">{t("tools.matchesCount", { count: totalHits, files: groups.length })}</span> : null}
      >
        {groups.length > 0 ? (
          <div className="max-h-64 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
            {(expandedAll ? groups : groups.slice(0, 8)).map((g) => (
              <div key={g.file} className="px-3 py-1.5">
                <button type="button" onClick={() => onOpenFile?.(g.file, { startLine: g.hits[0]?.line })} className="flex cursor-pointer items-center gap-1.5 text-left font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)]">
                  <WorkspaceFileIcon fileName={g.file} className="h-3.5 w-3.5 shrink-0" />
                  <span className="truncate">{g.file}</span>
                  <span className="rounded bg-[var(--ai4j-surface-2)] px-1 text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">{g.hits.length}</span>
                </button>
                <div className="mt-1 space-y-0.5 pl-5">
                  {g.hits.slice(0, 5).map((hit, idx) => (
                    <button key={`${g.file}:${hit.line ?? idx}:${idx}`} type="button" onClick={() => onOpenFile?.(g.file, { startLine: hit.line })} className="flex w-full cursor-pointer items-baseline gap-2 rounded px-1 py-0.5 text-left font-mono text-[11px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]">
                      {hit.line !== undefined && <span className="w-8 shrink-0 text-right tabular-nums text-[var(--ai4j-text-dim)]">{hit.line}</span>}
                      <span className="min-w-0 flex-1 truncate">{hit.text}</span>
                    </button>
                  ))}
                </div>
              </div>
            ))}
            {groups.length > 8 && !expandedAll && <button type="button" onClick={() => setExpandedAll(true)} className="w-full cursor-pointer py-1.5 text-center text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-alpha-subtle)]">{t("chatModern.expandAll")} ({groups.length})</button>}
          </div>
        ) : <pre className="max-h-48 overflow-auto px-3 py-2 font-mono text-[11.5px] whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">{cleanOutput || t("common.empty")}</pre>}
      </CardShell>
    )
  }
  if (classification.archetype === "glob") {
    const files = parseGlobFiles(tool.rawOutput)
    return (
      <CardShell
        left={<><FolderSearch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /><span className="truncate">{String(parsedArgs?.pattern || tool.target || "*")}</span></>}
        right={<span className="shrink-0 font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-muted)]">{t("tools.filesCount", { count: files.length })}</span>}
      >
        {files.length > 0 ? (
          <div className="flex flex-wrap gap-1.5 p-2.5">
            {(expandedAll ? files : files.slice(0, 24)).map((f) => (
              <button key={f} type="button" onClick={() => onOpenFile?.(f)} title={f} className="inline-flex max-w-full cursor-pointer items-center gap-1 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-text-primary)]">
                <WorkspaceFileIcon fileName={f} className="h-3 w-3 shrink-0" /><span className="truncate">{f}</span>
              </button>
            ))}
            {files.length > 24 && !expandedAll && <button type="button" onClick={() => setExpandedAll(true)} className="cursor-pointer rounded-md bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)]">+{files.length - 24}</button>}
          </div>
        ) : emptyBox}
      </CardShell>
    )
  }
  if (classification.archetype === "script") {
    const scriptCode = String(parsedArgs?.code || parsedArgs?.script || "")
    const scriptLang = String(parsedArgs?.language || "python")
    return (
      <CardShell>
        {scriptCode && (
          <div>
            <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1 text-[11px] font-medium text-[var(--ai4j-text-muted)]"><Code2 className="h-3 w-3 text-[var(--ai4j-accent)]" /><span>{t("tools.scriptCode")}</span><span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 font-mono text-[10px]">{scriptLang}</span></div>
            <div className="max-h-52 overflow-auto"><PierreCodeSurface code={scriptCode} lang={scriptLang} /></div>
          </div>
        )}
        {cleanOutput && (
          <div className="border-t border-[var(--ai4j-border-subtle)]">
            <div className="bg-[var(--ai4j-surface-1)] px-3 py-1 text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">{t("tools.scriptOutput")}</div>
            <pre className="max-h-48 overflow-auto px-3 py-2 font-mono text-[11.5px] whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">{cleanOutput}</pre>
          </div>
        )}
      </CardShell>
    )
  }

  const Icon = ARCHETYPE_ICONS[classification.archetype as keyof typeof ARCHETYPE_ICONS] ?? Layers
  return (
    <CardShell className="text-[12px]">
      {kvArgs.length > 0 && (
        <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
          <div className="mb-1.5 flex items-center gap-1.5 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">
            <Icon className={cn("h-3.5 w-3.5", Icon === Layers ? "text-[var(--ai4j-text-muted)]" : "text-[var(--ai4j-accent)]")} />
            <span>{classification.mcpServer ? `MCP · ${classification.mcpServer} / ${classification.mcpTool}` : t("tools.arguments")}</span>
          </div>
          <div className="grid grid-cols-1 gap-1 sm:grid-cols-2">
            {kvArgs.map((entry) => (
              <div key={entry.key} className={cn("rounded-lg bg-[var(--ai4j-surface-elevated)] px-2 py-1 ring-1 ring-[var(--ai4j-border-subtle)]", entry.isMultiline && "sm:col-span-2")}>
                <div className="font-mono text-[10px] text-[var(--ai4j-text-dim)]">{entry.key}</div>
                <div className="mt-0.5 break-words font-mono text-[11.5px] text-[var(--ai4j-text-primary)]">{entry.value}</div>
              </div>
            ))}
          </div>
        </div>
      )}
      {cleanOutput && (
        <div className="px-3 py-2">
          <div className="mb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">{t("tools.result")}</div>
          <pre className={cn("max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[11.5px] leading-relaxed", tool.status === "error" ? "text-rose-600 dark:text-rose-400" : "text-[var(--ai4j-text-secondary)]")}>{cleanOutput}</pre>
        </div>
      )}
    </CardShell>
  )
}
