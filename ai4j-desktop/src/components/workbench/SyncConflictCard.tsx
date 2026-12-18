import { AlertTriangle, Check, GitBranch, Globe, Loader2, ShieldAlert } from "lucide-react"
import { type ReactNode, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { FencedWorktreeRecoveryBanner } from "@/components/workbench/FencedWorktreeRecoveryBanner"
import type { HttpTransport } from "@/api/http"
import type { FencedDraftClient } from "@/lib/fencedDraftClient"
import { cn } from "@/lib/utils"
import {
  requiresLocalDiscardConfirmation,
  type AsyncSyncConflictItem,
  type ConflictResolutionOptions,
  type SyncConflictResolution,
  type SyncConflictState,
  type SyncFieldDecision,
} from "@/lib/workbenchOverview"

export interface SyncConflictCardProps {
  conflict: AsyncSyncConflictItem
  busy?: boolean
  syncState?: SyncConflictState
  error?: string | null
  canResolve: boolean
  navSlot?: ReactNode
  transport?: HttpTransport | null
  fencedDraftClient?: FencedDraftClient
  onFencedDiscarded?: (taskId: string) => void
  onResolve: (
    conflict: AsyncSyncConflictItem,
    resolution: SyncConflictResolution,
    options?: ConflictResolutionOptions,
  ) => Promise<void> | void
}

const FOOTER_ACTIONS: ReadonlyArray<readonly [SyncConflictResolution, string]> = [
  ["keep-local", "overviewPanel.conflictKeepLocal"],
  ["branch-resolve", "overviewPanel.conflictBranchResolve"],
  ["adopt-remote", "overviewPanel.conflictAdoptRemote"],
]

export function SyncConflictCard({
  conflict,
  busy = false,
  syncState,
  error,
  canResolve,
  navSlot,
  transport,
  fencedDraftClient,
  onFencedDiscarded,
  onResolve,
}: SyncConflictCardProps) {
  const { t } = useTranslation()
  const effectiveState: SyncConflictState = syncState ?? conflict.syncState ?? "pending"
  const isAcceptedSyncing = effectiveState === "accepted_syncing"
  const isLocked = busy || isAcceptedSyncing || !canResolve
  const [confirmAdoptOpen, setConfirmAdoptOpen] = useState(false)

  const fieldConflicts = conflict.fieldConflicts ?? []
  const hasFieldConflicts = fieldConflicts.length > 0
  const initialDecisions = useMemo(() => {
    const map: Record<string, SyncFieldDecision> = {}
    for (const fc of fieldConflicts) {
      map[fc.field] = { choice: "local", value: fc.localValue ?? "" }
    }
    return map
  }, [fieldConflicts])
  const [fieldDecisions, setFieldDecisions] = useState<Record<string, SyncFieldDecision>>(initialDecisions)

  const getDecision = (field: string, fallbackLocal: string): SyncFieldDecision =>
    fieldDecisions[field] ?? { choice: "local", value: fallbackLocal }

  const setFieldChoice = (field: string, choice: "local" | "remote" | "custom", value: string) => {
    setFieldDecisions((prev) => ({ ...prev, [field]: { choice, value } }))
  }

  const triggerAction = (resolution: SyncConflictResolution) => {
    if (isLocked) return
    if (requiresLocalDiscardConfirmation(conflict, resolution)) {
      setConfirmAdoptOpen(true)
      return
    }
    void onResolve(conflict, resolution)
  }

  const handleConfirmAdoptRemote = () => {
    setConfirmAdoptOpen(false)
    void onResolve(conflict, "adopt-remote")
  }

  const handleApplyFieldMerge = () => {
    if (isLocked || !hasFieldConflicts) return
    const merged: Record<string, SyncFieldDecision> = {}
    for (const fc of fieldConflicts) {
      merged[fc.field] = getDecision(fc.field, fc.localValue ?? "")
    }
    void onResolve(conflict, "merge-fields", { fieldDecisions: merged })
  }

  const showTakeoverReassurance = Boolean(
    conflict.takenOverBy
    || conflict.localWorkPreserved
    || conflict.code === "EPOCH_FENCED",
  )
  const fencedCode = (conflict.code || "").toUpperCase()
  const isFencedConflict = fencedCode === "EPOCH_FENCED" || fencedCode === "EXECUTION_HANDED_OFF"

  const effectiveError = error || conflict.error || ""

  return (
    <article
      data-testid={`sync-conflict-${conflict.id}`}
      data-conflict-state={effectiveState}
      className={cn(
        "flex min-w-0 flex-col gap-3 rounded-xl border bg-[var(--ai4j-surface-elevated)] p-3",
        isAcceptedSyncing
          ? "border-[var(--ai4j-accent-border)]"
          : "border-[var(--ai4j-danger-border)]",
      )}
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-1.5">
          <Badge variant={isAcceptedSyncing ? "blue" : "rose"}>
            <GitBranch className="size-3" />
            {conflict.code || "EPOCH_FENCED"}
          </Badge>
          <Badge variant="outline">{t("overviewPanel.syncConflictBadge")}</Badge>
          {conflict.centerName && (
            <Badge variant="outline" data-testid="decision-remote-badge">
              <Globe className="size-3" />
              {conflict.centerName}
            </Badge>
          )}
          {isAcceptedSyncing && (
            <Badge variant="blue" data-testid={`conflict-accepted-syncing-${conflict.id}`}>
              <Loader2 className="size-3 animate-spin" />
              {t("overviewPanel.conflictAcceptedSyncing")}
            </Badge>
          )}
        </div>
        {navSlot}
      </div>

      <div className="flex flex-col gap-1.5">
        <h3 className="text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)]">
          {conflict.title}
        </h3>
        {conflict.summary && (
          <p className="text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {conflict.summary}
          </p>
        )}
      </div>

      {showTakeoverReassurance && (
        <div
          data-testid={`conflict-takeover-banner-${conflict.id}`}
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-2.5 py-2 text-[12px] leading-relaxed text-[var(--ai4j-warning)]"
        >
          <span className="flex items-center gap-1.5 font-medium">
            <ShieldAlert className="size-3.5 shrink-0" />
            {conflict.takenOverBy
              ? t("overviewPanel.conflictTakenOverPreserved", { owner: conflict.takenOverBy })
              : t("overviewPanel.conflictLocalPreserved")}
          </span>
          {conflict.staleLeaseEpoch != null && conflict.currentLeaseEpoch != null && (
            <span className="font-mono text-[12px] tabular-nums">
              {t("overviewPanel.conflictEpochRange", {
                stale: conflict.staleLeaseEpoch,
                current: conflict.currentLeaseEpoch,
              })}
            </span>
          )}
        </div>
      )}

      {isFencedConflict && (
        <FencedWorktreeRecoveryBanner
          taskId={conflict.taskId || conflict.id}
          workspacePath={conflict.workspacePath}
          transport={transport}
          client={fencedDraftClient}
          onDiscarded={onFencedDiscarded}
        />
      )}

      {(conflict.localBranch || conflict.remoteBranch) && (
        <div className="flex flex-wrap items-center gap-3 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
          {conflict.localBranch && (
            <span>{t("overviewPanel.localBranchTag", { branch: conflict.localBranch })}</span>
          )}
          {conflict.remoteBranch && (
            <span>{t("overviewPanel.remoteBranchTag", { branch: conflict.remoteBranch })}</span>
          )}
        </div>
      )}

      {hasFieldConflicts && (
        <div
          data-testid={`conflict-field-diff-${conflict.id}`}
          className="flex flex-col gap-2.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5"
        >
          {fieldConflicts.map((fc) => {
            const remoteText = fc.remoteValue ?? fc.centerValue ?? ""
            const localText = fc.localValue ?? ""
            const dec = getDecision(fc.field, localText)
            const diffLines = Array.isArray(fc.diffLines) ? fc.diffLines.filter(Boolean) : []
            return (
              <div
                key={fc.field}
                data-testid={`conflict-field-${conflict.id}-${fc.field}`}
                className="flex min-w-0 flex-col gap-2"
              >
                <div className="flex min-w-0 flex-wrap items-center justify-between gap-2">
                  <span className="font-mono text-[12px] font-medium text-[var(--ai4j-text-primary)]">
                    {fc.fieldLabel || fc.field}
                  </span>
                  {fc.diffSummary && (
                    <span className="min-w-0 max-w-full truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">
                      {fc.diffSummary}
                    </span>
                  )}
                </div>

                {fc.baseValue != null && fc.baseValue !== "" && (
                  <div className="rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
                    <span className="whitespace-pre-wrap break-words">
                      {t("overviewPanel.conflictFieldBaseTag", { value: fc.baseValue })}
                    </span>
                  </div>
                )}

                <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                  <div
                    className={cn(
                      "flex min-w-0 flex-col gap-1.5 rounded-md border p-2 text-[12px] leading-relaxed transition-colors",
                      dec.choice === "local"
                        ? "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]",
                    )}
                  >
                    <div className="flex items-center justify-between gap-1.5">
                      <span className="font-medium text-[var(--ai4j-text-primary)]">
                        {t("overviewPanel.conflictFieldLocal")}
                      </span>
                      {fc.localAuthor && (
                        <span className="truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">
                          {fc.localAuthor}
                        </span>
                      )}
                    </div>
                    <div
                      data-testid={`conflict-field-local-${conflict.id}-${fc.field}`}
                      className="whitespace-pre-wrap break-words rounded bg-[var(--ai4j-diff-added-bg)] px-2 py-1.5 text-[12px] text-[var(--ai4j-diff-added)]"
                    >
                      {localText}
                    </div>
                  </div>

                  <div
                    className={cn(
                      "flex min-w-0 flex-col gap-1.5 rounded-md border p-2 text-[12px] leading-relaxed transition-colors",
                      dec.choice === "remote"
                        ? "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]",
                    )}
                  >
                    <div className="flex items-center justify-between gap-1.5">
                      <span className="font-medium text-[var(--ai4j-text-primary)]">
                        {t("overviewPanel.conflictFieldRemote")}
                      </span>
                      {fc.remoteAuthor && (
                        <span className="truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">
                          {fc.remoteAuthor}
                        </span>
                      )}
                    </div>
                    <div
                      data-testid={`conflict-field-remote-${conflict.id}-${fc.field}`}
                      className="whitespace-pre-wrap break-words rounded bg-[var(--ai4j-diff-removed-bg)] px-2 py-1.5 text-[12px] text-[var(--ai4j-diff-removed)]"
                    >
                      {remoteText}
                    </div>
                  </div>
                </div>

                {diffLines.length > 0 && (
                  <div
                    data-testid={`conflict-field-difflines-${conflict.id}-${fc.field}`}
                    className="flex min-w-0 flex-col gap-0.5 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-1.5 font-mono text-[12px] leading-relaxed"
                  >
                    {diffLines.map((line, idx) => {
                      const isLocal = line.startsWith("local:") || line.startsWith("+")
                      const isRemote = line.startsWith("remote:") || line.startsWith("-")
                      return (
                        <div
                          key={`${fc.field}-diff-${idx}`}
                          className={cn(
                            "whitespace-pre-wrap break-words rounded px-1.5 py-0.5",
                            isLocal
                              ? "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-diff-added)]"
                              : isRemote
                                ? "bg-[var(--ai4j-diff-removed-bg)] text-[var(--ai4j-diff-removed)]"
                                : "text-[var(--ai4j-text-muted)]",
                          )}
                        >
                          {line}
                        </div>
                      )
                    })}
                  </div>
                )}

                <div className="flex flex-wrap items-center gap-1.5">
                  {(
                    [
                      ["local", t("overviewPanel.conflictPickLocal"), localText],
                      ["remote", t("overviewPanel.conflictPickRemote"), remoteText],
                      [
                        "custom",
                        t("overviewPanel.conflictPickCustom"),
                        dec.choice === "custom" ? dec.value : `${localText}\n${remoteText}`.trim(),
                      ],
                    ] as const
                  ).map(([mode, label, nextVal]) => {
                    const active = dec.choice === mode
                    return (
                      <button
                        key={mode}
                        type="button"
                        aria-pressed={active}
                        disabled={isLocked}
                        data-testid={`conflict-pick-${mode}-${conflict.id}-${fc.field}`}
                        onClick={() => setFieldChoice(fc.field, mode, nextVal)}
                        className={cn(
                          "inline-flex h-[var(--ai4j-control-h-sm)] cursor-pointer items-center gap-1 rounded-[var(--ai4j-radius-md)] border px-2.5 text-[12px] font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--radix-blue-7)] disabled:pointer-events-none disabled:opacity-45",
                          active
                            ? "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)]"
                            : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)]",
                        )}
                      >
                        {active && <Check className="size-3" />}
                        <span>{label}</span>
                      </button>
                    )
                  })}
                </div>

                {dec.choice === "custom" && (
                  <textarea
                    rows={3}
                    disabled={isLocked}
                    value={dec.value}
                    data-testid={`conflict-custom-input-${conflict.id}-${fc.field}`}
                    onChange={(e) => setFieldChoice(fc.field, "custom", e.target.value)}
                    className="w-full rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-2 text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--radix-blue-7)]"
                  />
                )}
              </div>
            )
          })}

          <div className="flex justify-end">
            <Button
              size="sm"
              variant="primary"
              disabled={isLocked}
              data-testid={`conflict-merge-fields-${conflict.id}`}
              onClick={handleApplyFieldMerge}
            >
              {busy && <Loader2 className="size-3 animate-spin" />}
              {t("overviewPanel.conflictApplyMerge")}
            </Button>
          </div>
        </div>
      )}

      {isAcceptedSyncing && (
        <div
          role="status"
          aria-live="polite"
          data-testid={`conflict-syncing-notice-${conflict.id}`}
          className="flex items-center gap-2 rounded-lg border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] px-2.5 py-2 text-[12px] leading-relaxed text-[var(--ai4j-accent-text)]"
        >
          <Loader2 className="size-3.5 shrink-0 animate-spin" />
          <span>{t("overviewPanel.conflictAcceptedSyncingNotice")}</span>
        </div>
      )}

      <div className="flex flex-wrap items-center gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
        {FOOTER_ACTIONS.map(([res, labelKey]) => {
          const isPrimarySafe = res === "keep-local" && !hasFieldConflicts
          const isDestructiveAdopt = res === "adopt-remote"
          return (
            <Button
              key={res}
              size="sm"
              variant={isPrimarySafe ? "primary" : "outline"}
              className={cn(
                isDestructiveAdopt && "border-[var(--ai4j-danger-border)] text-[var(--ai4j-danger)] hover:border-[var(--ai4j-danger)] hover:bg-[var(--ai4j-danger-soft)]",
              )}
              data-testid={`conflict-${res}-${conflict.id}`}
              disabled={isLocked}
              onClick={() => triggerAction(res)}
            >
              {isPrimarySafe && busy && <Loader2 className="size-3 animate-spin" />}
              {res === "branch-resolve" && <GitBranch className="size-3" />}
              {t(labelKey)}
            </Button>
          )
        })}
      </div>

      {effectiveError && (
        <div
          role="alert"
          data-testid={`conflict-error-${conflict.id}`}
          className="flex items-start gap-2 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-2 text-[12px] leading-relaxed text-[var(--ai4j-danger)]"
        >
          <AlertTriangle className="mt-0.5 size-3.5 shrink-0" />
          <span className="min-w-0 break-words">{effectiveError}</span>
        </div>
      )}

      <Dialog open={confirmAdoptOpen} onOpenChange={(next) => { if (!busy) setConfirmAdoptOpen(next) }}>
        <DialogContent data-testid="conflict-adopt-confirm-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <AlertTriangle className="size-4 text-[var(--ai4j-danger)]" />
              <span>{t("overviewPanel.conflictAdoptConfirmTitle")}</span>
            </DialogTitle>
            <DialogDescription>
              {conflict.localBranch
                ? t("overviewPanel.conflictAdoptConfirmDescBranch", { branch: conflict.localBranch })
                : t("overviewPanel.conflictAdoptConfirmDesc")}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button
              size="sm"
              variant="outline"
              disabled={busy}
              data-testid="conflict-adopt-cancel"
              onClick={() => setConfirmAdoptOpen(false)}
            >
              {t("common.cancel")}
            </Button>
            <Button
              size="sm"
              variant="outline"
              disabled={busy}
              data-testid="conflict-adopt-confirm"
              className="border-[var(--radix-red-solid)] bg-[var(--radix-red-solid)] text-white hover:border-[var(--radix-red-solid-hover)] hover:bg-[var(--radix-red-solid-hover)]"
              onClick={handleConfirmAdoptRemote}
            >
              {t("overviewPanel.conflictAdoptConfirmAction")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </article>
  )
}
