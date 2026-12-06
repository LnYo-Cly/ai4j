import { AlertTriangle, CheckCircle2, ChevronRight, Loader2 } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { TeamBoardSnapshot } from "@/types"

export function RightDockTeamBoardSection({ teamBoard }: { teamBoard: TeamBoardSnapshot }) {
  const { t } = useTranslation()
  const [expandedTaskId, setExpandedTaskId] = useState<string | null>(null)
  const [showAllSharedTasks, setShowAllSharedTasks] = useState(false)

  const canCollapse = teamBoard.tasks.length >= 7
  const visible =
    canCollapse && !showAllSharedTasks ? teamBoard.tasks.slice(0, 5) : teamBoard.tasks

  return (
    <div className="mt-3 space-y-1.5 border-t border-[var(--ai4j-border-default)] pt-3">
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5">
          <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("rightDock.agents.sharedTasksTitle")}
          </span>
          <span
            className={cn(
              "rounded-full px-1.5 py-0 text-[10px] font-medium",
              teamBoard.enabled
                ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
            )}
          >
            {teamBoard.enabled
              ? t("rightDock.agents.teamEnabled")
              : t("rightDock.agents.teamPaused")}
          </span>
        </div>
        <div className="text-[10.5px] text-[var(--ai4j-text-dim)]">
          {[
            teamBoard.counts.completed > 0
              ? t("rightDock.agents.countCompleted", { count: teamBoard.counts.completed })
              : "",
            teamBoard.counts.inProgress > 0
              ? t("rightDock.agents.countInProgress", { count: teamBoard.counts.inProgress })
              : "",
            teamBoard.counts.pending > 0
              ? t("rightDock.agents.countPending", { count: teamBoard.counts.pending })
              : "",
          ]
            .filter(Boolean)
            .join(" · ") || t("rightDock.agents.zeroTasks")}
        </div>
      </div>

      {teamBoard.tasks.length === 0 ? (
        <div className="rounded-lg border border-dashed border-[var(--ai4j-border-default)] px-3 py-2.5 text-[11px] text-[var(--ai4j-text-dim)]">
          {t("rightDock.agents.teamEmptyPrefix")}
          <code className="font-mono">team_task_create / list / update</code>
          {t("rightDock.agents.teamEmptySuffix")}
        </div>
      ) : (
        <div className="space-y-1">
          {visible.map((task) => {
            const expanded = expandedTaskId === task.id
            const isBlocked = task.status === "pending" && !task.ready
            return (
              <div
                key={task.id}
                className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
              >
                <button
                  type="button"
                  onClick={() => setExpandedTaskId(expanded ? null : task.id)}
                  title={`${task.subject}${task.owner ? ` · ${task.owner}` : ""}`}
                  className="flex w-full items-center gap-2 px-2 py-1.5 text-left transition-colors hover:bg-[var(--ai4j-alpha-subtle)] cursor-pointer"
                >
                  <span className="flex h-4 w-4 shrink-0 items-center justify-center">
                    {task.status === "completed" ? (
                      <CheckCircle2 className="h-3.5 w-3.5 text-emerald-500" />
                    ) : task.status === "in_progress" ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />
                    ) : isBlocked ? (
                      <AlertTriangle className="h-3.5 w-3.5 text-amber-500" />
                    ) : (
                      <span className="h-2 w-2 rounded-full bg-[var(--ai4j-border-strong)]" />
                    )}
                  </span>
                  <span
                    className={cn(
                      "min-w-0 flex-1 truncate text-[12px]",
                      task.status === "completed"
                        ? "text-[var(--ai4j-text-dim)] line-through"
                        : "font-medium text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    {task.subject}
                  </span>
                  {task.owner && (
                    <span className="max-w-[76px] shrink-0 truncate rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--ai4j-text-muted)]">
                      {task.owner}
                    </span>
                  )}
                  <ChevronRight
                    className={cn(
                      "h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)] transition-transform",
                      expanded && "rotate-90",
                    )}
                  />
                </button>
                {expanded && (
                  <div className="space-y-1.5 border-t border-[var(--ai4j-border-subtle)] px-3 py-2 text-[11.5px] text-[var(--ai4j-text-secondary)]">
                    {task.description && (
                      <div className="whitespace-pre-wrap leading-relaxed">{task.description}</div>
                    )}
                    <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-[var(--ai4j-text-dim)]">
                      <span>
                        {t("rightDock.agents.ownerLabel")}
                        <span className="font-mono text-[var(--ai4j-text-secondary)]">
                          {task.owner || t("rightDock.agents.unassigned")}
                        </span>
                      </span>
                      <span className="font-mono">
                        {t("dockWave3.revisionBadge", { rev: task.revision })}
                      </span>
                      {task.blockedBy.length > 0 && (
                        <span className="text-amber-600 dark:text-amber-400">
                          {t("rightDock.agents.blockedByLabel", {
                            deps: task.blockedBy.join(", "),
                          })}
                        </span>
                      )}
                    </div>
                    {task.writeScopes.length > 0 && (
                      <div className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                        {t("rightDock.agents.writeScopesLabel", {
                          scopes: task.writeScopes.join(", "),
                        })}
                      </div>
                    )}
                    {task.writeScopeWarnings.length > 0 && (
                      <div className="rounded bg-amber-500/15 px-2 py-1 text-[10.5px] text-amber-700 dark:text-amber-300">
                        {task.writeScopeWarnings.join(t("rightDock.agents.warningSeparator"))}
                      </div>
                    )}
                  </div>
                )}
              </div>
            )
          })}
          {canCollapse && (
            <button
              type="button"
              onClick={() => setShowAllSharedTasks((v) => !v)}
              className="w-full rounded-md py-1 text-center text-[11px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {showAllSharedTasks
                ? t("common.collapse")
                : t("rightDock.agents.showMoreTasks", { count: teamBoard.tasks.length - 5 })}
            </button>
          )}
        </div>
      )}
    </div>
  )
}
