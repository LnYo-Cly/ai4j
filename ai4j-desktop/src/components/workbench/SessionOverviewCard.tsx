import { Archive, BookOpen, ChevronRight, Columns2, FileDiff, FileText, Folder, GitBranch, MoreVertical, PanelRight, ShieldCheck, Terminal, Wrench, X } from "lucide-react"
import type React from "react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { DeliverableScopeBadge } from "@/components/ai/DeliverableCard"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { Badge } from "@/components/ui/badge"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { normalizeDeliverableItem } from "@/lib/deliverableHonesty"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { deriveTaskRecoveryContext } from "@/lib/sessionTaskRecovery"
import { cn, formatDuration } from "@/lib/utils"
import { computeDiffTotals, deriveSessionKnowledgeCitations, deriveSessionSkillsUsed, isHtmlDeliverable, type AsyncSyncConflictItem, type SessionSkillUsage, type SidePanelTarget } from "@/lib/workbenchOverview"
import { normalizeActivityQuadState, resolveAgentEntityKind } from "@/lib/workerRouting"
import type { AgentActivityItem, AgentsSnapshot, BackgroundJobItem, ChatTurn, DeliverableItem, HarnessOverview, JobsSnapshot, SessionListItem, SkillItem } from "@/types"
import type { IcebergInboxItem } from "@/types/iceberg"
import type { DatasetView, KnowledgeCitationItem } from "@/types/knowledge"

export type OverviewSurfaceMode = "inline" | "overlay" | "mobile"

export interface SessionOverviewCardProps {
  modifiedFiles: Array<{ path: string; added: number; removed: number }>; deliverables: DeliverableItem[]; agents: AgentsSnapshot | null
  jobs: JobsSnapshot; harnessOverview?: HarnessOverview | null; sessions?: SessionListItem[]; pendingItems?: IcebergInboxItem[]; syncConflicts?: AsyncSyncConflictItem[]
  turns?: ChatTurn[]; availableSkills?: SkillItem[]; usedSkills?: SessionSkillUsage[]; citationsByTurn?: Record<string, KnowledgeCitationItem[]>
  knowledgeCitations?: KnowledgeCitationItem[]; datasets?: DatasetView[]; mobileSheet?: boolean; surfaceMode?: OverviewSurfaceMode
  onOpenTarget: (target: SidePanelTarget) => void; onOpenDecisions?: (scope?: "workspace" | "all") => void; onOpenCapabilities?: () => void
  onOpenFile: (path: string, opts?: { preferDiff?: boolean }) => void; onSelectDeliverable?: (item: DeliverableItem) => void
  onSelectTask?: (taskId: string) => void; onSelectWorker?: (workerId: string) => void; onOpenWorkerPane?: (worker: AgentActivityItem) => void; onInspectJob?: (job: BackgroundJobItem) => void
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
  onOpenInKnowledge?: (datasetId: string, documentId: string, focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null }) => void
  onOpenControlPlane: () => void; onClose?: () => void
}

type SectionKey = "workers" | "jobs" | "deliverables" | "files" | "tasks" | "skills"
const ROW_CLS = "ai4j-interactive flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg px-2 py-1.5 text-left text-[13px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-[0.99]"
const NAV_ROW_CLS = "ai4j-interactive flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg px-2 py-1.5 text-left text-[13px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-[0.99]"
const PENDING_CLS = "ai4j-interactive flex w-full cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-elevated)] px-2 py-1.5 text-left text-xs text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-soft)]"
const MENU_ITEM_CLS = "flex w-full cursor-pointer items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[13px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"
const DEFAULT_VISIBLE_FILES = 4

function splitFileDisplayPath(rawPath: string): { base: string; dir: string } {
  const norm = normalizeReviewPath(rawPath)
  const idx = norm.lastIndexOf("/")
  if (idx <= 0) return { base: norm || rawPath, dir: "" }
  return { base: norm.slice(idx + 1), dir: norm.slice(0, idx) }
}

