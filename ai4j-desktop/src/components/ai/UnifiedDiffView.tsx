import { Check, Columns2, Copy, ExternalLink, Rows2, WrapText } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { useCopyAction } from "@/components/ai/markdown/markdownUiPrimitives"
import { parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"

const EXT_LANG_MAP: Record<string, string> = {
  java: "java", py: "python", ts: "typescript", tsx: "tsx", js: "javascript", jsx: "jsx",
  json: "json", md: "markdown", yml: "yaml", yaml: "yaml", xml: "xml", html: "html",
  css: "css", sh: "bash", ps1: "powershell", sql: "sql", go: "go", rs: "rust",
}
const TOOL_BTN = "rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"

export function detectLanguage(path?: string): string {
  return path ? EXT_LANG_MAP[path.split(".").pop()?.toLowerCase() || ""] || "diff" : "diff"
}

export function parseJsonSafe(raw?: string): Record<string, unknown> | null {
  const trimmed = raw?.trim() || ""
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
  return { added, removed, sizeLabel: bytes >= 1024 ? `${Math.max(1, Math.round(bytes / 1024))}KB` : `${bytes}B` }
}

export function UnifiedDiffView({ file, patch, onOpenInDock }: { file?: string; patch: string; onOpenInDock?: () => void }) {
  const { t } = useTranslation()
  const [wrapLines, setWrapLines] = useState(false)
  const [diffStyle, setDiffStyle] = useState<"unified" | "split">("unified")
  const [copied, copyPatch] = useCopyAction(1500)
  const lang = detectLanguage(file)
  const parsedFile = file ? parseFileRef(file) : null

  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-sm)]">
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
        <div className="flex min-w-0 items-center gap-1.5">
          <WorkspaceFileIcon fileName={parsedFile?.basename} lang={lang} className="h-3.5 w-3.5" />
          <span className="truncate font-mono text-[var(--ai4j-text-primary)]">{file || lang}</span>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          {onOpenInDock && (
            <button type="button" onClick={onOpenInDock} title={t("agentBlocks.reviewInDockTip")} className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
              <ExternalLink className="h-3 w-3" /><span>{t("agentBlocks.reviewLabel")}</span>
            </button>
          )}
          <button type="button" onClick={() => setDiffStyle((s) => (s === "unified" ? "split" : "unified"))} title={diffStyle === "unified" ? t("agentBlocks.switchSplitDiff") : t("agentBlocks.switchUnifiedDiff")} className={TOOL_BTN}>
            {diffStyle === "unified" ? <Columns2 className="h-3.5 w-3.5" /> : <Rows2 className="h-3.5 w-3.5" />}
          </button>
          <button type="button" onClick={() => setWrapLines((v) => !v)} title={wrapLines ? t("agentBlocks.disableWrap") : t("agentBlocks.enableWrap")} className={cn(TOOL_BTN, wrapLines && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]")}>
            <WrapText className="h-3.5 w-3.5" />
          </button>
          <button type="button" onClick={() => copyPatch(patch)} title={t("agentBlocks.copyDiff")} className={TOOL_BTN}>
            {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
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
  title: string; subtitle: string; status: "running" | "idle" | "completed" | "error"
}

const STATUS_ALIASES: Record<string, RosterRow["status"]> = {
  running: "running", active: "running", in_progress: "running",
  completed: "completed", done: "completed", success: "completed", error: "error", failed: "error",
}
const ROSTER_STATUS_META: Record<RosterRow["status"], { labelKey: string; textCls: string; dotCls: string }> = {
  running: { labelKey: "agentBlocks.statusRunning", textCls: "text-[var(--ai4j-accent)]", dotCls: "animate-pulse bg-[var(--ai4j-accent)]" },
  completed: { labelKey: "agentBlocks.statusCompleted", textCls: "text-emerald-600 dark:text-emerald-400", dotCls: "bg-emerald-500" },
  error: { labelKey: "agentBlocks.statusFailed", textCls: "text-rose-600 dark:text-rose-400", dotCls: "bg-rose-500" },
  idle: { labelKey: "agentBlocks.statusIdle", textCls: "text-amber-500 dark:text-amber-400", dotCls: "bg-amber-500" },
}

export function tryParseSubagentRoster(raw?: string): RosterRow[] | null {
  const parsed = parseJsonSafe(raw)
  const arr = !parsed ? null : Array.isArray(parsed) ? parsed : [parsed.agents, parsed.activities, parsed.subagents, parsed.members].find(Array.isArray)
  if (!arr || arr.length === 0) return null
  const rows: RosterRow[] = []
  for (const item of arr) {
    if (!item || typeof item !== "object") continue
    const obj = item as Record<string, unknown>
    rows.push({
      title: String(obj.task || obj.summary || obj.role || obj.name || obj.title || obj.id || "agent"),
      subtitle: String(obj.id || obj.agentId || obj.name || obj.role || ""),
      status: STATUS_ALIASES[String(obj.status || obj.state || "idle").toLowerCase()] || "idle",
    })
  }
  return rows.length > 0 ? rows : null
}

export function ExpandedAgentRosterCard({ rows }: { rows: RosterRow[] }) {
  const { t } = useTranslation()
  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
      <div className="border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">{t("agentBlocks.callResult")}</div>
      <div className="max-h-72 divide-y divide-[var(--ai4j-border-subtle)] overflow-auto">
        {rows.map((r, i) => {
          const meta = ROSTER_STATUS_META[r.status]
          return (
            <div key={`${r.subtitle}-${i}`} className="flex items-center justify-between gap-3 bg-[var(--ai4j-surface-0)] px-3.5 py-2.5">
              <div className="min-w-0 flex-1">
                <div className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{r.title}</div>
                {r.subtitle && r.subtitle !== r.title && <div className="mt-0.5 truncate font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{r.subtitle}</div>}
              </div>
              <span className={cn("inline-flex shrink-0 items-center gap-1.5 text-[12px] font-medium", meta.textCls)}>
                <span className={cn("h-1.5 w-1.5 rounded-full", meta.dotCls)} /><span>{t(meta.labelKey)}</span>
              </span>
            </div>
          )
        })}
      </div>
    </div>
  )
}
