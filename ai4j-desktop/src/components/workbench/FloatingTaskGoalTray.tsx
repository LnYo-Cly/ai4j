import {
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Edit3,
  ListTodo,
  Loader2,
  PauseCircle,
  PlayCircle,
  Target,
  Trash2,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { useImeGuard } from "@/hooks/useImeGuard"
import { computeTodoProgress } from "@/lib/todoHelpers"
import { cn } from "@/lib/utils"
import type { ActiveGoal, AgentMode, TodoItem } from "@/types"

interface FloatingTaskGoalTrayProps {
  todos: TodoItem[]
  taskTrayOpen: boolean
  onToggleTaskTray: () => void

  mode: AgentMode
  activeGoal: ActiveGoal | null
  goalEditing: boolean
  goalDraft: string
  onChangeGoalDraft: (val: string) => void
  onStartEditGoal: (initial: string) => void
  onCancelEditGoal: () => void
  onSaveGoal: () => void
  onDeleteGoal: () => void
  onToggleGoalPause: () => void
  onToggleGoalAutoContinue: () => void
}

export function FloatingTaskGoalTray({
  todos,
  taskTrayOpen,
  onToggleTaskTray,
  mode,
  activeGoal,
  goalEditing,
  goalDraft,
  onChangeGoalDraft,
  onStartEditGoal,
  onCancelEditGoal,
  onSaveGoal,
  onDeleteGoal,
  onToggleGoalPause,
  onToggleGoalAutoContinue,
}: FloatingTaskGoalTrayProps) {
  const { t } = useTranslation()
  const goalIme = useImeGuard()

  return (
    <>
      {/* Collapsible Task Tray */}
      {todos.length > 0 && (() => {
        const progress = computeTodoProgress(todos)
        return (
          <div
            data-testid="floating-todo-tray"
            className="overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[12.5px] shadow-[var(--ai4j-shadow-sm)]"
          >
            <button
              type="button"
              data-testid="floating-todo-toggle"
              aria-expanded={taskTrayOpen}
              onClick={onToggleTaskTray}
              className="flex w-full items-center justify-between gap-2.5 px-3.5 py-2 text-left transition-colors hover:bg-[var(--ai4j-alpha-subtle)] cursor-pointer"
            >
              <div className="flex min-w-0 flex-1 items-center gap-2 text-[var(--ai4j-text-primary)]">
                {progress.active > 0 ? (
                  <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
                ) : progress.allDone ? (
                  <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
                ) : (
                  <ListTodo className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                )}
                <span className="shrink-0 font-medium">
                  {progress.allDone ? t("taskGoalTray.tasksDone") : t("taskGoalTray.tasksLabel")}
                </span>
                {progress.focusText && !progress.allDone && (
                  <>
                    <span className="shrink-0 text-[var(--ai4j-border-strong)]">·</span>
                    <span
                      data-testid="floating-todo-focus"
                      className="min-w-0 flex-1 truncate text-[12px] text-[var(--ai4j-text-secondary)]"
                    >
                      {progress.focusText}
                    </span>
                  </>
                )}
              </div>
              <div className="flex shrink-0 items-center gap-2">
                <span
                  data-testid="floating-todo-count"
                  className="font-mono text-[11.5px] tabular-nums text-[var(--ai4j-text-dim)]"
                >
                  {progress.done}/{progress.total}
                </span>
                <span
                  aria-hidden="true"
                  className="hidden h-1.5 w-12 overflow-hidden rounded-full bg-[var(--ai4j-surface-2)] sm:block"
                >
                  <span
                    style={{ width: `${progress.percent}%` }}
                    className={cn(
                      "block h-full rounded-full transition-all duration-300",
                      progress.allDone ? "bg-emerald-500" : "bg-[var(--ai4j-accent)]",
                    )}
                  />
                </span>
                {taskTrayOpen ? (
                  <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                ) : (
                  <ChevronUp className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                )}
              </div>
            </button>
            {taskTrayOpen && (
              <div
                data-testid="floating-todo-list"
                className="max-h-52 space-y-1.5 overflow-y-auto border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-3 py-2.5"
              >
                {todos.map((item) => {
                  const displayLabel = item.status === "active" && item.activeForm ? item.activeForm : item.label
                  return (
                    <div
                      key={item.id}
                      data-testid="floating-todo-item"
                      data-status={item.status}
                      className={cn(
                        "flex items-center gap-2.5 rounded-lg px-2 py-1 text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors",
                        item.status === "active" && "bg-[var(--ai4j-accent-soft)]",
                      )}
                    >
                      {item.status === "done" ? (
                        <Check className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
                      ) : item.status === "active" ? (
                        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
                      ) : (
                        <span className="mx-0.5 h-2.5 w-2.5 shrink-0 rounded-full border-[1.5px] border-[var(--ai4j-border-strong)]" />
                      )}
                      <span
                        title={item.label}
                        className={cn(
                          "min-w-0 flex-1 truncate",
                          item.status === "done" && "text-[var(--ai4j-text-dim)] line-through",
                          item.status === "active" && "font-medium text-[var(--ai4j-text-primary)]",
                        )}
                      >
                        {displayLabel}
                      </span>
                    </div>
                  )
                })}
              </div>
            )}
          </div>
        )
      })()}

      {/* Active Goal Pill */}
      {(activeGoal || goalEditing || mode === "harness") && (
        <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3.5 py-2 text-[12.5px] shadow-[var(--ai4j-shadow-sm)]">
          {goalEditing ? (
            <div className="flex items-center gap-2">
              <Target className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <input
                type="text"
                autoFocus
                data-focus-ring="none"
                value={goalDraft}
                onChange={(e) => onChangeGoalDraft(e.target.value)}
                {...goalIme.compositionProps}
                onKeyDown={(e) => {
                  if (goalIme.shouldIgnoreKeyDown(e)) return
                  if (e.key === "Enter") onSaveGoal()
                  if (e.key === "Escape") onCancelEditGoal()
                }}
                placeholder={t("taskGoalTray.goalPlaceholder")}
                className="h-6 min-w-0 flex-1 bg-transparent text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
              />
              <Button size="sm" variant="primary" onClick={onSaveGoal}>
                {t("common.save")}
              </Button>
              <Button size="sm" variant="ghost" onClick={onCancelEditGoal}>
                {t("common.cancel")}
              </Button>
            </div>
          ) : activeGoal ? (
            <div className="flex items-center gap-2">
              <Target
                className={cn(
                  "h-3.5 w-3.5 shrink-0",
                  activeGoal.status === "paused" ? "text-amber-500" : "text-[var(--ai4j-text-dim)]",
                )}
              />
              <span className="shrink-0 font-medium text-[var(--ai4j-text-primary)]">
                {activeGoal.status === "paused"
                  ? t("taskGoalTray.goalPaused")
                  : activeGoal.status === "completed"
                    ? t("taskGoalTray.goalCompleted")
                    : activeGoal.status === "blocked"
                      ? t("taskGoalTray.goalBlocked")
                      : t("taskGoalTray.goalActive")}
              </span>
              <span className="min-w-0 flex-1 truncate text-[var(--ai4j-text-secondary)]">
                {activeGoal.title}
              </span>
              {activeGoal.maxGoalRounds && (
                <span className="shrink-0 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                  R{activeGoal.roundsStarted ?? 0}/{activeGoal.maxGoalRounds}
                </span>
              )}
              <button
                type="button"
                onClick={onToggleGoalAutoContinue}
                title={t("taskGoalTray.autoContinueTip")}
                className={cn(
                  "shrink-0 rounded-full px-2 py-0.5 text-[10.5px] font-medium transition-colors cursor-pointer",
                  activeGoal.autoContinue
                    ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                {activeGoal.autoContinue ? t("taskGoalTray.autoContinueOn") : t("taskGoalTray.autoContinueOff")}
              </button>
              <button
                type="button"
                onClick={() => onStartEditGoal(activeGoal.title)}
                title={t("taskGoalTray.editGoalTip")}
                className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <Edit3 className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={onDeleteGoal}
                title={t("taskGoalTray.deleteGoalTip")}
                className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-rose-500/15 hover:text-rose-600 dark:hover:text-rose-300 cursor-pointer"
              >
                <Trash2 className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={onToggleGoalPause}
                title={activeGoal.status === "paused" ? t("taskGoalTray.resumeGoalTip") : t("taskGoalTray.pauseGoalTip")}
                className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {activeGoal.status === "paused" ? (
                  <PlayCircle className="h-3.5 w-3.5" />
                ) : (
                  <PauseCircle className="h-3.5 w-3.5" />
                )}
              </button>
            </div>
          ) : (
            <div className="flex items-center justify-between text-[var(--ai4j-text-dim)]">
              <span className="inline-flex items-center gap-1.5">
                <Target className="h-3.5 w-3.5" />
                <span>{t("taskGoalTray.noGoalSet")}</span>
              </span>
              <button
                type="button"
                onClick={() => onStartEditGoal("")}
                className="font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
              >
                {t("taskGoalTray.setGoalBtn")}
              </button>
            </div>
          )}
        </div>
      )}
    </>
  )
}
