import { GitBranch, Undo2, Users } from "lucide-react"
import type { ReactNode } from "react"
import { useTranslation } from "react-i18next"
import { ModalField, ModalFooterButtons } from "@/components/modals/modalFormPrimitives"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"

export interface TurnDialogTarget { turnId: string; rawTurnId: string; userText: string }
export type RewindModeOption = "both" | "conversation_only" | "code_only"

interface SessionActionModalsProps {
  rewindDialogTarget: TurnDialogTarget | null; rewindMode: RewindModeOption; rewinding: boolean
  onChangeRewindMode: (mode: RewindModeOption) => void; onCloseRewind: () => void; onConfirmRewind: () => void
  forkDialogTarget: TurnDialogTarget | null; forkTitle: string; forkCreateWorktree: boolean; forking: boolean
  onChangeForkTitle: (val: string) => void; onChangeForkWorktree: (val: boolean) => void; onCloseFork: () => void; onConfirmFork: () => void
  teamDisableConfirmOpen: boolean; onCloseTeamDisable: () => void; onConfirmTeamDisable: () => void
}

const REWIND_OPTIONS: ReadonlyArray<[RewindModeOption, string, string]> = [
  ["both", "chat.rewindModeBoth", "chat.rewindModeBothDesc"],
  ["conversation_only", "chat.rewindModeConvOnly", "chat.rewindModeConvOnlyDesc"],
  ["code_only", "chat.rewindModeCodeOnly", "chat.rewindModeCodeOnlyDesc"],
]

function ActionDialog({ open, busy, maxWidth = "max-w-lg", icon, title, desc, cancelLabel, submitLabel, submitIcon, onClose, onConfirm, children }: {
  open: boolean; busy?: boolean; maxWidth?: string; icon: ReactNode; title: string; desc: ReactNode
  cancelLabel: string; submitLabel: string; submitIcon?: ReactNode; onClose: () => void; onConfirm: () => void; children?: ReactNode
}) {
  return (
    <Dialog open={open} onOpenChange={(next) => { if (!next && !busy) onClose() }}>
      <DialogContent className={maxWidth}>
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">{icon}<span>{title}</span></DialogTitle>
          <DialogDescription>{desc}</DialogDescription>
        </DialogHeader>
        {children}
        <DialogFooter><ModalFooterButtons cancelLabel={cancelLabel} submitLabel={submitLabel} onCancel={onClose} onSubmit={onConfirm} cancelDisabled={busy} submitDisabled={busy} submitting={busy} submitIcon={submitIcon} /></DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function SessionActionModals({
  rewindDialogTarget, rewindMode, rewinding, onChangeRewindMode, onCloseRewind, onConfirmRewind,
  forkDialogTarget, forkTitle, forkCreateWorktree, forking, onChangeForkTitle, onChangeForkWorktree, onCloseFork, onConfirmFork,
  teamDisableConfirmOpen, onCloseTeamDisable, onConfirmTeamDisable,
}: SessionActionModalsProps) {
  const { t } = useTranslation()
  const previewCls = "rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)] line-clamp-3"
  return (
    <>
      <ActionDialog open={Boolean(rewindDialogTarget)} busy={rewinding} icon={<Undo2 className="h-4 w-4 text-[var(--ai4j-accent)]" />} title={t("chat.rewindDialogTitle")} desc={t("chat.rewindDialogDesc")}
        cancelLabel={t("common.cancel")} submitLabel={t(rewinding ? "chat.rewinding" : "chat.rewindConfirm")} submitIcon={<Undo2 className="h-3.5 w-3.5" />} onClose={onCloseRewind} onConfirm={onConfirmRewind}>
        {rewindDialogTarget && (
          <div className="mt-3 space-y-3">
            <div className={previewCls}>{rewindDialogTarget.userText}</div>
            <div className="space-y-2">
              {REWIND_OPTIONS.map(([val, titleKey, descKey]) => (
                <button key={val} type="button" onClick={() => onChangeRewindMode(val)} className={cn("flex w-full items-start gap-2.5 rounded-xl border px-3 py-2.5 text-left transition-colors cursor-pointer", rewindMode === val ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]")}>
                  <span className={cn("mt-0.5 flex h-4 w-4 shrink-0 items-center justify-center rounded-full border", rewindMode === val ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)]" : "border-[var(--ai4j-border-strong)]")}>
                    {rewindMode === val && <span className="h-1.5 w-1.5 rounded-full bg-current" />}
                  </span>
                  <div className="min-w-0 flex-1">
                    <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t(titleKey)}</div>
                    <div className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">{t(descKey)}</div>
                  </div>
                </button>
              ))}
            </div>
          </div>
        )}
      </ActionDialog>
      <ActionDialog open={Boolean(forkDialogTarget)} busy={forking} icon={<GitBranch className="h-4 w-4 text-violet-500" />} title={t("chat.forkDialogTitle")} desc={t("chat.forkDialogDesc")}
        cancelLabel={t("common.cancel")} submitLabel={t(forking ? "chat.forking" : "chat.forkConfirm")} submitIcon={<GitBranch className="h-3.5 w-3.5" />} onClose={onCloseFork} onConfirm={onConfirmFork}>
        {forkDialogTarget && (
          <div className="mt-3 space-y-3.5">
            <div className={previewCls}>{forkDialogTarget.userText}</div>
            <ModalField label={t("chat.forkTitleLabel")} mutedLabel>
              <Input value={forkTitle} onChange={(e) => onChangeForkTitle(e.target.value)} placeholder={t("chat.forkTitlePlaceholder")} onKeyDown={(e) => {
                if (e.key === "Enter" && !forking) {
                  e.preventDefault()
                  onConfirmFork()
                }
              }} />
            </ModalField>
            <label className="flex items-start gap-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 transition-colors hover:border-[var(--ai4j-border-strong)] cursor-pointer">
              <input type="checkbox" checked={forkCreateWorktree} onChange={(e) => onChangeForkWorktree(e.target.checked)} className="mt-0.5 h-4 w-4 rounded border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-accent)] focus:ring-[var(--ai4j-accent)] cursor-pointer" />
              <div className="min-w-0 flex-1">
                <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("chat.forkCreateWorktree")}</div>
                <div className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">{t("chat.forkCreateWorktreeDesc")}</div>
              </div>
            </label>
          </div>
        )}
      </ActionDialog>
      <ActionDialog open={teamDisableConfirmOpen} maxWidth="max-w-md" icon={<Users className="h-4 w-4 text-amber-500" />} title={t("sessionModalsWave3.teamDisableTitle")}
        desc={<>{t("sessionModalsWave3.teamDisableDescPrefix")}<code className="font-mono text-[11.5px]">team_task_*</code>{t("sessionModalsWave3.teamDisableDescSuffix")}</>}
        cancelLabel={t("common.cancel")} submitLabel={t("sessionModalsWave3.teamDisableConfirm")} onClose={onCloseTeamDisable} onConfirm={onConfirmTeamDisable} />
    </>
  )
}
