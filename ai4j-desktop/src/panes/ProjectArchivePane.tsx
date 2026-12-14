import {
  AlertCircle, Brain, CheckCircle2, ChevronDown, ChevronRight, FileText,
  GitBranch, GitMerge, HelpCircle, Layers, Loader2, MoreHorizontal, Network, RefreshCw, ShieldAlert, ShieldCheck, XCircle,
} from "lucide-react"
import { lazy, Suspense, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  createNativeHaClient,
  type CapabilityAvailability,
  type NativeHaClient,
  type ReceiptFacets,
  type TaskViewModel,
  type WorkViewModel,
} from "@/api/nativeHaClient"
import { Button } from "@/components/ui/button"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { cn } from "@/lib/utils"
import type { DeliverableItem, HarnessBlockerExplanation, HarnessOverview, HarnessTask } from "@/types"

const ArchiveCausalGraph = lazy(() => import("./ArchiveCausalGraph").then((m) => ({ default: m.ArchiveCausalGraph })))

export interface ProjectArchivePaneProps {
  workspaceName: string
  overview: HarnessOverview | null
  deliverables: DeliverableItem[]
  loading?: boolean
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  onRefresh: () => void
  onOpenDeliverable?: (item: DeliverableItem) => void
  onOpenMemory?: () => void
  onOpenTrajectory?: () => void
  onOpenFleet?: () => void
  onOpenDocSync?: () => void
  onOpenDuty?: () => void
  onOpenTopology?: () => void
  onToast?: (msg: string) => void
}

type ArchiveTab = "work" | "decisions" | "graph"

function deriveTaskFacets(task: HarnessTask, projected?: TaskViewModel | null): ReceiptFacets {
  if (projected?.receiptFacets) return projected.receiptFacets
  const st = (task.status || "").toUpperCase()
  const done = st === "DONE" || st === "COMPLETED"
  const active = st !== "PLANNED"
  return {
    accepted: true,
    durable: Boolean(task.version && task.version > 0) || active || done,
    projected: Boolean(projected) || active || done,
    centerConfirmed: done || Boolean(projected?.reviewApproved && projected?.consentSatisfied),
    replicaCaughtUp: done,
    revision: projected?.version ?? task.version ?? 1,
  }
}

function statusPillTone(status?: string | null): string {
  const s = (status || "").toUpperCase()
  if (s === "DONE" || s === "COMPLETED") return "bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]"
  if (s === "BLOCKED" || s === "FAILED") return "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
  if (s === "ACTIVE" || s === "IN_PROGRESS" || s === "IN_REVIEW") return "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)]"
  return "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-muted)]"
}

function statusDotTone(status?: string | null): string {
  const s = (status || "").toUpperCase()
  if (s === "DONE" || s === "COMPLETED") return "bg-[var(--ai4j-success-solid)]"
  if (s === "BLOCKED" || s === "FAILED") return "bg-[var(--ai4j-danger-solid)]"
  if (s === "ACTIVE" || s === "IN_PROGRESS" || s === "IN_REVIEW") return "bg-[var(--ai4j-accent)]"
  return "bg-[var(--ai4j-text-dim)]"
}

function FacetStageChips({ facets }: { facets: ReceiptFacets }) {
  const { t } = useTranslation()
  const stages: Array<[string, boolean]> = [
    [t("ade.facetAccepted"), facets.accepted],
    [t("ade.facetDurable"), facets.durable],
    [t("ade.facetProjected"), facets.projected],
    [t("ade.facetVerified"), facets.centerConfirmed],
  ]
  return (
    <span data-testid="receipt-facet-chips" className="inline-flex flex-wrap items-center gap-1">
      {stages.map(([label, ok]) => (
        <span
          key={label}
          className={cn(
            "rounded px-1.5 py-0.5 font-mono text-xs leading-none",
            ok
              ? "bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]"
              : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-dim)]",
          )}
        >
          {label}
        </span>
      ))}
    </span>
  )
}

