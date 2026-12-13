import {
  BookOpen,
  ChevronLeft,
  ChevronRight,
  ExternalLink,
  FileText,
  GitCompare,
  Image as ImageIcon,
  Loader2,
  ShieldOff,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  isKnowledgeAccessDeniedError,
  type KnowledgeApiClient,
  type VersionedDocumentDetail,
} from "@/api/knowledgeClient"
import { KnowledgeVersionCompareDialog } from "@/components/knowledge/KnowledgeVersionCompareDialog"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import type {
  KnowledgeCitationFocusTarget,
  KnowledgeCitationItem,
} from "@/types/knowledge"

function citationMatchKey(item: KnowledgeCitationItem): string {
  return `${item.citationId}::${item.datasetId}::${item.documentId}::${item.chunkId ?? ""}`
}

function buildCitationBatch(target: KnowledgeCitationFocusTarget | null): {
  batch: KnowledgeCitationItem[]
  initialIndex: number
} {
  if (!target?.citation) return { batch: [], initialIndex: 0 }
  const rawList =
    Array.isArray(target.allCitations) && target.allCitations.length > 0
      ? target.allCitations
      : [target.citation]
  const seen = new Set<string>()
  const batch: KnowledgeCitationItem[] = []
  for (const item of rawList) {
    const key = citationMatchKey(item)
    if (seen.has(key)) continue
    seen.add(key)
    batch.push(item)
  }
  const targetKey = citationMatchKey(target.citation)
  let idx = batch.findIndex((item) => citationMatchKey(item) === targetKey)
  if (idx < 0) {
    idx = batch.findIndex((item) => item.citationId === target.citation.citationId)
  }
  if (idx < 0) {
    batch.unshift(target.citation)
    idx = 0
  }
  return { batch, initialIndex: idx }
}

export interface KnowledgeCitationDockPaneProps {
  kbClient: KnowledgeApiClient
  target: KnowledgeCitationFocusTarget | null
  onSelectTarget?: (next: KnowledgeCitationFocusTarget) => void
  onOpenInKnowledge?: (
    datasetId: string,
    documentId: string,
    focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null },
  ) => void
  onZoomImage?: (img: { src: string; name: string }) => void
}

