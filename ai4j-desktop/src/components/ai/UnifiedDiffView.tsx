import { Check, Columns2, Copy, ExternalLink, Rows2, WrapText } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"

export function detectLanguage(path?: string): string {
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

export function parseJsonSafe(raw?: string): Record<string, unknown> | null {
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

export function computeDiffStats(patch?: string): { added: number; removed: number; sizeLabel?: string } {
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
 * - Shiki syntax highlighting + collapsible context lines + unified/split switch + wrap + copy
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
  const { t } = useTranslation()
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
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-sm)]">
      {/* File + Diff Mode + Wrap + Copy Utility Bar */}
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
        <div className="flex min-w-0 items-center gap-1.5">
          <WorkspaceFileIcon fileName={parsedFile?.basename} lang={lang} className="h-3.5 w-3.5" />
          <span className="truncate font-mono text-[var(--ai4j-text-primary)]">{file || lang}</span>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          {onOpenInDock && (
            <button
              type="button"
              onClick={onOpenInDock}
              title={t("agentBlocks.reviewInDockTip")}
              className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <ExternalLink className="h-3 w-3" />
              <span>{t("agentBlocks.reviewLabel")}</span>
            </button>
          )}
          <button
            type="button"
            onClick={() => setDiffStyle((s) => (s === "unified" ? "split" : "unified"))}
            title={
              diffStyle === "unified"
                ? t("agentBlocks.switchSplitDiff")
                : t("agentBlocks.switchUnifiedDiff")
            }
            className="rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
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
            title={wrapLines ? t("agentBlocks.disableWrap") : t("agentBlocks.enableWrap")}
            className={cn(
              "rounded p-1 transition-colors cursor-pointer",
              wrapLines
                ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <WrapText className="h-3.5 w-3.5" />
          </button>
          <button
            type="button"
            onClick={handleCopy}
            title={t("agentBlocks.copyDiff")}
            className="rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            {copied ? (
              <Check className="h-3.5 w-3.5 text-emerald-500" />
            ) : (
              <Copy className="h-3.5 w-3.5" />
            )}
          </button>
        </div>
      </div>

      <div className="max-h-80 overflow-auto">
        <PierreDiffSurface patch={patch} fileName={file} diffStyle={diffStyle} wrap={wrapLines} />
      </div>
    </div>
  )
}

export interface RosterRow {
  title: string
  subtitle: string
  status: "running" | "idle" | "completed" | "error"
}

export function tryParseSubagentRoster(raw?: string): RosterRow[] | null {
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
    if (rawSt === "running" || rawSt === "active" || rawSt === "in_progress") {
      status = "running"
    } else if (rawSt === "completed" || rawSt === "done" || rawSt === "success") {
      status = "completed"
    } else if (rawSt === "error" || rawSt === "failed") {
      status = "error"
    }
    rows.push({ title, subtitle, status })
  }
  return rows.length > 0 ? rows : null
}

/** Expanded Subagent Roster Card */
export function ExpandedAgentRosterCard({ rows }: { rows: RosterRow[] }) {
  const { t } = useTranslation()
  const labelFor = (status: RosterRow["status"]) => {
    if (status === "running") return t("agentBlocks.statusRunning")
    if (status === "completed") return t("agentBlocks.statusCompleted")
    if (status === "error") return t("agentBlocks.statusFailed")
    return t("agentBlocks.statusIdle")
  }

  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
      <div className="border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
        {t("agentBlocks.callResult")}
      </div>
      <div className="max-h-72 divide-y divide-[var(--ai4j-border-subtle)] overflow-auto">
        {rows.map((r, i) => (
          <div
            key={`${r.subtitle}-${i}`}
            className="flex items-center justify-between gap-3 bg-[var(--ai4j-surface-0)] px-3.5 py-2.5"
          >
            <div className="min-w-0 flex-1">
              <div className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                {r.title}
              </div>
              {r.subtitle && r.subtitle !== r.title && (
                <div className="mt-0.5 truncate font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                  {r.subtitle}
                </div>
              )}
            </div>
            <span
              className={cn(
                "inline-flex shrink-0 items-center gap-1.5 text-[12px] font-medium",
                r.status === "running"
                  ? "text-[var(--ai4j-accent)]"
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
                    ? "animate-pulse bg-[var(--ai4j-accent)]"
                    : r.status === "completed"
                      ? "bg-emerald-500"
                      : r.status === "error"
                        ? "bg-rose-500"
                        : "bg-amber-500",
                )}
              />
              <span>{labelFor(r.status)}</span>
            </span>
          </div>
        ))}
      </div>
    </div>
  )
}
