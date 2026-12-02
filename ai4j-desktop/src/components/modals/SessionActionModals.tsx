import { GitBranch, Loader2, Undo2, Users } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"

export interface TurnDialogTarget {
  turnId: string
  rawTurnId: string
  userText: string
}

export type RewindModeOption = "both" | "conversation_only" | "code_only"

interface SessionActionModalsProps {
  rewindDialogTarget: TurnDialogTarget | null
  rewindMode: RewindModeOption
  rewinding: boolean
  onChangeRewindMode: (mode: RewindModeOption) => void
  onCloseRewind: () => void
  onConfirmRewind: () => void

  forkDialogTarget: TurnDialogTarget | null
  forkTitle: string
  forkCreateWorktree: boolean
  forking: boolean
  onChangeForkTitle: (val: string) => void
  onChangeForkWorktree: (val: boolean) => void
  onCloseFork: () => void
  onConfirmFork: () => void

  teamDisableConfirmOpen: boolean
  onCloseTeamDisable: () => void
  onConfirmTeamDisable: () => void
}

export function SessionActionModals({
  rewindDialogTarget,
  rewindMode,
  rewinding,
  onChangeRewindMode,
  onCloseRewind,
  onConfirmRewind,
  forkDialogTarget,
  forkTitle,
  forkCreateWorktree,
  forking,
  onChangeForkTitle,
  onChangeForkWorktree,
  onCloseFork,
  onConfirmFork,
  teamDisableConfirmOpen,
  onCloseTeamDisable,
  onConfirmTeamDisable,
}: SessionActionModalsProps) {
  const { t } = useTranslation()

  return (
    <>
      {/* Rewind Turn Checkpoint Radix Dialog */}
      <Dialog
        open={Boolean(rewindDialogTarget)}
        onOpenChange={(nextOpen) => {
          if (!nextOpen && !rewinding) onCloseRewind()
        }}
      >
        <DialogContent className="max-w-lg">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <Undo2 className="h-4 w-4 text-blue-500" />
              <span>{t("chat.rewindDialogTitle")}</span>
            </DialogTitle>
            <DialogDescription>{t("chat.rewindDialogDesc")}</DialogDescription>
          </DialogHeader>

          {rewindDialogTarget && (
            <div className="mt-3 space-y-3">
              <div className="rounded-xl border border-zinc-200/85 bg-zinc-50/85 px-3 py-2 text-[12.5px] leading-relaxed text-zinc-700 line-clamp-3 dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300">
                {rewindDialogTarget.userText}
              </div>

              <div className="space-y-2">
                {(
                  [
                    {
                      value: "both" as const,
                      title: t("chat.rewindModeBoth"),
                      desc: t("chat.rewindModeBothDesc"),
                    },
                    {
                      value: "conversation_only" as const,
                      title: t("chat.rewindModeConvOnly"),
                      desc: t("chat.rewindModeConvOnlyDesc"),
                    },
                    {
                      value: "code_only" as const,
                      title: t("chat.rewindModeCodeOnly"),
                      desc: t("chat.rewindModeCodeOnlyDesc"),
                    },
                  ] as const
                ).map((opt) => {
                  const selected = rewindMode === opt.value
                  return (
                    <button
                      key={opt.value}
                      type="button"
                      onClick={() => onChangeRewindMode(opt.value)}
                      className={cn(
                        "flex w-full items-start gap-2.5 rounded-xl border px-3 py-2.5 text-left transition-colors cursor-pointer",
                        selected
                          ? "border-blue-500 bg-blue-50/70 dark:border-blue-500/80 dark:bg-blue-500/12"
                          : "border-zinc-200/85 bg-white hover:border-zinc-300 dark:border-zinc-800 dark:bg-zinc-900/50 dark:hover:border-zinc-700",
                      )}
                    >
                      <span
                        className={cn(
                          "mt-0.5 flex h-4 w-4 shrink-0 items-center justify-center rounded-full border",
                          selected
                            ? "border-blue-600 bg-blue-600 text-white"
                            : "border-zinc-300 dark:border-zinc-600",
                        )}
                      >
                        {selected && <span className="h-1.5 w-1.5 rounded-full bg-white" />}
                      </span>
                      <div className="min-w-0 flex-1">
                        <div className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                          {opt.title}
                        </div>
                        <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                          {opt.desc}
                        </div>
                      </div>
                    </button>
                  )
                })}
              </div>
            </div>
          )}

          <DialogFooter>
            <Button variant="ghost" size="sm" disabled={rewinding} onClick={onCloseRewind}>
              {t("common.cancel")}
            </Button>
            <Button variant="primary" size="sm" disabled={rewinding} onClick={onConfirmRewind}>
              {rewinding ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Undo2 className="h-3.5 w-3.5" />
              )}
              <span>{rewinding ? t("chat.rewinding") : t("chat.rewindConfirm")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Fork Session Radix Dialog */}
      <Dialog
        open={Boolean(forkDialogTarget)}
        onOpenChange={(nextOpen) => {
          if (!nextOpen && !forking) onCloseFork()
        }}
      >
        <DialogContent className="max-w-lg">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <GitBranch className="h-4 w-4 text-violet-500" />
              <span>{t("chat.forkDialogTitle")}</span>
            </DialogTitle>
            <DialogDescription>{t("chat.forkDialogDesc")}</DialogDescription>
          </DialogHeader>

          {forkDialogTarget && (
            <div className="mt-3 space-y-3.5">
              <div className="rounded-xl border border-zinc-200/85 bg-zinc-50/85 px-3 py-2 text-[12.5px] leading-relaxed text-zinc-700 line-clamp-3 dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300">
                {forkDialogTarget.userText}
              </div>

              <div className="space-y-1.5">
                <label className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                  {t("chat.forkTitleLabel")}
                </label>
                <Input
                  value={forkTitle}
                  onChange={(e) => onChangeForkTitle(e.target.value)}
                  placeholder={t("chat.forkTitlePlaceholder")}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && !forking) {
                      e.preventDefault()
                      onConfirmFork()
                    }
                  }}
                />
              </div>

              <label className="flex items-start gap-2.5 rounded-xl border border-zinc-200/85 bg-zinc-50/60 px-3 py-2.5 transition-colors hover:border-zinc-300 dark:border-zinc-800 dark:bg-zinc-900/50 dark:hover:border-zinc-700 cursor-pointer">
                <input
                  type="checkbox"
                  checked={forkCreateWorktree}
                  onChange={(e) => onChangeForkWorktree(e.target.checked)}
                  className="mt-0.5 h-4 w-4 rounded border-zinc-300 text-blue-600 focus:ring-blue-500 dark:border-zinc-600 dark:bg-zinc-900 cursor-pointer"
                />
                <div className="min-w-0 flex-1">
                  <div className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                    {t("chat.forkCreateWorktree")}
                  </div>
                  <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                    {t("chat.forkCreateWorktreeDesc")}
                  </div>
                </div>
              </label>
            </div>
          )}

          <DialogFooter>
            <Button variant="ghost" size="sm" disabled={forking} onClick={onCloseFork}>
              {t("common.cancel")}
            </Button>
            <Button variant="primary" size="sm" disabled={forking} onClick={onConfirmFork}>
              {forking ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <GitBranch className="h-3.5 w-3.5" />
              )}
              <span>{forking ? t("chat.forking") : t("chat.forkConfirm")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Disable Team Collaboration Confirmation Dialog */}
      <Dialog
        open={teamDisableConfirmOpen}
        onOpenChange={(nextOpen) => {
          if (!nextOpen) onCloseTeamDisable()
        }}
      >
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <Users className="h-4 w-4 text-amber-500" />
              <span>确认关闭智能体团队协作？</span>
            </DialogTitle>
            <DialogDescription>
              当前会话已经产生过模型请求。关闭后将移除 4 个共享任务板工具（
              <code className="font-mono text-[11.5px]">team_task_*</code>
              ）并变更系统提示词前缀，可能导致本会话的 KV
              缓存暂时失效；普通单发子智能体仍可继续使用，已创建的共享任务记录与队友记录不会被删除。
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={onCloseTeamDisable}>
              取消
            </Button>
            <Button variant="primary" size="sm" onClick={onConfirmTeamDisable}>
              确认关闭
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}
