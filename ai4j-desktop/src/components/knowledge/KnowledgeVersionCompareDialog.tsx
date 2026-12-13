import { GitCompare, Loader2, ShieldOff } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  isKnowledgeAccessDeniedError,
  type DocumentVersionSnapshot,
  type KnowledgeApiClient,
} from "@/api/knowledgeClient"
import { KnowledgeIndexStatusBadge } from "@/components/knowledge/KnowledgeIndexStatusBadge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"

export interface KnowledgeVersionCompareDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  kbClient: KnowledgeApiClient
  datasetId: string
  documentId: string
  pinnedVersion: number
  passageId?: string | null
  highlightedSnippet?: string | null
  initialPinnedSnapshot?: DocumentVersionSnapshot | null
  initialLatestSnapshot?: DocumentVersionSnapshot | null
  initialRevoked?: boolean
}

function formatEpoch(ts?: number | null): string {
  if (!ts || ts <= 0) return "—"
  try {
    return new Date(ts).toLocaleString()
  } catch {
    return String(ts)
  }
}

function splitHighlightedContent(
  snapshot: DocumentVersionSnapshot | null,
  passageId?: string | null,
  fallbackSnippet?: string | null,
): { before: string; match: string; after: string } {
  const full = snapshot?.content || ""
  if (!full) return { before: "", match: "", after: "" }

  const focused =
    snapshot?.focusedPassage ??
    (passageId ? snapshot?.passages?.find((p) => p.passageId === passageId) ?? null : null)
  if (
    focused &&
    typeof focused.startOffset === "number" &&
    typeof focused.endOffset === "number" &&
    focused.startOffset >= 0 &&
    focused.endOffset > focused.startOffset &&
    focused.endOffset <= full.length
  ) {
    return {
      before: full.slice(0, focused.startOffset),
      match: full.slice(focused.startOffset, focused.endOffset),
      after: full.slice(focused.endOffset),
    }
  }
  const needle = (focused?.snippet || fallbackSnippet || "").trim().slice(0, 80)
  if (needle) {
    const idx = full.indexOf(needle)
    if (idx >= 0) {
      return {
        before: full.slice(0, idx),
        match: full.slice(idx, Math.min(full.length, idx + needle.length)),
        after: full.slice(Math.min(full.length, idx + needle.length)),
      }
    }
  }
  return { before: full, match: "", after: "" }
}

