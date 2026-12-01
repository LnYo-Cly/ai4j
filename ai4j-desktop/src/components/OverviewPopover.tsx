import {
  ArrowUpRight,
  Bot,
  CheckCircle2,
  ChevronRight,
  FileCode2,
  FileDiff,
  FileText,
  Folder,
  Globe,
  Loader2,
  MessageSquareQuote,
  Puzzle,
  Target,
  Terminal,
  XCircle,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import { SIDE_QUESTION_SHORTCUT_LABEL } from "@/components/ai/SelectionQuoteToolbar"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { cn } from "@/lib/utils"
import type {
  ActiveGoal,
  AgentsSnapshot,
  DeliverableItem,
  JobsSnapshot,
  ModifiedFileItem,
  RightDockTab,
} from "@/types"

interface OverviewPopoverProps {
  open: boolean
  onClose: () => void
  modifiedFiles: ModifiedFileItem[]
  deliverables: DeliverableItem[]
  agents: AgentsSnapshot | null
  jobs: JobsSnapshot
  activeGoal: ActiveGoal | null
  pluginCount: number
  onOpenDockTab: (tab: RightDockTab) => void
  onSelectDeliverable: (item: DeliverableItem) => void
  onOpenPlugins: () => void
  onFocusGoal: () => void
  trigger?: import("react").ReactNode
  onOpenChange?: (open: boolean) => void
}

export function OverviewPopover({
  open,
  onClose,
  onOpenChange,
  trigger,
  modifiedFiles,
  deliverables,
  agents,
  jobs,
  activeGoal,
  pluginCount,
  onOpenDockTab,
  onSelectDeliverable,
  onOpenPlugins,
  onFocusGoal,
}: OverviewPopoverProps) {
  const { t } = useTranslation()
  const totalAdded = modifiedFiles.reduce((acc, f) => acc + (f.added || 0), 0)
  const totalRemoved = modifiedFiles.reduce((acc, f) => acc + (f.removed || 0), 0)
  const agentList = agents?.activities ?? []
  const totalAgents =
    (agents?.subagentTotal ?? 0) + (agents?.teamTotal ?? 0) + (agents?.workerTotal ?? 0) ||
    agentList.length
  const visibleAgents = agentList.slice(0, 3)
  const visibleJobs = (jobs.jobs ?? []).slice(0, 2)
  const visibleDeliverables = deliverables.slice(0, 3)

  return (
    <Popover
      open={open}
      onOpenChange={(next) => {
        if (onOpenChange) onOpenChange(next)
        else if (!next) onClose()
      }}
    >
      {trigger && <PopoverTrigger asChild>{trigger}</PopoverTrigger>}
      <PopoverContent
        side="bottom"
        align="end"
        sideOffset={8}
        aria-label={t("overviewPopover.ariaLabel")}
        className="w-[276px] overflow-hidden rounded-2xl p-2 text-[12.5px]"
      >
      {/* Header */}
      <div className="flex items-center justify-between px-2.5 pt-1 pb-1.5">
        <span className="text-[11.5px] font-medium tracking-wide text-zinc-400 dark:text-zinc-500">
          {t("overviewPopover.title")}
        </span>
        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("overview")
          }}
          title={t("overviewPopover.pinRightTooltip")}
          className="inline-flex items-center gap-0.5 rounded-md px-1.5 py-0.5 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
        >
          <span>{t("overviewPopover.expandRight")}</span>
          <ArrowUpRight className="h-3 w-3" />
        </button>
      </div>

      {/* Primary Quick Rows */}
      <div className="space-y-0.5">
        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("side-question")
          }}
          className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
        >
          <span className="flex items-center gap-2">
            <MessageSquareQuote className="h-3.5 w-3.5 text-blue-500" />
            <span>{t("overviewPopover.sideQuestion")}</span>
          </span>
          <span className="text-[11px] text-zinc-400">{SIDE_QUESTION_SHORTCUT_LABEL}</span>
        </button>

        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("files")
          }}
          className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
        >
          <span className="flex items-center gap-2">
            <FileDiff className="h-3.5 w-3.5 text-zinc-400" />
            <span>{t("overviewPopover.reviewChanges")}</span>
          </span>
          {modifiedFiles.length > 0 ? (
            <span className="font-mono text-[11px] tabular-nums">
              <span className="text-emerald-600 dark:text-emerald-400">+{totalAdded}</span>{" "}
              <span className="text-rose-500">-{totalRemoved}</span>
            </span>
          ) : (
            <span className="text-[11px] text-zinc-400">0</span>
          )}
        </button>

        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("files")
          }}
          className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
        >
          <span className="flex items-center gap-2">
            <Folder className="h-3.5 w-3.5 text-zinc-400" />
            <span>{t("overviewPopover.workspaceFiles")}</span>
          </span>
          <span className="text-[11px] text-zinc-400">{t("overviewPopover.filesHint")}</span>
        </button>

        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("preview")
          }}
          className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
        >
          <span className="flex items-center gap-2">
            <Globe className="h-3.5 w-3.5 text-zinc-400" />
            <span>{t("overviewPopover.livePreview")}</span>
          </span>
          <span className="text-[11px] text-zinc-400">URL / HTML</span>
        </button>

        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("jobs")
          }}
          className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
        >
          <span className="flex items-center gap-2">
            <Terminal className="h-3.5 w-3.5 text-zinc-400" />
            <span>{t("overviewPopover.backgroundTerminalJobs")}</span>
          </span>
          {jobs.runningCount > 0 ? (
            <span className="rounded-full bg-blue-50 px-1.5 py-0.5 text-[10px] font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-300">
              {t("overviewPopover.runningCount", { count: jobs.runningCount })}
            </span>
          ) : (
            <span className="text-[11px] text-zinc-400">{jobs.totalCount}</span>
          )}
        </button>

        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenPlugins()
          }}
          className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
        >
          <span className="flex items-center gap-2">
            <Puzzle className="h-3.5 w-3.5 text-zinc-400" />
            <span>{t("overviewPopover.pluginsAndExtensions")}</span>
          </span>
          <span className="inline-flex items-center gap-1 text-[11px] text-zinc-400">
            {pluginCount > 0 && <span>{pluginCount}</span>}
            <ChevronRight className="h-3.5 w-3.5" />
          </span>
        </button>
      </div>

      {/* Subagents */}
      <div className="mt-2 border-t border-zinc-100 pt-2 dark:border-zinc-800/80">
        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("agents")
          }}
          className="flex w-full items-center justify-between px-2.5 pb-1 text-left text-[11px] font-medium text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
        >
          <span>
            {t("overviewPopover.subagents")}{" "}
            <span className="ml-1 font-mono text-zinc-400/90">{totalAgents}</span>
          </span>
          {totalAgents > 0 && <span className="text-[10.5px]">{t("overviewPopover.viewAll")}</span>}
        </button>
        {visibleAgents.length > 0 ? (
          <div className="space-y-0.5">
            {visibleAgents.map((a) => {
              const st = (a.status || "").toLowerCase()
              const isRunning = st === "running" || st === "in_progress" || st === "active"
              const isFailed = st === "failed" || st === "error"
              return (
                <button
                  key={a.id}
                  type="button"
                  onClick={() => {
                    onClose()
                    onOpenDockTab("agents")
                  }}
                  className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/85 dark:text-zinc-300 dark:hover:bg-zinc-800/75 cursor-pointer"
                >
                  {isRunning ? (
                    <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                  ) : isFailed ? (
                    <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
                  ) : (
                    <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                  )}
                  <span className="min-w-0 flex-1 truncate">{a.label || a.role || a.id}</span>
                </button>
              )
            })}
          </div>
        ) : (
          <div className="flex items-center gap-1.5 px-2.5 py-1 text-[11.5px] text-zinc-400">
            <Bot className="h-3 w-3 opacity-70" />
            <span>{t("overviewPopover.noActiveSubagents")}</span>
          </div>
        )}
      </div>

      {/* Background Tasks */}
      {visibleJobs.length > 0 && (
        <div className="mt-2 border-t border-zinc-100 pt-2 dark:border-zinc-800/80">
          <div className="flex items-center justify-between px-2.5 pb-1 text-[11px] font-medium text-zinc-400">
            <span>
              {t("overviewPopover.backgroundTasks")}{" "}
              <span className="ml-1 font-mono">{jobs.totalCount}</span>
            </span>
          </div>
          <div className="space-y-0.5">
            {visibleJobs.map((job) => (
              <button
                key={job.jobId}
                type="button"
                onClick={() => {
                  onClose()
                  onOpenDockTab("jobs")
                }}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/85 dark:text-zinc-300 dark:hover:bg-zinc-800/75 cursor-pointer"
              >
                <Terminal
                  className={cn(
                    "h-3.5 w-3.5 shrink-0",
                    job.status === "running" ? "text-blue-500" : "text-zinc-400",
                  )}
                />
                <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">
                  {job.command}
                </span>
              </button>
            ))}
          </div>
          {jobs.totalCount > visibleJobs.length && (
            <button
              type="button"
              onClick={() => {
                onClose()
                onOpenDockTab("jobs")
              }}
              className="mt-0.5 px-2.5 py-0.5 text-[11px] text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
            >
              {t("overviewPopover.viewAllWithCount", { count: jobs.totalCount })}
            </button>
          )}
        </div>
      )}

      {/* Active Goal */}
      <div className="mt-2 border-t border-zinc-100 pt-2 dark:border-zinc-800/80">
        <div className="flex items-center justify-between px-2.5 pb-1 text-[11px] font-medium text-zinc-400">
          <span>
            {t("overviewPopover.activeGoal")}{" "}
            <span className="ml-1 font-mono">{activeGoal ? 1 : 0}</span>
          </span>
        </div>
        <button
          type="button"
          onClick={() => {
            onClose()
            onFocusGoal()
          }}
          className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/85 dark:text-zinc-300 dark:hover:bg-zinc-800/75 cursor-pointer"
        >
          <Target
            className={cn(
              "h-3.5 w-3.5 shrink-0",
              activeGoal ? "text-blue-500" : "text-zinc-400",
            )}
          />
          <span className="min-w-0 flex-1 truncate">
            {activeGoal ? activeGoal.title : t("overviewPopover.setGoalPlaceholder")}
          </span>
        </button>
      </div>

      {/* Deliverables / Artifacts */}
      <div className="mt-2 border-t border-zinc-100 pt-2 dark:border-zinc-800/80">
        <button
          type="button"
          onClick={() => {
            onClose()
            onOpenDockTab("deliverables")
          }}
          className="flex w-full items-center justify-between px-2.5 pb-1 text-left text-[11px] font-medium text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
        >
          <span>
            {t("overviewPopover.deliverables")}{" "}
            <span className="ml-1 font-mono">{deliverables.length}</span>
          </span>
          {deliverables.length > 0 && (
            <span className="text-[10.5px]">{t("overviewPopover.viewAll")}</span>
          )}
        </button>
        {visibleDeliverables.length > 0 ? (
          <div className="space-y-0.5">
            {visibleDeliverables.map((d) => (
              <button
                key={d.id}
                type="button"
                onClick={() => {
                  onClose()
                  onSelectDeliverable(d)
                  onOpenDockTab("deliverables")
                }}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/85 dark:text-zinc-300 dark:hover:bg-zinc-800/75 cursor-pointer"
              >
                {d.kind === "code" || d.kind === "diff" ? (
                  <FileCode2 className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                ) : (
                  <FileText className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                )}
                <span className="min-w-0 flex-1 truncate">{d.title}</span>
              </button>
            ))}
          </div>
        ) : (
          <div className="px-2.5 py-1 text-[11.5px] text-zinc-400">
            {t("overviewPopover.noDeliverables")}
          </div>
        )}
      </div>
      </PopoverContent>
    </Popover>
  )
}
