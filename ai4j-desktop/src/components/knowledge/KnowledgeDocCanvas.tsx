import { Edit3, FileText, GitCompare, Layers, Loader2, Lock, Save, ShieldOff, Upload, WifiOff } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient, VersionedDocumentDetail } from "@/api/knowledgeClient"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { KnowledgeDocAssetsTab } from "@/components/knowledge/KnowledgeDocAssetsTab"
import { KnowledgeIndexStatusBadge } from "@/components/knowledge/KnowledgeIndexStatusBadge"
import { KnowledgeStarterChipsBar } from "@/components/knowledge/KnowledgeStarterChipsBar"
import { KnowledgeUnsavedConfirmDialog } from "@/components/knowledge/KnowledgeUnsavedConfirmDialog"
import type { WikiSourceJumpTarget } from "@/components/knowledge/KnowledgeWikiMarkdown"
import { KnowledgeWikiTab } from "@/components/knowledge/KnowledgeWikiTab"
import { KnowledgeZeroFrictionWelcome, type DroppedKnowledgeFile } from "@/components/knowledge/KnowledgeZeroFrictionWelcome"
import { Button } from "@/components/ui/button"
import { StructuredEmptyState } from "@/components/ui/empty-state"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { useImeGuard } from "@/hooks/useImeGuard"
import type { WikiCompileManager } from "@/hooks/useWikiCompileManager"
import {
  buildSliceOverlayBlocks,
  canMutateDataset,
  isInlineNoteDocument,
  type SliceOverlayBlock,
} from "@/lib/knowledgeUtils"
import type { DropAnalysisResult } from "@/lib/knowledgeV3Utils"
import { cn } from "@/lib/utils"
import { findFirstMatchingSliceId } from "@/lib/wikiMarkdown"
import type {
  ChunkPreviewResponse,
  DatasetView,
  KnowledgeDocumentDetail,
} from "@/types/knowledge"

export type DocCanvasTab = "source" | "slices" | "assets" | "wiki"

const SLICE_BAR_VARS = [
  "var(--ai4j-accent)",
  "var(--ai4j-skill)",
  "var(--ai4j-success)",
  "var(--ai4j-warning)",
  "var(--ai4j-danger)",
]

