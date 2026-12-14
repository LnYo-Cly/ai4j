import {
  AlertTriangle, ArrowDownUp, CheckCircle2, ChevronRight, Download, Eye,
  FileCode2, GitMerge, Loader2, Lock, RefreshCw, Upload,
} from "lucide-react"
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

export interface SideBySideDiffRow {
  localLineNo: number | null
  localText: string | null
  centerLineNo: number | null
  centerText: string | null
  kind: "same" | "changed" | "local-only" | "center-only"
}

function splitDocLines(raw?: string | null): string[] {
  if (!raw) return []
  return raw.replace(/\r\n/g, "\n").split("\n")
}

export function computeSideBySideDiff(localBody?: string | null, centerBody?: string | null): SideBySideDiffRow[] {
  const localLines = splitDocLines(localBody)
  const centerLines = splitDocLines(centerBody)
  const m = localLines.length
  const n = centerLines.length
  if (m === 0 && n === 0) return []

  const emitGap = (
    rows: SideBySideDiffRow[],
    lStart: number,
    lEnd: number,
    cStart: number,
    cEnd: number,
  ) => {
    const lCount = lEnd - lStart
    const cCount = cEnd - cStart
    const paired = Math.min(lCount, cCount)
    for (let k = 0; k < paired; k++) {
      rows.push({
        localLineNo: lStart + k + 1,
        localText: localLines[lStart + k],
        centerLineNo: cStart + k + 1,
        centerText: centerLines[cStart + k],
        kind: "changed",
      })
    }
    for (let k = paired; k < lCount; k++) {
      rows.push({
        localLineNo: lStart + k + 1,
        localText: localLines[lStart + k],
        centerLineNo: null,
        centerText: null,
        kind: "local-only",
      })
    }
    for (let k = paired; k < cCount; k++) {
      rows.push({
        localLineNo: null,
        localText: null,
        centerLineNo: cStart + k + 1,
        centerText: centerLines[cStart + k],
        kind: "center-only",
      })
    }
  }

  // Fallback for very large files to keep diff instantaneous
  if (m * n > 40_000) {
    const rows: SideBySideDiffRow[] = []
    const max = Math.max(m, n)
    for (let i = 0; i < max; i++) {
      const hasL = i < m
      const hasC = i < n
      if (hasL && hasC) {
        rows.push({
          localLineNo: i + 1,
          localText: localLines[i],
          centerLineNo: i + 1,
          centerText: centerLines[i],
          kind: localLines[i] === centerLines[i] ? "same" : "changed",
        })
      } else if (hasL) {
        rows.push({ localLineNo: i + 1, localText: localLines[i], centerLineNo: null, centerText: null, kind: "local-only" })
      } else {
        rows.push({ localLineNo: null, localText: null, centerLineNo: i + 1, centerText: centerLines[i], kind: "center-only" })
      }
    }
    return rows
  }

  const cols = n + 1
  const dp = new Uint16Array((m + 1) * cols)
  for (let i = m - 1; i >= 0; i--) {
    const rowOff = i * cols
    const nextOff = (i + 1) * cols
    for (let j = n - 1; j >= 0; j--) {
      if (localLines[i] === centerLines[j]) {
        dp[rowOff + j] = dp[nextOff + j + 1] + 1
      } else {
        const down = dp[nextOff + j]
        const right = dp[rowOff + j + 1]
        dp[rowOff + j] = down >= right ? down : right
      }
    }
  }

  const anchors: Array<[number, number]> = []
  let i = 0
  let j = 0
  while (i < m && j < n) {
    if (localLines[i] === centerLines[j]) {
      anchors.push([i, j])
      i += 1
      j += 1
    } else if (dp[(i + 1) * cols + j] >= dp[i * cols + j + 1]) {
      i += 1
    } else {
      j += 1
    }
  }

  const rows: SideBySideDiffRow[] = []
  let prevL = 0
  let prevC = 0
  for (const [al, ac] of anchors) {
    if (al > prevL || ac > prevC) emitGap(rows, prevL, al, prevC, ac)
    rows.push({
      localLineNo: al + 1,
      localText: localLines[al],
      centerLineNo: ac + 1,
      centerText: centerLines[ac],
      kind: "same",
    })
    prevL = al + 1
    prevC = ac + 1
  }
  if (prevL < m || prevC < n) emitGap(rows, prevL, m, prevC, n)
  return rows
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

  const diffRows = useMemo(
    () => (activeConflict ? computeSideBySideDiff(activeConflict.conflictLocalBody, activeConflict.conflictCenterBody) : []),
    [activeConflict],
  )
  const diffLineCount = useMemo(() => diffRows.filter((r) => r.kind !== "same").length, [diffRows])
  const hasBaseBody = Boolean(activeConflict?.conflictBaseBody?.trim())

  const report = statusRes?.report
  const gitLocked = Boolean(statusRes?.pausedByGitLock || report?.gitLocked)
  const cleanCount = report?.cleanCount ?? 0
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

  const handleSync = (dryRun: boolean) =>
    void runOp(dryRun ? "dry-run" : "sync", async () => {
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

  const statusStrip = (
    <div data-testid="docsync-status-strip" className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-[var(--ai4j-text-muted)]">
      <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
        <span className="h-1.5 w-1.5 rounded-full bg-[var(--ai4j-success-solid)]" />
        <span data-testid="docsync-clean-count" className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">{cleanCount}</span>
        <span>{t("ade.docSyncStatusClean")}</span>
      </span>
      <span aria-hidden="true" className="text-[var(--ai4j-border-strong)]">·</span>
      <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
        <span className={cn("h-1.5 w-1.5 rounded-full", modifiedCount > 0 ? "bg-[var(--ai4j-warning-solid)]" : "bg-[var(--ai4j-text-dim)]")} />
        <span data-testid="docsync-modified-count" className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">{modifiedCount}</span>
        <span>{t("ade.docSyncStatusModified")}</span>
      </span>
      <span aria-hidden="true" className="text-[var(--ai4j-border-strong)]">·</span>
      <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
        <span className={cn("h-1.5 w-1.5 rounded-full", conflictCount > 0 ? "bg-[var(--ai4j-danger-solid)]" : "bg-[var(--ai4j-text-dim)]")} />
        <span data-testid="docsync-conflict-count" className={cn("font-mono font-semibold tabular-nums", conflictCount > 0 ? "text-[var(--ai4j-danger)]" : "text-[var(--ai4j-text-primary)]")}>
          {conflictCount}
        </span>
        <span>{t("ade.docSyncStatusConflict")}</span>
      </span>
    </div>
  )

  return (
    <div data-testid="docsync-conflict-pane" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className="flex h-11 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4">
        <div className="flex min-w-0 items-center gap-2 overflow-hidden">
          {!hideTitle ? (
            <>
              <GitMerge className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              <h2 className="truncate text-[14px] font-semibold">{t("ade.docSyncTitle")}</h2>
            </>
          ) : (
            statusStrip
          )}
          {gitLocked && (
            <Badge variant="amber" data-testid="docsync-git-lock-badge" className="shrink-0">
              <Lock className="h-3 w-3" />
              <span>{t("ade.docSyncGitLockPaused")}</span>
            </Badge>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          <Button size="sm" variant="outline" data-testid="docsync-materialize-btn" disabled={!ha || busy !== null} onClick={handleMaterialize}>
            {busy === "materialize" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <FileCode2 className="h-3.5 w-3.5" />}
            <span>{t("ade.docSyncMaterialize")}</span>
          </Button>
          <Button size="sm" variant="outline" data-testid="docsync-dry-run-btn" disabled={!ha || busy !== null} onClick={() => handleSync(true)}>
            {busy === "dry-run" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Eye className="h-3.5 w-3.5" />}
            <span>{t("ade.docSyncDryRun")}</span>
          </Button>
          <Button size="sm" variant="primary" data-testid="docsync-sync-btn" disabled={!ha || busy !== null} onClick={() => handleSync(false)}>
            {busy === "sync" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ArrowDownUp className="h-3.5 w-3.5" />}
            <span>{t("ade.docSyncSyncNow")}</span>
          </Button>
          <Button size="icon-sm" variant="ghost" disabled={!ha || busy !== null} onClick={() => void refresh()} aria-label={t("common.refresh")}>
            <RefreshCw className={cn("h-3.5 w-3.5", busy === "refresh" && "animate-spin")} />
          </Button>
        </div>
      </header>

      {!hideTitle && (
        <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/45 px-4 py-1.5">
          {statusStrip}
          {syncPlanNote && (
            <span data-testid="docsync-plan-note" className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-xs tabular-nums text-[var(--ai4j-text-secondary)]">
              {syncPlanNote}
            </span>
          )}
        </div>
      )}

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4 text-xs">
        {error && (
          <div role="alert" className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[var(--ai4j-danger)]">
            {error}
          </div>
        )}

        {hideTitle && syncPlanNote && (
          <div data-testid="docsync-plan-note" className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 font-mono tabular-nums text-[var(--ai4j-text-secondary)]">
            {syncPlanNote}
          </div>
        )}

        <section className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-[13px] font-semibold">
              <AlertTriangle className={cn("h-4 w-4", conflicts.length > 0 ? "text-[var(--ai4j-warning)]" : "text-[var(--ai4j-text-dim)]")} />
              <span>{t("ade.docSyncConflictsTitle")}</span>
              <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">{conflicts.length}</span>
            </div>
            {activeConflict && (
              <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                {diffLineCount > 0 ? t("ade.docSyncDiffCount", { count: diffLineCount }) : t("ade.docSyncNoDiffLines")}
              </span>
            )}
          </div>

          {conflicts.length === 0 ? (
            <div className="flex items-center gap-2 rounded-lg border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-4 text-[var(--ai4j-text-muted)]">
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
                  <div
                    data-testid="docsync-side-by-side-diff"
                    className="overflow-hidden rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]"
                  >
                    <div className="grid grid-cols-1 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] md:grid-cols-2 md:divide-x md:divide-[var(--ai4j-border-subtle)]">
                      <div data-testid="docsync-col-local" className="flex items-center gap-1.5 px-3 py-1.5 font-medium text-[var(--ai4j-text-secondary)]">
                        <span className="h-2 w-2 rounded-full bg-[var(--ai4j-success-solid)]" />
                        <span>{t("ade.docSyncColLocal")}</span>
                      </div>
                      <div data-testid="docsync-col-center" className="hidden items-center gap-1.5 px-3 py-1.5 font-medium text-[var(--ai4j-text-secondary)] md:flex">
                        <span className="h-2 w-2 rounded-full bg-[var(--ai4j-danger-solid)]" />
                        <span>{t("ade.docSyncColCenter")}</span>
                      </div>
                    </div>

                    <div className="max-h-60 divide-y divide-[var(--ai4j-border-subtle)]/50 overflow-y-auto font-mono text-xs leading-5">
                      {diffRows.length === 0 ? (
                        <div className="px-3 py-4 text-center text-[var(--ai4j-text-dim)]">—</div>
                      ) : (
                        diffRows.map((row, idx) => {
                          const leftTone =
                            row.kind === "local-only"
                              ? "bg-[var(--ai4j-diff-added-bg)]/70"
                              : row.kind === "changed"
                                ? "bg-[var(--ai4j-warning-soft)]/55"
                                : row.kind === "center-only"
                                  ? "bg-[var(--ai4j-surface-1)]/60"
                                  : ""
                          const rightTone =
                            row.kind === "center-only"
                              ? "bg-[var(--ai4j-diff-removed-bg)]/65"
                              : row.kind === "changed"
                                ? "bg-[var(--ai4j-warning-soft)]/55"
                                : row.kind === "local-only"
                                  ? "bg-[var(--ai4j-surface-1)]/60"
                                  : ""
                          return (
                            <div
                              key={idx}
                              data-diff-kind={row.kind}
                              className="grid grid-cols-1 md:grid-cols-2 md:divide-x md:divide-[var(--ai4j-border-subtle)]"
                            >
                              <div className={cn("flex min-h-[22px] min-w-0", leftTone)}>
                                <span className="w-8 shrink-0 select-none border-r border-[var(--ai4j-border-subtle)]/60 pr-2 text-right tabular-nums text-[var(--ai4j-text-dim)]">
                                  {row.localLineNo ?? ""}
                                </span>
                                <span className="min-w-0 flex-1 whitespace-pre-wrap break-words px-2 py-0.5 text-[var(--ai4j-text-primary)]">
                                  {row.localText ?? ""}
                                </span>
                              </div>
                              <div className={cn("flex min-h-[22px] min-w-0", rightTone)}>
                                <span className="w-8 shrink-0 select-none border-r border-[var(--ai4j-border-subtle)]/60 pr-2 text-right tabular-nums text-[var(--ai4j-text-dim)]">
                                  {row.centerLineNo ?? ""}
                                </span>
                                <span className="min-w-0 flex-1 whitespace-pre-wrap break-words px-2 py-0.5 text-[var(--ai4j-text-primary)]">
                                  {row.centerText ?? ""}
                                </span>
                              </div>
                            </div>
                          )
                        })
                      )}
                    </div>
                  </div>

                  {hasBaseBody && (
                    <details
                      data-testid="docsync-base-disclosure"
                      className="group rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60"
                    >
                      <summary className="flex cursor-pointer list-none items-center gap-1.5 px-3 py-1.5 font-medium text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] [&::-webkit-details-marker]:hidden">
                        <ChevronRight className="h-3.5 w-3.5 shrink-0 transition-transform group-open:rotate-90" />
                        <span>{t("ade.docSyncViewBase")}</span>
                      </summary>
                      <pre
                        data-testid="docsync-col-base"
                        className="max-h-36 overflow-auto border-t border-[var(--ai4j-border-subtle)] px-3 py-2 font-mono leading-relaxed whitespace-pre-wrap break-words text-[var(--ai4j-text-secondary)]"
                      >
                        {activeConflict.conflictBaseBody}
                      </pre>
                    </details>
                  )}

                  <div className="space-y-2">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <label htmlFor="docsync-resolved-body" className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                        {t("ade.docSyncMergedLabel")}
                      </label>
                      <div className="flex flex-wrap items-center gap-1.5">
                        <Button size="sm" variant="outline" data-testid="docsync-overwrite-center-btn" disabled={busy !== null} onClick={() => handleResolveConflict("overwrite_center")}>
                          {t("ade.docSyncActionOverwriteCenter")}
                        </Button>
                        <Button size="sm" variant="outline" data-testid="docsync-discard-local-btn" disabled={busy !== null} onClick={() => handleResolveConflict("discard_local")}>
                          {t("ade.docSyncActionDiscardLocal")}
                        </Button>
                        <Button size="sm" variant="primary" data-testid="docsync-resolve-btn" disabled={busy !== null} onClick={() => handleResolveConflict("resolve")}>
                          {busy === "resolve:resolve" && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                          <span>{t("ade.docSyncActionResolve")}</span>
                        </Button>
                      </div>
                    </div>
                    <textarea
                      id="docsync-resolved-body"
                      data-testid="docsync-resolved-textarea"
                      rows={5}
                      value={resolvedDraft}
                      onChange={(e) => setResolvedDrafts((prev) => ({ ...prev, [activeConflict.docId]: e.target.value }))}
                      className="w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-2.5 font-mono text-xs text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
                    />
                  </div>
                </div>
              )}
            </div>
          )}
        </section>

        <section
          data-testid="docsync-public-ledger-section"
          className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-4 py-3"
        >
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="min-w-0 space-y-0.5">
              <div className="flex items-center gap-2">
                <span className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{t("ade.publicLedgerTitle")}</span>
                <code className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">.harness-public/</code>
              </div>
              <p className="text-xs text-[var(--ai4j-text-muted)]">{t("ade.publicLedgerSummary")}</p>
            </div>
            <div className="flex shrink-0 items-center gap-1.5">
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
