import {
  Activity,
  AlertTriangle,
  CheckCircle2,
  FileCode2,
  GitCommitHorizontal,
  Kanban,
  List,
  Plus,
  Scale,
  Search,
  Sparkles,
  TestTube2,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterProfile } from "@/api/centerTypes"
import { CenterOpsPanel } from "@/components/control-plane/CenterOpsPanel"
import { HarnessLedgerTab } from "@/components/control-plane/HarnessGovernanceTabs"
import { HarnessLiveFloorTab } from "@/components/control-plane/HarnessRuntimeTabs"
import { HarnessWorkBoardTab } from "@/components/control-plane/HarnessWorkBoardTab"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { filterDelegations } from "@/lib/projectLedgerSource"
import { cn } from "@/lib/utils"
import type { MeshHttpTransport } from "@/services/meshClient"
import type {
  DelegationOwnership,
  DelegationStatus,
  DelegationView,
  LedgerEntryRecord,
  ProjectLedgerMode,
} from "@/types/nextGenPreview"

interface NextGenTasksStageProps {
  projectId: string
  projectName?: string
  isLiveProject?: boolean
  ledgerMode?: ProjectLedgerMode
  boundCenter?: CenterProfile | null
  harnessCtx?: HarnessSubViewContext | null
  daemonClient?: MeshHttpTransport
  delegations: DelegationView[]
  ledgerEntries: LedgerEntryRecord[]
  selectedTaskId: string | null
  onSelectTask: (task: DelegationView) => void
  onOpenCreateTask: () => void
  onEnableLocalLedger?: () => void
  onConnectRemoteLedger?: () => void
  requestedLiveSubTab?: "work" | "live" | "ledger" | null
  requestedSubTabToken?: number
  onToast?: (message: string) => void
}

const STATUS_ORDER: DelegationStatus[] = ["in_review", "blocked", "active", "planned", "done"]

