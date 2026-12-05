import { Check, CheckCircle2, ChevronRight, ChevronUp, ListTodo, Loader2, XCircle } from "lucide-react"
import { useMemo, useState } from "react"
import type { ChatProcessMode } from "@/components/ai/AgentBlocks"
import { Shimmer } from "@/components/ai/Shimmer"
import { computeTodoProgress, parseTodoToolItems } from "@/lib/todoHelpers"
import { cn, formatDuration } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

export function TodoToolCard({
  tool,
  processMode = "concise",
}: {
  tool: ChatToolCall
  processMode?: ChatProcessMode
}) {
  const [open, setOpen] = useState(processMode === "expanded")
  const items = useMemo(
    () => parseTodoToolItems(tool.arguments, tool.rawOutput),
    [tool.arguments, tool.rawOutput],
  )
  const progress = useMemo(() => (items ? computeTodoProgress(items) : null), [items])
  const isError = tool.status === "error"
  const isRunning = tool.status === "running"
  const hasList = Boolean(items && items.length > 0)

  const subtitle = (() => {
    if (progress) {
      if (progress.total === 0) return "已清空任务清单"
      if (progress.allDone) return `${progress.total}/${progress.total} 已完成`
      return `${progress.done}/${progress.total} · ${progress.focusText}`
    }
    return tool.target || tool.summary || "任务清单"
  })()

  return (
    <div className="my-0.5" data-testid="todo-tool-card">
      <div
        role={hasList ? "button" : undefined}
        tabIndex={hasList ? 0 : undefined}
        onClick={() => hasList && setOpen((v) => !v)}
        onKeyDown={(e) => {
          if (hasList && (e.key === "Enter" || e.key === " ")) {
            e.preventDefault()
            setOpen((v) => !v)
          }
        }}
        className={cn(
          "group flex w-full items-center gap-1.5 rounded-md px-1.5 py-[3.5px] text-left text-[12.5px] transition-colors",
          isError
            ? "bg-rose-50/90 text-rose-700 hover:bg-rose-100/80 dark:bg-rose-500/12 dark:text-rose-300"
            : "hover:bg-zinc-100/75 dark:hover:bg-zinc-800/55",
          hasList && "cursor-pointer",
        )}
      >
        {hasList ? (
          open ? (
            <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
          ) : (
            <ChevronRight className="h-3.5 w-3.5 shrink-0 text-zinc-400/75" />
          )
        ) : (
          <span className="w-3.5 shrink-0" />
        )}

        {isRunning ? (
          <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
        ) : progress?.allDone ? (
          <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
        ) : (
          <ListTodo className="h-3.5 w-3.5 shrink-0 text-zinc-400 dark:text-zinc-500" />
        )}

        {isRunning ? (
          <Shimmer className="shrink-0 font-medium">更新任务清单</Shimmer>
        ) : (
          <span
            className={cn(
              "shrink-0 font-medium",
              isError ? "text-rose-700 dark:text-rose-300" : "text-zinc-600 dark:text-zinc-300",
            )}
          >
            更新任务清单
          </span>
        )}

        <span className="shrink-0 text-zinc-300 dark:text-zinc-600">·</span>
        <span
          className={cn(
            "min-w-0 flex-1 truncate text-[12px]",
            isError ? "text-rose-700 dark:text-rose-300" : "text-zinc-500 dark:text-zinc-400",
          )}
        >
          {subtitle}
        </span>

        {progress && progress.total > 0 && (
          <span className="hidden shrink-0 items-center gap-1.5 sm:inline-flex">
            <span className="h-1 w-10 overflow-hidden rounded-full bg-zinc-200/80 dark:bg-zinc-800">
              <span
                style={{ width: `${progress.percent}%` }}
                className={cn(
                  "block h-full rounded-full transition-all",
                  progress.allDone ? "bg-emerald-500" : "bg-blue-500",
                )}
              />
            </span>
          </span>
        )}

        {isError && <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" />}
        {tool.durationMs > 0 && (
          <span className="shrink-0 font-mono text-[11px] text-zinc-400">
            {formatDuration(tool.durationMs)}
          </span>
        )}
      </div>

      {open && items && items.length > 0 && (
        <div
          data-testid="todo-tool-snapshot"
          className="mt-1 mb-2 ml-5 space-y-1 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] px-3 py-2 text-[12px] dark:border-zinc-800 dark:bg-zinc-900/60"
        >
          {items.map((item) => (
            <div
              key={item.id}
              className={cn(
                "flex items-center gap-2 rounded-md px-1.5 py-0.5",
                item.status === "active" && "bg-blue-50/75 dark:bg-blue-500/12",
              )}
            >
              {item.status === "done" ? (
                <Check className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
              ) : item.status === "active" ? (
                <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
              ) : (
                <span className="mx-0.5 h-2.5 w-2.5 shrink-0 rounded-full border border-zinc-300 dark:border-zinc-600" />
              )}
              <span
                className={cn(
                  "min-w-0 flex-1 truncate",
                  item.status === "done" && "text-zinc-400 line-through dark:text-zinc-500",
                  item.status === "active" && "font-medium text-zinc-800 dark:text-zinc-100",
                  item.status === "pending" && "text-zinc-600 dark:text-zinc-300",
                )}
              >
                {item.status === "active" && item.activeForm ? item.activeForm : item.label}
              </span>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
