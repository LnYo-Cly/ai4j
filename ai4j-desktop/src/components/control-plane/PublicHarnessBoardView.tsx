import {
  CheckCircle2,
  Clock,
  FolderKanban,
  Globe,
  LogIn,
  RefreshCw,
  ShieldCheck,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { PublicHarnessBoardResponse } from "@/api/centerTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"

export interface PublicHarnessBoardViewProps {
  board: PublicHarnessBoardResponse
  refreshing?: boolean
  onRefresh?: () => Promise<void> | void
  onOpenSignIn: () => void
}

type PublicStatusFilter = "ALL" | "ACTIVE" | "IN_REVIEW" | "DONE"

function statusBadgeVariant(
  status: string,
): "emerald" | "blue" | "amber" | "rose" | "default" {
  switch ((status || "").toUpperCase()) {
    case "DONE":
    case "COMPLETED":
      return "emerald"
    case "ACTIVE":
    case "RUNNING":
      return "blue"
    case "IN_REVIEW":
      return "amber"
    case "BLOCKED":
    case "FAILED":
      return "rose"
    default:
      return "default"
  }
}

function formatEpoch(epochMs?: number): string {
  if (!epochMs || !Number.isFinite(epochMs)) return "-"
  try {
    return new Date(epochMs).toLocaleString()
  } catch {
    return String(epochMs)
  }
}

export function PublicHarnessBoardView({
  board,
  refreshing = false,
  onRefresh,
  onOpenSignIn,
}: PublicHarnessBoardViewProps) {
  const { t } = useTranslation()
  const [statusFilter, setStatusFilter] = useState<PublicStatusFilter>("ALL")
  const [selectedWorkId, setSelectedWorkId] = useState<string>("ALL")

  const works = board.works ?? []
  const tasks = board.tasks ?? []

  const filteredTasks = useMemo(() => {
    return tasks.filter((task) => {
      const normalizedStatus = (task.status || "").toUpperCase()
      if (statusFilter !== "ALL" && normalizedStatus !== statusFilter) {
        return false
      }
      if (selectedWorkId !== "ALL" && (task.workId || "") !== selectedWorkId) {
        return false
      }
      return true
    })
  }, [tasks, statusFilter, selectedWorkId])

  const summary = board.summary ?? {
    totalWorks: works.length,
    activeTasks: tasks.filter((item) => (item.status || "").toUpperCase() === "ACTIVE").length,
    inReviewTasks: tasks.filter((item) => (item.status || "").toUpperCase() === "IN_REVIEW").length,
    doneTasks: tasks.filter((item) => (item.status || "").toUpperCase() === "DONE").length,
  }

  return (
    <div
      data-testid="public-board-view"
      className="min-h-0 flex-1 overflow-y-auto bg-[#FAFAFB] p-5 dark:bg-[#0B0B0D]"
    >
      <div className="mx-auto max-w-6xl space-y-5">
        {/* Top Hero & Sign-in CTA */}
        <div className="rounded-2xl border border-zinc-200/85 bg-white p-5 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/75">
          <div className="flex flex-wrap items-start justify-between gap-4">
            <div className="min-w-0 space-y-1.5">
              <div className="flex flex-wrap items-center gap-2">
                <Badge variant="blue">
                  <Globe className="mr-1 h-3 w-3" />
                  <span>{t("publicBoard.badge")}</span>
                </Badge>
                {board.tenantId && (
                  <Badge variant="outline">
                    {t("publicBoard.tenantLabel", { tenant: board.tenantId })}
                  </Badge>
                )}
              </div>
              <h2
                data-testid="public-board-title"
                className="text-[19px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100"
              >
                {board.title || t("publicBoard.defaultTitle")}
              </h2>
              <p className="text-[12.5px] text-zinc-500 dark:text-zinc-400">
                {t("publicBoard.subtitle")}
              </p>
              {board.generatedAtEpochMs && (
                <div className="inline-flex items-center gap-1.5 font-mono text-[11px] text-zinc-400">
                  <Clock className="h-3 w-3" />
                  <span>
                    {t("publicBoard.updatedAt", { time: formatEpoch(board.generatedAtEpochMs) })}
                  </span>
                </div>
              )}
            </div>

            <div className="flex shrink-0 flex-wrap items-center gap-2">
              {onRefresh && (
                <Button
                  size="sm"
                  variant="outline"
                  data-testid="public-board-refresh"
                  disabled={refreshing}
                  onClick={() => void onRefresh()}
                >
                  <RefreshCw className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`} />
                  <span>{t("publicBoard.refresh")}</span>
                </Button>
              )}
              <Button
                size="sm"
                variant="primary"
                data-testid="public-board-sign-in-btn"
                onClick={onOpenSignIn}
              >
                <LogIn className="h-3.5 w-3.5" />
                <span>{t("publicBoard.signInToConsole")}</span>
              </Button>
            </div>
          </div>

          {/* 4-Card KPI Summary */}
          <div
            data-testid="public-board-summary"
            className="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-4"
          >
            <div
              data-testid="public-board-metric-works"
              className="rounded-xl border border-zinc-200/80 bg-zinc-50/75 px-3.5 py-2.5 dark:border-zinc-800 dark:bg-zinc-950/60"
            >
              <div className="text-[11.5px] text-zinc-500">{t("publicBoard.metrics.totalWorks")}</div>
              <div className="mt-1 font-mono text-[22px] font-semibold text-zinc-900 dark:text-zinc-100">
                {summary.totalWorks}
              </div>
            </div>
            <div
              data-testid="public-board-metric-active"
              className="rounded-xl border border-blue-200/80 bg-blue-50/60 px-3.5 py-2.5 dark:border-blue-500/25 dark:bg-blue-500/10"
            >
              <div className="text-[11.5px] text-blue-700 dark:text-blue-300">
                {t("publicBoard.metrics.activeTasks")}
              </div>
              <div className="mt-1 font-mono text-[22px] font-semibold text-blue-700 dark:text-blue-200">
                {summary.activeTasks}
              </div>
            </div>
            <div
              data-testid="public-board-metric-review"
              className="rounded-xl border border-amber-200/80 bg-amber-50/60 px-3.5 py-2.5 dark:border-amber-500/25 dark:bg-amber-500/10"
            >
              <div className="text-[11.5px] text-amber-700 dark:text-amber-300">
                {t("publicBoard.metrics.inReviewTasks")}
              </div>
              <div className="mt-1 font-mono text-[22px] font-semibold text-amber-700 dark:text-amber-200">
                {summary.inReviewTasks}
              </div>
            </div>
            <div
              data-testid="public-board-metric-done"
              className="rounded-xl border border-emerald-200/80 bg-emerald-50/60 px-3.5 py-2.5 dark:border-emerald-500/25 dark:bg-emerald-500/10"
            >
              <div className="text-[11.5px] text-emerald-700 dark:text-emerald-300">
                {t("publicBoard.metrics.doneTasks")}
              </div>
              <div className="mt-1 font-mono text-[22px] font-semibold text-emerald-700 dark:text-emerald-200">
                {summary.doneTasks}
              </div>
            </div>
          </div>
        </div>

        {/* Two-Column Works + Tasks Read-Only Board */}
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
          {/* Works Column */}
          <div
            data-testid="public-board-works"
            className="space-y-2.5 rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs lg:col-span-4 dark:border-zinc-800/85 dark:bg-zinc-900/75"
          >
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <FolderKanban className="h-4 w-4 text-blue-500" />
                <span>{t("publicBoard.worksTitle", { count: works.length })}</span>
              </div>
              {selectedWorkId !== "ALL" && (
                <Button size="sm" variant="ghost" onClick={() => setSelectedWorkId("ALL")}>
                  {t("publicBoard.filter.allWorks")}
                </Button>
              )}
            </div>

            {works.length === 0 ? (
              <div className="rounded-xl border border-dashed border-zinc-200 px-3 py-6 text-center text-[12px] text-zinc-500 dark:border-zinc-800">
                {t("publicBoard.noWorks")}
              </div>
            ) : (
              <div className="space-y-2">
                {works.map((work) => {
                  const active = selectedWorkId === work.id
                  return (
                    <button
                      key={work.id}
                      type="button"
                      data-testid={`public-board-work-${work.id}`}
                      onClick={() => setSelectedWorkId(active ? "ALL" : work.id)}
                      className={`w-full rounded-xl border p-3 text-left transition-colors cursor-pointer ${
                        active
                          ? "border-blue-500 bg-blue-50/70 dark:border-blue-400 dark:bg-blue-500/15"
                          : "border-zinc-200/80 bg-zinc-50/60 hover:border-zinc-300 dark:border-zinc-800 dark:bg-zinc-950/60"
                      }`}
                    >
                      <div className="flex items-start justify-between gap-2">
                        <span className="text-[12.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                          {work.title || work.id}
                        </span>
                        <Badge variant={statusBadgeVariant(work.status)}>{work.status}</Badge>
                      </div>
                      <div className="mt-1 font-mono text-[11px] text-zinc-500">{work.id}</div>
                    </button>
                  )
                })}
              </div>
            )}
          </div>

          {/* Tasks Column */}
          <div
            data-testid="public-board-tasks"
            className="space-y-3 rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs lg:col-span-8 dark:border-zinc-800/85 dark:bg-zinc-900/75"
          >
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <CheckCircle2 className="h-4 w-4 text-emerald-500" />
                <span>{t("publicBoard.tasksTitle", { count: filteredTasks.length })}</span>
              </div>
              <div data-testid="public-board-status-filter">
                <SegmentedControl<PublicStatusFilter>
                  value={statusFilter}
                  onValueChange={setStatusFilter}
                  testIdPrefix="public-board-filter"
                  options={[
                    { value: "ALL", label: t("publicBoard.filter.all"), count: tasks.length },
                    { value: "ACTIVE", label: t("publicBoard.filter.active"), count: summary.activeTasks },
                    {
                      value: "IN_REVIEW",
                      label: t("publicBoard.filter.inReview"),
                      count: summary.inReviewTasks,
                    },
                    { value: "DONE", label: t("publicBoard.filter.done"), count: summary.doneTasks },
                  ]}
                />
              </div>
            </div>

            {filteredTasks.length === 0 ? (
              <div className="rounded-xl border border-dashed border-zinc-200 px-3 py-8 text-center text-[12px] text-zinc-500 dark:border-zinc-800">
                {t("publicBoard.noTasks")}
              </div>
            ) : (
              <div className="space-y-2">
                {filteredTasks.map((task) => (
                  <div
                    key={task.id}
                    data-testid={`public-board-task-${task.id}`}
                    className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/55 px-3.5 py-2.5 dark:border-zinc-800 dark:bg-zinc-950/60"
                  >
                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                          {task.title || task.id}
                        </span>
                        <Badge variant={statusBadgeVariant(task.status)}>{task.status}</Badge>
                        {typeof task.priority === "number" && (
                          <Badge variant="outline">
                            {t("publicBoard.priorityLabel", { priority: task.priority })}
                          </Badge>
                        )}
                      </div>
                      <div className="mt-0.5 flex flex-wrap items-center gap-2 font-mono text-[11px] text-zinc-500">
                        <span>{task.id}</span>
                        {task.workId && <span>· {task.workId}</span>}
                      </div>
                    </div>
                    <div className="shrink-0 font-mono text-[11px] text-zinc-400">
                      {formatEpoch(task.updatedAtEpochMs)}
                    </div>
                  </div>
                ))}
              </div>
            )}

            <div className="flex items-center gap-1.5 pt-1 text-[11px] text-zinc-400">
              <ShieldCheck className="h-3.5 w-3.5 text-emerald-500" />
              <span>{t("center.zeroCredentialNotice")}</span>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}