export function NextGenTasksStage({
  projectId,
  projectName = "",
  isLiveProject = false,
  ledgerMode = "local",
  boundCenter = null,
  harnessCtx = null,
  daemonClient,
  delegations,
  ledgerEntries,
  selectedTaskId,
  onSelectTask,
  onOpenCreateTask,
  onEnableLocalLedger,
  onConnectRemoteLedger,
  requestedLiveSubTab = null,
  requestedSubTabToken = 0,
  onToast,
}: NextGenTasksStageProps) {
  const { t } = useTranslation()
  const [ownership, setOwnership] = useState<DelegationOwnership | "all">("all")
  const [viewMode, setViewMode] = useState<"list" | "board" | "ledger">("list")
  const [liveSubTab, setLiveSubTab] = useState<"work" | "live" | "ledger">("work")
  const [query, setQuery] = useState("")

  useEffect(() => {
    if (!requestedLiveSubTab) return
    setLiveSubTab(requestedLiveSubTab)
    if (requestedLiveSubTab === "ledger") setViewMode("ledger")
    else setViewMode("list")
  }, [requestedLiveSubTab, requestedSubTabToken])

  const filtered = useMemo(() => {
    const list = filterDelegations(delegations, { projectId, ownership, query })
    return [...list].sort((a, b) => STATUS_ORDER.indexOf(a.status) - STATUS_ORDER.indexOf(b.status))
  }, [delegations, projectId, ownership, query])

  // Zero-intrusion opt-in screen for projects without a Harness ledger yet
  if (ledgerMode === "none") {
    return (
      <div
        data-testid="nextgen-ledger-optin"
        className="flex min-h-0 flex-1 flex-col items-center justify-center px-6 py-10"
      >
        <div className="w-full max-w-md space-y-4">
          <div className="space-y-1.5">
            <h2 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.optIn.title", { name: projectName || projectId })}
            </h2>
            <p className="text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.optIn.desc")}
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2.5 pt-1">
            <Button
              size="sm"
              variant="primary"
              data-testid="nextgen-enable-local-ledger-btn"
              onClick={onEnableLocalLedger}
            >
              {t("nextGenPreview.optIn.enableLocal")}
            </Button>
            <Button
              size="sm"
              variant="outline"
              data-testid="nextgen-connect-remote-ledger-btn"
              onClick={onConnectRemoteLedger}
            >
              {t("nextGenPreview.optIn.connectRemote")}
            </Button>
          </div>
        </div>
      </div>
    )
  }

  // Real bound remote CenterProfile -> mount live CenterOpsPanel scoped cleanly to that center
  if (ledgerMode === "remote" && boundCenter) {
    return (
      <div
        data-testid="nextgen-remote-center-tasks"
        className="flex min-h-0 flex-1 flex-col overflow-hidden"
      >
        <CenterOpsPanel
          key={boundCenter.id}
          daemonClient={daemonClient}
          initialProfiles={[boundCenter]}
          onToast={(msg) => onToast?.(msg)}
        />
      </div>
    )
  }

  // Live workspace project with connected local Harness daemon -> mount full real Harness WorkBoard / LiveFloor / Ledger
  if (isLiveProject && harnessCtx?.overview) {
    const runningCount =
      (harnessCtx.overview.agents?.workerRunning ?? 0) +
      (harnessCtx.overview.agents?.subagentRunning ?? 0) +
      (harnessCtx.overview.agents?.teamRunning ?? 0)
    return (
      <div
        data-testid="nextgen-live-harness-tasks"
        className="flex min-h-0 flex-1 flex-col overflow-hidden"
      >
        <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-6 py-2">
          <SegmentedControl<"work" | "live" | "ledger">
            size="sm"
            value={liveSubTab}
            onValueChange={setLiveSubTab}
            options={[
              {
                value: "work",
                label: t("nextGenPreview.capabilitiesV2.tabWorkBoard"),
                icon: List,
              },
              {
                value: "live",
                label: t("nextGenPreview.capabilitiesV2.tabLiveFloor"),
                icon: Activity,
                count: runningCount > 0 ? runningCount : undefined,
              },
              {
                value: "ledger",
                label: t("nextGenPreview.projectTabs.ledger"),
                icon: Scale,
              },
            ]}
          />
        </div>
        <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
          {liveSubTab === "work" && (
            <HarnessWorkBoardTab ctx={harnessCtx} initialSubMode="list" />
          )}
          {liveSubTab === "live" && <HarnessLiveFloorTab ctx={harnessCtx} />}
          {liveSubTab === "ledger" && <HarnessLedgerTab ctx={harnessCtx} />}
        </div>
      </div>
    )
  }

  const columns: Array<{ status: DelegationStatus; label: string; dot: string }> = [
    { status: "planned", label: t("nextGenPreview.tasks.colPlanned"), dot: "bg-zinc-400" },
    { status: "active", label: t("nextGenPreview.tasks.colActive"), dot: "bg-blue-500" },
    { status: "blocked", label: t("nextGenPreview.tasks.colBlocked"), dot: "bg-amber-500" },
    { status: "in_review", label: t("nextGenPreview.tasks.colInReview"), dot: "bg-violet-500" },
    { status: "done", label: t("nextGenPreview.tasks.colDone"), dot: "bg-emerald-500" },
  ]

  const statusMeta = (status: DelegationStatus) =>
    columns.find((c) => c.status === status) ?? columns[0]

  const ownershipBadge = (own: DelegationOwnership) => {
    if (own === "mine") return <Badge variant="blue">{t("nextGenPreview.tasks.ownershipMine")}</Badge>
    if (own === "colleague") {
      return <Badge variant="default">{t("nextGenPreview.tasks.ownershipColleague")}</Badge>
    }
    return <Badge variant="amber">{t("nextGenPreview.tasks.ownershipClaimable")}</Badge>
  }

  return (
    <div
      data-testid="nextgen-tasks-stage"
      className="flex min-h-0 flex-1 flex-col overflow-hidden"
    >
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-2.5 border-b border-[var(--ai4j-border-subtle)] px-6 py-2.5">
        <div className="flex flex-wrap items-center gap-2">
          <SegmentedControl<"list" | "board" | "ledger">
            size="sm"
            value={viewMode}
            onValueChange={setViewMode}
            options={[
              { value: "list", label: t("nextGenPreview.tasks.viewList"), icon: List },
              { value: "board", label: t("nextGenPreview.tasks.viewBoard"), icon: Kanban },
              { value: "ledger", label: t("nextGenPreview.projectTabs.ledger"), icon: Scale },
            ]}
          />
          {viewMode !== "ledger" && (
            <>
              <SegmentedControl<DelegationOwnership | "all">
                size="sm"
                value={ownership}
                onValueChange={setOwnership}
                options={[
                  { value: "all", label: t("nextGenPreview.tasks.ownershipAll") },
                  { value: "mine", label: t("nextGenPreview.tasks.ownershipMine") },
                  { value: "colleague", label: t("nextGenPreview.tasks.ownershipColleague") },
                  { value: "claimable", label: t("nextGenPreview.tasks.ownershipClaimable") },
                ]}
              />
              <div className="relative w-52">
                <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
                <Input
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder={t("nextGenPreview.tasks.searchPlaceholder")}
                  className="h-8 pl-8 text-[12px]"
                />
              </div>
            </>
          )}
        </div>
        <Button
          size="sm"
          variant="primary"
          data-testid="nextgen-create-task-btn"
          onClick={onOpenCreateTask}
        >
          <Plus className="h-3.5 w-3.5" />
          <span>{t("nextGenPreview.tasks.createTask")}</span>
        </Button>
      </div>

      {viewMode === "ledger" ? (
        <NextGenLedgerStage projectId={projectId} entries={ledgerEntries} />
      ) : (
        <div className="min-h-0 flex-1 overflow-auto px-6 py-3">
          {viewMode === "list" ? (
            /* De-cardified Linear-style flat hairline-divided task rows */
            <div className="mx-auto max-w-4xl divide-y divide-[var(--ai4j-border-subtle)]">
              {filtered.map((task) => {
                const meta = statusMeta(task.status)
                const selected = selectedTaskId === task.id
                return (
                  <button
                    key={task.id}
                    type="button"
                    data-testid={`task-card-${task.id}`}
                    onClick={() => onSelectTask(task)}
                    className={cn(
                      "flex w-full flex-col gap-1.5 px-3 py-3.5 text-left transition-colors cursor-pointer",
                      selected
                        ? "bg-[var(--ai4j-accent-soft)]/50"
                        : "hover:bg-[var(--ai4j-surface-1)]",
                    )}
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex min-w-0 items-center gap-2.5">
                        <span className={cn("h-2 w-2 shrink-0 rounded-full", meta.dot)} />
                        <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                          {task.id}
                        </span>
                        <span className="truncate text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
                          {task.title}
                        </span>
                      </div>
                      <div className="flex shrink-0 items-center gap-2">
                        {ownershipBadge(task.ownership)}
                        <span className="text-[11.5px] text-[var(--ai4j-text-muted)]">
                          {meta.label}
                        </span>
                      </div>
                    </div>

                    <div className="flex flex-wrap items-center justify-between gap-2 pl-4.5 text-[12px] text-[var(--ai4j-text-muted)]">
                      <div className="flex flex-wrap items-center gap-3">
                        <span>
                          <span className="text-[var(--ai4j-text-dim)]">
                            {t("nextGenPreview.tasks.accountableLabel")}:{" "}
                          </span>
                          {task.accountableCeo}
                        </span>
                        <span>
                          <span className="text-[var(--ai4j-text-dim)]">
                            {t("nextGenPreview.tasks.executorLabel")}:{" "}
                          </span>
                          {task.executorIdentity}
                        </span>
                      </div>
                      <div className="flex items-center gap-3 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                        <span className="inline-flex items-center gap-1">
                          <GitCommitHorizontal className="h-3 w-3" />
                          {t("nextGenPreview.tasks.commitsUnit", { count: task.commitsCount })}
                        </span>
                        <span className="inline-flex items-center gap-1">
                          <FileCode2 className="h-3 w-3" />
                          {t("nextGenPreview.tasks.filesUnit", { count: task.changedFilesCount })}
                        </span>
                        {task.testsTotal > 0 && (
                          <span className="inline-flex items-center gap-1 text-emerald-500">
                            <TestTube2 className="h-3 w-3" />
                            {t("nextGenPreview.tasks.testsUnit", {
                              passed: task.testsPassed,
                              total: task.testsTotal,
                            })}
                          </span>
                        )}
                      </div>
                    </div>

                    {task.premiseChallenge && (
                      <div className="ml-4.5 flex items-start gap-1.5 text-[11.5px] text-amber-600 dark:text-amber-300">
                        <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                        <span>{task.premiseChallenge}</span>
                      </div>
                    )}
                  </button>
                )
              })}
            </div>
          ) : (
            /* Flat De-cardified Kanban Columns */
            <div className="grid min-w-[920px] grid-cols-5 divide-x divide-[var(--ai4j-border-subtle)]">
              {columns.map((col) => {
                const items = filtered.filter((d) => d.status === col.status)
                return (
                  <section
                    key={col.status}
                    data-testid={`task-col-${col.status}`}
                    className="flex flex-col px-3 py-2"
                  >
                    <div className="mb-3 flex items-center justify-between">
                      <div className="flex items-center gap-2 text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                        <span className={cn("h-2 w-2 rounded-full", col.dot)} />
                        <span>{col.label}</span>
                      </div>
                      <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                        {items.length}
                      </span>
                    </div>
                    <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                      {items.length === 0 ? (
                        <div className="py-6 text-center text-[11.5px] text-[var(--ai4j-text-dim)]">
                          {t("nextGenPreview.tasks.emptyCol")}
                        </div>
                      ) : (
                        items.map((task) => (
                          <button
                            key={task.id}
                            type="button"
                            data-testid={`task-board-card-${task.id}`}
                            onClick={() => onSelectTask(task)}
                            className={cn(
                              "w-full px-1.5 py-3 text-left transition-colors cursor-pointer",
                              selectedTaskId === task.id
                                ? "bg-[var(--ai4j-accent-soft)]/50"
                                : "hover:bg-[var(--ai4j-surface-1)]",
                            )}
                          >
                            <div className="flex items-center justify-between gap-1.5">
                              <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                                {task.id}
                              </span>
                              {ownershipBadge(task.ownership)}
                            </div>
                            <div className="mt-1 text-[12.5px] font-medium leading-snug text-[var(--ai4j-text-primary)]">
                              {task.title}
                            </div>
                            <div className="mt-1.5 space-y-0.5 text-[11px] text-[var(--ai4j-text-muted)]">
                              <div className="truncate">
                                {t("nextGenPreview.tasks.accountableLabel")}: {task.accountableCeo}
                              </div>
                              <div className="truncate">
                                {t("nextGenPreview.tasks.executorLabel")}: {task.executorIdentity}
                              </div>
                            </div>
                            <div className="mt-2 flex flex-wrap items-center gap-2 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                              <span>{t("nextGenPreview.tasks.commitsUnit", { count: task.commitsCount })}</span>
                              {task.testsTotal > 0 && (
                                <span className="text-emerald-500">
                                  {task.testsPassed}/{task.testsTotal}
                                </span>
                              )}
                            </div>
                          </button>
                        ))
                      )}
                    </div>
                  </section>
                )
              })}
            </div>
          )}
        </div>
      )}
    </div>
  )
}

