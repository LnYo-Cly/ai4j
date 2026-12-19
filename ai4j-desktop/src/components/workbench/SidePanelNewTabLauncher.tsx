import { useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"
import type { SidePanelTarget } from "@/lib/workbenchOverview"

export interface LauncherToolEntry {
  target: SidePanelTarget
  label: string
  icon: React.ComponentType<{ className?: string }>
}

export interface SidePanelNewTabLauncherProps {
  tools: LauncherToolEntry[]
  onSelectTarget: (target: SidePanelTarget) => void
  onOpenFile: (path: string) => void
  onOpenInLivePreview: (target: string) => void
  runningSubagents: number
  runningJobs: number
  modifiedFiles: Array<{ path: string; added: number; removed: number }>
}

const ENTRY_CLS = "flex w-full cursor-pointer items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[13px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"

/** Unified `+` New Tab launcher for the right side panel. */
export function SidePanelNewTabLauncher({
  tools, onSelectTarget, onOpenFile, onOpenInLivePreview, runningSubagents, runningJobs, modifiedFiles,
}: SidePanelNewTabLauncherProps) {
  const { t } = useTranslation()
  const [query, setQuery] = useState("")
  const composingRef = useRef(false)
  const normalized = query.trim().toLowerCase()

  const filteredTools = useMemo(
    () => (normalized ? tools.filter((tool) => tool.label.toLowerCase().includes(normalized)) : tools),
    [tools, normalized],
  )
  const filteredFiles = useMemo(
    () => (normalized ? modifiedFiles.filter((f) => f.path.toLowerCase().includes(normalized)).slice(0, 8) : modifiedFiles.slice(0, 6)),
    [modifiedFiles, normalized],
  )
  const looksLikeUrl = /^(https?:\/\/|localhost|\d+\.\d+\.\d+\.\d+|file:)/i.test(query.trim())

  return (
    <div data-testid="side-panel-new-tab-launcher" className="flex h-full min-h-0 flex-col overflow-y-auto px-3 py-3">
      <input
        data-testid="side-panel-launcher-search"
        value={query}
        onChange={(e) => setQuery(e.target.value)}
        onCompositionStart={() => { composingRef.current = true }}
        onCompositionEnd={() => { composingRef.current = false }}
        onKeyDown={(e) => {
          if (composingRef.current || e.nativeEvent.isComposing || e.keyCode === 229) return
          if (e.key === "Enter" && looksLikeUrl) {
            e.preventDefault()
            onOpenInLivePreview(query.trim())
          }
        }}
        placeholder={t("overviewPanel.launcherSearchPlaceholder")}
        aria-label={t("overviewPanel.launcherSearchPlaceholder")}
        className="w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-[13px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
      />

      {looksLikeUrl && (
        <button type="button" data-testid="side-panel-launcher-open-url" onClick={() => onOpenInLivePreview(query.trim())} className={cn(ENTRY_CLS, "mt-2")}>
          <span className="truncate">{t("overviewPanel.launcherOpenUrl", { url: query.trim() })}</span>
        </button>
      )}

      <div className="mt-3 flex flex-col">
        {filteredTools.map((tool) => {
          const Icon = tool.icon
          return (
            <button key={tool.target} type="button" data-testid={`side-panel-launcher-tool-${tool.target}`} onClick={() => onSelectTarget(tool.target)} className={ENTRY_CLS}>
              <Icon className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
              <span className="truncate">{tool.label}</span>
            </button>
          )
        })}
        {filteredTools.length === 0 && !looksLikeUrl && (
          <div className="px-2.5 py-2 text-[12px] text-[var(--ai4j-text-dim)]">{t("overviewPanel.launcherNoMatches")}</div>
        )}
      </div>

      {(runningSubagents > 0 || runningJobs > 0) && (
        <div className="mt-3 border-t border-[var(--ai4j-border-subtle)] pt-2">
          {runningSubagents > 0 && (
            <button type="button" data-testid="side-panel-launcher-subagents" onClick={() => onSelectTarget("agents")} className={ENTRY_CLS}>
              <span className="tabular-nums">{t("overviewPanel.launcherSubagentsRunning", { count: runningSubagents })}</span>
            </button>
          )}
          {runningJobs > 0 && (
            <button type="button" data-testid="side-panel-launcher-jobs" onClick={() => onSelectTarget("jobs")} className={ENTRY_CLS}>
              <span className="tabular-nums">{t("overviewPanel.launcherJobsRunning", { count: runningJobs })}</span>
            </button>
          )}
        </div>
      )}

      {filteredFiles.length > 0 && (
        <div className="mt-3 border-t border-[var(--ai4j-border-subtle)] pt-2">
          {filteredFiles.map((f) => {
            const basename = f.path.replace(/\\/g, "/").split("/").pop() || f.path
            return (
              <button key={f.path} type="button" data-testid="side-panel-launcher-file" onClick={() => onOpenFile(f.path)} className={ENTRY_CLS}>
                <WorkspaceFileIcon fileName={basename} className="h-3.5 w-3.5 shrink-0" />
                <span className="min-w-0 flex-1 truncate">{basename}</span>
                <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">+{f.added} -{f.removed}</span>
              </button>
            )
          })}
        </div>
      )}
    </div>
  )
}