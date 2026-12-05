import {
  Edit3,
  FileText,
  Image as ImageIcon,
  Layers,
  Loader2,
  Lock,
  Save,
  Sparkles,
  StickyNote,
  Table as TableIcon,
  Upload,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { useImeGuard } from "@/hooks/useImeGuard"
import {
  buildSliceOverlayBlocks,
  canMutateDataset,
  isInlineNoteDocument,
  type SliceOverlayBlock,
} from "@/lib/knowledgeUtils"
import { cn } from "@/lib/utils"
import type {
  ChunkPreviewResponse,
  DatasetView,
  KnowledgeDocumentDetail,
} from "@/types/knowledge"

export type DocCanvasTab = "source" | "slices" | "assets"

const SLICE_BAR_VARS = [
  "var(--ai4j-accent)",
  "var(--ai4j-skill)",
  "var(--ai4j-success)",
  "var(--ai4j-warning)",
  "var(--ai4j-danger)",
]

export interface KnowledgeDocCanvasProps {
  dataset: DatasetView | null
  document: KnowledgeDocumentDetail | null
  loading: boolean
  activeTab: DocCanvasTab
  onTabChange: (tab: DocCanvasTab) => void
  livePreview: ChunkPreviewResponse | null
  previewLoading: boolean
  highlightedChunkId: string | null
  highlightedRange?: { start: number; end: number } | null
  resolveMediaUrl: (url: string) => string
  onSaveInlineNote: (payload: { title: string; content: string; tags: string[] }) => Promise<void>
  onOpenCreateNote: () => void
  onTriggerUpload: () => void
  onOpenCreateDataset: () => void
  onZoomImage?: (img: { src: string; name: string }) => void
}

export function KnowledgeDocCanvas({
  dataset,
  document,
  loading,
  activeTab,
  onTabChange,
  livePreview,
  previewLoading,
  highlightedChunkId,
  highlightedRange,
  resolveMediaUrl,
  onSaveInlineNote,
  onOpenCreateNote,
  onTriggerUpload,
  onOpenCreateDataset,
  onZoomImage,
}: KnowledgeDocCanvasProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [editingNote, setEditingNote] = useState(false)
  const [noteTitle, setNoteTitle] = useState("")
  const [noteContent, setNoteContent] = useState("")
  const [noteTags, setNoteTags] = useState("")
  const [savingNote, setSavingNote] = useState(false)
  const [noteError, setNoteError] = useState<string | null>(null)
  const sliceRefs = useRef<Record<string, HTMLDivElement | null>>({})

  const writable = canMutateDataset(dataset)
  const isNote = isInlineNoteDocument(document)

  useEffect(() => {
    setEditingNote(false)
    setNoteError(null)
    if (document) {
      setNoteTitle(document.title || document.sourceName || "")
      setNoteContent(document.normalizedContent || "")
      const rawTags = document.metadata?.tags
      setNoteTags(Array.isArray(rawTags) ? rawTags.map(String).join(", ") : "")
    }
  }, [document])

  const effectiveContent = livePreview?.normalizedContent ?? document?.normalizedContent ?? ""
  const effectiveChunks = livePreview?.chunks ?? document?.chunks ?? []

  const sliceBlocks = useMemo(
    () => buildSliceOverlayBlocks(effectiveContent, effectiveChunks),
    [effectiveContent, effectiveChunks],
  )

  // Auto-scroll to X-Ray hit slice whenever highlightedChunkId updates
  useEffect(() => {
    if (!highlightedChunkId || activeTab !== "slices") return
    const node = sliceRefs.current[highlightedChunkId]
    if (node && typeof node.scrollIntoView === "function") {
      node.scrollIntoView({ behavior: "smooth", block: "center" })
    }
  }, [highlightedChunkId, activeTab, sliceBlocks])

  const isBlockHighlighted = (block: SliceOverlayBlock): boolean => {
    if (highlightedChunkId && block.chunkId === highlightedChunkId) return true
    if (
      highlightedRange &&
      block.chunkRole !== "GAP" &&
      block.startOffset < highlightedRange.end &&
      block.endOffset > highlightedRange.start
    ) {
      return true
    }
    return false
  }

  const handleSaveNote = async () => {
    if (!noteContent.trim() || savingNote) return
    setSavingNote(true)
    setNoteError(null)
    try {
      const tags = noteTags
        .split(/[,，]/)
        .map((s) => s.trim())
        .filter(Boolean)
      await onSaveInlineNote({
        title: noteTitle.trim() || document?.title || "Note",
        content: noteContent,
        tags,
      })
      setEditingNote(false)
    } catch (err) {
      setNoteError(err instanceof Error ? err.message : String(err))
    } finally {
      setSavingNote(false)
    }
  }

  if (!dataset) {
    return (
      <div className="flex min-w-0 flex-1 flex-col items-center justify-center bg-[var(--ai4j-surface-0)] p-8 text-center">
        <FileText className="h-10 w-10 text-[var(--ai4j-text-dim)]" />
        <h3 className="mt-3 text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledge.canvas.emptyDatasetTitle")}
        </h3>
        <p className="mt-1.5 max-w-md text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
          {t("knowledge.canvas.emptyDatasetDesc")}
        </p>
        <Button variant="primary" size="sm" className="mt-4" onClick={onOpenCreateDataset}>
          {t("knowledge.actions.createDataset")}
        </Button>
      </div>
    )
  }

  if (dataset.scope === "REMOTE") {
    return (
      <div className="flex min-w-0 flex-1 flex-col items-center justify-center bg-[var(--ai4j-surface-0)] p-8 text-center">
        <div className="flex h-11 w-11 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
          <Lock className="h-5 w-5 text-[var(--ai4j-accent)]" />
        </div>
        <h3 className="mt-3 text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
          {dataset.name}
        </h3>
        <p className="mt-1.5 max-w-md text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
          {t("knowledge.canvas.remoteReadOnlyNotice")}
        </p>
        {dataset.remote?.endpointUrl && (
          <div className="mt-3 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 font-mono text-[11.5px] text-[var(--ai4j-text-secondary)]">
            {dataset.remote.endpointUrl}
            {dataset.remote.remoteDataset ? ` · ${dataset.remote.remoteDataset}` : ""}
          </div>
        )}
      </div>
    )
  }

  if (loading) {
    return (
      <div className="flex min-w-0 flex-1 items-center justify-center bg-[var(--ai4j-surface-0)] text-[12.5px] text-[var(--ai4j-text-muted)]">
        <Loader2 className="mr-2 h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
        <span>{t("common.loading")}</span>
      </div>
    )
  }

  if (!document) {
    return (
      <div className="flex min-w-0 flex-1 flex-col items-center justify-center bg-[var(--ai4j-surface-0)] p-8 text-center">
        <FileText className="h-9 w-9 text-[var(--ai4j-text-dim)]" />
        <h3 className="mt-3 text-[14.5px] font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledge.canvas.emptyDocTitle")}
        </h3>
        <p className="mt-1.5 max-w-md text-[12.5px] text-[var(--ai4j-text-muted)]">
          {t("knowledge.canvas.emptyDocDesc")}
        </p>
        {writable && (
          <div className="mt-4 flex items-center gap-2">
            <Button variant="primary" size="sm" onClick={onTriggerUpload}>
              <Upload className="h-3.5 w-3.5" />
              <span>{t("knowledge.actions.uploadFile")}</span>
            </Button>
            <Button variant="secondary" size="sm" onClick={onOpenCreateNote}>
              <StickyNote className="h-3.5 w-3.5" />
              <span>{t("knowledge.actions.newNote")}</span>
            </Button>
          </div>
        )}
      </div>
    )
  }

  return (
    <div className="flex min-w-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]">
      {/* Canvas Subheader & Mode Toggle */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2">
        <div className="flex min-w-0 items-center gap-2">
          <span className="truncate text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
            {document.title || document.sourceName || document.documentId}
          </span>
          <span className="shrink-0 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
            {t("knowledge.canvas.sliceCount", { count: effectiveChunks.length })}
          </span>
        </div>

        <div className="flex items-center gap-2">
          {isNote && writable && activeTab === "source" && !editingNote && (
            <Button variant="secondary" size="sm" onClick={() => setEditingNote(true)}>
              <Edit3 className="h-3.5 w-3.5" />
              <span>{t("knowledge.actions.editNote")}</span>
            </Button>
          )}
          <SegmentedControl
            size="sm"
            value={activeTab}
            onValueChange={(v) => onTabChange(v as DocCanvasTab)}
            options={[
              { value: "source", label: t("knowledge.canvas.tabSource") },
              { value: "slices", label: t("knowledge.canvas.tabSlices") },
              { value: "assets", label: t("knowledge.canvas.tabAssets") },
            ]}
          />
        </div>
      </div>

      {/* Live Preview Banner when experimenting in Pipeline Drawer */}
      {livePreview && (
        <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-accent-soft)] px-4 py-1.5 text-[11.5px] text-[var(--ai4j-accent)]">
          <span className="inline-flex items-center gap-1.5 font-medium">
            <Sparkles className="h-3.5 w-3.5" />
            <span>
              {t("knowledge.canvas.livePreviewBanner", { count: livePreview.chunkCount })}
            </span>
          </span>
          {previewLoading && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
        </div>
      )}

      {/* Main Scrollable Canvas Body */}
      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
        {activeTab === "source" && (
          <div className="mx-auto max-w-3xl">
            {editingNote && writable ? (
              <div className="space-y-3">
                <Input
                  value={noteTitle}
                  onChange={(e) => setNoteTitle(e.target.value)}
                  {...ime.compositionProps}
                  placeholder={t("knowledge.canvas.noteTitlePlaceholder")}
                />
                <Input
                  value={noteTags}
                  onChange={(e) => setNoteTags(e.target.value)}
                  {...ime.compositionProps}
                  placeholder={t("knowledge.canvas.noteTagsPlaceholder")}
                />
                <textarea
                  value={noteContent}
                  onChange={(e) => setNoteContent(e.target.value)}
                  {...ime.compositionProps}
                  rows={16}
                  className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3.5 font-mono text-[12.5px] leading-relaxed text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
                />
                {noteError && (
                  <div
                    role="alert"
                    className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
                  >
                    {noteError}
                  </div>
                )}
                <div className="flex items-center justify-end gap-2">
                  <Button
                    variant="ghost"
                    size="sm"
                    onClick={() => {
                      setNoteError(null)
                      setEditingNote(false)
                    }}
                  >
                    {t("knowledge.actions.cancelEdit")}
                  </Button>
                  <Button
                    variant="primary"
                    size="sm"
                    disabled={savingNote || !noteContent.trim()}
                    onClick={() => void handleSaveNote()}
                  >
                    {savingNote ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Save className="h-3.5 w-3.5" />
                    )}
                    <span>{t("knowledge.actions.saveNote")}</span>
                  </Button>
                </div>
              </div>
            ) : (
              <MarkdownRenderer
                content={document.normalizedContent || ""}
                resolveImageUrl={resolveMediaUrl}
                onImageClick={(info) => onZoomImage?.({ src: info.src, name: info.name })}
              />
            )}
          </div>
        )}

        {activeTab === "slices" && (
          <div className="mx-auto max-w-3xl space-y-3" data-testid="knowledge-slice-overlay">
            {sliceBlocks.map((block) => {
              if (block.chunkRole === "GAP") {
                return (
                  <div
                    key={block.id}
                    className="whitespace-pre-wrap px-3 py-1 text-[13px] leading-relaxed text-[var(--ai4j-text-dim)]"
                  >
                    {block.text}
                  </div>
                )
              }
              const barColor = SLICE_BAR_VARS[block.colorSlot % SLICE_BAR_VARS.length]
              const highlighted = isBlockHighlighted(block)
              return (
                <div
                  key={block.id}
                  ref={(el) => {
                    if (block.chunkId) sliceRefs.current[block.chunkId] = el
                  }}
                  data-slice-id={block.chunkId}
                  data-highlighted={highlighted ? "true" : "false"}
                  style={{ borderLeftColor: barColor }}
                  className={cn(
                    "rounded-r-xl border border-l-[3px] px-3.5 py-2.5 transition-all",
                    highlighted
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] ring-2 ring-[var(--ai4j-accent-soft)]"
                      : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]",
                  )}
                >
                  <div className="mb-1.5 flex flex-wrap items-center gap-2 text-[11px]">
                    <span
                      className="rounded px-1.5 py-0.5 font-mono font-semibold text-[var(--ai4j-accent-fg)]"
                      style={{ backgroundColor: barColor }}
                    >
                      {block.indexLabel}
                    </span>
                    {block.chunkRole === "PARENT" && (
                      <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-text-secondary)]">
                        <Layers className="mr-1 inline h-3 w-3" />
                        {t("knowledge.canvas.parentChunkLabel")}
                      </span>
                    )}
                    {block.sectionTitle && (
                      <span className="truncate font-medium text-[var(--ai4j-text-primary)]">
                        {block.sectionTitle}
                      </span>
                    )}
                    <span className="ml-auto font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                      {t("knowledge.canvas.offsetRange", {
                        start: block.startOffset,
                        end: block.endOffset,
                      })}
                    </span>
                  </div>

                  {block.children.length > 0 ? (
                    <div className="space-y-2 pl-2">
                      {block.children.map((child) => {
                        const childColor = SLICE_BAR_VARS[child.colorSlot % SLICE_BAR_VARS.length]
                        const childHi = isBlockHighlighted(child)
                        return (
                          <div
                            key={child.id}
                            ref={(el) => {
                              if (child.chunkId) sliceRefs.current[child.chunkId] = el
                            }}
                            data-slice-id={child.chunkId}
                            data-highlighted={childHi ? "true" : "false"}
                            style={{ borderLeftColor: childColor }}
                            className={cn(
                              "rounded-r-lg border border-l-[3px] px-3 py-2 transition-all",
                              childHi
                                ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                                : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]",
                            )}
                          >
                            <div className="mb-1 flex items-center justify-between gap-2 text-[10.5px] text-[var(--ai4j-text-muted)]">
                              <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">
                                {child.indexLabel} · {t("knowledge.canvas.childChunkLabel")}
                              </span>
                              <span className="font-mono">
                                {child.startOffset}–{child.endOffset}
                              </span>
                            </div>
                            <div className="whitespace-pre-wrap break-words text-[13px] leading-relaxed text-[var(--ai4j-text-primary)]">
                              {child.text}
                            </div>
                          </div>
                        )
                      })}
                    </div>
                  ) : (
                    <div className="whitespace-pre-wrap break-words text-[13px] leading-relaxed text-[var(--ai4j-text-primary)]">
                      {block.text}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}

        {activeTab === "assets" && (
          <div className="mx-auto max-w-3xl space-y-6">
            <div>
              <div className="mb-2.5 flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                <TableIcon className="h-4 w-4 text-[var(--ai4j-accent)]" />
                <span>
                  {t("knowledge.canvas.tablesHeading", { count: document.tables?.length || 0 })}
                </span>
              </div>
              {document.tables && document.tables.length > 0 ? (
                <div className="space-y-3">
                  {document.tables.map((tbl) => (
                    <div
                      key={tbl.chunkId}
                      className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3.5"
                    >
                      {tbl.sectionTitle && (
                        <div className="mb-2 text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                          {tbl.sectionTitle}
                        </div>
                      )}
                      <MarkdownRenderer content={tbl.content} resolveImageUrl={resolveMediaUrl} />
                    </div>
                  ))}
                </div>
              ) : (
                <p className="text-[12.5px] text-[var(--ai4j-text-muted)]">
                  {t("knowledge.canvas.noTables")}
                </p>
              )}
            </div>

            <div>
              <div className="mb-2.5 flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                <ImageIcon className="h-4 w-4 text-[var(--ai4j-accent)]" />
                <span>
                  {t("knowledge.canvas.imagesHeading", {
                    count: document.mediaAssets?.length || 0,
                  })}
                </span>
              </div>
              {document.mediaAssets && document.mediaAssets.length > 0 ? (
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                  {document.mediaAssets.map((asset) => {
                    const src = resolveMediaUrl(asset.url || "")
                    const label = asset.caption || asset.assetId
                    return (
                      <div
                        key={asset.assetId}
                        className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]"
                      >
                        {src && (
                          <button
                            type="button"
                            onClick={() => onZoomImage?.({ src, name: label })}
                            className="block w-full bg-[var(--ai4j-surface-2)] p-2 cursor-zoom-in"
                          >
                            <img
                              src={src}
                              alt={label}
                              className="mx-auto max-h-48 object-contain"
                            />
                          </button>
                        )}
                        <div className="p-2.5 text-[11.5px]">
                          <div className="font-medium text-[var(--ai4j-text-primary)]">{label}</div>
                          {asset.visualDescription && (
                            <p className="mt-1 line-clamp-3 text-[var(--ai4j-text-muted)]">
                              {asset.visualDescription}
                            </p>
                          )}
                        </div>
                      </div>
                    )
                  })}
                </div>
              ) : (
                <p className="text-[12.5px] text-[var(--ai4j-text-muted)]">
                  {t("knowledge.canvas.noImages")}
                </p>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