function SectionBlock({ testId, title, count, extra, open, onToggle, children }: { testId: string; title: string; count: number; extra?: React.ReactNode; open: boolean; onToggle: () => void; children: React.ReactNode }) {
  return (
    <section data-testid={testId} className="border-t border-[var(--ai4j-border-subtle)] pt-2">
      <div className="flex items-center justify-between gap-1.5 px-1.5 py-0.5">
        <button type="button" aria-expanded={open} onClick={onToggle} className="group flex min-w-0 flex-1 cursor-pointer items-center gap-1.5 text-left text-xs font-medium text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]">
          <span className="truncate">{title}</span>
          <span className="shrink-0 rounded bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 font-mono text-xs leading-none font-normal tabular-nums text-[var(--ai4j-text-muted)]">{count}</span>
          <ChevronRight className={cn("h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)] opacity-0 transition-[transform,opacity] duration-150 group-hover:opacity-100", open ? "rotate-90" : "opacity-60")} />
        </button>
        {extra}
      </div>
      {open && <div className="ai4j-collapse-in mt-1 flex flex-col gap-0.5">{children}</div>}
    </section>
  )
}

function OverviewRow({ icon, label, subLabel, labelCls, right, onClick, title, testId }: { icon?: React.ReactNode; label: string; subLabel?: string; labelCls?: string; right?: React.ReactNode; onClick: () => void; title?: string; testId?: string }) {
  return (
    <button type="button" data-testid={testId} onClick={onClick} title={title} className={ROW_CLS}>
      <span className="flex min-w-0 flex-1 items-center gap-2">
        {icon}
        <span className="flex min-w-0 flex-1 items-baseline gap-1.5">
          <span className={cn("truncate", labelCls)}>{label}</span>
          {subLabel && <span className="min-w-0 shrink truncate text-xs text-[var(--ai4j-text-dim)]">{subLabel}</span>}
        </span>
      </span>
      {right}
    </button>
  )
}