export function ProjectArchivePane({
  workspaceName,
  overview,
  deliverables,
  loading = false,
  client,
  haClient: injectedHaClient,
  onRefresh,
  onOpenDeliverable,
  onOpenMemory,
  onOpenTrajectory,
  onOpenFleet,
  onOpenDocSync,
  onOpenDuty,
  onOpenTopology,
  onToast,
}: ProjectArchivePaneProps) {
  const { t } = useTranslation()
  const ha = useMemo(() => injectedHaClient ?? (client ? createNativeHaClient(client) : null), [client, injectedHaClient])
  const [tab, setTab] = useState<ArchiveTab>("work")
  const [projectedTasks, setProjectedTasks] = useState<TaskViewModel[]>([])
  const [projectedWorks, setProjectedWorks] = useState<WorkViewModel[]>([])
  const [expandedTaskId, setExpandedTaskId] = useState<string | null>(null)
  const [explanations, setExplanations] = useState<Record<string, HarnessBlockerExplanation | null>>({})
  const [capabilitiesByTask, setCapabilitiesByTask] = useState<Record<string, CapabilityAvailability[]>>({})
  const [loadingExplainId, setLoadingExplainId] = useState<string | null>(null)
  const [reckonBusyId, setReckonBusyId] = useState<string | null>(null)
  const [reckonOverrides, setReckonOverrides] = useState<Record<string, string>>({})

  useEffect(() => {
    if (!ha) return
    let cancelled = false
    void Promise.all([ha.getProjectedTasks().catch(() => []), ha.getProjectedWorks().catch(() => [])]).then(([ts, ws]) => {
      if (cancelled) return
      if (ts.length > 0) setProjectedTasks(ts)
      if (ws.length > 0) setProjectedWorks(ws)
    })
    return () => { cancelled = true }
  }, [ha, overview?.stats?.stateVersion])

  const tasks = overview?.tasks ?? []
  const works = overview?.works ?? []
  const projectedTaskById = useMemo(() => new Map(projectedTasks.map((pt) => [pt.taskId, pt])), [projectedTasks])
  const projectedWorkById = useMemo(() => new Map(projectedWorks.map((pw) => [pw.workId, pw])), [projectedWorks])
  const doneCount = tasks.filter((item) => {
    const st = (item.status || "").toUpperCase()
    return st === "DONE" || st === "COMPLETED"
  }).length
  const decisions = overview?.decisions ?? []
  const facts = overview?.facts ?? []
  const relations = overview?.relations ?? []

  const hasGovernanceLinks = Boolean(onOpenDocSync || onOpenDuty || onOpenTopology)
  const hasUtilityLinks = Boolean(onOpenMemory || onOpenTrajectory || onOpenFleet)
  const hasMoreLinks = hasGovernanceLinks || hasUtilityLinks

  const formatFacetSummary = (facets: ReceiptFacets) =>
    [
      `${t("ade.facetAccepted")}${facets.accepted ? " ✓" : " ·"}`,
      `${t("ade.facetDurable")}${facets.durable ? " ✓" : " ·"}`,
      `${t("ade.facetProjected")}${facets.projected ? " ✓" : " ·"}`,
      `${t("ade.facetVerified")}${facets.centerConfirmed ? " ✓" : " ·"}`,
    ].join(" · ")

  const toggleInspectTask = async (taskId: string) => {
    if (expandedTaskId === taskId) {
      setExpandedTaskId(null)
      return
    }
    setExpandedTaskId(taskId)
    if (!ha) return
    setLoadingExplainId(taskId)
    try {
      const [expRes, caps] = await Promise.all([
        ha.explainRef(`task/${taskId}`).catch(() => ({ explanation: null })),
        ha.getTaskCapabilities(taskId).catch(() => []),
      ])
      setExplanations((prev) => ({ ...prev, [taskId]: expRes.explanation ?? null }))
      setCapabilitiesByTask((prev) => ({ ...prev, [taskId]: caps }))
    } finally {
      setLoadingExplainId(null)
    }
  }

  const handleInspectBlockerRef = (ref: string) => {
    const taskId = ref.startsWith("task/") ? ref.slice(5) : ref
    setTab("work")
    void toggleInspectTask(taskId)
  }

  const handleReckon = async (decisionId: string, satisfied: boolean) => {
    if (!ha || reckonBusyId) return
    setReckonBusyId(decisionId)
    try {
      await ha.reckonDecision({
        decisionId,
        satisfied,
        autoRevokeRules: !satisfied,
        summary: satisfied ? "Confirmed in Project Archive" : "Falsified in Project Archive",
      })
      setReckonOverrides((prev) => ({ ...prev, [decisionId]: satisfied ? "CONFIRMED" : "FALSIFIED" }))
      onToast?.(t("ade.reckonDoneToast"))
      onRefresh()
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setReckonBusyId(null)
    }
  }

  return (
    <div
      data-testid="project-archive-pane"
      data-workspace={workspaceName}
      aria-label={workspaceName}
      className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]"
    >
      <header className="flex h-11 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4">
        <div role="tablist" className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]">
          {([
            ["work", t("panes.archiveWorkTab"), tasks.length + deliverables.length],
            ["decisions", t("panes.archiveDecisionsTab"), decisions.length + facts.length],
            ["graph", t("panes.archiveGraphTab"), relations.length],
          ] as const).map(([id, label, count]) => (
            <button
              key={id}
              type="button"
              role="tab"
              data-testid={`archive-tab-${id}`}
              aria-selected={tab === id}
              onClick={() => setTab(id)}
              className={cn(
                "inline-flex h-7 shrink-0 cursor-pointer items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 text-[13px] font-medium transition-colors",
                tab === id
                  ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span>{label}</span>
              <span className="font-mono text-xs tabular-nums opacity-70">{count}</span>
            </button>
          ))}
        </div>

        <div className="flex shrink-0 items-center gap-1">
          {hasMoreLinks && (
            <DropdownMenu>
              <DropdownMenuTrigger asChild>
                <button
                  type="button"
                  data-testid="archive-more-menu-btn"
                  aria-label={t("ade.archiveMoreActions")}
                  title={t("ade.archiveMoreActions")}
                  className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
                >
                  <MoreHorizontal className="h-4 w-4" />
                </button>
              </DropdownMenuTrigger>
              <DropdownMenuContent align="end">
                {onOpenDocSync && (
                  <DropdownMenuItem data-testid="archive-open-docsync" onSelect={onOpenDocSync}>
                    <GitMerge className="h-3.5 w-3.5" />
                    <span>{t("ade.archiveDocSyncBtn")}</span>
                  </DropdownMenuItem>
                )}
                {onOpenDuty && (
                  <DropdownMenuItem data-testid="archive-open-duty" onSelect={onOpenDuty}>
                    <ShieldAlert className="h-3.5 w-3.5" />
                    <span>{t("ade.archiveDutyBtn")}</span>
                  </DropdownMenuItem>
                )}
                {onOpenTopology && (
                  <DropdownMenuItem data-testid="archive-open-topology" onSelect={onOpenTopology}>
                    <Network className="h-3.5 w-3.5" />
                    <span>{t("ade.archiveFleetBtn")}</span>
                  </DropdownMenuItem>
                )}
                {hasGovernanceLinks && hasUtilityLinks && <DropdownMenuSeparator />}
                {onOpenMemory && (
                  <DropdownMenuItem data-testid="archive-open-memory" onSelect={onOpenMemory}>
                    <Brain className="h-3.5 w-3.5" />
                    <span>{t("sidebar.memoryExplorer")}</span>
                  </DropdownMenuItem>
                )}
                {onOpenTrajectory && (
                  <DropdownMenuItem data-testid="archive-open-trajectory" onSelect={onOpenTrajectory}>
                    <GitBranch className="h-3.5 w-3.5" />
                    <span>{t("header.trajectoryTitle")}</span>
                  </DropdownMenuItem>
                )}
                {onOpenFleet && (
                  <DropdownMenuItem data-testid="archive-open-fleet" onSelect={onOpenFleet}>
                    <ShieldCheck className="h-3.5 w-3.5" />
                    <span>{t("iceberg.openControlPlane")}</span>
                  </DropdownMenuItem>
                )}
              </DropdownMenuContent>
            </DropdownMenu>
          )}
          <button
            type="button"
            onClick={onRefresh}
            aria-label={t("common.refresh")}
            title={t("common.refresh")}
            className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
          >
            <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
          </button>
        </div>
      </header>

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4">
        {tab === "work" && (
          <>
            {works.length > 0 && (
              <section className="space-y-1.5">
                <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                  {works.slice(0, 8).map((w) => {
                    const pw = projectedWorkById.get(w.workId)
                    return (
                      <div
                        key={w.workId}
                        title={pw?.receiptFacets ? formatFacetSummary(pw.receiptFacets) : undefined}
                        className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-3 py-2.5 text-[13px]"
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="truncate font-semibold text-[var(--ai4j-text-primary)]">{w.title}</span>
                          <span className="shrink-0 font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                            {pw ? `${pw.completedTasks}/${pw.totalTasks}` : (w.status || "ACTIVE")}
                          </span>
                        </div>
                      </div>
                    )
                  })}
                </div>
              </section>
            )}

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
                      {item.path && <span className="max-w-[40%] shrink-0 truncate font-mono text-xs text-[var(--ai4j-text-dim)]">{item.path}</span>}
                    </button>
                  ))}
                </div>
              )}
            </section>

            <section className="space-y-1.5">
              <div className="flex items-center justify-between gap-2">
                <span className="text-[13px] font-medium text-[var(--ai4j-text-muted)]">{t("panes.archiveTasks")}</span>
                {tasks.length > 0 && (
                  <span data-testid="archive-task-progress" className="font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">
                    {doneCount}/{tasks.length}
                  </span>
                )}
              </div>
              {tasks.length === 0 ? (
                <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-center text-[13px] text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
              ) : (
                <div className="space-y-1.5">
                  {tasks.slice(0, 30).map((item) => {
                    const pt = projectedTaskById.get(item.taskId)
                    const facets = deriveTaskFacets(item, pt)
                    const isExpanded = expandedTaskId === item.taskId
                    const explanation = explanations[item.taskId]
                    const caps = capabilitiesByTask[item.taskId] ?? pt?.capabilities ?? []
                    return (
                      <div key={item.taskId} data-testid={`archive-task-${item.taskId}`} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-3 py-2.5 text-[13px]">
                        <div className="flex items-center justify-between gap-2">
                          <button
                            type="button"
                            data-testid={`archive-explain-${item.taskId}`}
                            onClick={() => void toggleInspectTask(item.taskId)}
                            className="flex min-w-0 flex-1 cursor-pointer items-center gap-2 text-left"
                          >
                            {isExpanded ? <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
                            <span className={cn("h-2 w-2 shrink-0 rounded-full", statusDotTone(item.status))} />
                            <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{item.title || item.taskId}</span>
                          </button>
                          <span
                            data-testid={`archive-task-status-${item.taskId}`}
                            title={formatFacetSummary(facets)}
                            className={cn("shrink-0 rounded px-1.5 py-0.5 font-mono text-xs", statusPillTone(item.status))}
                          >
                            {item.status}
                          </span>
                        </div>

                        {isExpanded && (
                          <div data-testid={`archive-task-detail-${item.taskId}`} className="mt-2.5 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5 text-[13px]">
                            <div className="flex flex-wrap items-center gap-2">
                              <span className="text-xs text-[var(--ai4j-text-dim)]">{t("ade.archiveReceiptStage")}</span>
                              <FacetStageChips facets={facets} />
                            </div>

                            {loadingExplainId === item.taskId ? (
                              <div className="flex items-center gap-1.5 text-[var(--ai4j-text-muted)]">
                                <Loader2 className="h-3.5 w-3.5 animate-spin" />
                                <span>{t("common.loading")}</span>
                              </div>
                            ) : (
                              <>
                                {explanation && (explanation.blocked || (explanation.blockers && explanation.blockers.length > 0)) ? (
                                  <div data-testid={`archive-blocker-${item.taskId}`} className="space-y-1 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)]/50 px-2.5 py-2 text-[var(--ai4j-danger)]">
                                    <div className="flex items-center gap-1.5 font-medium">
                                      <AlertCircle className="h-3.5 w-3.5 shrink-0" />
                                      <span>{explanation.summary || explanation.root?.message || item.blockedReason}</span>
                                    </div>
                                    {explanation.root?.remediationHint && (
                                      <div className="text-[var(--ai4j-text-secondary)]">
                                        {t("ade.blockerRemediation")}: {explanation.root.remediationHint}
                                      </div>
                                    )}
                                  </div>
                                ) : (
                                  <div className="flex items-center gap-1.5 text-[var(--ai4j-text-muted)]">
                                    <HelpCircle className="h-3.5 w-3.5 shrink-0" />
                                    <span>{item.blockedReason || t("ade.blockerNone")}</span>
                                  </div>
                                )}

                                {caps.length > 0 && (
                                  <div data-testid={`archive-capabilities-${item.taskId}`} className="flex flex-wrap gap-1.5">
                                    {caps.map((cap) => (
                                      <span
                                        key={cap.action}
                                        title={cap.available ? cap.explanation : `${cap.explanation}${cap.nextStep ? ` — ${t("ade.capabilityNextStep")}: ${cap.nextStep}` : ""}`}
                                        className={cn(
                                          "inline-flex items-center gap-1 rounded-md border px-2 py-0.5 font-mono text-xs",
                                          cap.available
                                            ? "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)]/40 text-[var(--ai4j-success)]"
                                            : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-dim)]",
                                        )}
                                      >
                                        <span>{cap.action}</span>
                                        {!cap.available && <span>· {cap.reasonCode}</span>}
                                      </span>
                                    ))}
                                  </div>
                                )}
                              </>
                            )}
                          </div>
                        )}
                      </div>
                    )
                  })}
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
                decisions.slice(0, 25).map((d) => {
                  const effectiveReckon = reckonOverrides[d.decisionId] ?? d.reckonStatus
                  const canReckon = Boolean(ha) && d.status === "ACCEPTED" && (!effectiveReckon || effectiveReckon === "UNRECKONED")
                  return (
                    <div key={d.decisionId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 p-3 text-[13px]">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-medium text-[var(--ai4j-text-primary)]">{d.question || d.decisionId}</span>
                        <div className="flex shrink-0 items-center gap-1.5">
                          {effectiveReckon && effectiveReckon !== "UNRECKONED" && (
                            <span className={cn("rounded px-1.5 py-0.5 font-mono text-xs", effectiveReckon === "CONFIRMED" ? "bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]" : "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]")}>
                              {effectiveReckon}
                            </span>
                          )}
                          <span className="rounded bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">{d.status}</span>
                        </div>
                      </div>
                      {d.chosenOption && <div className="mt-1 text-[13px] text-[var(--ai4j-text-secondary)]">{d.chosenOption}</div>}
                      {canReckon && (
                        <div className="mt-2 flex items-center gap-1.5">
                          <Button size="sm" variant="outline" data-testid={`archive-reckon-confirm-${d.decisionId}`} disabled={reckonBusyId === d.decisionId} onClick={() => void handleReckon(d.decisionId, true)}>
                            <CheckCircle2 className="h-3 w-3" />
                            <span>{t("ade.reckonConfirm")}</span>
                          </Button>
                          <Button size="sm" variant="ghost" data-testid={`archive-reckon-falsify-${d.decisionId}`} disabled={reckonBusyId === d.decisionId} onClick={() => void handleReckon(d.decisionId, false)}>
                            <XCircle className="h-3 w-3" />
                            <span>{t("ade.reckonFalsify")}</span>
                          </Button>
                        </div>
                      )}
                    </div>
                  )
                })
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
          <section className="space-y-2.5">
            <div className="flex items-center justify-between gap-2 text-[13px] font-medium text-[var(--ai4j-text-muted)]">
              <span className="inline-flex items-center gap-1.5">
                <Layers className="h-3.5 w-3.5" />
                <span>{t("panes.archiveRelations")}</span>
              </span>
              <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">{relations.length}</span>
            </div>
            <Suspense fallback={<div className="py-6 text-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
              <ArchiveCausalGraph tasks={tasks} relations={relations} onInspectBlocker={handleInspectBlockerRef} />
            </Suspense>
          </section>
        )}
      </div>
    </div>
  )
}
