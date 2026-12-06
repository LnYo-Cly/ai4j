import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { KnowledgeDocCanvas, type DocCanvasTab } from "@/components/knowledge/KnowledgeDocCanvas"
import { KnowledgeHeaderBar, type RightDrawerMode } from "@/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeMcpModal } from "@/components/knowledge/KnowledgeMcpModal"
import {
  ConfirmReindexDialog,
  ConnectRemoteModal,
  CreateDatasetModal,
  CreateNoteModal,
  KnowledgeDeleteConfirmDialog,
  LinkFolderModal,
  type KnowledgeDeleteTarget,
} from "@/components/knowledge/KnowledgeModals"
import { KnowledgeRightDrawerHost } from "@/components/knowledge/KnowledgeRightDrawerHost"
import { KnowledgeTreeSidebar } from "@/components/knowledge/KnowledgeTreeSidebar"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { useKnowledgeV3Actions } from "@/hooks/useKnowledgeV3Actions"
import { useWikiCompileManager } from "@/hooks/useWikiCompileManager"
import {
  canMutateDataset,
  executeShadowReindex,
  fileToBase64,
  resolveDocumentIdForDatasetSwitch,
  resolveDrawerModeForDataset,
  shouldFetchDocumentDetail,
} from "@/lib/knowledgeUtils"
import type {
  ChunkPreviewResponse,
  CreateDatasetInput,
  DatasetView,
  KnowledgeDocumentDetail,
  KnowledgeDocumentSummary,
  KnowledgeProgressEvent,
  KnowledgeSearchHit,
  KnowledgeSearchResponse,
  RagPipelineProfile,
} from "@/types/knowledge"

export interface KnowledgeViewProps {
  kbClient: KnowledgeApiClient
  kbV2Client?: KnowledgeV2ApiClient
  kbV3Client?: KnowledgeV3ApiClient
  activeSessionId?: string | null
  datasets: DatasetView[]
  mountedDatasetIds: string[]
  isLocalTarget: boolean
  initialDatasetId?: string | null
  initialDocumentId?: string | null
  initialChunkId?: string | null
  initialRange?: { start: number; end: number } | null
  onConsumeInitialFocus?: () => void
  onRefreshDatasets: () => Promise<void>
  onRefreshSettings?: () => Promise<void>
  onToggleMountDataset: (datasetId: string) => Promise<void>
  onOpenRagModelsSettings?: () => void
  onAskInChat?: (datasetId: string | null, question: string) => void
  onToast: (msg: string) => void
  onZoomImage?: (img: { src: string; name: string }) => void
}

