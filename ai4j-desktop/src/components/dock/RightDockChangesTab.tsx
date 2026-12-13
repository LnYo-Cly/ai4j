import {
  ArrowRight, Bot, CheckCircle2, Columns2, ExternalLink, FileDiff, FileText,
  FolderOpen, Globe, Loader2, Search, Target, Terminal, X,
} from "lucide-react"
import type { ReactNode } from "react"
import { useTranslation } from "react-i18next"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { HighlightText } from "@/components/ui/marker"
import { Tip } from "@/components/ui/tooltip"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type {
  ActiveGoal, AgentsSnapshot, BackgroundJobItem, DeliverableItem,
  FileSearchItem, JobsSnapshot, RightDockTab,
} from "@/types"

export interface RightDockChangesTabProps {
  omniboxQuery: string
  omniboxFiles: FileSearchItem[]
  omniboxSearching: boolean
  modifiedFiles: Array<{ path: string; added: number; removed: number }>
  reviewedPaths: Record<string, boolean>
  deliverables: DeliverableItem[]
  agents: AgentsSnapshot | null
  jobs: JobsSnapshot
  activeGoal?: ActiveGoal | null
  onOmniboxQueryChange: (q: string) => void
  onOpenFile: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
  onOpenDiffPane?: (path: string) => void
  onOpenInLivePreview: (target: string) => void
  onSelectDeliverable: (d: DeliverableItem | null) => void
  onInspectJob: (job: BackgroundJobItem) => void
  onSelectTab: (tab: RightDockTab) => void
  onToggleReviewed: (normPath: string) => void
  onMarkAllReviewed: (reviewed: boolean) => void
}

const ROW_CLS = "flex w-full cursor-pointer items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[13px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

const SearchGroup = ({ title, count, children }: { title: string; count: number; children: ReactNode }) =>
  count === 0 ? null : (
    <div>
      <div className="mb-1 px-1.5 text-[13px] font-medium text-[var(--ai4j-text-dim)]">{title}</div>
      <div className="space-y-0.5">{children}</div>
    </div>
  )

