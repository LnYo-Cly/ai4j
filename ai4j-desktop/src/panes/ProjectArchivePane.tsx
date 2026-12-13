import { Archive, Brain, CheckCircle2, FileText, GitBranch, Layers, RefreshCw, ShieldCheck } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { DeliverableItem, HarnessOverview } from "@/types"

export interface ProjectArchivePaneProps {
  workspaceName: string
  overview: HarnessOverview | null
  deliverables: DeliverableItem[]
  loading?: boolean
  onRefresh: () => void
  onOpenDeliverable?: (item: DeliverableItem) => void
  onOpenMemory?: () => void
  onOpenTrajectory?: () => void
  onOpenFleet?: () => void
}

type ArchiveTab = "work" | "decisions" | "graph"

export function ProjectArchivePane({
  workspaceName,
  overview,
  deliverables,
  loading = false,
  onRefresh,
  onOpenDeliverable,
  onOpenMemory,
  onOpenTrajectory,
  onOpenFleet,
}: ProjectArchivePaneProps) {
  const { t } = useTranslation()
  const [tab, setTab] = useState<ArchiveTab>("work")

  const tasks = overview?.tasks ?? []
  const doneCount = tasks.filter((item) => {
    const st = (item.status || "").toUpperCase()
    return st === "DONE" || st === "COMPLETED"
  }).length
  const decisions = overview?.decisions ?? []
  const facts = overview?.facts ?? []
  const relations = overview?.relations ?? []

  return (
    <div data-testid="project-archive-pane" className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-2.5">
        <div className="flex min-w-0 items-center gap-2">
          <Archive className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          <h2 className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{workspaceName}</h2>
          <span className="rounded-md bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">
            {doneCount}/{tasks.length}
          </span>
        </div>
        <div className="flex items-center gap-1.5">
          {onOpenMemory && (
            <button type="button" data-testid="archive-open-memory" onClick={onOpenMemory} className="inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-border-subtle)] px-2 text-[13px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]">
              <Brain className="h-3.5 w-3.5" />
              <span>{t("sidebar.memoryExplorer")}</span>
            </button>
          )}
          {onOpenTrajectory && (
            <button type="button" data-testid="archive-open-trajectory" onClick={onOpenTrajectory} className="inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-border-subtle)] px-2 text-[13px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]">
              <GitBranch className="h-3.5 w-3.5" />
              <span>{t("header.trajectoryTitle")}</span>
            </button>
          )}
          {onOpenFleet && (
            <button type="button" data-testid="archive-open-fleet" onClick={onOpenFleet} className="inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-border-subtle)] px-2 text-[13px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]">
              <ShieldCheck className="h-3.5 w-3.5" />
              <span>{t("iceberg.openControlPlane")}</span>
            </button>
          )}
          <button type="button" onClick={onRefresh} aria-label={t("common.refresh")} className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
            <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
          </button>
        </div>
      </div>

      <div role="tablist" className="flex items-center gap-1 border-b border-[var(--ai4j-border-subtle)] px-4 py-1.5">
        {([
          ["work", t("panes.archiveWorkTab"), tasks.length + deliverables.length],
          ["decisions", t("panes.archiveDecisionsTab"), decisions.length + facts.length],
          ["graph", t("panes.archiveGraphTab"), relations.length],
        ] as const).map(([id, label, count]) => (
          <button
            key={id}
            type="button"
            role="tab"
            aria-selected={tab === id}
            onClick={() => setTab(id)}
            className={cn(
              "inline-flex cursor-pointer items-center gap-1.5 rounded-lg px-2.5 py-1 text-[13px] font-medium transition-colors",
              tab === id ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <span>{label}</span>
            <span className="font-mono tabular-nums opacity-70">{count}</span>
          </button>
        ))}
      </div>

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4">
        {tab === "work" && (
          <>
            <section className="space-y-1.5">
              <div className="text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("panes.archiveDeliverables")}</div>
              {deliverables.length === 0 ? (
                <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
              ) : (
                <div className="space-y-1">
                  {deliverables.slice(0, 20).map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => onOpenDeliverable?.(item)}
                      className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-3 py-2 text-left text-[13px] transition-colors hover:border-[var(--ai4j-border-strong)]"
                    >
                      <span className="flex min-w-0 items-center gap-2">
                        <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                        <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{item.title || item.path}</span>
                      </span>
                      {item.path && <span className="max-w-[40%] shrink-0 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">{item.path}</span>}
                    </button>
                  ))}
                </div>
              )}
            </section>

            <section className="space-y-1.5">
              <div className="text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("panes.archiveTasks")}</div>
              {tasks.length === 0 ? (
                <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
              ) : (
                <div className="space-y-1">
                  {tasks.slice(0, 30).map((item) => (
                    <div key={item.taskId} className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] px-3 py-2 text-[13px]">
                      <span className="flex min-w-0 items-center gap-2">
                        <CheckCircle2 className={cn("h-3.5 w-3.5 shrink-0", (item.status || "").toUpperCase() === "DONE" ? "text-emerald-600 dark:text-emerald-400" : "text-[var(--ai4j-text-dim)]")} />
                        <span className="truncate text-[var(--ai4j-text-primary)]">{item.title || item.taskId}</span>
                      </span>
                      <span className="shrink-0 rounded bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">{item.status}</span>
                    </div>
                  ))}
                </div>
              )}
            </section>
          </>
        )}

        {tab === "decisions" && (
          <>
            <section className="space-y-1.5">
              <div className="text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("panes.archiveDecisions")}</div>
              {decisions.length === 0 ? (
                <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
              ) : (
                decisions.slice(0, 25).map((d) => (
                  <div key={d.decisionId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 p-3 text-[13px]">
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-medium text-[var(--ai4j-text-primary)]">{d.question || d.decisionId}</span>
                      <span className="shrink-0 rounded bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">{d.status}</span>
                    </div>
                    {d.chosenOption && <div className="mt-1 text-[13px] text-[var(--ai4j-text-secondary)]">{d.chosenOption}</div>}
                  </div>
                ))
              )}
            </section>
            <section className="space-y-1.5">
              <div className="text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("panes.archiveFacts")}</div>
              {facts.length === 0 ? (
                <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
              ) : (
                facts.slice(0, 25).map((f) => (
                  <div key={f.factId} className="rounded-lg border border-[var(--ai4j-border-subtle)] px-3 py-2 text-[13px] text-[var(--ai4j-text-secondary)]">
                    {f.statement}
                  </div>
                ))
              )}
            </section>
          </>
        )}

        {tab === "graph" && (
          <section className="space-y-1.5">
            <div className="flex items-center gap-1.5 text-[13px] font-medium text-[var(--ai4j-text-muted)]">
              <Layers className="h-3.5 w-3.5" />
              <span>{t("panes.archiveRelations")}</span>
            </div>
            {relations.length === 0 ? (
              <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
            ) : (
              relations.slice(0, 40).map((rel, idx) => (
                <div key={rel.relationId || `${rel.fromId}-${rel.toId}-${idx}`} className="flex items-center gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] px-3 py-2 font-mono text-[13px] text-[var(--ai4j-text-secondary)]">
                  <span className="truncate">{rel.fromId}</span>
                  <span className="shrink-0 rounded bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 text-[var(--ai4j-text-dim)]">{rel.type}</span>
                  <span className="truncate">{rel.toId}</span>
                </div>
              ))
            )}
          </section>
        )}
      </div>
    </div>
  )
}