export function KnowledgeView({
  kbClient, kbV2Client, kbV3Client, activeSessionId, datasets, mountedDatasetIds,
  isLocalTarget, initialDatasetId, initialDocumentId, initialChunkId, initialRange, onConsumeInitialFocus,
  onRefreshDatasets, onRefreshSettings, onToggleMountDataset, onOpenRagModelsSettings, onAskInChat, onToast, onZoomImage,
}: KnowledgeViewProps) {
  const { t } = useTranslation()
  const treePane = useResizablePane("ai4j-kb-tree-width", 268, 210, 400)
  const drawerPane = useResizablePane("ai4j-kb-drawer-width", 360, 290, 560)

  const [activeDatasetId, setActiveDatasetId] = useState<string | null>(initialDatasetId || null)
  const [activeDocumentId, setActiveDocumentId] = useState<string | null>(initialDocumentId || null)
  const [documentsByDataset, setDocumentsByDataset] = useState<Record<string, KnowledgeDocumentSummary[]>>({})
  const [activeDocDetail, setActiveDocDetail] = useState<KnowledgeDocumentDetail | null>(null)
  const [docLoading, setDocLoading] = useState(false)
  const [canvasTab, setCanvasTab] = useState<DocCanvasTab>("source")
  const [rightDrawer, setRightDrawer] = useState<RightDrawerMode>("xray")

  // Live preview & X-Ray highlight state
  const [livePreview, setLivePreview] = useState<ChunkPreviewResponse | null>(null)
  const [previewLoading, setPreviewLoading] = useState(false)
  const [highlightedChunkId, setHighlightedChunkId] = useState<string | null>(null)
  const [highlightedRange, setHighlightedRange] = useState<{ start: number; end: number } | null>(null)
  const [searchResult, setSearchResult] = useState<KnowledgeSearchResponse | null>(null)
  const [searching, setSearching] = useState(false)
  const [xrayQuery, setXrayQuery] = useState<string | null>(null)

  // Async mutations & SSE streams
  const [syncingDatasetId, setSyncingDatasetId] = useState<string | null>(null)
  const [syncProgress, setSyncProgress] = useState<KnowledgeProgressEvent | null>(null)
  const [uploadingDatasetId, setUploadingDatasetId] = useState<string | null>(null)
  const [savingPipeline, setSavingPipeline] = useState(false)
  const [pendingReindexProfile, setPendingReindexProfile] = useState<RagPipelineProfile | null>(null)
  const [reindexing, setReindexing] = useState(false)
  const [reindexProgress, setReindexProgress] = useState<KnowledgeProgressEvent | null>(null)
  const [reindexError, setReindexError] = useState<string | null>(null)
  const [deleteError, setDeleteError] = useState<string | null>(null)
  const reindexAbortRef = useRef<AbortController | null>(null)
  const previewSeqRef = useRef(0)
  const previewAbortRef = useRef<AbortController | null>(null)
  const deepLinkRef = useRef<{ datasetId: string | null; documentId: string | null }>({
    datasetId: initialDatasetId || null,
    documentId: initialDocumentId || null,
  })
  const activeDatasetIdRef = useRef<string | null>(activeDatasetId)
  activeDatasetIdRef.current = activeDatasetId
  const wikiCompileManager = useWikiCompileManager({ kbV3Client, onRefreshDatasets, onToast })

  // Modals
  const [createOpen, setCreateOpen] = useState(false)
  const [linkFolderOpen, setLinkFolderOpen] = useState(false)
  const [connectRemoteOpen, setConnectRemoteOpen] = useState(false)
  const [mcpModalOpen, setMcpModalOpen] = useState(false)
  const [noteDatasetId, setNoteDatasetId] = useState<string | null>(null)
  const [deleteTarget, setDeleteTarget] = useState<KnowledgeDeleteTarget | null>(null)
  const [deleting, setDeleting] = useState(false)
  const hiddenUploadRef = useRef<HTMLInputElement | null>(null)

  const activeDataset = useMemo(() => datasets.find((d) => d.id === activeDatasetId) ?? null, [datasets, activeDatasetId])

  const handleSelectDataset = (nextDatasetId: string) => {
    if (nextDatasetId === activeDatasetId) return
    setActiveDatasetId(nextDatasetId)
    setActiveDocumentId(resolveDocumentIdForDatasetSwitch(activeDatasetId, nextDatasetId, activeDocumentId, documentsByDataset))
    setActiveDocDetail(null)
  }

  useEffect(() => {
    if (!initialDatasetId && !initialDocumentId && !initialChunkId && !initialRange) return
    deepLinkRef.current = { datasetId: initialDatasetId || null, documentId: initialDocumentId || null }
    if (initialDatasetId) {
      if (initialDatasetId !== activeDatasetIdRef.current && !initialDocumentId) {
        setActiveDocumentId(null)
        setActiveDocDetail(null)
      }
      setActiveDatasetId(initialDatasetId)
    }
    if (initialDocumentId) setActiveDocumentId(initialDocumentId)
    if (initialChunkId || initialRange) {
      setHighlightedChunkId(initialChunkId ?? null)
      setHighlightedRange(initialRange ?? null)
      setCanvasTab("slices")
    }
    onConsumeInitialFocus?.()
  }, [initialDatasetId, initialDocumentId, initialChunkId, initialRange, onConsumeInitialFocus])

  useEffect(() => {
    if (!activeDatasetId && datasets.length > 0) {
      setActiveDatasetId(datasets[0].id)
    }
  }, [activeDatasetId, datasets])

  useEffect(() => {
    setRightDrawer((prev) => resolveDrawerModeForDataset(prev, activeDataset))
  }, [activeDataset])

  const loadDocuments = useCallback(
    async (datasetId: string) => {
      const ds = datasets.find((d) => d.id === datasetId)
      if (ds?.scope === "REMOTE") {
        setDocumentsByDataset((prev) => ({ ...prev, [datasetId]: [] }))
        return
      }
      try {
        const docs = await kbClient.listDocuments(datasetId)
        setDocumentsByDataset((prev) => ({ ...prev, [datasetId]: docs }))
        if (activeDatasetIdRef.current === datasetId) {
          setActiveDocumentId((prevDoc) => {
            if (prevDoc && docs.some((d) => d.documentId === prevDoc)) return prevDoc
            return docs[0]?.documentId ?? null
          })
        }
      } catch (err) {
        onToast(err instanceof Error ? err.message : String(err))
      }
    },
    [datasets, kbClient, onToast],
  )

  useEffect(() => {
    if (!activeDatasetId) return
    void loadDocuments(activeDatasetId)
  }, [activeDatasetId, loadDocuments])

  const canFetchDocDetail = shouldFetchDocumentDetail(
    activeDatasetId,
    activeDocumentId,
    activeDataset?.scope,
    documentsByDataset,
    initialDatasetId || deepLinkRef.current.datasetId,
    initialDocumentId || deepLinkRef.current.documentId,
  )

  useEffect(() => {
    previewSeqRef.current += 1
    previewAbortRef.current?.abort()
    previewAbortRef.current = null
    setPreviewLoading(false)
    setLivePreview(null)
    if (!canFetchDocDetail || !activeDatasetId || !activeDocumentId) {
      setActiveDocDetail(null)
      setDocLoading(false)
      return
    }
    let cancelled = false
    setDocLoading(true)
    void kbClient
      .getDocumentDetail(activeDatasetId, activeDocumentId)
      .then((detail) => { if (!cancelled) setActiveDocDetail(detail) })
      .catch(() => { if (!cancelled) setActiveDocDetail(null) })
      .finally(() => { if (!cancelled) setDocLoading(false) })
    return () => { cancelled = true }
  }, [canFetchDocDetail, activeDatasetId, activeDocumentId, kbClient])

  const handleCreateDataset = async (input: CreateDatasetInput) => {
    try {
      const created = await kbClient.createDataset(input)
      await onRefreshDatasets()
      handleSelectDataset(created.id)
      if (created.linkedFolderPath && canMutateDataset(created)) {
        void handleSyncDataset(created.id)
      }
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
      throw err
    }
  }

  const handleUploadFiles = async (datasetId: string, files: FileList) => {
    setUploadingDatasetId(datasetId)
    try {
      for (let i = 0; i < files.length; i++) {
        const file = files[i]
        const base64 = await fileToBase64(file)
        await kbClient.uploadDocument(datasetId, {
          fileName: file.name,
          title: file.name,
          contentBase64: base64,
          mimeType: file.type || undefined,
        })
      }
      await onRefreshDatasets()
      await loadDocuments(datasetId)
      onToast(`${files.length} file(s) indexed`)
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setUploadingDatasetId(null)
    }
  }

  const handleSyncDataset = async (datasetId: string) => {
    setSyncingDatasetId(datasetId)
    setSyncProgress(null)
    try {
      await kbClient.syncDatasetStream(datasetId, (ev) => setSyncProgress(ev))
      await onRefreshDatasets()
      await loadDocuments(datasetId)
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setSyncingDatasetId(null)
      setSyncProgress(null)
    }
  }

  const handleCreateNote = async (payload: { title: string; content: string; tags: string[] }) => {
    if (!noteDatasetId) return
    try {
      await kbClient.createInlineNote(noteDatasetId, payload)
      await onRefreshDatasets()
      await loadDocuments(noteDatasetId)
      onToast(t("knowledge.canvas.noteSaved"))
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
      throw err
    }
  }

  const handleSaveInlineNote = async (payload: { title: string; content: string; tags: string[] }) => {
    if (!activeDatasetId || !activeDocumentId) return
    try {
      await kbClient.updateInlineNote(activeDatasetId, activeDocumentId, payload)
      const detail = await kbClient.getDocumentDetail(activeDatasetId, activeDocumentId)
      setActiveDocDetail(detail)
      await loadDocuments(activeDatasetId)
      onToast(t("knowledge.canvas.noteSaved"))
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
      throw err
    }
  }

  const handleConfirmDelete = async () => {
    if (!deleteTarget) return
    setDeleting(true)
    setDeleteError(null)
    try {
      if (deleteTarget.kind === "dataset") {
        await kbClient.deleteDataset(deleteTarget.dataset.id)
        if (activeDatasetId === deleteTarget.dataset.id) {
          setActiveDatasetId(null)
          setActiveDocumentId(null)
          setActiveDocDetail(null)
        }
        await onRefreshDatasets()
      } else {
        await kbClient.deleteDocument(deleteTarget.dataset.id, deleteTarget.doc.documentId)
        if (activeDocumentId === deleteTarget.doc.documentId) {
          setActiveDocumentId(null)
          setActiveDocDetail(null)
        }
        await onRefreshDatasets()
        await loadDocuments(deleteTarget.dataset.id)
      }
      setDeleteTarget(null)
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      setDeleteError(msg)
      onToast(msg)
    } finally {
      setDeleting(false)
    }
  }

  useEffect(() => () => { previewAbortRef.current?.abort() }, [])

  const handlePreviewPipeline = async (draft: RagPipelineProfile) => {
    if (!activeDatasetId || !activeDocumentId || activeDataset?.scope === "REMOTE") return
    const seq = ++previewSeqRef.current
    previewAbortRef.current?.abort()
    const ctrl = new AbortController()
    previewAbortRef.current = ctrl
    setPreviewLoading(true)
    setCanvasTab("slices")
    try {
      const preview = await kbClient.previewChunks(
        activeDatasetId,
        { documentId: activeDocumentId, preset: draft.preset ?? undefined, profile: draft },
        ctrl.signal,
      )
      if (previewSeqRef.current !== seq || ctrl.signal.aborted) return
      setLivePreview(preview)
    } catch (err) {
      if (previewSeqRef.current !== seq || ctrl.signal.aborted) return
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      if (previewSeqRef.current === seq) setPreviewLoading(false)
    }
  }

  const handleApplyHotProfile = async (draft: RagPipelineProfile) => {
    if (!activeDatasetId) return
    setSavingPipeline(true)
    try {
      await kbClient.updateDataset(activeDatasetId, { profile: draft })
      await onRefreshDatasets()
      setLivePreview(null)
      onToast(t("knowledge.pipeline.hotAppliedToast"))
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
      throw err
    } finally {
      setSavingPipeline(false)
    }
  }

  const handleConfirmShadowReindex = async () => {
    if (!activeDatasetId || !pendingReindexProfile) return
    setReindexing(true)
    setReindexProgress(null)
    setReindexError(null)
    const ctrl = new AbortController()
    reindexAbortRef.current = ctrl
    try {
      const outcome = await executeShadowReindex(
        {
          updateDataset: (id, patch) => kbClient.updateDataset(id, patch),
          reindexDatasetStream: (id, onProg, sig) => kbClient.reindexDatasetStream(id, onProg, sig),
          refreshDatasets: onRefreshDatasets,
          refreshDocuments: loadDocuments,
          refreshActiveDoc: activeDocumentId
            ? async () => {
                const refreshed = await kbClient.getDocumentDetail(activeDatasetId, activeDocumentId)
                setActiveDocDetail(refreshed)
              }
            : undefined,
        },
        activeDatasetId,
        pendingReindexProfile,
        (ev) => setReindexProgress(ev),
        ctrl.signal,
      )
      if (outcome.status === "completed") {
        setLivePreview(null)
        setPendingReindexProfile(null)
      } else if (outcome.status === "cancelled") {
        const msg = t("knowledge.modals.reindexCancelled")
        setReindexError(msg)
        onToast(msg)
      } else {
        setReindexError(outcome.message)
        onToast(outcome.message)
      }
    } finally {
      setReindexing(false)
      setReindexProgress(null)
      reindexAbortRef.current = null
    }
  }

  const handleRunSearch = async (query: string, scope: "current" | "all", topK: number) => {
    const targetIds =
      scope === "current" && activeDatasetId
        ? [activeDatasetId]
        : datasets.map((d) => d.id)
    if (targetIds.length === 0) return
    setSearching(true)
    try {
      const res = await kbClient.search({
        query,
        datasetIds: targetIds,
        topK,
        includeTrace: true,
      })
      setSearchResult(res)
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setSearching(false)
    }
  }

  const handleSelectHit = (hit: KnowledgeSearchHit) => {
    setActiveDatasetId(hit.datasetId)
    setActiveDocumentId(hit.documentId)
    setCanvasTab("slices")
    setHighlightedChunkId(hit.chunkId)
    const start = hit.startOffset ?? hit.charStart
    const end = hit.endOffset ?? hit.charEnd
    setHighlightedRange(
      typeof start === "number" && typeof end === "number" && end > start
        ? { start, end }
        : null,
    )
  }

  const v3Actions = useKnowledgeV3Actions({
    kbClient, activeDatasetId, onRefreshDatasets, onLoadDocuments: loadDocuments,
    onSyncDataset: handleSyncDataset, onSelectDataset: handleSelectDataset,
    onSetActiveDocumentId: setActiveDocumentId, onSetCanvasTab: setCanvasTab,
    onSetHighlightedChunkId: setHighlightedChunkId, onSetHighlightedRange: setHighlightedRange,
    onSetRightDrawer: setRightDrawer, onSetXrayQuery: setXrayQuery,
    onRunSearch: handleRunSearch, onToast,
  })

  const isMounted = Boolean(activeDataset && mountedDatasetIds.includes(activeDataset.id))

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)]">
      <input
        ref={hiddenUploadRef}
        type="file"
        multiple
        className="hidden"
        onChange={(e) => {
          if (activeDatasetId && e.target.files && e.target.files.length > 0) {
            void handleUploadFiles(activeDatasetId, e.target.files)
          }
          e.target.value = ""
        }}
      />

      <KnowledgeHeaderBar
        activeDataset={activeDataset}
        isMounted={isMounted}
        rightDrawer={rightDrawer}
        syncingDatasetId={syncingDatasetId}
        syncProgress={syncProgress}
        kbV3Client={kbV3Client}
        onToggleMount={(id) => void onToggleMountDataset(id)}
        onToggleAutoMountWorkspace={(ds) => void v3Actions.handleToggleAutoMountWorkspace(ds)}
        onRequestReindex={(ds) => { setReindexError(null); setPendingReindexProfile(ds.profile) }}
        onRefreshDatasets={onRefreshDatasets}
        onRefreshSettings={onRefreshSettings}
        onOpenRagModelsSettings={onOpenRagModelsSettings}
        onToggleDrawer={(target) => setRightDrawer((prev) => (prev === target ? "none" : target))}
        onOpenMcpModal={kbV2Client ? () => setMcpModalOpen(true) : undefined}
        onToast={onToast}
      />

      {/* 3-Pane Resizable Workspace */}
      <div className="flex min-h-0 flex-1 overflow-hidden">
        <KnowledgeTreeSidebar
          width={treePane.size}
          datasets={datasets}
          activeDatasetId={activeDatasetId}
          activeDocumentId={activeDocumentId}
          documentsByDataset={documentsByDataset}
          syncingDatasetId={syncingDatasetId}
          uploadingDatasetId={uploadingDatasetId}
          onSelectDataset={handleSelectDataset}
          onSelectDocument={(dsId, docId) => {
            setActiveDatasetId(dsId); setActiveDocumentId(docId); setHighlightedChunkId(null); setHighlightedRange(null)
          }}
          onOpenCreateDataset={() => setCreateOpen(true)}
          onOpenLinkFolder={() => setLinkFolderOpen(true)}
          onOpenCreateNote={(dsId) => setNoteDatasetId(dsId)}
          onOpenConnectRemote={() => setConnectRemoteOpen(true)}
          onUploadFiles={(dsId, files) => void handleUploadFiles(dsId, files)}
          onSyncDataset={(dsId) => void handleSyncDataset(dsId)}
          onRequestDeleteDataset={(ds) => { setDeleteError(null); setDeleteTarget({ kind: "dataset", dataset: ds }) }}
          onRequestDeleteDocument={(ds, doc) => { setDeleteError(null); setDeleteTarget({ kind: "document", dataset: ds, doc }) }}
        />

        <ResizeHandle direction="horizontal" edge="grow-right" currentSize={treePane.size} minSize={210} maxSize={400} onResize={treePane.setSize} onReset={treePane.resetSize} />

        <KnowledgeDocCanvas
          dataset={activeDataset}
          document={activeDocDetail}
          loading={docLoading}
          activeTab={canvasTab}
          onTabChange={setCanvasTab}
          livePreview={livePreview}
          previewLoading={previewLoading}
          highlightedChunkId={highlightedChunkId}
          highlightedRange={highlightedRange}
          kbClient={kbClient}
          kbV3Client={kbV3Client}
          wikiCompileManager={wikiCompileManager}
          isLocalTarget={isLocalTarget}
          resolveMediaUrl={(url) => kbClient.resolveMediaUrl(url)}
          onSaveInlineNote={handleSaveInlineNote}
          onOpenCreateNote={() => activeDatasetId && setNoteDatasetId(activeDatasetId)}
          onTriggerUpload={() => hiddenUploadRef.current?.click()}
          onOpenCreateDataset={() => setCreateOpen(true)}
          onOpenLinkFolder={() => setLinkFolderOpen(true)}
          onDropAutoCreate={v3Actions.handleDropAutoCreate}
          onNativeLocalDrop={v3Actions.handleNativeLocalPathsDrop}
          onJumpToWikiSource={v3Actions.handleJumpToWikiSource}
          onTestStarterQuestion={v3Actions.handleTestStarterQuestion}
          onAskStarterInChat={onAskInChat ? (q) => onAskInChat(activeDatasetId, q) : undefined}
          onRefreshDatasets={onRefreshDatasets}
          onToast={onToast}
          onZoomImage={onZoomImage}
        />

        <KnowledgeRightDrawerHost
          rightDrawer={rightDrawer}
          width={drawerPane.size}
          onResize={drawerPane.setSize}
          onResetSize={drawerPane.resetSize}
          activeDataset={activeDataset}
          allDatasetIds={datasets.map((d) => d.id)}
          selectedHitChunkId={highlightedChunkId}
          searching={searching}
          searchResult={searchResult}
          externalXrayQuery={xrayQuery}
          previewLoading={previewLoading}
          savingPipeline={savingPipeline}
          kbV2Client={kbV2Client}
          resolveMediaUrl={(url) => kbClient.resolveMediaUrl(url)}
          onRunSearch={handleRunSearch}
          onSelectHit={handleSelectHit}
          onPreviewPipeline={(draft) => void handlePreviewPipeline(draft)}
          onApplyHotProfile={handleApplyHotProfile}
          onRequestShadowReindex={(draft) => { setReindexError(null); setPendingReindexProfile(draft) }}
          onRefreshDatasets={onRefreshDatasets}
          onOpenAutoTune={() => setRightDrawer("autotune")}
          onToast={onToast}
          onClose={() => setRightDrawer("none")}
        />
      </div>

      {/* Radix Dialog Modals */}
      <CreateDatasetModal open={createOpen} onOpenChange={setCreateOpen} onSubmit={handleCreateDataset} />
      <LinkFolderModal open={linkFolderOpen} onOpenChange={setLinkFolderOpen} isLocalTarget={isLocalTarget} onSubmit={handleCreateDataset} />
      <CreateNoteModal open={noteDatasetId !== null} onOpenChange={(open) => !open && setNoteDatasetId(null)} onSubmit={handleCreateNote} />
      <ConnectRemoteModal open={connectRemoteOpen} onOpenChange={setConnectRemoteOpen} onSubmit={handleCreateDataset} />
      <KnowledgeDeleteConfirmDialog target={deleteTarget} error={deleteError} busy={deleting} onClose={() => { setDeleteTarget(null); setDeleteError(null) }} onConfirm={handleConfirmDelete} />
      <ConfirmReindexDialog
        open={pendingReindexProfile !== null}
        documentCount={activeDataset?.documentCount ?? 0}
        running={reindexing}
        progress={reindexProgress}
        error={reindexError}
        onOpenChange={(open) => { if (!open) { setPendingReindexProfile(null); setReindexError(null) } }}
        onConfirm={handleConfirmShadowReindex}
        onCancelStream={() => reindexAbortRef.current?.abort()}
      />
      {kbV2Client && <KnowledgeMcpModal open={mcpModalOpen} onOpenChange={setMcpModalOpen} kbV2Client={kbV2Client} sessionId={activeSessionId} />}
    </div>
  )
}