export function KnowledgeCitationDockPane({
  kbClient,
  target,
  onSelectTarget,
  onOpenInKnowledge,
  onZoomImage,
}: KnowledgeCitationDockPaneProps) {
  const { t } = useTranslation()
  const [detail, setDetail] = useState<VersionedDocumentDetail | null>(null)
  const [pinnedVersionContent, setPinnedVersionContent] = useState<string | null>(null)
  const [loading, setLoading] = useState(false)
  const [accessRevoked, setAccessRevoked] = useState(false)
  const [compareOpen, setCompareOpen] = useState(false)
  const highlightRef = useRef<HTMLDivElement | null>(null)

  const { batch, initialIndex } = useMemo(() => buildCitationBatch(target), [target])
  const [activeIndex, setActiveIndex] = useState(initialIndex)

  useEffect(() => {
    setActiveIndex(initialIndex)
  }, [initialIndex, target])

  const safeIndex = batch.length > 0 ? Math.max(0, Math.min(activeIndex, batch.length - 1)) : 0
  const citation = batch[safeIndex] ?? null

  const selectIndex = (nextIdx: number) => {
    if (batch.length === 0) return
    const wrapped = ((nextIdx % batch.length) + batch.length) % batch.length
    setActiveIndex(wrapped)
    const nextCitation = batch[wrapped]
    if (nextCitation && onSelectTarget) {
      onSelectTarget({ citation: nextCitation, allCitations: batch })
    }
  }

  useEffect(() => {
    setCompareOpen(false)
    setPinnedVersionContent(null)
    if (!citation || !citation.datasetId || !citation.documentId || citation.scope === "REMOTE") {
      setDetail(null)
      setAccessRevoked(false)
      setLoading(false)
      return
    }
    const datasetId = citation.datasetId
    const documentId = citation.documentId
    const rawPinned = (citation as KnowledgeCitationItem & { documentVersion?: number }).documentVersion
    const requestedVersion = typeof rawPinned === "number" && rawPinned >= 1 ? rawPinned : null
    let cancelled = false
    setLoading(true)
    setAccessRevoked(false)
    void kbClient
      .getDocumentDetail(datasetId, documentId)
      .then(async (res) => {
        if (cancelled) return
        setAccessRevoked(false)
        setDetail(res)
        if (requestedVersion && typeof res.version === "number" && res.version !== requestedVersion) {
          try {
            const snap = await kbClient.getDocumentVersion(
              datasetId,
              documentId,
              requestedVersion,
              (citation as KnowledgeCitationItem & { passageId?: string }).passageId || citation.chunkId,
            )
            if (!cancelled && typeof snap?.content === "string") {
              setPinnedVersionContent(snap.content)
            }
          } catch (verErr) {
            if (!cancelled && isKnowledgeAccessDeniedError(verErr)) {
              kbClient.purgeCachedContent(datasetId, documentId)
              setDetail(null)
              setPinnedVersionContent(null)
              setAccessRevoked(true)
            }
          }
        }
      })
      .catch((err) => {
        if (!cancelled) {
          setDetail(null)
          setPinnedVersionContent(null)
          if (isKnowledgeAccessDeniedError(err)) {
            kbClient.purgeCachedContent(datasetId, documentId)
            setAccessRevoked(true)
          }
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [citation, kbClient])

  const pinnedVersion = useMemo(() => {
    const raw = (citation as KnowledgeCitationItem & { documentVersion?: number } | null)?.documentVersion
    if (typeof raw === "number" && raw >= 1) return raw
    if (typeof detail?.version === "number" && detail.version >= 1) return detail.version
    return 1
  }, [citation, detail])

  const splitText = useMemo(() => {
    const full = pinnedVersionContent ?? detail?.normalizedContent ?? ""
    if (!full || !citation) return null
    const start = citation.startOffset
    const end = citation.endOffset
    if (
      typeof start === "number" &&
      typeof end === "number" &&
      start >= 0 &&
      end > start &&
      end <= full.length
    ) {
      return {
        before: full.slice(0, start),
        match: full.slice(start, end),
        after: full.slice(end),
      }
    }
    if (citation.snippet) {
      const needle = citation.snippet.replace(/\.\.\.$/, "").trim().slice(0, 80)
      const idx = needle ? full.indexOf(needle) : -1
      if (idx >= 0) {
        return {
          before: full.slice(0, idx),
          match: full.slice(idx, Math.min(full.length, idx + citation.snippet.length)),
          after: full.slice(Math.min(full.length, idx + citation.snippet.length)),
        }
      }
    }
    return { before: full, match: "", after: "" }
  }, [citation, detail])

  useEffect(() => {
    if (splitText?.match && highlightRef.current) {
      highlightRef.current.scrollIntoView({ behavior: "smooth", block: "center" })
    }
  }, [splitText])

  if (!citation) {
    return (
      <div className="flex flex-col items-center justify-center px-6 py-14 text-center">
        <BookOpen className="h-8 w-8 text-[var(--ai4j-text-dim)]" />
        <p className="mt-2.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
          {t("knowledge.chat.citationDockEmpty")}
        </p>
      </div>
    )
  }

  return (
    <div className="flex h-full flex-col bg-[var(--ai4j-surface-0)]" data-testid="kb-citation-dock-pane">
      {/* Citation Header */}
      <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3.5 space-y-2">
        {batch.length > 1 && (
          <div
            data-testid="kb-dock-citation-batch-bar"
            className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 py-1"
          >
            <div className="flex min-w-0 flex-wrap items-center gap-1">
              {batch.map((item, idx) => (
                <button
                  key={citationMatchKey(item)}
                  type="button"
                  data-testid={`kb-dock-citation-chip-${item.citationId}`}
                  aria-current={idx === safeIndex ? "true" : undefined}
                  onClick={() => selectIndex(idx)}
                  className={cn(
                    "rounded px-1.5 py-0.5 font-mono text-[12px] font-semibold transition-colors cursor-pointer",
                    idx === safeIndex
                      ? "bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)]"
                      : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent)]",
                  )}
                >
                  {item.citationId}
                </button>
              ))}
            </div>
            <div className="flex shrink-0 items-center gap-1">
              <button
                type="button"
                data-testid="kb-dock-citation-prev"
                aria-label={t("knowledge.chat.prevCitation")}
                onClick={() => selectIndex(safeIndex - 1)}
                className="rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <ChevronLeft className="h-3.5 w-3.5" />
              </button>
              <span
                data-testid="kb-dock-citation-counter"
                className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]"
              >
                {safeIndex + 1}/{batch.length}
              </span>
              <button
                type="button"
                data-testid="kb-dock-citation-next"
                aria-label={t("knowledge.chat.nextCitation")}
                onClick={() => selectIndex(safeIndex + 1)}
                className="rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <ChevronRight className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>
        )}

        <div className="flex items-start justify-between gap-2">
          <div className="flex min-w-0 items-center gap-2">
            <span className="shrink-0 rounded bg-[var(--ai4j-accent)] px-1.5 py-0.5 font-mono text-[12px] font-semibold text-[var(--ai4j-accent-fg)]">
              {citation.citationId}
            </span>
            <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
            <span className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
              {citation.sourceName || citation.documentId}
            </span>
          </div>
          {onOpenInKnowledge && (
            <Button
              variant="secondary"
              size="sm"
              onClick={() =>
                onOpenInKnowledge(citation.datasetId, citation.documentId, {
                  chunkId: citation.chunkId ?? null,
                  startOffset: citation.startOffset ?? null,
                  endOffset: citation.endOffset ?? null,
                })
              }
            >
              <ExternalLink className="h-3 w-3" />
              <span>{t("knowledge.actions.openInWorkbench")}</span>
            </Button>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]">
          <span>{citation.datasetName || citation.datasetId}</span>
          <button
            type="button"
            data-testid="w11-citation-version-badge"
            title={t("knowledgeV3.w11.versionCompare.compareBtn")}
            aria-label={t("knowledgeV3.w11.versionCompare.compareBtn")}
            onClick={() => setCompareOpen(true)}
            className="inline-flex items-center gap-1 rounded-md border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-mono text-[12px] font-medium tabular-nums text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-surface-2)] cursor-pointer"
          >
            <GitCompare className="h-3 w-3" />
            <span>v{pinnedVersion}</span>
          </button>
          {citation.sectionTitle && <span> {citation.sectionTitle}</span>}
          {citation.pageNumber != null && (
            <span> {t("knowledge.chat.citationPage", { page: citation.pageNumber })}</span>
          )}
          {typeof citation.score === "number" && (
            <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] tabular-nums text-[var(--ai4j-accent)]">
              {t("knowledge.chat.citationScore", { score: citation.score.toFixed(3) })}
            </span>
          )}
        </div>
      </div>

      {/* Document Passage Highlight & Media Assets */}
      <div className="min-h-0 flex-1 overflow-y-auto p-4 flex flex-col gap-4">
        {accessRevoked ? (
          <div
            role="alert"
            data-testid="w11-revoked-403-banner"
            className="flex items-start gap-3 rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-4 text-[14px] leading-relaxed text-[var(--ai4j-danger)]"
          >
            <ShieldOff className="mt-0.5 h-4 w-4 shrink-0" />
            <div className="flex flex-col gap-1">
              <div className="font-semibold">{t("knowledgeV3.w11.revoked.title")}</div>
              <div className="text-[12px] text-[var(--ai4j-text-secondary)]">
                {t("knowledgeV3.w11.revoked.desc")}
              </div>
            </div>
          </div>
        ) : (
          <>
            {citation.mediaRefs && citation.mediaRefs.length > 0 && (
              <div className="flex flex-col gap-2">
                <div className="flex items-center gap-1.5 text-[12px] font-semibold text-[var(--ai4j-text-secondary)]">
                  <ImageIcon className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  <span>
                    {t("knowledge.canvas.imagesHeading", { count: citation.mediaRefs.length })}
                  </span>
                </div>
                <div className="grid grid-cols-1 gap-2">
                  {citation.mediaRefs.map((ref) => {
                    const src = kbClient.resolveMediaUrl(ref.url || ref.thumbnailUrl || "")
                    const label = ref.caption || ref.assetId
                    return (
                      <button
                        key={ref.assetId}
                        type="button"
                        onClick={() => src && onZoomImage?.({ src, name: label })}
                        className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2 text-left cursor-zoom-in"
                      >
                        {src && <img src={src} alt={label} className="mx-auto max-h-56 object-contain" />}
                        <div className="mt-1.5 text-[12px] text-[var(--ai4j-text-muted)]">{label}</div>
                      </button>
                    )
                  })}
                </div>
              </div>
            )}

            {loading ? (
              <div className="flex items-center justify-center py-8 text-[12px] text-[var(--ai4j-text-muted)]">
                <Loader2 className="mr-2 h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
                <span>{t("common.loading")}</span>
              </div>
            ) : splitText ? (
              <div className="whitespace-pre-wrap break-words rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]">
                {splitText.before}
                {splitText.match && (
                  <div
                    ref={highlightRef}
                    data-testid="kb-dock-highlighted-passage"
                    className="my-2 rounded-lg border-l-[3px] border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] px-3 py-2 text-[var(--ai4j-text-primary)]"
                  >
                    <div className="mb-1 text-[12px] font-medium text-[var(--ai4j-accent)]">
                      {t("knowledge.chat.citationHighlightBadge")} {citation.citationId}
                    </div>
                    {splitText.match}
                  </div>
                )}
                {splitText.after}
              </div>
            ) : (
              <div className="rounded-xl border-l-[3px] border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] p-3.5 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]">
                {citation.snippet || t("common.empty")}
              </div>
            )}
          </>
        )}
      </div>

      <KnowledgeVersionCompareDialog
        open={compareOpen}
        onOpenChange={setCompareOpen}
        kbClient={kbClient}
        datasetId={citation.datasetId}
        documentId={citation.documentId}
        pinnedVersion={pinnedVersion}
        passageId={citation.chunkId ?? null}
        highlightedSnippet={accessRevoked ? null : citation.snippet ?? null}
        initialRevoked={accessRevoked}
      />
    </div>
  )
}
