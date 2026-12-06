import {
  BookOpen,
  ChevronLeft,
  ChevronRight,
  ExternalLink,
  FileText,
  Image as ImageIcon,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface CitationPeekPopoverProps {
  citations: KnowledgeCitationItem[]
  resolveMediaUrl?: (url: string) => string
  onOpenCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
  onZoomImage?: (img: { src: string; name: string }) => void
}

export function CitationPeekPopover({
  citations,
  resolveMediaUrl,
  onOpenCitation,
  onZoomImage,
}: CitationPeekPopoverProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [activeIdx, setActiveIdx] = useState(0)
  const closeTimerRef = useRef<number | null>(null)
  const pointerDownRef = useRef(false)

  useEffect(() => {
    return () => {
      if (closeTimerRef.current !== null) {
        window.clearTimeout(closeTimerRef.current)
      }
    }
  }, [])

  if (!citations || citations.length === 0) return null

  const safeIdx = Math.min(activeIdx, citations.length - 1)
  const active = citations[safeIdx]
  const pillLabel =
    citations.length === 1
      ? active.citationId
      : `${citations[0].citationId}+${citations.length - 1}`

  const scheduleClose = () => {
    if (closeTimerRef.current !== null) window.clearTimeout(closeTimerRef.current)
    closeTimerRef.current = window.setTimeout(() => setOpen(false), 150)
  }

  const cancelClose = () => {
    if (closeTimerRef.current !== null) {
      window.clearTimeout(closeTimerRef.current)
      closeTimerRef.current = null
    }
  }

  const firstMedia = active.mediaRefs?.[0]
  const resolvedThumb = firstMedia
    ? resolveMediaUrl
      ? resolveMediaUrl(firstMedia.thumbnailUrl || firstMedia.url || "")
      : firstMedia.thumbnailUrl || firstMedia.url || ""
    : ""

  const handleOpen = () => {
    if (firstMedia && resolvedThumb && !active.snippet && onZoomImage) {
      onZoomImage({ src: resolvedThumb, name: firstMedia.caption || active.sourceName || active.citationId })
      return
    }
    onOpenCitation?.(active, citations)
    setOpen(false)
  }

  const handleKeyNavigation = (e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      setOpen(false)
      return
    }
    if (citations.length > 1 && e.key === "ArrowLeft") {
      e.preventDefault()
      setOpen(true)
      setActiveIdx((i) => (i - 1 + citations.length) % citations.length)
      return
    }
    if (citations.length > 1 && e.key === "ArrowRight") {
      e.preventDefault()
      setOpen(true)
      setActiveIdx((i) => (i + 1) % citations.length)
    }
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <span
        className="mx-0.5 inline-flex align-baseline"
        onMouseEnter={() => {
          cancelClose()
          setOpen(true)
        }}
        onMouseLeave={scheduleClose}
      >
        <PopoverTrigger asChild>
          <button
            type="button"
            data-testid={`kb-citation-pill-${active.citationId}`}
            onPointerDown={() => {
              pointerDownRef.current = true
            }}
            onPointerCancel={() => {
              pointerDownRef.current = false
            }}
            onFocus={() => {
              if (pointerDownRef.current) {
                pointerDownRef.current = false
                return
              }
              cancelClose()
              setOpen(true)
            }}
            onKeyDown={handleKeyNavigation}
            onClick={(e) => {
              pointerDownRef.current = false
              e.preventDefault()
              e.stopPropagation()
              if (!open && citations.length > 1) {
                cancelClose()
                setOpen(true)
                return
              }
              handleOpen()
            }}
            title={active.sourceName || active.documentId}
            className="inline-flex items-center gap-1 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-1.5 py-[1px] align-middle font-mono text-[10.5px] font-semibold leading-[1.35] text-[var(--ai4j-accent)] transition-colors hover:border-[var(--ai4j-accent)] cursor-pointer"
          >
            <BookOpen className="h-2.5 w-2.5 shrink-0" />
            <span>{pillLabel}</span>
          </button>
        </PopoverTrigger>
      </span>

      <PopoverContent
        side="top"
        align="center"
        sideOffset={6}
        collisionPadding={12}
        onOpenAutoFocus={(e) => e.preventDefault()}
        onKeyDown={handleKeyNavigation}
        onMouseEnter={cancelClose}
        onMouseLeave={scheduleClose}
        className="w-[320px] max-w-[calc(100vw-32px)] rounded-xl border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3 text-left shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
      >
        {/* Header */}
        <div className="mb-1.5 flex items-center justify-between gap-2 text-[11px] text-[var(--ai4j-text-muted)]">
          <div className="flex min-w-0 items-center gap-1.5">
            <span className="inline-flex shrink-0 items-center rounded bg-[var(--ai4j-accent)] px-1.5 py-0.5 font-mono text-[10px] font-semibold text-[var(--ai4j-accent-fg)]">
              {active.citationId}
            </span>
            <FileText className="h-3 w-3 shrink-0 text-[var(--ai4j-accent)]" />
            <span className="truncate font-medium text-[var(--ai4j-text-secondary)]">
              {active.datasetName || active.datasetId}
            </span>
          </div>

          <div className="flex shrink-0 items-center gap-1">
            {typeof active.score === "number" && Number.isFinite(active.score) && (
              <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--ai4j-accent)]">
                {t("knowledge.chat.citationScore", { score: active.score.toFixed(2) })}
              </span>
            )}
            {citations.length > 1 && (
              <>
                <button
                  type="button"
                  aria-label={t("knowledge.chat.prevCitation")}
                  onClick={(e) => {
                    e.stopPropagation()
                    setActiveIdx((i) => (i - 1 + citations.length) % citations.length)
                  }}
                  className="rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
                >
                  <ChevronLeft className="h-3 w-3" />
                </button>
                <span className="font-mono text-[10px]">
                  {safeIdx + 1}/{citations.length}
                </span>
                <button
                  type="button"
                  aria-label={t("knowledge.chat.nextCitation")}
                  onClick={(e) => {
                    e.stopPropagation()
                    setActiveIdx((i) => (i + 1) % citations.length)
                  }}
                  className="rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
                >
                  <ChevronRight className="h-3 w-3" />
                </button>
              </>
            )}
          </div>
        </div>

        {/* Title + Open CTA */}
        <button
          type="button"
          onClick={(e) => {
            e.stopPropagation()
            handleOpen()
          }}
          className="group/link flex w-full items-start justify-between gap-2 text-left cursor-pointer"
        >
          <span className="line-clamp-2 text-[12.5px] font-semibold leading-snug text-[var(--ai4j-text-primary)] group-hover/link:text-[var(--ai4j-accent)]">
            {active.sourceName || active.documentId}
          </span>
          <ExternalLink className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)] group-hover/link:text-[var(--ai4j-accent)]" />
        </button>

        {(active.sectionTitle || active.pageNumber != null) && (
          <div className="mt-1 truncate text-[10.5px] text-[var(--ai4j-text-muted)]">
            {[
              active.sectionTitle,
              active.pageNumber != null
                ? t("knowledge.chat.citationPage", { page: active.pageNumber })
                : null,
            ]
              .filter(Boolean)
              .join(" · ")}
          </div>
        )}

        {active.snippet && (
          <p className="mt-1.5 line-clamp-3 text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">
            {active.snippet}
          </p>
        )}

        {resolvedThumb && (
          <div className="mt-2 flex items-center gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-1.5">
            <img
              src={resolvedThumb}
              alt={firstMedia?.caption || active.citationId}
              onClick={(e) => {
                e.stopPropagation()
                onZoomImage?.({
                  src: resolvedThumb,
                  name: firstMedia?.caption || active.sourceName || active.citationId,
                })
              }}
              className="h-12 w-16 shrink-0 rounded object-cover cursor-zoom-in"
            />
            <span className="min-w-0 flex-1 text-[11px] text-[var(--ai4j-text-muted)]">
              <ImageIcon className="mr-1 inline h-3 w-3 text-[var(--ai4j-accent)]" />
              {firstMedia?.caption || firstMedia?.assetId}
            </span>
          </div>
        )}

        <div className="mt-2 text-[10.5px] font-medium text-[var(--ai4j-accent)]">
          {t("knowledge.chat.citationOpenSource")} →
        </div>
      </PopoverContent>
    </Popover>
  )
}
