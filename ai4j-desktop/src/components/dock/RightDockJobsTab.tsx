import { Play, RefreshCw, Square } from "lucide-react"
import { useTranslation } from "react-i18next"
import { GroupedTable } from "@/components/ui/grouped-table"
import type { BackgroundJobItem, JobsSnapshot } from "@/types"

export interface RightDockJobsTabProps {
  jobs: JobsSnapshot
  selectedJobId: string | null
  jobOutputText: string
  onRefreshJobs: () => void
  onKillJob: (jobId: string) => void
  onInspectJob: (job: BackgroundJobItem) => void
}

export function RightDockJobsTab({
  jobs,
  selectedJobId,
  jobOutputText,
  onRefreshJobs,
  onKillJob,
  onInspectJob,
}: RightDockJobsTabProps) {
  const { t } = useTranslation()
  const jobList = jobs.jobs ?? []

  return (
    <div className="space-y-2 p-2.5">
      <div className="flex items-center justify-between">
        <span className="text-[11px] font-medium text-[var(--ai4j-text-muted)]">
          {t("rightDock.jobs.headerSummary", {
            running: jobs.runningCount,
            total: jobs.totalCount,
          })}
        </span>
        <button
          type="button"
          onClick={onRefreshJobs}
          title={t("common.refresh")}
          aria-label={t("common.refresh")}
          className="rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <RefreshCw className="h-3 w-3" />
        </button>
      </div>

      {jobList.length === 0 ? (
        <div className="rounded-lg border border-dashed border-[var(--ai4j-border-default)] p-4 text-center text-xs text-[var(--ai4j-text-dim)]">
          {t("rightDock.jobs.emptyHint")}
        </div>
      ) : (
        <div className="space-y-2">
          <GroupedTable
            compact
            showColumnHeaders={false}
            getRowKey={(j) => j.jobId}
            selectedKey={selectedJobId}
            onSelectRow={(j) => onInspectJob(j)}
            groups={[
              {
                id: "running",
                label: t("common.running"),
                tone: "emerald",
                icon: (
                  <span className="inline-block h-2 w-2 animate-pulse rounded-full bg-emerald-500" />
                ),
                items: jobList.filter((j) => j.status === "running"),
              },
              {
                id: "failed",
                label: t("rightDock.jobs.groupFailed"),
                tone: "rose",
                icon: <span className="inline-block h-2 w-2 rounded-full bg-rose-500" />,
                items: jobList.filter((j) => j.status !== "running" && j.status !== "completed"),
              },
              {
                id: "completed",
                label: t("common.completed"),
                tone: "default",
                icon: (
                  <span className="inline-block h-2 w-2 rounded-full bg-[var(--ai4j-text-dim)]" />
                ),
                items: jobList.filter((j) => j.status === "completed"),
              },
            ]}
            columns={[
              {
                id: "cmd",
                header: t("rightDock.jobs.colCommand"),
                render: (job) => (
                  <div className="min-w-0">
                    <div className="flex items-center gap-1.5">
                      <span className="font-mono text-[11px] font-medium text-[var(--ai4j-text-primary)]">
                        {job.jobId}
                      </span>
                      <span className="text-[10px] text-[var(--ai4j-text-dim)] sm:hidden">
                        {(job.durationMs / 1000).toFixed(1)}s
                      </span>
                    </div>
                    <div className="mt-0.5 truncate font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                      {job.command}
                    </div>
                  </div>
                ),
              },
              {
                id: "duration",
                header: t("rightDock.jobs.colDuration"),
                align: "right",
                hideBelowPx: 320,
                render: (job) => (
                  <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                    {(job.durationMs / 1000).toFixed(1)}s
                  </span>
                ),
              },
              {
                id: "action",
                align: "right",
                render: (job) =>
                  job.status === "running" ? (
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation()
                        onKillJob(job.jobId)
                      }}
                      title={t("rightDock.jobs.killJob")}
                      className="rounded p-1 text-[var(--ai4j-danger)] transition-colors hover:bg-[var(--ai4j-danger-soft)] cursor-pointer"
                    >
                      <Square className="h-3 w-3" />
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation()
                        onInspectJob(job)
                      }}
                      title={t("rightDock.jobs.viewOutput")}
                      className="rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <Play className="h-3 w-3" />
                    </button>
                  ),
              },
            ]}
          />
          {selectedJobId && (
            <pre className="max-h-60 overflow-auto rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-code)] p-2.5 font-mono text-[11px] text-[var(--ai4j-text-primary)]">
              {jobOutputText}
            </pre>
          )}
        </div>
      )}
    </div>
  )
}