export interface KnowledgeDocCanvasProps {
  dataset: DatasetView | null; document: KnowledgeDocumentDetail | null; loading: boolean
  activeTab: DocCanvasTab; onTabChange: (tab: DocCanvasTab) => void
  livePreview: ChunkPreviewResponse | null; previewLoading: boolean
  highlightedChunkId: string | null; highlightedRange?: { start: number; end: number } | null
  kbClient?: KnowledgeApiClient; kbV3Client?: KnowledgeV3ApiClient; wikiCompileManager?: WikiCompileManager
  isLocalTarget?: boolean; connected?: boolean; accessDenied?: boolean
  onReconnect?: () => void; onRequestAccess?: () => void; onOpenSearchTest?: () => void
  resolveMediaUrl: (url: string) => string
  onSaveInlineNote: (payload: { title: string; content: string; tags: string[] }) => Promise<void>
  onOpenCreateNote: () => void; onTriggerUpload: () => void; onOpenCreateDataset: () => void; onOpenLinkFolder?: () => void
  onDropAutoCreate?: (files: DroppedKnowledgeFile[], analysis: DropAnalysisResult) => Promise<void>
  onNativeLocalDrop?: (paths: string[]) => Promise<void>; onJumpToWikiSource?: (target: WikiSourceJumpTarget) => void
  onTestStarterQuestion?: (question: string) => void; onAskStarterInChat?: (question: string) => void
  onRefreshDatasets?: () => Promise<void>; onDirtyChange?: (dirty: boolean) => void
  onToast?: (msg: string) => void; onZoomImage?: (img: { src: string; name: string }) => void
  onOpenVersionCompare?: (datasetId: string, documentId: string, pinnedVersion: number) => void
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
  kbClient, kbV3Client, wikiCompileManager, isLocalTarget = true,
  connected = true, accessDenied = false, onReconnect, onRequestAccess, onOpenSearchTest,
  resolveMediaUrl, onSaveInlineNote, onOpenCreateNote, onTriggerUpload, onOpenCreateDataset,
  onOpenLinkFolder, onDropAutoCreate, onNativeLocalDrop, onJumpToWikiSource,
  onTestStarterQuestion, onAskStarterInChat, onRefreshDatasets, onDirtyChange, onToast, onZoomImage, onOpenVersionCompare,
}: KnowledgeDocCanvasProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [editingNote, setEditingNote] = useState(false)
  const [noteTitle, setNoteTitle] = useState("")
  const [noteContent, setNoteContent] = useState("")
  const [noteTags, setNoteTags] = useState("")
  const [savingNote, setSavingNote] = useState(false)
  const [noteError, setNoteError] = useState<string | null>(null)
  const [wikiDirty, setWikiDirty] = useState(false)
  const [pendingNoteDiscard, setPendingNoteDiscard] = useState<(() => void) | null>(null)
  const [mountedWikiDatasetIds, setMountedWikiDatasetIds] = useState<Record<string, boolean>>({})
  const sliceRefs = useRef<Record<string, HTMLDivElement | null>>({})

  useEffect(() => {
    if (activeTab === "wiki" && dataset?.id) {
      setMountedWikiDatasetIds((prev) => (prev[dataset.id] ? prev : { ...prev, [dataset.id]: true }))
    }
  }, [activeTab, dataset?.id])

  const writable = canMutateDataset(dataset)
  const isNote = isInlineNoteDocument(document)
  const baseNoteTags = Array.isArray(document?.metadata?.tags) ? document.metadata.tags.map(String).join(", ") : ""
  const isNoteDirty = Boolean(
    editingNote && document && (noteTitle !== (document.title || document.sourceName || "") || noteContent !== (document.normalizedContent || "") || noteTags !== baseNoteTags),
  )

  useEffect(() => {
    onDirtyChange?.(isNoteDirty || wikiDirty)
    return () => onDirtyChange?.(false)
  }, [isNoteDirty, wikiDirty, onDirtyChange])

  const guardNoteDiscard = (action: () => void) => {
    if (isNoteDirty) { setPendingNoteDiscard(() => action); return }
    action()
  }

  useEffect(() => {
    setEditingNote(false)
    setNoteError(null)
    if (document) {
      setNoteTitle(document.title || document.sourceName || "")
      setNoteContent(document.normalizedContent || "")
      setNoteTags(baseNoteTags)
    }
  }, [document, baseNoteTags])

  const effectiveContent = livePreview?.normalizedContent ?? document?.normalizedContent ?? ""
  const effectiveChunks = livePreview?.chunks ?? document?.chunks ?? []

  const sliceBlocks = useMemo(
    () => buildSliceOverlayBlocks(effectiveContent, effectiveChunks),
    [effectiveContent, effectiveChunks],
  )

  // Auto-scroll to X-Ray hit slice or Wiki [S1] range slice whenever highlight updates
  useEffect(() => {
    if (activeTab !== "slices") return
    const targetId = findFirstMatchingSliceId(sliceBlocks, highlightedChunkId, highlightedRange)
    if (!targetId) return
    const node = sliceRefs.current[targetId]
    if (node && typeof node.scrollIntoView === "function") {
      node.scrollIntoView({ behavior: "smooth", block: "center" })
    }
  }, [highlightedChunkId, highlightedRange, activeTab, sliceBlocks])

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

  if (!connected && !dataset) {
    return (
      <div className="flex min-w-0 flex-1 items-center justify-center bg-[var(--ai4j-surface-0)] p-8">
        <StructuredEmptyState kind="disconnected" testId="kb-empty-disconnected" className="w-full max-w-md" icon={<WifiOff className="h-5 w-5" />} title={t("knowledge.empty.disconnectedTitle")} description={t("knowledge.empty.disconnectedDesc")} primaryAction={<Button variant="primary" size="sm" data-testid="kb-empty-reconnect-btn" onClick={() => onReconnect?.()}>{t("knowledge.empty.disconnectedCta")}</Button>} />
      </div>
    )
  }

  if (accessDenied) {
    return (
      <div className="flex min-w-0 flex-1 flex-col items-center justify-center gap-4 bg-[var(--ai4j-surface-0)] p-8">
        <div
          role="alert"
          data-testid="w11-revoked-403-banner"
          className="flex w-full max-w-md items-start gap-3 rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-4 text-[14px] leading-relaxed text-[var(--ai4j-danger)]"
        >
          <ShieldOff className="mt-0.5 h-4 w-4 shrink-0" />
          <div className="flex flex-col gap-1">
            <div className="font-semibold">{t("knowledgeV3.w11.revoked.title")}</div>
            <div className="text-[12px] text-[var(--ai4j-text-secondary)]">{t("knowledgeV3.w11.revoked.desc")}</div>
          </div>
        </div>
        <StructuredEmptyState kind="no-permission" testId="kb-empty-no-permission" className="w-full max-w-md" icon={<Lock className="h-5 w-5" />} title={t("knowledge.empty.noPermTitle")} description={t("knowledge.empty.noPermDesc")} primaryAction={<Button variant="primary" size="sm" data-testid="kb-empty-request-access-btn" onClick={() => onRequestAccess?.()}>{t("knowledge.empty.noPermCta")}</Button>} />
      </div>
    )
  }

  if (!dataset) {
    if (onDropAutoCreate) {
      return <KnowledgeZeroFrictionWelcome isLocalTarget={isLocalTarget} connected={connected} accessDenied={accessDenied} onReconnect={onReconnect} onRequestAccess={onRequestAccess} onDropAutoCreate={onDropAutoCreate} onNativeLocalDrop={onNativeLocalDrop} onOpenLinkFolder={onOpenLinkFolder ?? onOpenCreateDataset} onOpenCreateDataset={onOpenCreateDataset} onTestStarterQuestion={onTestStarterQuestion} onAskStarterInChat={onAskStarterInChat} />
    }
    return (
      <div className="flex min-w-0 flex-1 items-center justify-center bg-[var(--ai4j-surface-0)] p-8">
        <StructuredEmptyState kind="missing" testId="kb-empty-missing" className="w-full max-w-md" icon={<FileText className="h-5 w-5" />} title={t("knowledge.canvas.emptyDatasetTitle")} description={t("knowledge.canvas.emptyDatasetDesc")} primaryAction={<Button variant="primary" size="sm" data-testid="kb-empty-add-materials-btn" onClick={onOpenCreateDataset}>{t("knowledge.actions.createDataset")}</Button>} />
      </div>
    )
  }

  if (dataset.scope === "REMOTE") {
    return (
      <div className="flex min-w-0 flex-1 items-center justify-center bg-[var(--ai4j-surface-0)] p-8">
        <StructuredEmptyState kind="no-permission" testId="kb-empty-remote-readonly" className="w-full max-w-md" icon={<Lock className="h-5 w-5" />} title={dataset.name} description={t("knowledge.canvas.remoteReadOnlyNotice")} meta={dataset.remote?.endpointUrl ? <div className="rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{dataset.remote.endpointUrl}{dataset.remote.remoteDataset ? ` ${dataset.remote.remoteDataset}` : ""}</div> : undefined} primaryAction={<Button variant="primary" size="sm" onClick={() => (onOpenSearchTest ? onOpenSearchTest() : onRequestAccess?.())}>{t(onOpenSearchTest ? "knowledge.empty.remoteReadOnlyCta" : "knowledge.empty.noPermCta")}</Button>} />
      </div>
    )
  }

  const shouldKeepWikiMounted =
    Boolean(kbClient && kbV3Client) &&
    (activeTab === "wiki" ||
      Boolean(mountedWikiDatasetIds[dataset.id]) ||
      Boolean(wikiCompileManager?.getDatasetState(dataset.id).compiling))

  const showDocChrome = activeTab === "wiki" || (!loading && Boolean(document))

  const tabOptions = [
    { value: "source" as DocCanvasTab, label: t("knowledge.canvas.tabSource") },
    { value: "slices" as DocCanvasTab, label: t("knowledge.canvas.tabSlices") },
    { value: "assets" as DocCanvasTab, label: t("knowledge.canvas.tabAssets") },
    { value: "wiki" as DocCanvasTab, label: t("knowledgeV3.wiki.tabLabel"), testId: "kb-tab-wiki" },
  ]

  return (
    <div className="flex min-w-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]">
      {showDocChrome && (
        <>
          {/* Compact Single-Row Canvas Subheader & Mode Toggle */}
          <div className="flex h-10 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4">
            <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden">
              <span
                title={
                  activeTab === "wiki"
                    ? `${dataset.name} ${t("knowledgeV3.wiki.tabLabel")}`
                    : document?.title || document?.sourceName || document?.documentId
                }
                className="min-w-0 truncate text-[13px] font-semibold text-[var(--ai4j-text-primary)]"
              >
                {activeTab === "wiki"
                  ? `${dataset.name} ${t("knowledgeV3.wiki.tabLabel")}`
                  : document?.title || document?.sourceName || document?.documentId}
              </span>
              {activeTab !== "wiki" && (
                <>
                  {(document as VersionedDocumentDetail | null)?.indexStatus &&
                    (document as VersionedDocumentDetail).indexStatus !== "ready" && (
                      <KnowledgeIndexStatusBadge status={(document as VersionedDocumentDetail).indexStatus!} compact />
                    )}
                  {document && onOpenVersionCompare && (
                    <button
                      type="button"
                      data-testid="w11-citation-version-badge"
                      title={t("knowledgeV3.w11.versionCompare.compareBtn")}
                      aria-label={t("knowledgeV3.w11.versionCompare.compareBtn")}
                      onClick={() => onOpenVersionCompare(dataset.id, document.documentId, (document as VersionedDocumentDetail).version ?? 1)}
                      className="inline-flex shrink-0 items-center gap-1 rounded-md border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-mono text-xs font-medium tabular-nums text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-surface-2)] cursor-pointer"
                    >
                      <GitCompare className="h-3 w-3" />
                      <span>v{(document as VersionedDocumentDetail).version ?? 1}</span>
                    </button>
                  )}
                  <span className="shrink-0 whitespace-nowrap font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                    {t("knowledge.canvas.sliceCount", { count: effectiveChunks.length })}
                  </span>
                </>
              )}
            </div>

            <div className="flex shrink-0 items-center gap-1.5 overflow-x-auto [scrollbar-width:none]">
              {isNote && writable && activeTab === "source" && !editingNote && (
                <Button variant="secondary" size="sm" onClick={() => setEditingNote(true)}>
                  <Edit3 className="h-3.5 w-3.5" />
                  <span>{t("knowledge.actions.editNote")}</span>
                </Button>
              )}
              <SegmentedControl
                size="sm"
                value={activeTab}
                onValueChange={(v) => guardNoteDiscard(() => onTabChange(v as DocCanvasTab))}
                options={tabOptions}
              />
            </div>
          </div>

          {/* Live Preview Banner when experimenting in Pipeline Drawer */}
          {livePreview && (
            <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-accent-soft)] px-4 py-1.5 text-xs text-[var(--ai4j-accent)]">
              <span className="inline-flex items-center gap-1.5 font-medium">
                <Layers className="h-3.5 w-3.5" />
                <span>
                  {t("knowledge.canvas.livePreviewBanner", { count: livePreview.chunkCount })}
                </span>
              </span>
              {previewLoading && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            </div>
          )}
        </>
      )}

      {!showDocChrome && loading && (
        <div className="flex min-w-0 flex-1 items-center justify-center bg-[var(--ai4j-surface-0)] text-xs text-[var(--ai4j-text-muted)]">
          <Loader2 className="mr-2 h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
          <span>{t("common.loading")}</span>
        </div>
      )}

      {!showDocChrome && !loading && !document && (
        <div className="flex min-w-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]">
          {dataset.starterQuestions && dataset.starterQuestions.length > 0 && (
            <KnowledgeStarterChipsBar
              questions={dataset.starterQuestions}
              onTestInXray={onTestStarterQuestion}
              onAskInChat={onAskStarterInChat}
            />
          )}
          <div className="flex min-h-0 flex-1 items-center justify-center p-8">
          {writable ? (
            <StructuredEmptyState
              kind="missing"
              testId="kb-empty-doc"
              className="w-full max-w-md"
              icon={<FileText className="h-5 w-5" />}
              title={t("knowledge.canvas.emptyDocTitle")}
              description={t("knowledge.canvas.emptyDocDesc")}
              primaryAction={
                <Button variant="primary" size="sm" onClick={onTriggerUpload}>
                  <Upload className="h-3.5 w-3.5" />
                  <span>{t("knowledge.actions.uploadFile")}</span>
                </Button>
              }
              secondaryLinks={
                <>
                  <button type="button" onClick={onOpenCreateNote} className="cursor-pointer transition-colors hover:text-[var(--ai4j-text-primary)]">{t("knowledge.actions.newNote")}</button>
                  {kbClient && kbV3Client && <button type="button" data-testid="kb-tab-wiki" onClick={() => onTabChange("wiki")} className="cursor-pointer transition-colors hover:text-[var(--ai4j-text-primary)]">{t("knowledgeV3.wiki.tabLabel")}</button>}
                </>
              }
            />
          ) : (
            <StructuredEmptyState
              kind="no-permission"
              testId="kb-empty-no-permission"
              className="w-full max-w-md"
              icon={<Lock className="h-5 w-5" />}
              title={t("knowledge.empty.noPermTitle")}
              description={t("knowledge.empty.noPermDesc")}
              primaryAction={<Button variant="primary" size="sm" data-testid="kb-empty-request-access-btn" onClick={() => onRequestAccess?.()}>{t("knowledge.empty.noPermCta")}</Button>}
            />
          )}
          </div>
        </div>
      )}

      {/* Main Scrollable Canvas Body — keeps KnowledgeWikiTab mounted at a stable tree position */}
      <div
        className={cn(
          "min-h-0 flex-1 overflow-y-auto px-6 py-5",
          !showDocChrome && "hidden",
        )}
        aria-hidden={!showDocChrome ? "true" : undefined}
        data-testid={!showDocChrome && shouldKeepWikiMounted ? "kb-wiki-keepalive-host" : undefined}
      >
        {shouldKeepWikiMounted && kbClient && kbV3Client && (
          <div className={activeTab === "wiki" ? "mx-auto max-w-5xl" : "hidden"} aria-hidden={activeTab !== "wiki"}>
            <KnowledgeWikiTab
              key={dataset.id}
              dataset={dataset}
              kbClient={kbClient}
              kbV3Client={kbV3Client}
              isLocalTarget={isLocalTarget}
              compileManager={wikiCompileManager}
              onJumpToSourceDoc={onJumpToWikiSource}
              onDirtyChange={setWikiDirty}
              onRefreshDatasets={onRefreshDatasets ?? (async () => {})}
              onToast={onToast ?? (() => {})}
            />
          </div>
        )}

        {showDocChrome && activeTab === "source" && document && (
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
                  className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3.5 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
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
                    onClick={() => guardNoteDiscard(() => { setNoteError(null); setEditingNote(false) })}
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

        {showDocChrome && activeTab === "slices" && (
          <div className="mx-auto max-w-3xl space-y-3" data-testid="knowledge-slice-overlay">
            {sliceBlocks.map((block) => {
              if (block.chunkRole === "GAP") {
                return (
                  <div
                    key={block.id}
                    className="whitespace-pre-wrap px-3 py-1 text-[14px] leading-relaxed text-[var(--ai4j-text-dim)]"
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
                  <div className="mb-1.5 flex flex-wrap items-center gap-2 text-[12px]">
                    <span
                      className="rounded px-1.5 py-0.5 font-mono font-semibold text-[var(--ai4j-accent-fg)]"
                      style={{ backgroundColor: barColor }}
                    >
                      {block.indexLabel}
                    </span>
                    {block.chunkRole === "PARENT" && (
                      <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                        <Layers className="mr-1 inline h-3 w-3" />
                        {t("knowledge.canvas.parentChunkLabel")}
                      </span>
                    )}
                    {block.sectionTitle && (
                      <span className="truncate font-medium text-[var(--ai4j-text-primary)]">
                        {block.sectionTitle}
                      </span>
                    )}
                    <span className="ml-auto font-mono text-[12px] text-[var(--ai4j-text-muted)]">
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
                            <div className="mb-1 flex items-center justify-between gap-2 text-[12px] text-[var(--ai4j-text-muted)]">
                              <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">
                                {child.indexLabel} {t("knowledge.canvas.childChunkLabel")}
                              </span>
                              <span className="font-mono">
                                {child.startOffset}–{child.endOffset}
                              </span>
                            </div>
                            <div className="whitespace-pre-wrap break-words text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]">
                              {child.text}
                            </div>
                          </div>
                        )
                      })}
                    </div>
                  ) : (
                    <div className="whitespace-pre-wrap break-words text-[14px] leading-relaxed text-[var(--ai4j-text-primary)]">
                      {block.text}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}

        {showDocChrome && activeTab === "assets" && document && (
          <KnowledgeDocAssetsTab
            document={document}
            resolveMediaUrl={resolveMediaUrl}
            onZoomImage={onZoomImage}
          />
        )}
      </div>

      <KnowledgeUnsavedConfirmDialog
        open={pendingNoteDiscard !== null}
        onStay={() => setPendingNoteDiscard(null)}
        onDiscard={() => {
          const next = pendingNoteDiscard
          setPendingNoteDiscard(null)
          setNoteError(null)
          setEditingNote(false)
          next?.()
        }}
      />
    </div>
  )
}
