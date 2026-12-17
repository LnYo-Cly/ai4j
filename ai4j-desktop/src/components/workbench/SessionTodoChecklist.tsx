import { Check, CheckCircle2, ChevronDown, ListTodo, Loader2 } from "lucide-react"
import React, { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { computeTodoProgress } from "@/lib/todoHelpers"
import { cn } from "@/lib/utils"
import type { TodoItem } from "@/types"

export interface SessionTodoChecklistProps {
  sessionId: string | null
  todos: TodoItem[]
  open: boolean
  onToggleOpen: () => void
  className?: string
}

export const SessionTodoChecklist = React.memo(function SessionTodoChecklist({
  sessionId,
  todos,
  open,
  onToggleOpen,
  className,
}: SessionTodoChecklistProps) {
  const { t } = useTranslation()
  const progress = useMemo(() => computeTodoProgress(todos), [todos])

  if (todos.length === 0) return null

  const collapsedFocus = progress.allDone
    ? t("sessionTodo.allDone")
    : progress.activeItem
      ? progress.activeItem.activeForm || progress.activeItem.label
      : todos.find((item) => item.status !== "done")?.label || ""

  return (
    <div
      data-testid="session-todo-checklist"
      data-session-id={sessionId || ""}
      data-todo-total={progress.total}
      data-todo-done={progress.done}
      className={cn(
        "overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs",
        className,
      )}
    >
      <button
        type="button"
        data-testid="session-todo-toggle"
        aria-expanded={open}
        aria-label={t("sessionTodo.toggleLabel")}
        onClick={onToggleOpen}
        className="ai4j-interactive flex w-full cursor-pointer items-center justify-between gap-2 px-3.5 py-2 text-left text-[13px] transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
      >
        <div className="flex min-w-0 flex-1 items-center gap-2">
          {progress.allDone ? (
            <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-success)]" />
          ) : progress.active > 0 ? (
            <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
          ) : (
            <ListTodo className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
          )}
          <span className="shrink-0 font-medium text-[var(--ai4j-text-primary)]">{t("sessionTodo.title")}</span>
          <span
            data-testid="session-todo-counter"
            className="inline-flex shrink-0 items-center rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] font-mono text-xs font-medium tabular-nums text-[var(--ai4j-text-secondary)]"
          >
            {progress.done}/{progress.total}
          </span>
          {!open && collapsedFocus && (
            <span className="min-w-0 flex-1 truncate text-xs text-[var(--ai4j-text-muted)]">{collapsedFocus}</span>
          )}
        </div>
        <ChevronDown
          className={cn(
            "h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform duration-150",
            open && "rotate-180",
          )}
        />
      </button>

      {open && (
        <div
          data-testid="session-todo-list"
          className="ai4j-collapse-in max-h-44 space-y-1 overflow-y-auto border-t border-[var(--ai4j-border-subtle)] px-3 py-2 text-[13px]"
        >
          {todos.map((item) => {
            const label = item.status === "active" && item.activeForm ? item.activeForm : item.label
            return (
              <div
                key={item.id}
                data-testid="session-todo-item"
                data-todo-status={item.status}
                className={cn(
                  "flex items-center gap-2 rounded-lg px-2 py-1",
                  item.status === "active" && "bg-[var(--ai4j-accent-soft)]/55",
                )}
              >
                {item.status === "done" ? (
                  <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-success)]" />
                ) : item.status === "active" ? (
                  <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
                ) : (
                  <span className="mx-0.5 h-2.5 w-2.5 shrink-0 rounded-full border border-[var(--ai4j-border-strong)]" />
                )}
                <span
                  className={cn(
                    "min-w-0 flex-1 truncate",
                    item.status === "done" && "text-[var(--ai4j-text-dim)] line-through",
                    item.status === "active" && "font-medium text-[var(--ai4j-text-primary)]",
                    item.status === "pending" && "text-[var(--ai4j-text-secondary)]",
                  )}
                >
                  {label}
                </span>
              </div>
            )
          })}
        </div>
      )}
    </div>
  )
})
