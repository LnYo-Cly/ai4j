import { AlertTriangle, Download, FileDiff, Loader2, ShieldAlert, Trash2 } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HttpTransport } from "@/api/http"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { createFencedDraftClient, defaultPatchFileName, triggerBrowserPatchDownload, type FencedDraftClient } from "@/lib/fencedDraftClient"

export interface FencedWorktreeRecoveryBannerProps {
  taskId?: string | null
  workspacePath?: string | null
  transport?: HttpTransport | null
  client?: FencedDraftClient
  initialPatch?: string
  onToast?: (message: string) => void
  onDiscarded?: (taskId: string) => void
  downloadPatch?: (fileName: string, content: string) => void
}

export function FencedWorktreeRecoveryBanner({
  taskId,
  workspacePath,
  transport,
  client: injectedClient,
  initialPatch,
  onToast,
  onDiscarded,
  downloadPatch,
}: FencedWorktreeRecoveryBannerProps) {
  const { t } = useTranslation()
  const draftClient = useMemo(() => injectedClient ?? createFencedDraftClient(transport), [injectedClient, transport])
  const [viewOpen, setViewOpen] = useState(false)
  const [diffLoading, setDiffLoading] = useState(false)
  const [diffPatch, setDiffPatch] = useState(initialPatch ?? "")
  const [diffError, setDiffError] = useState<string | null>(null)
  const [exportBusy, setExportBusy] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)
  const [discardOpen, setDiscardOpen] = useState(false)
  const [discardBusy, setDiscardBusy] = useState(false)
  const [discardError, setDiscardError] = useState<string | null>(null)
  const [discarded, setDiscarded] = useState(false)

  if (discarded) return null
  const worktreeLabel = `.worktrees/${(taskId || "draft").trim()}`

  const handleViewDiff = async () => {
    setViewOpen(true)
    setDiffError(null)
    if (initialPatch !== undefined) {
      setDiffPatch(initialPatch)
      return
    }
    if (!taskId) return
    setDiffLoading(true)
    try {
      const diff = await draftClient.getDiff(taskId, workspacePath)
      setDiffPatch(diff.patch)
    } catch (err) {
      setDiffError(t("residentCeo.fencedDiffUnavailable", { message: err instanceof Error ? err.message : String(err) }))
    } finally {
      setDiffLoading(false)
    }
  }

  const handleExportPatch = async () => {
    if (exportBusy || !taskId) return
    setExportBusy(true)
    setActionError(null)
    let patch = ""
    let fileName = defaultPatchFileName(taskId)
    let primaryError: unknown = null
    try {
      const exported = await draftClient.exportPatch(taskId, workspacePath)
      patch = exported.patch
      fileName = exported.fileName || fileName
    } catch (err) {
      primaryError = err
    }
    if (!patch) {
      try {
        const diff = await draftClient.getDiff(taskId, workspacePath)
        if (diff.patch) patch = diff.patch
      } catch {
        // keep primary error / empty state below
      }
    }
    if (!patch && initialPatch) patch = initialPatch
    if (!patch) {
      const message = primaryError
        ? t("residentCeo.fencedExportFailed", { message: primaryError instanceof Error ? primaryError.message : String(primaryError) })
        : t("residentCeo.fencedExportEmpty")
      setActionError(message)
      onToast?.(message)
      setExportBusy(false)
      return
    }
    try {
      ;(downloadPatch ?? triggerBrowserPatchDownload)(fileName, patch)
      onToast?.(t("residentCeo.fencedExportDoneToast", { file: fileName }))
    } catch (err) {
      const message = t("residentCeo.fencedExportFailed", { message: err instanceof Error ? err.message : String(err) })
      setActionError(message)
      onToast?.(message)
    } finally {
      setExportBusy(false)
    }
  }

  const handleConfirmDiscard = async () => {
    if (discardBusy) return
    if (!taskId) {
      setDiscardError(t("residentCeo.fencedDiscardNeedsClient"))
      return
    }
    setDiscardBusy(true)
    setDiscardError(null)
    try {
      const result = await draftClient.discardDraft(taskId, { confirmed: true, workspacePath })
      if (result.discarded === false) throw new Error("Discard rejected by daemon")
      setDiscardOpen(false)
      setDiscarded(true)
      onDiscarded?.(taskId)
      onToast?.(t("residentCeo.fencedDiscardDoneToast"))
    } catch (err) {
      setDiscardError(t("residentCeo.fencedDiscardFailed", { message: err instanceof Error ? err.message : String(err) }))
    } finally {
      setDiscardBusy(false)
    }
  }

  return (
    <>
      <div
        data-testid="fenced-worktree-recovery-banner"
        className="flex min-w-0 flex-col gap-2 rounded-xl border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] p-3 text-[13px] text-[var(--ai4j-warning)]"
      >
        <div className="flex items-start gap-2">
          <ShieldAlert className="mt-0.5 size-4 shrink-0" />
          <div className="min-w-0 flex-1">
            <div className="font-semibold">{t("residentCeo.fencedTitle")}</div>
            <div className="mt-0.5 break-words font-mono text-xs">{t("residentCeo.fencedWorktreeKept", { path: worktreeLabel })}</div>
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          <Button size="sm" variant="outline" data-testid="fenced-view-diff-btn" onClick={() => void handleViewDiff()}>
            <FileDiff className="size-3" />
            <span>{t("residentCeo.fencedViewDiff")}</span>
          </Button>
          <Button size="sm" variant="outline" data-testid="fenced-export-patch-btn" disabled={exportBusy} onClick={() => void handleExportPatch()}>
            {exportBusy ? <Loader2 className="size-3 animate-spin" /> : <Download className="size-3" />}
            <span>{t("residentCeo.fencedExportPatch")}</span>
          </Button>
          <Button
            size="sm"
            variant="outline"
            data-testid="fenced-discard-btn"
            className="border-[var(--ai4j-danger-border)] text-[var(--ai4j-danger)]"
            onClick={() => { setDiscardError(null); setDiscardOpen(true) }}
          >
            <Trash2 className="size-3" />
            <span>{t("residentCeo.fencedDiscard")}</span>
          </Button>
        </div>
        {actionError && (
          <div role="alert" data-testid="fenced-action-error" className="flex items-start gap-1.5 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-xs text-[var(--ai4j-danger)]">
            <AlertTriangle className="mt-0.5 size-3.5 shrink-0" />
            <span className="min-w-0 break-words">{actionError}</span>
          </div>
        )}
      </div>

      <Dialog open={viewOpen} onOpenChange={setViewOpen}>
        <DialogContent data-testid="fenced-diff-dialog" className="max-w-2xl">
          <DialogHeader>
            <DialogTitle>{t("residentCeo.fencedDiffTitle")}</DialogTitle>
            <DialogDescription>{t("residentCeo.fencedWorktreeKept", { path: worktreeLabel })}</DialogDescription>
          </DialogHeader>
          <div className="mt-3 max-h-[50vh] overflow-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5">
            {diffLoading ? (
              <div className="flex items-center gap-2 text-[13px] text-[var(--ai4j-text-muted)]"><Loader2 className="size-3.5 animate-spin" /><span>{t("residentCeo.fencedDiffLoading")}</span></div>
            ) : diffError ? (
              <div role="alert" data-testid="fenced-diff-error" className="text-[13px] text-[var(--ai4j-danger)]">{diffError}</div>
            ) : diffPatch ? (
              <pre data-testid="fenced-diff-content" className="whitespace-pre-wrap break-words font-mono text-xs text-[var(--ai4j-text-primary)]">{diffPatch}</pre>
            ) : (
              <div data-testid="fenced-diff-empty" className="text-[13px] text-[var(--ai4j-text-muted)]">{t("residentCeo.fencedDiffEmpty")}</div>
            )}
          </div>
          <DialogFooter>
            <Button size="sm" variant="outline" data-testid="fenced-diff-close" onClick={() => setViewOpen(false)}>{t("residentCeo.fencedClose")}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={discardOpen} onOpenChange={(next) => { if (!discardBusy) setDiscardOpen(next) }}>
        <DialogContent data-testid="fenced-discard-confirm-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <AlertTriangle className="size-4 text-[var(--ai4j-danger)]" />
              <span>{t("residentCeo.fencedDiscardConfirmTitle")}</span>
            </DialogTitle>
            <DialogDescription>{t("residentCeo.fencedDiscardConfirmDesc", { path: worktreeLabel })}</DialogDescription>
          </DialogHeader>
          {discardError && (
            <div role="alert" data-testid="fenced-discard-error" className="mt-3 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-xs text-[var(--ai4j-danger)]">{discardError}</div>
          )}
          <DialogFooter>
            <Button size="sm" variant="outline" data-testid="fenced-discard-cancel" disabled={discardBusy} onClick={() => setDiscardOpen(false)}>
              {t("residentCeo.fencedDiscardCancel")}
            </Button>
            <Button
              size="sm"
              variant="outline"
              data-testid="fenced-discard-confirm"
              disabled={discardBusy || !taskId}
              className="border-[var(--radix-red-solid)] bg-[var(--radix-red-solid)] text-white hover:border-[var(--radix-red-solid-hover)] hover:bg-[var(--radix-red-solid-hover)]"
              onClick={() => void handleConfirmDiscard()}
            >
              {discardBusy && <Loader2 className="size-3 animate-spin" />}
              <span>{t("residentCeo.fencedDiscardConfirmAction")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}