export function SessionOverviewCard(p: SessionOverviewCardProps) {
  const { t } = useTranslation()
  const { pendingItems = [], syncConflicts = [], turns = [], availableSkills = [], citationsByTurn = {}, datasets = [], sessions = [] } = p
  const [collapsed, setCollapsed] = useState<Partial<Record<SectionKey, boolean>>>({})
  const [showAllFiles, setShowAllFiles] = useState(false)
  const [menuOpen, setMenuOpen] = useState(false)
  const toggle = (key: SectionKey) => setCollapsed((prev) => ({ ...prev, [key]: !prev[key] }))

  const surfaceMode: OverviewSurfaceMode = p.surfaceMode ?? (p.mobileSheet ? "mobile" : "inline")
  const diffTotals = useMemo(() => computeDiffTotals(p.modifiedFiles), [p.modifiedFiles])
  const activities = p.agents?.activities ?? []
  const runtimes = p.harnessOverview?.runtimes ?? []
  const runningWorkers = activities.filter((a) => (a.status || "").toLowerCase() === "running").length
  const jobList = p.jobs.jobs ?? []
  const tasks = p.harnessOverview?.tasks ?? []
  const evidenceCount = p.harnessOverview?.evidence?.length ?? 0
  const usedSkills = useMemo(() => p.usedSkills ?? deriveSessionSkillsUsed(turns, availableSkills), [p.usedSkills, turns, availableSkills])
  const citations = useMemo(() => p.knowledgeCitations ?? deriveSessionKnowledgeCitations(citationsByTurn, datasets), [p.knowledgeCitations, citationsByTurn, datasets])
  const dedupPendingItems = useMemo(() => {
    const conflictIds = new Set(syncConflicts.map((c) => c.id))
    return pendingItems.filter((it) => !conflictIds.has(it.id))
  }, [pendingItems, syncConflicts])
  const pendingCount = dedupPendingItems.length + syncConflicts.length
  const skillsTotal = usedSkills.length + citations.length
  const hasAnySection = Boolean(activities.length || jobList.length || p.deliverables.length || p.modifiedFiles.length || tasks.length || evidenceCount || skillsTotal)
  const visibleFiles = showAllFiles ? p.modifiedFiles : p.modifiedFiles.slice(0, DEFAULT_VISIBLE_FILES)

  const fire = (fn: () => void) => {
    setMenuOpen(false)
    fn()
    p.onClose?.()
  }
  const jump = (target: SidePanelTarget, before?: () => void) => {
    setMenuOpen(false)
    before?.()
    p.onOpenTarget(target)
    p.onClose?.()
  }
  const openDecisionsAll = () => fire(() => (p.onOpenDecisions ? p.onOpenDecisions("all") : p.onOpenTarget("decisions")))
  const openCitation = (cit: KnowledgeCitationItem) => {
    if (p.onOpenInKnowledge) p.onOpenInKnowledge(cit.datasetId, cit.documentId, { chunkId: cit.chunkId, startOffset: cit.startOffset, endOffset: cit.endOffset })
    else if (p.onOpenKnowledgeCitation) {
      p.onOpenKnowledgeCitation(cit, citations)
      p.onOpenTarget("knowledge")
    }
    p.onClose?.()
  }

  const surfaceCls = surfaceMode === "mobile"
    ? "max-h-[82dvh] w-full max-w-none bg-transparent"
    : surfaceMode === "overlay"
      ? "max-h-full w-[272px] max-w-[calc(100vw-24px)] rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md dark:ring-1 dark:ring-white/[0.08]"
      : "max-h-full w-[264px] rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-[var(--ai4j-shadow-sm)]"

  return (
    <div data-testid="session-overview-card" data-surface-mode={surfaceMode} className={cn("flex flex-col overflow-hidden text-[var(--ai4j-text-primary)]", surfaceCls)}>
      <div className="flex shrink-0 items-center justify-between gap-2 px-3 pt-2.5 pb-1">
        <span className="text-xs font-medium tracking-tight text-[var(--ai4j-text-dim)]">{t("overviewPanel.title")}</span>
        <div className="flex items-center gap-0.5">
          {p.mobileSheet ? (
            p.onClose && <button type="button" data-testid="mobile-overview-close" onClick={p.onClose} aria-label={t("common.close")} className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><X className="h-4 w-4" /></button>
          ) : (
            <Popover open={menuOpen} onOpenChange={setMenuOpen}>
              <PopoverTrigger asChild>
                <button type="button" data-testid="overview-more-btn" aria-label={t("overviewPanel.moreActions")} title={t("overviewPanel.moreActions")} className="flex h-6 w-6 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                  <MoreVertical className="h-3.5 w-3.5" />
                </button>
              </PopoverTrigger>
              <PopoverContent align="end" sideOffset={4} className="w-44 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-1 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
                <button type="button" onClick={() => jump("changes")} className={MENU_ITEM_CLS}>
                  <PanelRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  <span>{t("overviewPanel.openSidePanel")}</span>
                </button>
                {p.onClose && (
                  <button type="button" onClick={() => { setMenuOpen(false); p.onClose?.() }} className={MENU_ITEM_CLS}>
                    <X className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                    <span>{t("common.close")}</span>
                  </button>
                )}
              </PopoverContent>
            </Popover>
          )}
        </div>
      </div>

      <div className="flex min-h-0 flex-1 flex-col gap-2 overflow-y-auto px-2 pb-2.5 text-[13px]">
        {pendingCount > 0 && (
          <section data-testid="overview-pending-section" className="mx-1 rounded-lg border border-[var(--ai4j-warning-border)]/70 bg-[var(--ai4j-warning-soft)]/45 p-2">
            <div className="flex items-center justify-between gap-2 px-0.5">
              <div className="flex items-center gap-1.5 text-xs font-semibold text-[var(--ai4j-text-primary)]">
                <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ai4j-warning-solid)]" aria-hidden="true" />
                <span>{t("overviewPanel.pendingTitle")}</span>
                <span className="font-mono tabular-nums text-[var(--ai4j-warning)]">{pendingCount}</span>
              </div>
              <button type="button" data-testid="overview-pending-open-btn" onClick={openDecisionsAll} className="cursor-pointer text-xs font-medium text-[var(--ai4j-accent-text)] underline-offset-2 hover:underline">{t("overviewPanel.pendingViewAll", { count: pendingCount })}</button>
            </div>
            <div className="mt-1.5 flex flex-col gap-1">
              {syncConflicts.slice(0, 2).map((c) => <button key={c.id} type="button" onClick={openDecisionsAll} className={PENDING_CLS}><GitBranch className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-danger)]" /><span className="min-w-0 flex-1 truncate font-medium">{c.title}</span><Badge variant="rose">{c.code || "EPOCH_FENCED"}</Badge></button>)}
              {dedupPendingItems.slice(0, Math.max(1, 3 - syncConflicts.length)).map((item) => <button key={item.id} type="button" onClick={openDecisionsAll} className={PENDING_CLS}><ShieldCheck className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" /><span className="min-w-0 flex-1 truncate font-medium">{item.title}</span></button>)}
            </div>
          </section>
        )}

        <nav data-testid="overview-quick-grid" aria-label={t("overviewPanel.title")} className="flex flex-col gap-0.5">
          <button type="button" data-testid="overview-quick-review" onClick={() => jump("changes")} className={NAV_ROW_CLS}>
            <span className="flex min-w-0 items-center gap-2">
              <FileDiff className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              <span className="truncate">{t("overviewPanel.quickReview")}</span>
            </span>
            {diffTotals.fileCount > 0 && (
              <span data-testid="overview-review-diff-stat" className="shrink-0 font-mono text-xs tabular-nums">
                <span className="text-[var(--ai4j-diff-added)]">+{diffTotals.added}</span>{" "}
                <span className="text-[var(--ai4j-diff-removed)]">-{diffTotals.removed}</span>
              </span>
            )}
          </button>
          <button type="button" data-testid="overview-quick-files" onClick={() => fire(() => p.onOpenTarget("files"))} className={NAV_ROW_CLS}>
            <span className="flex min-w-0 items-center gap-2">
              <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              <span className="truncate">{t("overviewPanel.quickFiles")}</span>
            </span>
          </button>
          <button type="button" data-testid="overview-quick-preview" onClick={() => fire(() => p.onOpenTarget("preview"))} className={NAV_ROW_CLS}>
            <span className="flex min-w-0 items-center gap-2">
              <Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              <span className="truncate">{t("overviewPanel.quickPreview")}</span>
            </span>
          </button>
          <button type="button" data-testid="overview-quick-control-plane" onClick={() => fire(p.onOpenControlPlane)} className={NAV_ROW_CLS}>
            <span className="flex min-w-0 items-center gap-2">
              <ShieldCheck className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              <span className="truncate">{t("overviewPanel.quickControlPlane")}</span>
            </span>
            <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
          </button>
        </nav>

        {activities.length > 0 && (
          <SectionBlock testId="overview-section-workers" title={t("overviewPanel.sectionWorkers")} count={activities.length} open={!collapsed.workers} onToggle={() => toggle("workers")} extra={<div className="flex items-center gap-1.5">{runningWorkers > 0 && <Badge variant="emerald">{t("overviewPanel.runningBadge", { count: runningWorkers })}</Badge>}<button type="button" onClick={() => jump("agents")} className="cursor-pointer text-xs font-medium text-[var(--ai4j-accent)] hover:underline">{t("overviewPanel.sectionWorkersCanvas")}</button></div>}>
            {activities.slice(0, 6).map((act) => {
              const entity = resolveAgentEntityKind(act)
              const quad = normalizeActivityQuadState(act, p.harnessOverview)
              const dotCls = quad === "working" ? "bg-[var(--radix-blue-9)]" : quad === "needs_you" ? "bg-[var(--radix-amber-9)]" : quad === "blocked" ? "bg-[var(--radix-red-9)]" : "bg-[var(--radix-green-9)]"
              const rtKey = (act.runtimeInstanceId || "").trim()
              const matchedRt = rtKey ? runtimes.find((r) => r.id === rtKey || r.name === rtKey) : undefined
              const actExtra = act as AgentActivityItem & { icon?: string | null; clientKind?: string | null; command?: string | null; provider?: string | null; providerId?: string | null }
              const resolvedRtType = (act.runtimeType || matchedRt?.runtimeType || "").trim()
              const explicitSdk = resolvedRtType.toLowerCase() === "ai4j-sdk" && !actExtra.clientKind && !matchedRt?.clientKind && !actExtra.command && !matchedRt?.command
              const entityTitle = t(entity.labelKey)
              const workerIcon = (
                <span
                  data-testid={!entity.isolatedWorktree ? `overview-entity-kind-${act.id}` : undefined}
                  title={!entity.isolatedWorktree ? entityTitle : undefined}
                  className="relative flex h-5 w-5 shrink-0 items-center justify-center rounded-md bg-[var(--ai4j-surface-1)]"
                >
                  <AgentCliIcon
                    kind={explicitSdk ? "ai4j" : undefined}
                    icon={actExtra.icon ?? matchedRt?.icon}
                    clientKind={actExtra.clientKind ?? matchedRt?.clientKind}
                    command={actExtra.command ?? matchedRt?.command}
                    runtimeType={resolvedRtType || "ai4j-sdk"}
                    id={act.runtimeInstanceId || matchedRt?.id || act.id}
                    name={[matchedRt?.name, act.model, matchedRt?.model, act.label, act.role].filter(Boolean).join(" ")}
                    providerId={actExtra.providerId ?? actExtra.provider ?? matchedRt?.providerId}
                    className="h-3.5 w-3.5 shrink-0"
                  />
                  <span className={cn("absolute -right-0.5 -bottom-0.5 h-1.5 w-1.5 rounded-full ring-2 ring-[var(--ai4j-surface-elevated)]", dotCls)} />
                </span>
              )
              return (
                <div key={act.id} className="group flex items-center gap-0.5">
                  <OverviewRow
                    icon={workerIcon}
                    label={act.label || act.role || act.id}
                    labelCls="font-medium text-[var(--ai4j-text-primary)]"
                    right={(
                      <span className="flex shrink-0 items-center gap-1">
                        {entity.isolatedWorktree && (
                          <span data-testid={`overview-entity-kind-${act.id}`} title={entityTitle} aria-label={entityTitle} className="inline-flex shrink-0 items-center text-[var(--ai4j-text-dim)]">
                            <GitBranch className="h-3 w-3" />
                          </span>
                        )}
                        <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">{act.durationMs ? formatDuration(act.durationMs) : t(quad === "working" ? "overviewPanel.quadWorking" : quad === "needs_you" ? "overviewPanel.quadNeedsYou" : quad === "blocked" ? "overviewPanel.quadBlocked" : "overviewPanel.quadDone")}</span>
                      </span>
                    )}
                    onClick={() => fire(() => (p.onSelectWorker ? p.onSelectWorker(act.id) : p.onOpenTarget("worker")))}
                  />
                  {p.onOpenWorkerPane && (
                    <button type="button" data-testid={`overview-open-worker-pane-${act.id}`} title={t("panes.openWorkerInPane")} aria-label={t("panes.openWorkerInPane")} onClick={() => fire(() => p.onOpenWorkerPane?.(act))} className="flex h-6 w-6 shrink-0 cursor-pointer items-center justify-center rounded-md text-[var(--ai4j-text-dim)] opacity-0 transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 focus-visible:opacity-100">
                      <Columns2 className="h-3.5 w-3.5" />
                    </button>
                  )}
                </div>
              )
            })}
          </SectionBlock>
        )}

        {jobList.length > 0 && (
          <SectionBlock testId="overview-section-jobs" title={t("overviewPanel.sectionJobs")} count={jobList.length} open={!collapsed.jobs} onToggle={() => toggle("jobs")} extra={p.jobs.runningCount > 0 ? <Badge variant="emerald">{t("overviewPanel.runningBadge", { count: p.jobs.runningCount })}</Badge> : undefined}>
            {jobList.slice(0, 4).map((job) => <OverviewRow key={job.jobId} icon={<Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />} label={job.command} labelCls="font-mono text-xs" right={<span className="shrink-0 font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">{(job.durationMs / 1000).toFixed(1)}s</span>} onClick={() => jump("jobs", () => p.onInspectJob?.(job))} />)}
          </SectionBlock>
        )}

        {p.modifiedFiles.length > 0 && (
          <SectionBlock testId="overview-section-files" title={t("overviewPanel.sectionFiles")} count={p.modifiedFiles.length} open={!collapsed.files} onToggle={() => toggle("files")}>
            {visibleFiles.map((mf) => {
              const { base, dir } = splitFileDisplayPath(mf.path)
              return (
                <OverviewRow
                  key={mf.path}
                  title={mf.path}
                  icon={<WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" />}
                  label={base}
                  subLabel={dir}
                  labelCls="font-medium text-[var(--ai4j-text-primary)]"
                  right={(
                    <span className="shrink-0 font-mono text-xs tabular-nums">
                      {mf.added > 0 && <span className="text-[var(--ai4j-diff-added)]">+{mf.added}</span>}
                      {mf.added > 0 && mf.removed > 0 && " "}
                      {mf.removed > 0 && <span className="text-[var(--ai4j-diff-removed)]">-{mf.removed}</span>}
                    </span>
                  )}
                  onClick={() => fire(() => p.onOpenFile(mf.path, { preferDiff: true }))}
                />
              )
            })}
            {p.modifiedFiles.length > DEFAULT_VISIBLE_FILES && (
              <button type="button" data-testid="overview-files-see-all" onClick={() => setShowAllFiles((v) => !v)} className="cursor-pointer self-start rounded-md px-2 py-1 text-xs font-medium text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                {t(showAllFiles ? "overviewPanel.showLess" : "overviewPanel.seeAll")}
              </button>
            )}
          </SectionBlock>
        )}

        {p.deliverables.length > 0 && (
          <SectionBlock testId="overview-section-deliverables" title={t("overviewPanel.sectionDeliverables")} count={p.deliverables.length} open={!collapsed.deliverables} onToggle={() => toggle("deliverables")}>
            {p.deliverables.slice(0, 6).map((d) => {
              const dv = normalizeDeliverableItem(d)
              return (
                <OverviewRow
                  key={d.id}
                  testId={`overview-deliverable-${d.id}`}
                  icon={<FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />}
                  label={d.title}
                  right={(
                    <span className="flex shrink-0 items-center gap-1">
                      {dv.submissionVersion && <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{dv.submissionVersion}</span>}
                      {isHtmlDeliverable(d) && <Badge variant="emerald">{t("overviewPanel.htmlBadge")}</Badge>}
                      <DeliverableScopeBadge scope={dv.availabilityScope} compact />
                    </span>
                  )}
                  onClick={() => jump("deliverables", () => p.onSelectDeliverable?.(d))}
                />
              )
            })}
          </SectionBlock>
        )}

        {(tasks.length > 0 || evidenceCount > 0) && (
          <SectionBlock testId="overview-section-tasks" title={t("overviewPanel.sectionTasks")} count={tasks.length} open={!collapsed.tasks} onToggle={() => toggle("tasks")} extra={evidenceCount > 0 ? <Badge variant="outline">{t("overviewPanel.evidenceBadge", { count: evidenceCount })}</Badge> : undefined}>
            {tasks.slice(0, 6).map((tk) => {
              const ctx = deriveTaskRecoveryContext(tk, p.harnessOverview, sessions)
              return (
                <OverviewRow
                  key={tk.taskId}
                  testId={`overview-task-${tk.taskId}`}
                  icon={ctx.originSessionArchived ? <Archive className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" /> : undefined}
                  label={tk.title}
                  labelCls="font-medium text-[var(--ai4j-text-primary)]"
                  right={(
                    <span className="flex shrink-0 items-center gap-1">
                      {ctx.originSessionArchived && <Badge variant="outline" data-testid={`overview-task-archived-${tk.taskId}`}>{t("overviewPanel.archivedOriginBadge")}</Badge>}
                      <Badge variant="outline" className="shrink-0">{tk.status}</Badge>
                    </span>
                  )}
                  onClick={() => jump("task", () => p.onSelectTask?.(tk.taskId))}
                />
              )
            })}
          </SectionBlock>
        )}

        {skillsTotal > 0 && (
          <SectionBlock testId="overview-section-skills-knowledge" title={t("overviewPanel.sectionSkillsKnowledge")} count={skillsTotal} open={!collapsed.skills} onToggle={() => toggle("skills")}>
            {usedSkills.map((sk) => <OverviewRow key={`skill:${sk.name}`} icon={<Wrench className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />} label={`/${sk.name}`} labelCls="font-mono text-xs" right={<Badge variant="outline">{t("overviewPanel.skillBadge")}{sk.count > 1 ? ` ×${sk.count}` : ""}</Badge>} onClick={() => fire(() => (p.onOpenCapabilities ? p.onOpenCapabilities() : p.onOpenTarget("agents")))} />)}
            {citations.slice(0, 6).map((cit) => <OverviewRow key={`cit:${cit.citationId}:${cit.documentId}:${cit.chunkId || ""}`} icon={<BookOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />} label={cit.sourceName || cit.sectionTitle || cit.documentId} right={<Badge variant="outline" className="max-w-[84px] truncate">{cit.datasetName || t("overviewPanel.knowledgeBadge")}</Badge>} onClick={() => openCitation(cit)} />)}
          </SectionBlock>
        )}

        {!hasAnySection && pendingCount === 0 && (
          <p className="border-t border-[var(--ai4j-border-subtle)] px-2 pt-2.5 pb-1 text-center text-xs text-[var(--ai4j-text-dim)]">{t("overviewPanel.emptySessionHint")}</p>
        )}
      </div>
    </div>
  )
}
