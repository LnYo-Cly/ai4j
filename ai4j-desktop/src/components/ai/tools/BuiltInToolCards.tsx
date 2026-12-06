import {
  BookOpen,
  ChevronDown,
  ChevronUp,
  Code2,
  ExternalLink,
  FileSearch,
  FolderSearch,
  Globe,
  Image as ImageIcon,
  Layers,
  Plug,
  Sparkles,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { PierreCodeSurface } from "@/components/ai/PierreCodeViewer"
import { PluginToolCard } from "@/components/ai/tools/PluginToolCard"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import {
  classifyToolArchetype,
  extractReadCodeSnippet,
  parseGlobFiles,
  parseGrepHits,
  parseKeyValueArgs,
  stripAnsi,
} from "@/lib/toolParsers"
import { cn } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

interface BuiltInToolDetailProps {
  tool: ChatToolCall
  filePath?: string
  startLine?: number
  language?: string
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
}

function tryJsonObject(raw?: string | null): Record<string, unknown> | null {
  if (!raw || !raw.trim().startsWith("{")) return null
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === "object" && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null
  } catch {
    return null
  }
}

export function BuiltInToolDetailCard({
  tool,
  filePath,
  startLine,
  language = "text",
  onOpenFile,
}: BuiltInToolDetailProps) {
  const { t } = useTranslation()
  const [expandedAll, setExpandedAll] = useState(false)
  const classification = useMemo(
    () => classifyToolArchetype(tool.verb, tool.rawName),
    [tool.verb, tool.rawName],
  )
  const parsedArgs = useMemo(() => tryJsonObject(tool.arguments), [tool.arguments])
  const kvArgs = useMemo(() => parseKeyValueArgs(tool.arguments), [tool.arguments])
  const cleanOutput = useMemo(() => stripAnsi(tool.rawOutput || tool.summary || ""), [tool.rawOutput, tool.summary])

  // 1. Read File -> Syntax-highlighted snippet + open-at-line jump
  if (classification.archetype === "read") {
    const targetPath = filePath || (parsedArgs?.path ? String(parsedArgs.path) : "")
    const { code, startLine: detectedStart } = extractReadCodeSnippet(tool.rawOutput)
    const effectiveStart = startLine ?? (typeof parsedArgs?.startLine === "number" ? parsedArgs.startLine : detectedStart)
    const lines = code ? code.split("\n") : []
    const previewCode = !expandedAll && lines.length > 24 ? lines.slice(0, 24).join("\n") : code

    return (
      <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px]">
          <span className="flex min-w-0 items-center gap-1.5 font-mono text-[var(--ai4j-text-secondary)]">
            <WorkspaceFileIcon fileName={targetPath} className="h-3.5 w-3.5 shrink-0" />
            <span className="truncate">{targetPath || tool.target}</span>
            {lines.length > 0 && (
              <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">
                L{effectiveStart}–{effectiveStart + lines.length - 1}
              </span>
            )}
          </span>
          {targetPath && onOpenFile && (
            <button
              type="button"
              onClick={() => onOpenFile(targetPath, { startLine: effectiveStart })}
              className="inline-flex shrink-0 items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
            >
              <span>{t("tools.openAtLine")}</span>
              <ExternalLink className="h-3 w-3" />
            </button>
          )}
        </div>
        {previewCode ? (
          <>
            <div className="max-h-72 overflow-auto">
              <PierreCodeSurface code={previewCode} lang={language} fileName={targetPath || undefined} />
            </div>
            {lines.length > 24 && (
              <button
                type="button"
                onClick={() => setExpandedAll((v) => !v)}
                className="flex w-full items-center justify-center gap-1 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] py-1.5 text-[11px] font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {expandedAll ? (
                  <>
                    <ChevronUp className="h-3 w-3" />
                    <span>{t("chatModern.collapseLines")}</span>
                  </>
                ) : (
                  <>
                    <ChevronDown className="h-3 w-3" />
                    <span>{t("chatModern.expandLines", { count: lines.length })}</span>
                  </>
                )}
              </button>
            )}
          </>
        ) : (
          <div className="px-3 py-2 text-[11.5px] text-[var(--ai4j-text-muted)]">{cleanOutput || t("common.empty")}</div>
        )}
      </div>
    )
  }

  // 2. Grep -> Grouped clickable file hits
  if (classification.archetype === "grep") {
    const groups = parseGrepHits(tool.rawOutput)
    const totalHits = groups.reduce((acc, g) => acc + g.hits.length, 0)
    const pattern = parsedArgs?.pattern ? String(parsedArgs.pattern) : tool.target
    const visibleGroups = expandedAll ? groups : groups.slice(0, 8)
    return (
      <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px]">
          <span className="flex min-w-0 items-center gap-1.5 text-[var(--ai4j-text-secondary)]">
            <FileSearch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
            <span className="truncate font-mono">{pattern}</span>
          </span>
          {totalHits > 0 && (
            <span className="shrink-0 font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-muted)]">
              {t("tools.matchesCount", { count: totalHits, files: groups.length })}
            </span>
          )}
        </div>
        {groups.length > 0 ? (
          <div className="max-h-64 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
            {visibleGroups.map((g) => (
              <div key={g.file} className="px-3 py-1.5">
                <button
                  type="button"
                  onClick={() => onOpenFile?.(g.file, { startLine: g.hits[0]?.line })}
                  className="flex items-center gap-1.5 text-left font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)] cursor-pointer"
                >
                  <WorkspaceFileIcon fileName={g.file} className="h-3.5 w-3.5 shrink-0" />
                  <span className="truncate">{g.file}</span>
                  <span className="rounded bg-[var(--ai4j-surface-2)] px-1 text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">
                    {g.hits.length}
                  </span>
                </button>
                <div className="mt-1 space-y-0.5 pl-5">
                  {g.hits.slice(0, 5).map((hit, idx) => (
                    <button
                      key={`${g.file}:${hit.line ?? idx}:${idx}`}
                      type="button"
                      onClick={() => onOpenFile?.(g.file, { startLine: hit.line })}
                      className="flex w-full items-baseline gap-2 rounded px-1 py-0.5 text-left font-mono text-[11px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      {hit.line !== undefined && (
                        <span className="w-8 shrink-0 text-right tabular-nums text-[var(--ai4j-text-dim)]">
                          {hit.line}
                        </span>
                      )}
                      <span className="min-w-0 flex-1 truncate">{hit.text}</span>
                    </button>
                  ))}
                </div>
              </div>
            ))}
            {groups.length > 8 && !expandedAll && (
              <button
                type="button"
                onClick={() => setExpandedAll(true)}
                className="w-full py-1.5 text-center text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-alpha-subtle)] cursor-pointer"
              >
                {t("chatModern.expandAll")} ({groups.length})
              </button>
            )}
          </div>
        ) : (
          <pre className="max-h-48 overflow-auto px-3 py-2 font-mono text-[11.5px] whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">
            {cleanOutput || t("common.empty")}
          </pre>
        )}
      </div>
    )
  }

  // 3. Glob -> Compact clickable file chips
  if (classification.archetype === "glob") {
    const files = parseGlobFiles(tool.rawOutput)
    const visibleFiles = expandedAll ? files : files.slice(0, 24)
    return (
      <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px]">
          <span className="flex min-w-0 items-center gap-1.5 font-mono text-[var(--ai4j-text-secondary)]">
            <FolderSearch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
            <span className="truncate">{String(parsedArgs?.pattern || tool.target || "*")}</span>
          </span>
          <span className="shrink-0 font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-muted)]">
            {t("tools.filesCount", { count: files.length })}
          </span>
        </div>
        {files.length > 0 ? (
          <div className="flex flex-wrap gap-1.5 p-2.5">
            {visibleFiles.map((f) => (
              <button
                key={f}
                type="button"
                onClick={() => onOpenFile?.(f)}
                title={f}
                className="inline-flex max-w-full items-center gap-1 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <WorkspaceFileIcon fileName={f} className="h-3 w-3 shrink-0" />
                <span className="truncate">{f}</span>
              </button>
            ))}
            {files.length > 24 && !expandedAll && (
              <button
                type="button"
                onClick={() => setExpandedAll(true)}
                className="rounded-md bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] cursor-pointer"
              >
                +{files.length - 24}
              </button>
            )}
          </div>
        ) : (
          <div className="px-3 py-2 text-[11.5px] text-[var(--ai4j-text-muted)]">{cleanOutput || t("common.empty")}</div>
        )}
      </div>
    )
  }

  // 4. Script Execution (`run_code` / PTC) -> Split Code + Output
  if (classification.archetype === "script") {
    const scriptCode = String(parsedArgs?.code || parsedArgs?.script || "")
    const scriptLang = String(parsedArgs?.language || "python")
    return (
      <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        {scriptCode && (
          <div>
            <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1 text-[11px] font-medium text-[var(--ai4j-text-muted)]">
              <Code2 className="h-3 w-3 text-[var(--ai4j-accent)]" />
              <span>{t("tools.scriptCode")}</span>
              <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 font-mono text-[10px]">
                {scriptLang}
              </span>
            </div>
            <div className="max-h-52 overflow-auto">
              <PierreCodeSurface code={scriptCode} lang={scriptLang} />
            </div>
          </div>
        )}
        {cleanOutput && (
          <div className="border-t border-[var(--ai4j-border-subtle)]">
            <div className="bg-[var(--ai4j-surface-1)] px-3 py-1 text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
              {t("tools.scriptOutput")}
            </div>
            <pre className="max-h-48 overflow-auto px-3 py-2 font-mono text-[11.5px] whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">
              {cleanOutput}
            </pre>
          </div>
        )}
      </div>
    )
  }

  // 5. Native AI4J Extension Plugins (`plugin__<ext>__<tool>`) -> Compact inline pills + A2UI surface + collapsible raw JSON
  if (classification.archetype === "plugin") {
    return (
      <PluginToolCard
        tool={tool}
        pluginId={classification.pluginId}
        pluginTool={classification.pluginTool}
        onOpenFile={onOpenFile}
      />
    )
  }

  // 6. Web Fetch / KB / Image / Workflow / MCP / Universal Structured KV Card (zero minified JSON dumps!)
  const headerIcon =
    classification.archetype === "web_fetch" ? (
      <Globe className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
    ) : classification.archetype === "kb" ? (
      <BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
    ) : classification.archetype === "image" ? (
      <ImageIcon className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
    ) : classification.archetype === "mcp" ? (
      <Plug className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
    ) : classification.archetype === "workflow" ? (
      <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
    ) : (
      <Layers className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
    )

  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[12px]">
      {kvArgs.length > 0 && (
        <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
          <div className="mb-1.5 flex items-center gap-1.5 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">
            {headerIcon}
            <span>
              {classification.mcpServer
                ? `MCP · ${classification.mcpServer} / ${classification.mcpTool}`
                : t("tools.arguments")}
            </span>
          </div>
          <div className="grid grid-cols-1 gap-1 sm:grid-cols-2">
            {kvArgs.map((entry) => (
              <div
                key={entry.key}
                className={cn(
                  "rounded-lg bg-[var(--ai4j-surface-elevated)] px-2 py-1 ring-1 ring-[var(--ai4j-border-subtle)]",
                  entry.isMultiline && "sm:col-span-2",
                )}
              >
                <div className="font-mono text-[10px] text-[var(--ai4j-text-dim)]">{entry.key}</div>
                <div className="mt-0.5 break-words font-mono text-[11.5px] text-[var(--ai4j-text-primary)]">
                  {entry.value}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      {cleanOutput && (
        <div className="px-3 py-2">
          <div className="mb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">
            {t("tools.result")}
          </div>
          <pre
            className={cn(
              "max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[11.5px] leading-relaxed",
              tool.status === "error"
                ? "text-rose-600 dark:text-rose-400"
                : "text-[var(--ai4j-text-secondary)]",
            )}
          >
            {cleanOutput}
          </pre>
        </div>
      )}
    </div>
  )
}