export function KnowledgeVersionCompareDialog({
  open,
  onOpenChange,
  kbClient,
  datasetId,
  documentId,
  pinnedVersion,
  passageId,
  highlightedSnippet,
  initialPinnedSnapshot = null,
  initialLatestSnapshot = null,
  initialRevoked = false,
}: KnowledgeVersionCompareDialogProps) {
  const { t } = useTranslation()
  const [loading, setLoading] = useState(false)
  const [revoked, setRevoked] = useState(initialRevoked)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [pinnedSnap, setPinnedSnap] = useState<DocumentVersionSnapshot | null>(
    initialRevoked ? null : initialPinnedSnapshot,
  )
  const [latestSnap, setLatestSnap] = useState<DocumentVersionSnapshot | null>(
    initialRevoked ? null : initialLatestSnapshot,
  )

  useEffect(() => {
    if (!open || !datasetId || !documentId) return
    if (initialRevoked) {
      kbClient.purgeCachedContent(datasetId, documentId)
      setPinnedSnap(null)
      setLatestSnap(null)
      setRevoked(true)
      return
    }
    if (initialPinnedSnapshot && initialLatestSnapshot) {
      setPinnedSnap(initialPinnedSnapshot)
      setLatestSnap(initialLatestSnapshot)
      setRevoked(false)
      return
    }

    let cancelled = false
    setLoading(true)
    setErrorMsg(null)
    setRevoked(false)

    void (async () => {
      try {
        const pinned = await kbClient.getDocumentVersion(
          datasetId,
          documentId,
          Math.max(1, pinnedVersion),
          passageId || undefined,
        )
        if (cancelled) return
        setPinnedSnap(pinned)
        const latestVer = pinned.latestVersion ?? pinned.version
        if (latestVer > pinned.version) {
          const latest = await kbClient.getDocumentVersion(datasetId, documentId, latestVer)
          if (!cancelled) setLatestSnap(latest)
        } else {
          setLatestSnap(pinned)
        }
      } catch (err) {
        if (cancelled) return
        if (isKnowledgeAccessDeniedError(err)) {
          // Zero-leakage invariant (T19): purge every cached version & snippet immediately on 403.
          kbClient.purgeCachedContent(datasetId, documentId)
          setPinnedSnap(null)
          setLatestSnap(null)
          setRevoked(true)
        } else {
          setErrorMsg(err instanceof Error ? err.message : String(err))
        }
      } finally {
        if (!cancelled) setLoading(false)
      }
    })()

    return () => {
      cancelled = true
    }
  }, [
    open,
    datasetId,
    documentId,
    pinnedVersion,
    passageId,
    kbClient,
    initialPinnedSnapshot,
    initialLatestSnapshot,
    initialRevoked,
  ])

  const pinnedSplit = useMemo(
    () => (revoked ? null : splitHighlightedContent(pinnedSnap, passageId, highlightedSnippet)),
    [revoked, pinnedSnap, passageId, highlightedSnippet],
  )

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        data-testid="w11-version-compare-dialog"
        className="max-w-4xl max-h-[86vh] overflow-y-auto bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)]"
      >
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2 text-[16px] font-semibold">
            <GitCompare className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV3.w11.versionCompare.title")}</span>
          </DialogTitle>
          <DialogDescription className="text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.w11.versionCompare.subtitle")}
          </DialogDescription>
        </DialogHeader>

        {revoked ? (
          <div
            role="alert"
            data-testid="w11-revoked-403-banner"
            className="flex items-start gap-3 rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-4 text-[14px] leading-relaxed text-[var(--ai4j-danger)]"
          >
            <ShieldOff className="mt-0.5 h-4 w-4 shrink-0" />
            <div className="space-y-1">
              <div className="font-semibold">{t("knowledgeV3.w11.revoked.title")}</div>
              <div className="text-[12px] text-[var(--ai4j-text-secondary)]">
                {t("knowledgeV3.w11.revoked.desc")}
              </div>
            </div>
          </div>
        ) : loading ? (
          <div className="flex items-center justify-center gap-2 py-12 text-[14px] text-[var(--ai4j-text-muted)]">
            <Loader2 className="h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
            <span>{t("common.loading")}</span>
          </div>
        ) : errorMsg ? (
          <div
            role="alert"
            className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-4 py-3 text-[12px] text-[var(--ai4j-danger)]"
          >
            {errorMsg}
          </div>
        ) : (
          <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
            {/* Pinned Historical Citation Version */}
            <section
              data-testid="w11-version-compare-pinned"
              className="flex flex-col gap-2.5 rounded-xl border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-surface-0)] p-3.5"
            >
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2">
                <div className="flex items-center gap-2">
                  <span className="rounded-md bg-[var(--ai4j-accent-soft)] px-2 py-0.5 font-mono text-[12px] font-semibold tabular-nums text-[var(--ai4j-accent)]">
                    v{pinnedSnap?.version ?? pinnedVersion}
                  </span>
                  <span className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                    {t("knowledgeV3.w11.versionCompare.pinnedLabel")}
                  </span>
                </div>
                {pinnedSnap && <KnowledgeIndexStatusBadge status={pinnedSnap.indexStatus} compact />}
              </div>
              <div className="flex flex-wrap items-center gap-3 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">
                <span>SHA {pinnedSnap?.sha256 ? pinnedSnap.sha256.slice(0, 10) : "—"}</span>
                <span>{formatEpoch(pinnedSnap?.updatedAtEpochMs)}</span>
              </div>
              <div className="max-h-72 overflow-y-auto whitespace-pre-wrap break-words rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]">
                {pinnedSplit?.before}
                {pinnedSplit?.match && (
                  <mark
                    data-testid="w11-version-pinned-passage"
                    className="rounded bg-[var(--ai4j-accent-soft)] px-1 py-0.5 text-[var(--ai4j-text-primary)]"
                  >
                    {pinnedSplit.match}
                  </mark>
                )}
                {pinnedSplit?.after}
              </div>
            </section>

            {/* Latest Version */}
            <section
              data-testid="w11-version-compare-latest"
              className="flex flex-col gap-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-3.5"
            >
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2">
                <div className="flex items-center gap-2">
                  <span className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[12px] font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
                    v{latestSnap?.version ?? pinnedSnap?.latestVersion ?? pinnedVersion}
                  </span>
                  <span className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                    {t("knowledgeV3.w11.versionCompare.latestLabel")}
                  </span>
                </div>
                {latestSnap && <KnowledgeIndexStatusBadge status={latestSnap.indexStatus} compact />}
              </div>
              <div className="flex flex-wrap items-center gap-3 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">
                <span>SHA {latestSnap?.sha256 ? latestSnap.sha256.slice(0, 10) : "—"}</span>
                <span>{formatEpoch(latestSnap?.updatedAtEpochMs)}</span>
              </div>
              <div className="max-h-72 overflow-y-auto whitespace-pre-wrap break-words rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]">
                {latestSnap?.content || t("common.empty")}
              </div>
            </section>
          </div>
        )}

        <DialogFooter>
          <Button variant="secondary" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.close")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