const SearchRow = ({ icon, text, query, mono, badge, filePath, onClick }: { icon: ReactNode; text: string; query: string; mono?: boolean; badge?: string; filePath?: string; onClick: () => void }) => (
  <button type="button" data-side-panel-file-path={filePath} onClick={onClick} className={ROW_CLS}>
    {icon}
    <span className={cn("min-w-0 flex-1 truncate", mono && "font-mono")}><HighlightText text={text} query={query} /></span>
    {badge && <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[var(--ai4j-text-muted)]">{badge}</span>}
  </button>
)

export function RightDockChangesTab({
  omniboxQuery, omniboxFiles, omniboxSearching, modifiedFiles, reviewedPaths,
  deliverables, agents, jobs, activeGoal, onOmniboxQueryChange, onOpenFile,
  onOpenDiffPane, onOpenInLivePreview, onSelectDeliverable, onInspectJob, onSelectTab,
  onToggleReviewed, onMarkAllReviewed,
}: RightDockChangesTabProps) {
  const { t } = useTranslation()
  const q = omniboxQuery.trim()
  const qLower = q.toLowerCase()
  const looksLikeUrlOrHtml = /^https?:\/\//i.test(q) || /^(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])(:\d+)?(\/.*)?$/i.test(q) || /\.html?$/i.test(q)
  const totalAdded = modifiedFiles.reduce((acc, f) => acc + (f.added || 0), 0)
  const totalRemoved = modifiedFiles.reduce((acc, f) => acc + (f.removed || 0), 0)
  const allAgents = agents?.activities ?? []
  const matchedDeliverables = q ? deliverables.filter((d) => d.title.toLowerCase().includes(qLower) || (d.path || "").toLowerCase().includes(qLower)) : deliverables.slice(0, 4)
  const matchedAgents = q ? allAgents.filter((a) => [a.label, a.role, a.summary, a.id].filter(Boolean).join(" ").toLowerCase().includes(qLower)) : allAgents.slice(0, 4)
  const matchedJobs = q ? (jobs.jobs ?? []).filter((j) => j.command.toLowerCase().includes(qLower) || j.jobId.toLowerCase().includes(qLower)) : (jobs.jobs ?? []).slice(0, 3)

  const openDeliverable = (d: DeliverableItem) => {
    onSelectDeliverable(d)
    onSelectTab("deliverables")
  }
  const openJob = (j: BackgroundJobItem) => {
    onInspectJob(j)
    onSelectTab("jobs")
  }
  const handleOmniboxSubmit = () => {
    if (!q) return
    if (looksLikeUrlOrHtml) return onOpenInLivePreview(q)
    if (omniboxFiles.length > 0) return onOpenFile(omniboxFiles[0].path)
    if (matchedDeliverables.length > 0) return openDeliverable(matchedDeliverables[0])
    if (matchedAgents.length > 0) return onSelectTab("agents")
    if (matchedJobs.length > 0) openJob(matchedJobs[0])
  }

  const reviewedCount = modifiedFiles.filter((f) => Boolean(reviewedPaths[normalizeReviewPath(f.path)])).length
  const allReviewed = modifiedFiles.length > 0 && reviewedCount === modifiedFiles.length
  const noSearchHits = !omniboxSearching && !looksLikeUrlOrHtml && !omniboxFiles.length && !matchedDeliverables.length && !matchedAgents.length && !matchedJobs.length

  return (
    <div className="space-y-4 p-3.5">
      <div className="flex h-9 items-center gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 transition-colors focus-within:border-[var(--ai4j-accent)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)]">
        <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <input
          type="text"
          value={omniboxQuery}
          onChange={(e) => onOmniboxQueryChange(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault()
              handleOmniboxSubmit()
            } else if (e.key === "Escape" && omniboxQuery) {
              e.preventDefault()
              e.stopPropagation()
              onOmniboxQueryChange("")
            }
          }}
          placeholder={t("dock.searchFilesPlaceholder")}
          className="min-w-0 flex-1 bg-transparent text-[13px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
        />
        {omniboxSearching ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" /> : omniboxQuery ? (
          <button type="button" onClick={() => onOmniboxQueryChange("")} title={t("common.clearSearch")} aria-label={t("common.clearSearch")} className="cursor-pointer rounded-full p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><X className="h-3 w-3" /></button>
        ) : null}
      </div>

      {q ? (
        <div className="space-y-3">
          {looksLikeUrlOrHtml && (
            <button type="button" onClick={() => onOpenInLivePreview(q)} className="flex w-full cursor-pointer items-center gap-2.5 rounded-xl border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-3 py-2 text-left text-[13px] font-medium text-[var(--ai4j-accent)] transition-opacity hover:opacity-90">
              <Globe className="h-4 w-4 shrink-0" />
              <span className="min-w-0 flex-1 truncate">{t("dock.openInPreview", { target: q })}</span>
              <ExternalLink className="h-3.5 w-3.5 shrink-0 opacity-70" />
            </button>
          )}
          <SearchGroup title={t("rightDock.overview.workspaceFilesCount", { count: omniboxFiles.length })} count={omniboxFiles.length}>
            {omniboxFiles.map((f) => <SearchRow key={f.path} mono badge={f.rootName} filePath={normalizeReviewPath(f.path)} text={f.displayPath || f.path} query={q} onClick={() => onOpenFile(f.path)} icon={<WorkspaceFileIcon fileName={f.displayPath || f.path} className="h-3.5 w-3.5 shrink-0" />} />)}
          </SearchGroup>
          <SearchGroup title={t("rightDock.overview.deliverablesCount", { count: matchedDeliverables.length })} count={matchedDeliverables.length}>
            {matchedDeliverables.map((d) => <SearchRow key={d.id} text={d.title} query={q} onClick={() => openDeliverable(d)} icon={<FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />} />)}
          </SearchGroup>
          <SearchGroup title={t("rightDock.overview.subagentsCount", { count: matchedAgents.length })} count={matchedAgents.length}>
            {matchedAgents.map((a) => <SearchRow key={a.id} text={a.label || a.role || a.id} query={q} onClick={() => onSelectTab("agents")} icon={<Bot className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />} />)}
          </SearchGroup>
          <SearchGroup title={t("rightDock.overview.jobsCount", { count: matchedJobs.length })} count={matchedJobs.length}>
            {matchedJobs.map((j) => <SearchRow key={j.jobId} mono text={j.command} query={q} onClick={() => openJob(j)} icon={<Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />} />)}
          </SearchGroup>
          {noSearchHits && <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] px-4 py-6 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("rightDock.overview.noSearchResults", { query: q })}</div>}
        </div>
      ) : (
        <>
          <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[13px]">
            <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
              <span className="inline-flex min-w-0 items-center gap-1.5 font-semibold text-[var(--ai4j-text-primary)]">
                <FileDiff className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                <span className="truncate">{t("dock.modifiedFilesTitle")}</span>
                <span className="font-mono font-normal tabular-nums text-[var(--ai4j-text-dim)]">{modifiedFiles.length}</span>
              </span>
              {modifiedFiles.length > 0 && (
                <span className="shrink-0 font-mono tabular-nums">
                  <span className="text-emerald-600 dark:text-emerald-400">+{totalAdded}</span>{" "}
                  <span className="text-rose-500">-{totalRemoved}</span>
                </span>
              )}
            </div>
            {modifiedFiles.length > 0 && (
              <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-1.5">
                <span className="tabular-nums text-[var(--ai4j-text-muted)]">{t("dockModern.reviewedProgress", { reviewed: reviewedCount, total: modifiedFiles.length })}</span>
                <button type="button" onClick={() => onMarkAllReviewed(!allReviewed)} className="cursor-pointer font-medium text-[var(--ai4j-accent)] hover:underline">{allReviewed ? t("dockWave3.unmarkAllReviewed") : t("dockModern.markAllReviewed")}</button>
              </div>
            )}
            {modifiedFiles.length === 0 ? (
              <div className="flex flex-col items-center px-4 py-8 text-center">
                <div className="font-medium text-[var(--ai4j-text-secondary)]">{t("dock.noModifiedFiles")}</div>
                <button type="button" data-testid="dock-empty-browse-files-btn" onClick={() => onSelectTab("files")} className="mt-3.5 inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-1.5 font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                  <FolderOpen className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  <span>{t("dockWave3.browseWorkspaceFiles")}</span>
                  <ArrowRight className="h-3 w-3 opacity-70" />
                </button>
              </div>
            ) : (
              <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                {modifiedFiles.map((mf) => {
                  const norm = normalizeReviewPath(mf.path)
                  const parts = norm.split("/")
                  const base = parts.pop() || norm
                  const dir = parts.join("/")
                  const isReviewed = Boolean(reviewedPaths[norm])
                  return (
                    <div key={mf.path} className={cn("group flex items-center justify-between gap-2 px-3 py-2 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]", isReviewed && "opacity-60")}>
                      <button type="button" data-side-panel-file-path={norm} onClick={() => onOpenFile(mf.path, { preferDiff: true })} title={mf.path} className="flex min-w-0 flex-1 cursor-pointer items-center gap-2 text-left">
                        <WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" />
                        <div className="min-w-0 flex-1">
                          <div className={cn("truncate font-medium text-[var(--ai4j-text-primary)] group-hover:text-[var(--ai4j-accent)]", isReviewed && "line-through")}>{base}</div>
                          {dir && <div className="truncate font-mono text-[var(--ai4j-text-dim)]">{dir}</div>}
                        </div>
                      </button>
                      <div className="flex shrink-0 items-center gap-1.5">
                        <span className="font-mono tabular-nums">
                          {mf.added > 0 && <span className="text-emerald-600 dark:text-emerald-400">+{mf.added}</span>}
                          {mf.added > 0 && mf.removed > 0 && " "}
                          {mf.removed > 0 && <span className="text-rose-500">-{mf.removed}</span>}
                        </span>
                        {onOpenDiffPane && (
                          <Tip content={t("panes.openDiffInPane")}>
                            <button type="button" data-testid={`open-diff-pane-${norm}`} aria-label={t("panes.openDiffInPane")} title={t("panes.openDiffInPane")} onClick={() => onOpenDiffPane(mf.path)} className="cursor-pointer rounded p-0.5 text-[var(--ai4j-text-muted)] opacity-0 transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 focus-visible:opacity-100">
                              <Columns2 className="h-3.5 w-3.5" />
                            </button>
                          </Tip>
                        )}
                        <Tip content={t("dock.reviewed")}>
                          <button type="button" aria-label={t("dock.reviewed")} aria-pressed={isReviewed} onClick={() => onToggleReviewed(norm)} className={cn("cursor-pointer rounded p-0.5 transition-colors", isReviewed ? "text-emerald-500" : "text-[var(--ai4j-text-muted)] opacity-0 hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 focus-visible:opacity-100")}>
                            <CheckCircle2 className="h-3.5 w-3.5" />
                          </button>
                        </Tip>
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
          </div>
          {activeGoal && (
            <div className="flex items-start gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[13px] text-[var(--ai4j-text-secondary)]">
              <Target className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="min-w-0 flex-1 leading-snug">{activeGoal.title}</span>
            </div>
          )}
        </>
      )}
    </div>
  )
}
