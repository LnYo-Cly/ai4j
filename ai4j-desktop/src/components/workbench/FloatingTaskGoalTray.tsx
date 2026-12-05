import {
  Check,
  ChevronDown,
  ChevronUp,
  Edit3,
  ListTodo,
  PauseCircle,
  PlayCircle,
  Target,
  Trash2,
} from "lucide-react"
import { Button } from "@/components/ui/button"
import { useImeGuard } from "@/hooks/useImeGuard"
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
  const goalIme = useImeGuard()

  return (
    <>
      {/* Collapsible Task Tray */}
      {todos.length > 0 && (() => {
        const activeCount = todos.filter((t) => t.status === "active").length
        const pendingCount = todos.filter((t) => t.status === "pending").length
        const doneCount = todos.filter((t) => t.status === "done").length
        return (
          <div className="overflow-hidden rounded-2xl border border-zinc-200/80 bg-white/95 text-[12.5px] shadow-[0_2px_10px_rgba(15,23,42,0.035)] dark:border-zinc-800 dark:bg-[#161619]/95">
            <button
              type="button"
              onClick={onToggleTaskTray}
              className="flex w-full items-center justify-between gap-2 px-3.5 py-2 text-left transition-colors hover:bg-zinc-50/90 dark:hover:bg-zinc-800/50 cursor-pointer"
            >
              <div className="flex items-center gap-2 text-zinc-800 dark:text-zinc-100">
                <ListTodo className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                <span className="font-medium">任务</span>
                <span className="text-[12px] text-zinc-400">
                  {activeCount > 0 ? `${activeCount} 进行中` : `${doneCount}/${todos.length} 已完成`}
                  {pendingCount > 0 ? ` · ${pendingCount} 待处理` : ""}
                </span>
              </div>
              {taskTrayOpen ? (
                <ChevronDown className="h-3.5 w-3.5 text-zinc-400" />
              ) : (
                <ChevronUp className="h-3.5 w-3.5 text-zinc-400" />
              )}
            </button>
            {taskTrayOpen && (
              <div className="max-h-52 space-y-2.5 overflow-y-auto border-t border-zinc-100 bg-white px-4 py-3 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
                {todos.map((item) => (
                  <div
                    key={item.id}
                    className="flex items-center gap-2.5 text-[12.5px] text-zinc-600 dark:text-zinc-300"
                  >
                    {item.status === "done" ? (
                      <Check className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
                    ) : item.status === "active" ? (
                      <span className="h-3.5 w-3.5 shrink-0 rounded-full border-[1.5px] border-zinc-400 dark:border-zinc-400" />
                    ) : (
                      <span className="mx-1 h-1.5 w-1.5 shrink-0 rounded-full bg-zinc-300 dark:bg-zinc-600" />
                    )}
                    <span
                      className={cn(
                        "min-w-0 flex-1 truncate",
                        item.status === "done" && "text-zinc-400 line-through",
                        item.status === "active" && "text-zinc-800 dark:text-zinc-100",
                      )}
                    >
                      {item.label}
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>
        )
      })()}

      {/* Active Goal Pill */}
      {(activeGoal || goalEditing || mode === "harness") && (
        <div className="rounded-2xl border border-zinc-200/80 bg-white/95 px-3.5 py-2 text-[12.5px] shadow-[0_2px_10px_rgba(15,23,42,0.035)] dark:border-zinc-800 dark:bg-[#161619]/95">
          {goalEditing ? (
            <div className="flex items-center gap-2">
              <Target className="h-3.5 w-3.5 shrink-0 text-blue-500" />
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
                placeholder="输入当前进行中的长期目标..."
                className="h-6 min-w-0 flex-1 bg-transparent text-[12.5px] text-zinc-800 focus:outline-none dark:text-zinc-200"
              />
              <Button size="sm" variant="primary" onClick={onSaveGoal}>
                保存
              </Button>
              <Button size="sm" variant="ghost" onClick={onCancelEditGoal}>
                取消
              </Button>
            </div>
          ) : activeGoal ? (
            <div className="flex items-center gap-2">
              <Target
                className={cn(
                  "h-3.5 w-3.5 shrink-0",
                  activeGoal.status === "paused" ? "text-amber-500" : "text-zinc-400",
                )}
              />
              <span className="shrink-0 font-medium text-zinc-800 dark:text-zinc-100">
                {activeGoal.status === "paused"
                  ? "已暂停的目标"
                  : activeGoal.status === "completed"
                    ? "已完成的目标"
                    : activeGoal.status === "blocked"
                      ? "已阻断的目标"
                      : "进行中的目标"}
              </span>
              <span className="min-w-0 flex-1 truncate text-zinc-600 dark:text-zinc-300">
                {activeGoal.title}
              </span>
              {activeGoal.maxGoalRounds && (
                <span className="shrink-0 font-mono text-[10.5px] text-zinc-400">
                  R{activeGoal.roundsStarted ?? 0}/{activeGoal.maxGoalRounds}
                </span>
              )}
              <button
                type="button"
                onClick={onToggleGoalAutoContinue}
                title="开关 Goal Round Driver：idle 时自动续跑下一轮"
                className={cn(
                  "shrink-0 rounded-full px-2 py-0.5 text-[10.5px] font-medium transition-colors cursor-pointer",
                  activeGoal.autoContinue
                    ? "bg-blue-50 text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                    : "bg-zinc-100 text-zinc-500 hover:text-zinc-800 dark:hover:text-zinc-100 dark:bg-zinc-800 dark:text-zinc-400",
                )}
              >
                {activeGoal.autoContinue ? "自动续跑 · 开" : "自动续跑"}
              </button>
              <button
                type="button"
                onClick={() => onStartEditGoal(activeGoal.title)}
                title="编辑目标"
                className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <Edit3 className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={onDeleteGoal}
                title="清除目标"
                className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-rose-50 hover:text-rose-600 dark:hover:text-rose-300 dark:hover:bg-rose-500/16 cursor-pointer"
              >
                <Trash2 className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={onToggleGoalPause}
                title={activeGoal.status === "paused" ? "恢复目标" : "暂停目标"}
                className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                {activeGoal.status === "paused" ? (
                  <PlayCircle className="h-3.5 w-3.5" />
                ) : (
                  <PauseCircle className="h-3.5 w-3.5" />
                )}
              </button>
            </div>
          ) : (
            <div className="flex items-center justify-between text-zinc-400">
              <span className="inline-flex items-center gap-1.5">
                <Target className="h-3.5 w-3.5" />
                <span>Harness CEO 尚未设定进行中的长期目标</span>
              </span>
              <button
                type="button"
                onClick={() => onStartEditGoal("")}
                className="font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
              >
                + 设定目标
              </button>
            </div>
          )}
        </div>
      )}
    </>
  )
}