export function NextGenLedgerStage({
  projectId,
  entries,
}: {
  projectId: string
  entries: LedgerEntryRecord[]
}) {
  const { t } = useTranslation()
  const [kindFilter, setKindFilter] = useState<"all" | LedgerEntryRecord["kind"]>("all")

  const filtered = useMemo(
    () =>
      entries.filter((e) => {
        if (e.projectId !== projectId && entries.some((x) => x.projectId === projectId)) {
          return false
        }
        return kindFilter === "all" || e.kind === kindFilter
      }),
    [entries, projectId, kindFilter],
  )

  return (
    <div
      data-testid="nextgen-ledger-stage"
      className="min-h-0 flex-1 overflow-y-auto px-6 py-4"
    >
      <div className="mx-auto max-w-4xl space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="flex items-center gap-2 text-[14.5px] font-semibold text-[var(--ai4j-text-primary)]">
              <Scale className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.ledger.title")}</span>
            </h2>
            <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.ledger.subtitle")}
            </p>
          </div>
          <SegmentedControl<"all" | LedgerEntryRecord["kind"]>
            size="sm"
            value={kindFilter}
            onValueChange={setKindFilter}
            options={[
              { value: "all", label: t("nextGenPreview.ledger.all") },
              { value: "decision", label: t("nextGenPreview.ledger.decisions") },
              { value: "fact", label: t("nextGenPreview.ledger.facts") },
              { value: "rule", label: t("nextGenPreview.ledger.rules") },
              { value: "event", label: t("nextGenPreview.ledger.events") },
            ]}
          />
        </div>

        {filtered.length === 0 ? (
          <div className="py-10 text-center text-[12.5px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.ledger.empty")}
          </div>
        ) : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
            {filtered.map((entry) => (
              <div key={entry.id} className="py-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2">
                    <Badge
                      variant={
                        entry.kind === "decision"
                          ? "blue"
                          : entry.kind === "rule"
                            ? "violet"
                            : entry.kind === "fact"
                              ? "emerald"
                              : "default"
                      }
                    >
                      {entry.source}
                    </Badge>
                    <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                      {entry.id}
                    </span>
                  </div>
                  <span className="text-[11px] text-[var(--ai4j-text-dim)]">{entry.timestamp}</span>
                </div>
                <div className="mt-1.5 flex items-start gap-2">
                  {entry.kind === "rule" ? (
                    <Sparkles className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                  ) : (
                    <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-500" />
                  )}
                  <div>
                    <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                      {entry.title}
                    </div>
                    <p className="mt-0.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
                      {entry.detail}
                    </p>
                  </div>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  )
}
