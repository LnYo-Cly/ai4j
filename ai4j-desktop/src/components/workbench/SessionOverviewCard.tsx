import {
  AlertTriangle, BookOpen, Bot, ChevronDown, ChevronRight, FileDiff, FileText,
  Folder, GitBranch, Globe, ShieldCheck, Sparkles, Terminal,
} from "lucide-react"
import type React from "react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { formatDuration } from "@/lib/utils"
import {
  computeDiffTotals, deriveSessionKnowledgeCitations, deriveSessionSkillsUsed, isHtmlDeliverable,
  type AsyncSyncConflictItem, type SessionSkillUsage, type SidePanelTarget,
} from "@/lib/workbenchOverview"
import type { AgentsSnapshot, BackgroundJobItem, ChatTurn, DeliverableItem, HarnessOverview, JobsSnapshot, SkillItem } from "@/types"
import type { IcebergInboxItem } from "@/types/iceberg"
import type { DatasetView, KnowledgeCitationItem } from "@/types/knowledge"

export interface SessionOverviewCardProps {
  modifiedFiles: Array<{ path: string; added: number; removed: number }>
  deliverables: DeliverableItem[]
  agents: AgentsSnapshot | null
  jobs: JobsSnapshot
  harnessOverview?: HarnessOverview | null
  pendingItems?: IcebergInboxItem[]
  syncConflicts?: AsyncSyncConflictItem[]
  turns?: ChatTurn[]
  availableSkills?: SkillItem[]
  usedSkills?: SessionSkillUsage[]
  citationsByTurn?: Record<string, KnowledgeCitationItem[]>
  knowledgeCitations?: KnowledgeCitationItem[]
  datasets?: DatasetView[]
  onOpenTarget: (target: SidePanelTarget) => void
  onOpenDecisions?: (scope?: "workspace" | "all") => void
  onOpenCapabilities?: () => void
  onOpenFile: (path: string, opts?: { preferDiff?: boolean }) => void
  onSelectDeliverable?: (item: DeliverableItem) => void
  onSelectTask?: (taskId: string) => void
  onSelectWorker?: (workerId: string) => void
  onInspectJob?: (job: BackgroundJobItem) => void
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
  onOpenInKnowledge?: (datasetId: string, documentId: string, focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null }) => void
  onOpenControlPlane: () => void
  onClose?: () => void
}

type SectionKey = "workers" | "jobs" | "deliverables" | "files" | "tasks" | "skills"
const ROW_CLS = "flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
const QUICK_CLS = "flex cursor-pointer flex-col gap-1 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5 text-left transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)]"

