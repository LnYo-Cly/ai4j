import { AlertTriangle } from "lucide-react"
import { useEffect } from "react"
import { hasTauriIpc, type QuitImpactSummary } from "@/api/hostLifecycleClient"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { getHostLifecycleCopy, type HostLifecycleLocale } from "@/i18n/hostLifecycleLocales"
import { getTauriEventListen } from "@/lib/tauriDragDrop"
import { cn } from "@/lib/utils"

const BADGE_BASE = "inline-flex items-center gap-1 rounded-[var(--ai4j-radius-sm)] border px-2 py-0.5 text-xs font-medium whitespace-nowrap"
const TONE_AMBER = "border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]"

export function useTrayRequestQuitListener(onRequestQuit: (payload?: Partial<QuitImpactSummary> | null) => void) {
  useEffect(() => {
    const listen = getTauriEventListen()
    if (typeof listen !== "function") return
    let unlisten: (() => void) | null = null
    let disposed = false
    void Promise.resolve(
      listen<Partial<QuitImpactSummary> | null>("studio://request-quit", (evt) => {
        if (disposed) return
        const payload = evt && typeof evt === "object" && "payload" in evt ? evt.payload : null
        onRequestQuit(payload && typeof payload === "object" ? payload : null)
      }),
    ).then((fn) => {
      if (typeof fn !== "function") return
      if (disposed) fn()
      else unlisten = fn
    }).catch(() => {})
    return () => {
      disposed = true
      unlisten?.()
    }
  }, [onRequestQuit])
}

export interface QuitImpactDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  summary: QuitImpactSummary | null
  activeLocale: HostLifecycleLocale
  onHideToTray: () => void
  onConfirmQuit: () => void
}

export function QuitImpactDialog({
  open,
  onOpenChange,
  summary,
  activeLocale,
  onHideToTray,
  onConfirmQuit,
}: QuitImpactDialogProps) {
  const copy = getHostLifecycleCopy(activeLocale)

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent data-testid="quit-impact-dialog">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <AlertTriangle className="h-4 w-4 text-[var(--radix-amber-11)]" />
            <span>{copy.quitDialogTitle}</span>
          </DialogTitle>
          <DialogDescription>{summary?.summaryMessage ?? copy.quitSafeDetachedMsg}</DialogDescription>
        </DialogHeader>
        {summary && (
          <div className="mt-3 flex flex-col gap-2 text-xs text-[var(--ai4j-text-secondary)]">
            <div className="flex items-center justify-between rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-1)] px-3 py-2">
              <span>{copy.quitImpactActiveRuns}</span>
              <span className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">{summary.activeRunCount}</span>
            </div>
            <div className="flex items-center justify-between rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-1)] px-3 py-2">
              <span>{copy.quitImpactSchedules}</span>
              <span className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">{summary.enabledScheduleCount}</span>
            </div>
            {summary.impactedSchedules.length > 0 && (
              <div data-testid="quit-impacted-schedules-list" className="mt-1 flex flex-col gap-1.5 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5">
                <div className="text-xs font-medium text-[var(--ai4j-text-muted)]">{copy.quitImpactedListTitle}</div>
                {summary.impactedSchedules.map((sched) => (
                  <div key={sched.id} data-testid={`quit-impacted-item-${sched.id}`} className="flex items-center justify-between gap-2 text-xs">
                    <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{sched.name}</span>
                    <div className="flex shrink-0 items-center gap-1.5">
                      {sched.activeRun && <span className={cn(BADGE_BASE, TONE_AMBER)}>{copy.quitActiveRunBadge}</span>}
                      <span className="text-[var(--ai4j-text-muted)]">{sched.hostLocation}</span>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
        <DialogFooter>
          {hasTauriIpc() ? (
            <>
              <Button type="button" variant="outline" size="sm" onClick={() => onOpenChange(false)}>
                {copy.quitDialogCancelBtn}
              </Button>
              {summary?.willKillDaemon && (
                <Button type="button" variant="outline" size="sm" data-testid="quit-impact-hide-tray" onClick={onHideToTray}>
                  {copy.quitDialogHideTrayBtn}
                </Button>
              )}
              <Button
                type="button"
                variant={summary?.willKillDaemon ? "destructive" : "primary"}
                size="sm"
                data-testid="quit-impact-confirm"
                className={summary?.willKillDaemon ? "bg-[var(--radix-red-solid)] text-white hover:bg-[var(--radix-red-solid-hover)]" : undefined}
                onClick={onConfirmQuit}
              >
                {copy.quitDialogConfirmBtn}
              </Button>
            </>
          ) : (
            <Button type="button" variant="primary" size="sm" data-testid="quit-impact-confirm" onClick={() => onOpenChange(false)}>
              {copy.quitDialogDismissBtn}
            </Button>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
