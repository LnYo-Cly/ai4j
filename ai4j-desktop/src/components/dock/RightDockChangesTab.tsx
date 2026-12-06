import {
  ArrowRight,
  Bot,
  CheckCircle2,
  ExternalLink,
  FileDiff,
  FileText,
  FolderOpen,
  Globe,
  Loader2,
  Search,
  Target,
  Terminal,
  X,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { HighlightText } from "@/components/ui/marker"
import { Tip } from "@/components/ui/tooltip"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type {
  ActiveGoal,
  AgentsSnapshot,
  BackgroundJobItem,
  DeliverableItem,
  FileSearchItem,
  JobsSnapshot,
  RightDockTab,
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
  onOpenFile: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
  onOpenInLivePreview: (target: string) => void
  onSelectDeliverable: (d: DeliverableItem | null) => void
  onInspectJob: (job: BackgroundJobItem) => void
  onSelectTab: (tab: RightDockTab) => void
  onToggleReviewed: (normPath: string) => void
  onMarkAllReviewed: (reviewed: boolean) => void
}

export function RightDockChangesTab({
  omniboxQuery,
  omniboxFiles,
  omniboxSearching,
  modifiedFiles,
  reviewedPaths,
  deliverables,
  agents,
  jobs,
  activeGoal,
  onOmniboxQueryChange,
  onOpenFile,
  onOpenInLivePreview,
  onSelectDeliverable,
  onInspectJob,
  onSelectTab,
  onToggleReviewed,
  onMarkAllReviewed,
}: RightDockChangesTabProps) {
  const { t } = useTranslation()

  const q = omniboxQuery.trim()
  const qLower = q.toLowerCase()
  const looksLikeUrlOrHtml =
    /^https?:\/\//i.test(q) ||
    /^(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])(:\d+)?(\/.*)?$/i.test(q) ||
    /\.html?$/i.test(q)
  const totalAdded = modifiedFiles.reduce((acc, f) => acc + (f.added || 0), 0)
  const totalRemoved = modifiedFiles.reduce((acc, f) => acc + (f.removed || 0), 0)
  const allAgentItems = agents?.activities ?? []
  const matchedDeliverables = q
    ? deliverables.filter(
        (d) =>
          d.title.toLowerCase().includes(qLower) || (d.path || "").toLowerCase().includes(qLower),
      )
    : deliverables.slice(0, 4)
  const matchedAgents = q
    ? allAgentItems.filter((a) =>
        [a.label, a.role, a.summary, a.id].filter(Boolean).join(" ").toLowerCase().includes(qLower),
      )
    : allAgentItems.slice(0, 4)
  const matchedJobs = q
    ? (jobs.jobs ?? []).filter(
        (j) =>
          j.command.toLowerCase().includes(qLower) || j.jobId.toLowerCase().includes(qLower),
      )
    : (jobs.jobs ?? []).slice(0, 3)

  const handleOmniboxSubmit = () => {
    if (!q) return
    if (looksLikeUrlOrHtml) {
      onOpenInLivePreview(q)
      return
    }
    if (omniboxFiles.length > 0) {
      onOpenFile(omniboxFiles[0].path)
      return
    }
    if (matchedDeliverables.length > 0) {
      onSelectDeliverable(matchedDeliverables[0])
      onSelectTab("deliverables")
      return
    }
    if (matchedAgents.length > 0) {
      onSelectTab("agents")
      return
    }
    if (matchedJobs.length > 0) {
      onInspectJob(matchedJobs[0])
      onSelectTab("jobs")
    }
  }

  const reviewedCount = modifiedFiles.filter((f) =>
    Boolean(reviewedPaths[normalizeReviewPath(f.path)]),
  ).length
  const allReviewed = modifiedFiles.length > 0 && reviewedCount === modifiedFiles.length

  return (
    <div className="space-y-4 p-3.5">
      {/* Sleek Compact Search / Preview Launcher */}
      <div className="flex h-8.5 items-center gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 transition-all focus-within:border-[var(--ai4j-accent)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)]">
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
              onOmniboxQueryChange("")
            }
          }}
          placeholder={t("dock.searchFilesPlaceholder")}
          className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
        />
        {omniboxSearching ? (
          <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" />
        ) : omniboxQuery ? (
          <button
            type="button"
            onClick={() => onOmniboxQueryChange("")}
            className="rounded-full p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            title={t("common.clearSearch")}
          >
            <X className="h-3 w-3" />
          </button>
        ) : null}
      </div>

      {q ? (
        <div className="space-y-3">
          {looksLikeUrlOrHtml && (
            <button
              type="button"
              onClick={() => onOpenInLivePreview(q)}
              className="flex w-full items-center gap-2.5 rounded-xl border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-3 py-2 text-left text-[12.5px] font-medium text-[var(--ai4j-accent)] transition-opacity hover:opacity-90 cursor-pointer"
            >
              <Globe className="h-4 w-4 shrink-0" />
              <span className="min-w-0 flex-1 truncate">
                {t("dock.openInPreview", { target: q })}
              </span>
              <ExternalLink className="h-3.5 w-3.5 shrink-0 opacity-70" />
            </button>
          )}

          {omniboxFiles.length > 0 && (
            <div>
              <div className="mb-1 px-1.5 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
                {t("rightDock.overview.workspaceFilesCount", { count: omniboxFiles.length })}
              </div>
              <div className="space-y-0.5">
                {omniboxFiles.map((f) => (
                  <button
                    key={f.path}
                    type="button"
                    onClick={() => onOpenFile(f.path)}
                    className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <WorkspaceFileIcon
                      fileName={f.displayPath || f.path}
                      className="h-3.5 w-3.5 shrink-0"
                    />
                    <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">
                      <HighlightText text={f.displayPath || f.path} query={q} />
                    </span>
                    {f.rootName && (
                      <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10px] text-[var(--ai4j-text-muted)]">
                        {f.rootName}
                      </span>
                    )}
                  </button>
                ))}
              </div>
            </div>
          )}

          {matchedDeliverables.length > 0 && (
            <div>
              <div className="mb-1 px-1.5 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
                {t("rightDock.overview.deliverablesCount", { count: matchedDeliverables.length })}
              </div>
              <div className="space-y-0.5">
                {matchedDeliverables.map((d) => (
                  <button
                    key={d.id}
                    type="button"
                    onClick={() => {
                      onSelectDeliverable(d)
                      onSelectTab("deliverables")
                    }}
                    className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                    <span className="min-w-0 flex-1 truncate">
                      <HighlightText text={d.title} query={q} />
                    </span>
                  </button>
                ))}
              </div>
            </div>
          )}

          {matchedAgents.length > 0 && (
            <div>
              <div className="mb-1 px-1.5 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
                {t("rightDock.overview.subagentsCount", { count: matchedAgents.length })}
              </div>
              <div className="space-y-0.5">
                {matchedAgents.map((a) => (
                  <button
                    key={a.id}
                    type="button"
                    onClick={() => onSelectTab("agents")}
                    className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <Bot className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                    <span className="min-w-0 flex-1 truncate">
                      <HighlightText text={a.label || a.role || a.id} query={q} />
                    </span>
                  </button>
                ))}
              </div>
            </div>
          )}

          {matchedJobs.length > 0 && (
            <div>
              <div className="mb-1 px-1.5 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
                {t("rightDock.overview.jobsCount", { count: matchedJobs.length })}
              </div>
              <div className="space-y-0.5">
                {matchedJobs.map((j) => (
                  <button
                    key={j.jobId}
                    type="button"
                    onClick={() => {
                      onInspectJob(j)
                      onSelectTab("jobs")
                    }}
                    className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                    <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">
                      <HighlightText text={j.command} query={q} />
                    </span>
                  </button>
                ))}
              </div>
            </div>
          )}

          {!omniboxSearching &&
            !looksLikeUrlOrHtml &&
            omniboxFiles.length === 0 &&
            matchedDeliverables.length === 0 &&
            matchedAgents.length === 0 &&
            matchedJobs.length === 0 && (
              <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] px-4 py-6 text-center text-[12px] text-[var(--ai4j-text-dim)]">
                {t("rightDock.overview.noSearchResults", { query: q })}
              </div>
            )}
        </div>
      ) : (
        <>
          {/* Pure Session Changes Diff Review Card (zero duplicate file tree) */}
          <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
            <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
              <span className="inline-flex min-w-0 items-center gap-1.5 text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                <FileDiff className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                <span className="truncate">{t("dock.modifiedFilesTitle")}</span>
                <span className="font-mono text-[11px] font-normal tabular-nums text-[var(--ai4j-text-dim)]">
                  {modifiedFiles.length}
                </span>
              </span>
              {modifiedFiles.length > 0 && (
                <div className="flex shrink-0 items-center gap-2">
                  <span className="font-mono text-[11px] tabular-nums">
                    <span className="text-emerald-600 dark:text-emerald-400">+{totalAdded}</span>{" "}
                    <span className="text-rose-500">-{totalRemoved}</span>
                  </span>
                </div>
              )}
            </div>

            {modifiedFiles.length > 0 && (
              <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-1.5 text-[11px]">
                <span className="tabular-nums text-[var(--ai4j-text-muted)]">
                  {t("dockModern.reviewedProgress", {
                    reviewed: reviewedCount,
                    total: modifiedFiles.length,
                  })}
                </span>
                <button
                  type="button"
                  onClick={() => onMarkAllReviewed(!allReviewed)}
                  className="font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                >
                  {allReviewed
                    ? t("dockWave3.unmarkAllReviewed")
                    : t("dockModern.markAllReviewed")}
                </button>
              </div>
            )}

            {modifiedFiles.length === 0 ? (
              <div className="flex flex-col items-center px-4 py-8 text-center">
                <div className="text-[12.5px] font-medium text-[var(--ai4j-text-secondary)]">
                  {t("dock.noModifiedFiles")}
                </div>
                <p className="mt-1 max-w-[260px] text-[11.5px] leading-relaxed text-[var(--ai4j-text-dim)]">
                  {t("dock.noModifiedHint")}
                </p>
                <button
                  type="button"
                  data-testid="dock-empty-browse-files-btn"
                  onClick={() => onSelectTab("files")}
                  className="mt-3.5 inline-flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-1.5 text-[11.5px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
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
                    <div
                      key={mf.path}
                      className={cn(
                        "group flex items-center justify-between gap-2 px-3 py-2 text-[12px] transition-colors hover:bg-[var(--ai4j-alpha-subtle)]",
                        isReviewed && "opacity-60",
                      )}
                    >
                      <button
                        type="button"
                        onClick={() => onOpenFile(mf.path, { preferDiff: true })}
                        title={mf.path}
                        className="flex min-w-0 flex-1 items-center gap-2 text-left cursor-pointer"
                      >
                        <WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" />
                        <div className="min-w-0 flex-1">
                          <div
                            className={cn(
                              "truncate font-medium text-[var(--ai4j-text-primary)] group-hover:text-[var(--ai4j-accent)]",
                              isReviewed && "line-through",
                            )}
                          >
                            {base}
                          </div>
                          {dir && (
                            <div className="truncate font-mono text-[10px] text-[var(--ai4j-text-dim)]">
                              {dir}
                            </div>
                          )}
                        </div>
                      </button>
                      <div className="flex shrink-0 items-center gap-1.5">
                        <span className="font-mono text-[10.5px] tabular-nums">
                          {mf.added > 0 && (
                            <span className="text-emerald-600 dark:text-emerald-400">
                              +{mf.added}
                            </span>
                          )}
                          {mf.added > 0 && mf.removed > 0 && " "}
                          {mf.removed > 0 && <span className="text-rose-500">-{mf.removed}</span>}
                        </span>
                        <Tip content={t("dock.reviewed")}>
                          <button
                            type="button"
                            onClick={() => onToggleReviewed(norm)}
                            className={cn(
                              "rounded p-0.5 transition-colors cursor-pointer",
                              isReviewed
                                ? "text-emerald-500"
                                : "text-[var(--ai4j-text-dim)] opacity-0 hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100",
                            )}
                          >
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

          {/* Active Goal summary only when present */}
          {activeGoal && (
            <div className="flex items-start gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px] text-[var(--ai4j-text-secondary)]">
              <Target className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="min-w-0 flex-1 leading-snug">{activeGoal.title}</span>
            </div>
          )}
        </>
      )}
    </div>
  )
}