function SectionBlock({ testId, title, count, extra, open, onToggle, children }: {
  testId: string; title: string; count: number; extra?: React.ReactNode; open: boolean; onToggle: () => void; children: React.ReactNode
}) {
  return (
    <section data-testid={testId} className="border-t border-[var(--ai4j-border-subtle)] pt-2">
      <div className="flex items-center justify-between gap-1.5 px-1 py-0.5">
        <button type="button" aria-expanded={open} onClick={onToggle} className="flex min-w-0 flex-1 cursor-pointer items-center gap-1.5 text-left text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)]">
          {open ? <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
          <span className="truncate">{title}</span>
          <span className="font-mono text-[10.5px] font-normal tabular-nums text-[var(--ai4j-text-dim)]">{count}</span>
        </button>
        {extra}
      </div>
      {open && <div className="mt-1 space-y-0.5">{children}</div>}
    </section>
  )
}

export function SessionOverviewCard(props: SessionOverviewCardProps) {
  const {
    modifiedFiles, deliverables, agents, jobs, harnessOverview = null, pendingItems = [],
    syncConflicts = [], turns = [], availableSkills = [], usedSkills: explicitSkills,
    citationsByTurn = {}, knowledgeCitations: explicitCitations, datasets = [],
    onOpenTarget, onOpenDecisions, onOpenCapabilities, onOpenFile, onSelectDeliverable, onSelectTask, onSelectWorker,
    onInspectJob, onOpenKnowledgeCitation, onOpenInKnowledge, onOpenControlPlane, onClose,
  } = props
  const { t } = useTranslation()
  const [collapsed, setCollapsed] = useState<Partial<Record<SectionKey, boolean>>>({})
  const toggleSection = (key: SectionKey) => setCollapsed((p) => ({ ...p, [key]: !p[key] }))

  const diffTotals = useMemo(() => computeDiffTotals(modifiedFiles), [modifiedFiles])
  const activities = agents?.activities ?? []
  const runningWorkers = activities.filter((a) => (a.status || "").toLowerCase() === "running").length
  const jobList = jobs.jobs ?? []
  const tasks = harnessOverview?.tasks ?? []
  const evidenceCount = harnessOverview?.evidence?.length ?? 0
  const usedSkills = useMemo(() => explicitSkills ?? deriveSessionSkillsUsed(turns, availableSkills), [explicitSkills, turns, availableSkills])
  const citations = useMemo(() => explicitCitations ?? deriveSessionKnowledgeCitations(citationsByTurn, datasets), [explicitCitations, citationsByTurn, datasets])
  const pendingCount = pendingItems.length + syncConflicts.length
  const skillsKnowledgeTotal = usedSkills.length + citations.length
  const hasAnySection = activities.length > 0 || jobList.length > 0 || deliverables.length > 0 || modifiedFiles.length > 0 || tasks.length > 0 || evidenceCount > 0 || skillsKnowledgeTotal > 0
  const fire = (fn: () => void) => { fn(); onClose?.() }

  return (
    <div data-testid="session-overview-card" className="flex max-h-[78vh] w-[360px] max-w-[calc(100vw-24px)] flex-col overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-lg)] backdrop-blur-md">
      <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
        <span className="text-[12.5px] font-semibold tracking-tight">{t("overviewPanel.title")}</span>
        <button type="button" onClick={() => fire(() => onOpenTarget("changes"))} className="cursor-pointer rounded-md px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]">
          {t("overviewPanel.openSidePanel")}
        </button>
      </div>

      <div className="min-h-0 flex-1 space-y-2.5 overflow-y-auto p-3">
        {pendingCount > 0 && (
          <section data-testid="overview-pending-section" className="rounded-xl border border-amber-500/35 bg-amber-500/10 p-2.5">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 text-[12px] font-semibold text-amber-800 dark:text-amber-200">
                <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" />
                <span>{t("overviewPanel.pendingTitle")}</span>
                <span className="font-mono text-[11px] tabular-nums">{pendingCount}</span>
              </div>
              <button type="button" data-testid="overview-pending-open-btn" onClick={() => fire(() => (onOpenDecisions ? onOpenDecisions("all") : onOpenTarget("decisions")))} className="cursor-pointer text-[11px] font-medium text-amber-800 underline-offset-2 hover:underline dark:text-amber-200">
                {t("overviewPanel.pendingViewAll", { count: pendingCount })}
              </button>
            </div>
            <div className="mt-1.5 space-y-1">
              {syncConflicts.slice(0, 2).map((c) => (
                <button key={c.id} type="button" onClick={() => fire(() => (onOpenDecisions ? onOpenDecisions("all") : onOpenTarget("decisions")))} className="flex w-full cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-0)]/80 px-2 py-1 text-left text-[11.5px] transition-colors hover:bg-[var(--ai4j-surface-0)]">
                  <GitBranch className="h-3 w-3 shrink-0 text-rose-500" /><span className="min-w-0 flex-1 truncate font-medium">{c.title}</span>
                  <Badge variant="rose" className="text-[9.5px]">{c.code || "EPOCH_FENCED"}</Badge>
                </button>
              ))}
              {pendingItems.slice(0, Math.max(1, 3 - syncConflicts.length)).map((item) => (
                <button key={item.id} type="button" onClick={() => fire(() => (onOpenDecisions ? onOpenDecisions("all") : onOpenTarget("decisions")))} className="flex w-full cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-0)]/80 px-2 py-1 text-left text-[11.5px] transition-colors hover:bg-[var(--ai4j-surface-0)]">
                  <ShieldCheck className="h-3 w-3 shrink-0 text-amber-600 dark:text-amber-400" /><span className="min-w-0 flex-1 truncate font-medium">{item.title}</span>
                </button>
              ))}
            </div>
          </section>
        )}

        <div data-testid="overview-quick-grid" className="grid grid-cols-2 gap-1.5">
          <button type="button" data-testid="overview-quick-review" onClick={() => fire(() => onOpenTarget("changes"))} className={QUICK_CLS}>
            <div className="flex items-center justify-between gap-1">
              <FileDiff className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              {diffTotals.fileCount > 0 && (
                <span data-testid="overview-review-diff-stat" className="font-mono text-[10.5px] tabular-nums">
                  <span className="text-emerald-600 dark:text-emerald-400">+{diffTotals.added}</span>{" "}
                  <span className="text-rose-500">-{diffTotals.removed}</span>
                </span>
              )}
            </div>
            <div className="flex items-center justify-between text-[12px] font-medium">
              <span>{t("overviewPanel.quickReview")}</span>
              {diffTotals.fileCount > 0 && <span className="font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-dim)]">{diffTotals.fileCount}</span>}
            </div>
          </button>
          <button type="button" data-testid="overview-quick-files" onClick={() => fire(() => onOpenTarget("files"))} className={QUICK_CLS}>
            <Folder className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span className="text-[12px] font-medium">{t("overviewPanel.quickFiles")}</span>
          </button>
          <button type="button" data-testid="overview-quick-preview" onClick={() => fire(() => onOpenTarget("preview"))} className={QUICK_CLS}>
            <Globe className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            <span className="truncate text-[12px] font-medium">{t("overviewPanel.quickPreview")}</span>
          </button>
          <button type="button" data-testid="overview-quick-control-plane" onClick={() => fire(onOpenControlPlane)} className={QUICK_CLS}>
            <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span className="truncate text-[12px] font-medium">{t("overviewPanel.quickControlPlane")}</span>
          </button>
        </div>

        {activities.length > 0 && (
          <SectionBlock testId="overview-section-workers" title={t("overviewPanel.sectionWorkers")} count={activities.length} open={!collapsed.workers} onToggle={() => toggleSection("workers")} extra={
            <div className="flex items-center gap-1.5">
              {runningWorkers > 0 && <Badge variant="emerald">{t("overviewPanel.runningBadge", { count: runningWorkers })}</Badge>}
              <button type="button" onClick={() => fire(() => onOpenTarget("agents"))} className="cursor-pointer text-[10.5px] font-medium text-[var(--ai4j-accent)] hover:underline">{t("overviewPanel.sectionWorkersCanvas")}</button>
            </div>
          }>
            {activities.slice(0, 6).map((act) => (
              <button key={act.id} type="button" onClick={() => fire(() => (onSelectWorker ? onSelectWorker(act.id) : onOpenTarget("worker")))} className={ROW_CLS}>
                <span className="flex min-w-0 items-center gap-1.5"><Bot className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /><span className="truncate font-medium">{act.label || act.role || act.id}</span></span>
                <span className="shrink-0 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{act.durationMs ? formatDuration(act.durationMs) : act.status}</span>
              </button>
            ))}
          </SectionBlock>
        )}

        {jobList.length > 0 && (
          <SectionBlock testId="overview-section-jobs" title={t("overviewPanel.sectionJobs")} count={jobList.length} open={!collapsed.jobs} onToggle={() => toggleSection("jobs")} extra={jobs.runningCount > 0 ? <Badge variant="emerald">{t("overviewPanel.runningBadge", { count: jobs.runningCount })}</Badge> : undefined}>
            {jobList.slice(0, 5).map((job) => (
              <button key={job.jobId} type="button" onClick={() => fire(() => { onInspectJob?.(job); onOpenTarget("jobs") })} className={ROW_CLS}>
                <span className="flex min-w-0 items-center gap-1.5"><Terminal className="h-3.5 w-3.5 shrink-0 text-amber-500" /><span className="truncate font-mono text-[11.5px]">{job.command}</span></span>
                <span className="shrink-0 font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-dim)]">{(job.durationMs / 1000).toFixed(1)}s</span>
              </button>
            ))}
          </SectionBlock>
        )}

        {deliverables.length > 0 && (
          <SectionBlock testId="overview-section-deliverables" title={t("overviewPanel.sectionDeliverables")} count={deliverables.length} open={!collapsed.deliverables} onToggle={() => toggleSection("deliverables")}>
            {deliverables.slice(0, 6).map((d) => (
              <button key={d.id} type="button" onClick={() => fire(() => { onSelectDeliverable?.(d); onOpenTarget("deliverables") })} className={ROW_CLS}>
                <span className="flex min-w-0 items-center gap-1.5"><FileText className="h-3.5 w-3.5 shrink-0 text-emerald-500" /><span className="truncate">{d.title}</span></span>
                {isHtmlDeliverable(d) && <Badge variant="emerald" className="text-[9.5px]">{t("overviewPanel.htmlBadge")}</Badge>}
              </button>
            ))}
          </SectionBlock>
        )}

        {modifiedFiles.length > 0 && (
          <SectionBlock testId="overview-section-files" title={t("overviewPanel.sectionFiles")} count={modifiedFiles.length} open={!collapsed.files} onToggle={() => toggleSection("files")}>
            {modifiedFiles.slice(0, 8).map((mf) => {
              const norm = normalizeReviewPath(mf.path)
              const base = norm.split("/").pop() || norm
              return (
                <button key={mf.path} type="button" onClick={() => fire(() => onOpenFile(mf.path, { preferDiff: true }))} title={mf.path} className={ROW_CLS}>
                  <span className="flex min-w-0 items-center gap-1.5"><WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" /><span className="truncate font-mono text-[11.5px]">{base}</span></span>
                  <span className="shrink-0 font-mono text-[10.5px] tabular-nums">
                    {mf.added > 0 && <span className="text-emerald-600 dark:text-emerald-400">+{mf.added}</span>}{" "}
                    {mf.removed > 0 && <span className="text-rose-500">-{mf.removed}</span>}
                  </span>
                </button>
              )
            })}
          </SectionBlock>
        )}

        {(tasks.length > 0 || evidenceCount > 0) && (
          <SectionBlock testId="overview-section-tasks" title={t("overviewPanel.sectionTasks")} count={tasks.length} open={!collapsed.tasks} onToggle={() => toggleSection("tasks")} extra={evidenceCount > 0 ? <Badge variant="outline">{t("overviewPanel.evidenceBadge", { count: evidenceCount })}</Badge> : undefined}>
            {tasks.slice(0, 6).map((tk) => (
              <button key={tk.taskId} type="button" onClick={() => fire(() => { onSelectTask?.(tk.taskId); onOpenTarget("task") })} className={ROW_CLS}>
                <span className="truncate font-medium">{tk.title}</span>
                <Badge variant="outline" className="shrink-0 text-[9.5px]">{tk.status}</Badge>
              </button>
            ))}
          </SectionBlock>
        )}

        {skillsKnowledgeTotal > 0 && (
          <SectionBlock testId="overview-section-skills-knowledge" title={t("overviewPanel.sectionSkillsKnowledge")} count={skillsKnowledgeTotal} open={!collapsed.skills} onToggle={() => toggleSection("skills")}>
            {usedSkills.map((sk) => (
              <button key={`skill:${sk.name}`} type="button" onClick={() => fire(() => (onOpenCapabilities ? onOpenCapabilities() : onOpenTarget("agents")))} className={ROW_CLS}>
                <span className="flex min-w-0 items-center gap-1.5"><Sparkles className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /><span className="truncate font-mono text-[11.5px]">/{sk.name}</span></span>
                <Badge variant="outline" className="text-[9.5px]">{t("overviewPanel.skillBadge")}{sk.count > 1 ? ` ×${sk.count}` : ""}</Badge>
              </button>
            ))}
            {citations.slice(0, 6).map((cit) => (
              <button key={`cit:${cit.citationId}:${cit.documentId}:${cit.chunkId || ""}`} type="button" onClick={() => fire(() => { if (onOpenInKnowledge) onOpenInKnowledge(cit.datasetId, cit.documentId, { chunkId: cit.chunkId, startOffset: cit.startOffset, endOffset: cit.endOffset }); else if (onOpenKnowledgeCitation) { onOpenKnowledgeCitation(cit, citations); onOpenTarget("knowledge") } })} className={ROW_CLS}>
                <span className="flex min-w-0 items-center gap-1.5"><BookOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /><span className="truncate text-[11.5px]">{cit.sourceName || cit.sectionTitle || cit.documentId}</span></span>
                <Badge variant="outline" className="max-w-[96px] truncate text-[9.5px]">{cit.datasetName || t("overviewPanel.knowledgeBadge")}</Badge>
              </button>
            ))}
          </SectionBlock>
        )}

        {!hasAnySection && pendingCount === 0 && (
          <p className="px-1 py-2 text-center text-[11.5px] text-[var(--ai4j-text-dim)]">{t("overviewPanel.emptySessionHint")}</p>
        )}
      </div>
    </div>
  )
}
