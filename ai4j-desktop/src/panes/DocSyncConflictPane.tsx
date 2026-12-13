import { AlertTriangle, ArrowDownUp, CheckCircle2, Download, FileCode2, GitMerge, Loader2, Lock, RefreshCw, Upload } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  createNativeHaClient,
  type DocSyncConflictRecord,
  type DocSyncStatusResponse,
  type NativeHaClient,
  type PublicLedgerExportResult,
  type PublicLedgerImportResult,
} from "@/api/nativeHaClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"

export interface DocSyncConflictPaneProps {
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  scope?: string
  hideTitle?: boolean
  initialStatus?: DocSyncStatusResponse | null
  initialConflicts?: DocSyncConflictRecord[]
  onToast?: (msg: string) => void
}

export function DocSyncConflictPane({
  client,
  haClient: injectedHaClient,
  scope,
  hideTitle = false,
  initialStatus = null,
  initialConflicts,
  onToast,
}: DocSyncConflictPaneProps) {
  const { t } = useTranslation()
  const ha = useMemo(() => injectedHaClient ?? (client ? createNativeHaClient(client) : null), [client, injectedHaClient])

  const [statusRes, setStatusRes] = useState<DocSyncStatusResponse | null>(initialStatus)
  const [conflicts, setConflicts] = useState<DocSyncConflictRecord[]>(initialConflicts ?? [])
  const [selectedDocId, setSelectedDocId] = useState<string | null>(initialConflicts?.[0]?.docId ?? null)
  const [resolvedDrafts, setResolvedDrafts] = useState<Record<string, string>>({})
  const [dryRun, setDryRun] = useState(false)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [publicExportReceipt, setPublicExportReceipt] = useState<PublicLedgerExportResult | null>(null)
  const [publicImportReceipt, setPublicImportReceipt] = useState<PublicLedgerImportResult | null>(null)
  const [syncPlanNote, setSyncPlanNote] = useState<string | null>(null)

  const refresh = useCallback(async () => {
    if (!ha) return
    setBusy("refresh")
    setError(null)
    try {
      const [st, cf] = await Promise.all([ha.getDocSyncStatus({ scope }), ha.listDocSyncConflicts(scope)])
      setStatusRes(st)
      setConflicts(cf)
      setSelectedDocId((prev) => (prev && cf.some((c) => c.docId === prev) ? prev : cf[0]?.docId ?? null))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }, [ha, scope])

  useEffect(() => {
    if (!ha || initialStatus !== null || initialConflicts !== undefined) return
    void refresh()
  }, [ha, initialStatus, initialConflicts, refresh])

  const activeConflict = useMemo(
    () => conflicts.find((c) => c.docId === selectedDocId) ?? conflicts[0] ?? null,
    [conflicts, selectedDocId],
  )

  const resolvedDraft = activeConflict
    ? (resolvedDrafts[activeConflict.docId] ?? activeConflict.conflictLocalBody ?? activeConflict.conflictCenterBody ?? "")
    : ""

  const report = statusRes?.report
  const gitLocked = Boolean(statusRes?.pausedByGitLock || report?.gitLocked)
  const modifiedCount = (report?.localModifiedCount ?? 0) + (report?.centerModifiedCount ?? 0)
  const conflictCount = Math.max(report?.conflictCount ?? 0, conflicts.length)

  const runOp = async (key: string, fn: () => Promise<void>) => {
    setBusy(key)
    setError(null)
    try {
      await fn()
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }

  const handleMaterialize = () =>
    void runOp("materialize", async () => {
      if (!ha) return
      const res = await ha.materializeDocSync({ scope })
      onToast?.(t("ade.docSyncMaterializedToast", { count: res.result.materializedCount }))
      await refresh()
    })

  const handleSync = () =>
    void runOp("sync", async () => {
      if (!ha) return
      const res = await ha.syncDocSync({ scope, dryRun })
      if (res.dryRun && res.plan) {
        setSyncPlanNote(
          `push=${res.plan.pushCount} pull=${res.plan.pullCount} conflict=${res.plan.conflictCount}`,
        )
      } else if (res.result) {
        setSyncPlanNote(null)
        onToast?.(t("ade.docSyncSyncedToast", { push: res.result.pushedToCenterCount, pull: res.result.pulledToLocalCount }))
      }
      await refresh()
    })

  const handleResolveConflict = (strategy: "resolve" | "discard_local" | "overwrite_center") => {
    if (!ha || !activeConflict) return
    void runOp(`resolve:${strategy}`, async () => {
      await ha.resolveDocSyncConflict({
        docId: activeConflict.docId,
        strategy,
        ...(strategy === "resolve" ? { resolvedBody: resolvedDraft } : {}),
      })
      setConflicts((prev) => prev.filter((c) => c.docId !== activeConflict.docId))
      onToast?.(t("ade.docSyncResolvedToast"))
      await refresh()
    })
  }

  const handleExportPublic = () =>
    void runOp("public-export", async () => {
      if (!ha) return
      const res = await ha.exportPublicLedger({ scope })
      setPublicExportReceipt(res.result)
      onToast?.(t("ade.publicLedgerExportReceipt", { exported: res.result.exportedCount, redacted: res.result.redactedCount }))
    })

  const handleImportPublic = () =>
    void runOp("public-import", async () => {
      if (!ha) return
      const res = await ha.importPublicLedger({})
      setPublicImportReceipt(res.result)
      onToast?.(
        t("ade.publicLedgerImportReceipt", {
          imported: res.result.importedCount,
          updated: res.result.updatedCount,
          skipped: res.result.skippedNonWhitelistedCount,
        }),
      )
      await refresh()
    })

  return (
    <div data-testid="docsync-conflict-pane" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-2.5">
        <div className="flex min-w-0 items-center gap-2">
          {!hideTitle && (
            <>
              <GitMerge className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              <h2 className="truncate text-[14px] font-semibold">{t("ade.docSyncTitle")}</h2>
            </>
          )}
          {gitLocked && (
            <Badge variant="amber" data-testid="docsync-git-lock-badge">
              <Lock className="h-3 w-3" />
              <span>{t("ade.docSyncGitLockPaused")}</span>
            </Badge>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          <Button size="sm" variant="outline" data-testid="docsync-materialize-btn" disabled={!ha || busy !== null} onClick={handleMaterialize}>
            {busy === "materialize" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <FileCode2 className="h-3.5 w-3.5" />}
            <span>{t("ade.docSyncMaterialize")}</span>
          </Button>
          <label className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-1 text-xs text-[var(--ai4j-text-secondary)]">
            <input type="checkbox" checked={dryRun} onChange={(e) => setDryRun(e.target.checked)} className="h-3 w-3 accent-[var(--ai4j-accent)]" />
            <span>{t("ade.docSyncDryRun")}</span>
          </label>
          <Button size="sm" variant="primary" data-testid="docsync-sync-btn" disabled={!ha || busy !== null} onClick={handleSync}>
            {busy === "sync" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ArrowDownUp className="h-3.5 w-3.5" />}
            <span>{t("ade.docSyncSyncNow")}</span>
          </Button>
          <Button size="icon-sm" variant="ghost" disabled={!ha || busy !== null} onClick={() => void refresh()} aria-label={t("common.refresh")}>
            <RefreshCw className={cn("h-3.5 w-3.5", busy === "refresh" && "animate-spin")} />
          </Button>
        </div>
      </header>

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4 text-xs">
        {error && (
          <div role="alert" className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[var(--ai4j-danger)]">
            {error}
          </div>
        )}

        <section className="grid grid-cols-3 gap-3">
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="text-[var(--ai4j-text-muted)]">{t("ade.docSyncStatusClean")}</div>
            <div data-testid="docsync-clean-count" className="mt-1 font-mono text-[18px] font-semibold tabular-nums text-[var(--ai4j-success)]">
              {report?.cleanCount ?? 0}
            </div>
          </div>
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="text-[var(--ai4j-text-muted)]">{t("ade.docSyncStatusModified")}</div>
            <div data-testid="docsync-modified-count" className="mt-1 font-mono text-[18px] font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
              {modifiedCount}
            </div>
          </div>
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="text-[var(--ai4j-text-muted)]">{t("ade.docSyncStatusConflict")}</div>
            <div data-testid="docsync-conflict-count" className={cn("mt-1 font-mono text-[18px] font-semibold tabular-nums", conflictCount > 0 ? "text-[var(--ai4j-danger)]" : "text-[var(--ai4j-text-primary)]")}>
              {conflictCount}
            </div>
          </div>
        </section>

        {syncPlanNote && (
          <div className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 font-mono tabular-nums text-[var(--ai4j-text-secondary)]">
            {syncPlanNote}
          </div>
        )}

        <section className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2 font-semibold text-[13px]">
              <AlertTriangle className={cn("h-4 w-4", conflicts.length > 0 ? "text-[var(--ai4j-warning)]" : "text-[var(--ai4j-text-dim)]")} />
              <span>{t("ade.docSyncConflictsTitle")}</span>
              <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">{conflicts.length}</span>
            </div>
          </div>

          {conflicts.length === 0 ? (
            <div className="flex items-center gap-2 rounded-lg border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-5 text-[var(--ai4j-text-muted)]">
              <CheckCircle2 className="h-4 w-4 text-[var(--ai4j-success)]" />
              <span>{t("ade.docSyncNoConflicts")}</span>
            </div>
          ) : (
            <div className="space-y-3">
              <div className="flex flex-wrap gap-1.5">
                {conflicts.map((c) => (
                  <button
                    key={c.docId}
                    type="button"
                    data-testid={`docsync-conflict-item-${c.docId}`}
                    onClick={() => setSelectedDocId(c.docId)}
                    className={cn(
                      "cursor-pointer rounded-lg border px-2.5 py-1 font-mono transition-colors",
                      activeConflict?.docId === c.docId
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    {c.relativePath || c.docId}
                  </button>
                ))}
              </div>

              {activeConflict && (
                <div data-testid="docsync-three-way-editor" className="space-y-3">
                  <div className="grid grid-cols-1 gap-2.5 lg:grid-cols-3">
                    {([
                      ["base", t("ade.docSyncColBase"), activeConflict.conflictBaseBody],
                      ["local", t("ade.docSyncColLocal"), activeConflict.conflictLocalBody],
                      ["center", t("ade.docSyncColCenter"), activeConflict.conflictCenterBody],
                    ] as const).map(([key, label, content]) => (
                      <div key={key} data-testid={`docsync-col-${key}`} className="flex flex-col rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
                        <div className="border-b border-[var(--ai4j-border-subtle)] px-2.5 py-1.5 font-medium text-[var(--ai4j-text-muted)]">{label}</div>
                        <pre className="max-h-40 overflow-auto p-2.5 font-mono leading-relaxed whitespace-pre-wrap break-words text-[var(--ai4j-text-secondary)]">
                          {content || "—"}
                        </pre>
                      </div>
                    ))}
                  </div>

                  <div className="space-y-1.5">
                    <label htmlFor="docsync-resolved-body" className="block font-medium text-[var(--ai4j-text-muted)]">
                      {t("ade.docSyncMergedLabel")}
                    </label>
                    <textarea
                      id="docsync-resolved-body"
                      data-testid="docsync-resolved-textarea"
                      rows={5}
                      value={resolvedDraft}
                      onChange={(e) => setResolvedDrafts((prev) => ({ ...prev, [activeConflict.docId]: e.target.value }))}
                      className="w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-2.5 font-mono text-xs text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
                    />
                  </div>

                  <div className="flex flex-wrap items-center justify-end gap-2">
                    <Button size="sm" variant="outline" data-testid="docsync-discard-local-btn" disabled={busy !== null} onClick={() => handleResolveConflict("discard_local")}>
                      {t("ade.docSyncActionDiscardLocal")}
                    </Button>
                    <Button size="sm" variant="outline" data-testid="docsync-overwrite-center-btn" disabled={busy !== null} onClick={() => handleResolveConflict("overwrite_center")}>
                      {t("ade.docSyncActionOverwriteCenter")}
                    </Button>
                    <Button size="sm" variant="primary" data-testid="docsync-resolve-btn" disabled={busy !== null} onClick={() => handleResolveConflict("resolve")}>
                      {busy === "resolve:resolve" && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                      <span>{t("ade.docSyncActionResolve")}</span>
                    </Button>
                  </div>
                </div>
              )}
            </div>
          )}
        </section>

        <section data-testid="docsync-public-ledger-section" className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="text-[13px] font-semibold">{t("ade.publicLedgerTitle")}</span>
            <div className="flex items-center gap-1.5">
              <Button size="sm" variant="outline" data-testid="public-ledger-export-btn" disabled={!ha || busy !== null} onClick={handleExportPublic}>
                {busy === "public-export" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Upload className="h-3.5 w-3.5" />}
                <span>{t("ade.publicLedgerExport")}</span>
              </Button>
              <Button size="sm" variant="outline" data-testid="public-ledger-import-btn" disabled={!ha || busy !== null} onClick={handleImportPublic}>
                {busy === "public-import" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Download className="h-3.5 w-3.5" />}
                <span>{t("ade.publicLedgerImport")}</span>
              </Button>
            </div>
          </div>

          {publicExportReceipt && (
            <div data-testid="public-ledger-export-receipt" className="rounded-lg border border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)]/50 px-3 py-2 font-mono tabular-nums text-[var(--ai4j-success)]">
              {t("ade.publicLedgerExportReceipt", { exported: publicExportReceipt.exportedCount, redacted: publicExportReceipt.redactedCount })}
            </div>
          )}
          {publicImportReceipt && (
            <div data-testid="public-ledger-import-receipt" className="rounded-lg border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]/60 px-3 py-2 font-mono tabular-nums text-[var(--ai4j-accent-text)]">
              {t("ade.publicLedgerImportReceipt", {
                imported: publicImportReceipt.importedCount,
                updated: publicImportReceipt.updatedCount,
                skipped: publicImportReceipt.skippedNonWhitelistedCount,
              })}
            </div>
          )}
        </section>
      </div>
    </div>
  )
}
