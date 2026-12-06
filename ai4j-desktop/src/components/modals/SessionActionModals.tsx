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
              <Undo2 className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <span>{t("chat.rewindDialogTitle")}</span>
            </DialogTitle>
            <DialogDescription>{t("chat.rewindDialogDesc")}</DialogDescription>
          </DialogHeader>

          {rewindDialogTarget && (
            <div className="mt-3 space-y-3">
              <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)] line-clamp-3">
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
                          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                          : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]",
                      )}
                    >
                      <span
                        className={cn(
                          "mt-0.5 flex h-4 w-4 shrink-0 items-center justify-center rounded-full border",
                          selected
                            ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-contrast)]"
                            : "border-[var(--ai4j-border-strong)]",
                        )}
                      >
                        {selected && <span className="h-1.5 w-1.5 rounded-full bg-current" />}
                      </span>
                      <div className="min-w-0 flex-1">
                        <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                          {opt.title}
                        </div>
                        <div className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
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
              <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)] line-clamp-3">
                {forkDialogTarget.userText}
              </div>

              <div className="space-y-1.5">
                <label className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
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

              <label className="flex items-start gap-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 transition-colors hover:border-[var(--ai4j-border-strong)] cursor-pointer">
                <input
                  type="checkbox"
                  checked={forkCreateWorktree}
                  onChange={(e) => onChangeForkWorktree(e.target.checked)}
                  className="mt-0.5 h-4 w-4 rounded border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-accent)] focus:ring-[var(--ai4j-accent)] cursor-pointer"
                />
                <div className="min-w-0 flex-1">
                  <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                    {t("chat.forkCreateWorktree")}
                  </div>
                  <div className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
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
              <span>{t("sessionModalsWave3.teamDisableTitle")}</span>
            </DialogTitle>
            <DialogDescription>
              {t("sessionModalsWave3.teamDisableDescPrefix")}
              <code className="font-mono text-[11.5px]">team_task_*</code>
              {t("sessionModalsWave3.teamDisableDescSuffix")}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={onCloseTeamDisable}>
              {t("common.cancel")}
            </Button>
            <Button variant="primary" size="sm" onClick={onConfirmTeamDisable}>
              {t("sessionModalsWave3.teamDisableConfirm")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}
