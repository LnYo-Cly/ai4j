import { PanelLeftClose, PanelLeftOpen } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  isKnowledgeAccessDeniedError,
  stripRevokedDatasetFromSearchResult,
  type KnowledgeApiClient,
} from "@/api/knowledgeClient"
import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { KnowledgeDocCanvas, type DocCanvasTab } from "@/components/knowledge/KnowledgeDocCanvas"
import { KnowledgeHeaderBar, type RightDrawerMode } from "@/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeModalsHost } from "@/components/knowledge/KnowledgeModalsHost"
import { KnowledgeRightDrawerHost } from "@/components/knowledge/KnowledgeRightDrawerHost"
import { KnowledgeTreeSidebar } from "@/components/knowledge/KnowledgeTreeSidebar"
import { KnowledgeVersionCompareDialog } from "@/components/knowledge/KnowledgeVersionCompareDialog"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { uploadKnowledgeFilesBatch, useKnowledgeDelete, useKnowledgeReindex, useKnowledgeSyncManager } from "@/hooks/useKnowledgeSyncManager"
import { useKnowledgeV3Actions } from "@/hooks/useKnowledgeV3Actions"
import { useWikiCompileManager } from "@/hooks/useWikiCompileManager"
import { canMutateDataset, resolveDocumentIdForDatasetSwitch, resolveDrawerModeForDataset, shouldFetchDocumentDetail } from "@/lib/knowledgeUtils"
import type { ChunkPreviewResponse, CreateDatasetInput, DatasetView, KnowledgeDocumentDetail, KnowledgeDocumentSummary, KnowledgeSearchHit, KnowledgeSearchResponse, RagPipelineProfile } from "@/types/knowledge"

export interface KnowledgeViewProps {
  kbClient: KnowledgeApiClient
  kbV2Client?: KnowledgeV2ApiClient
  kbV3Client?: KnowledgeV3ApiClient
  activeSessionId?: string | null
  datasets: DatasetView[]
  mountedDatasetIds: string[]
  isLocalTarget: boolean
  connected?: boolean
  accessDenied?: boolean
  onReconnect?: () => void
  onRequestAccess?: () => void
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
  onBackToWorkbench?: () => void
  onOpenCommandPalette?: () => void
  isMac?: boolean
  embeddedInPane?: boolean
  onToast: (msg: string) => void
  onZoomImage?: (img: { src: string; name: string }) => void
}

export function KnowledgeView({
  kbClient, kbV2Client, kbV3Client, activeSessionId, datasets, mountedDatasetIds,
  isLocalTarget, connected = true, accessDenied = false, onReconnect, onRequestAccess,
  initialDatasetId, initialDocumentId, initialChunkId, initialRange, onConsumeInitialFocus,
  onRefreshDatasets, onRefreshSettings, onToggleMountDataset, onOpenRagModelsSettings, onAskInChat,
  isMac = false, embeddedInPane = false, onToast, onZoomImage,
}: KnowledgeViewProps) {
  const { t } = useTranslation()
  const treePane = useResizablePane("ai4j-kb-tree-width", 268, 210, 400)
  const drawerPane = useResizablePane("ai4j-kb-drawer-width", 360, 290, 560)
  const [treeOpen, setTreeOpen] = useState(true)

  const [activeDatasetId, setActiveDatasetId] = useState<string | null>(initialDatasetId || null)
  const [activeDocumentId, setActiveDocumentId] = useState<string | null>(initialDocumentId || null)
  const [documentsByDataset, setDocumentsByDataset] = useState<Record<string, KnowledgeDocumentSummary[]>>({})
  const [activeDocDetail, setActiveDocDetail] = useState<KnowledgeDocumentDetail | null>(null)
  const [docLoading, setDocLoading] = useState(false)
  const [loadAccessDenied, setLoadAccessDenied] = useState(false)
  const [canvasTab, setCanvasTab] = useState<DocCanvasTab>(() => (initialChunkId || initialRange ? "slices" : "source"))
  const [rightDrawer, setRightDrawer] = useState<RightDrawerMode>(() => (datasets.length > 0 ? "xray" : "none"))

  // Live preview & X-Ray highlight state
  const [livePreview, setLivePreview] = useState<ChunkPreviewResponse | null>(null)
  const [previewLoading, setPreviewLoading] = useState(false)
  const [highlightedChunkId, setHighlightedChunkId] = useState<string | null>(initialChunkId ?? null)
  const [highlightedRange, setHighlightedRange] = useState<{ start: number; end: number } | null>(initialRange ?? null)
  const [searchResult, setSearchResult] = useState<KnowledgeSearchResponse | null>(null)
  const [searching, setSearching] = useState(false)
  const [xrayQuery, setXrayQuery] = useState<string | null>(null)

  // Async mutations & SSE streams
  const [uploadingDatasetId, setUploadingDatasetId] = useState<string | null>(null)
  const [savingPipeline, setSavingPipeline] = useState(false)
  const [canvasDirty, setCanvasDirty] = useState(false)
  const [evalDirty, setEvalDirty] = useState(false)
  const [pendingDiscardAction, setPendingDiscardAction] = useState<(() => void) | null>(null)
  const previewSeqRef = useRef(0)
  const previewAbortRef = useRef<AbortController | null>(null)
  const deepLinkRef = useRef<{ datasetId: string | null; documentId: string | null }>({
    datasetId: initialDatasetId || null,
    documentId: initialDocumentId || null,
  })
  const datasetsRef = useRef(datasets)
  datasetsRef.current = datasets
  const onToastRef = useRef(onToast)
  onToastRef.current = onToast
  const activeDatasetIdRef = useRef<string | null>(activeDatasetId)
  activeDatasetIdRef.current = activeDatasetId
  const wikiCompileManager = useWikiCompileManager({ kbV3Client, onRefreshDatasets, onToast })

  // Modals
  const [createOpen, setCreateOpen] = useState(false)
  const [linkFolderOpen, setLinkFolderOpen] = useState(false)
  const [connectRemoteOpen, setConnectRemoteOpen] = useState(false)
  const [mcpModalOpen, setMcpModalOpen] = useState(false)
  const [noteDatasetId, setNoteDatasetId] = useState<string | null>(null)
  const [versionCompareTarget, setVersionCompareTarget] = useState<{ datasetId: string; documentId: string; pinnedVersion: number; passageId?: string | null } | null>(null)
  const hiddenUploadRef = useRef<HTMLInputElement | null>(null)

  const activeDataset = useMemo(() => datasets.find((d) => d.id === activeDatasetId) ?? null, [datasets, activeDatasetId])

  const guardUnsaved = (dirty: boolean, action: () => void) => {
    if (dirty) {
      setPendingDiscardAction(() => action)
      return
    }
    action()
  }

  const applySelectDataset = (nextDatasetId: string) => {
    if (nextDatasetId === activeDatasetId) return
    setActiveDatasetId(nextDatasetId)
    setActiveDocumentId(resolveDocumentIdForDatasetSwitch(activeDatasetId, nextDatasetId, activeDocumentId, documentsByDataset))
    setActiveDocDetail(null)
  }

  const handleSelectDataset = (nextDatasetId: string) => {
    if (nextDatasetId === activeDatasetId) return
    guardUnsaved(canvasDirty || evalDirty, () => applySelectDataset(nextDatasetId))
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
      const ds = datasetsRef.current.find((d) => d.id === datasetId)
      if (ds?.scope === "REMOTE") {
        setLoadAccessDenied(false)
        setDocumentsByDataset((prev) => ({ ...prev, [datasetId]: [] }))
        return
      }
      try {
        const docs = await kbClient.listDocuments(datasetId)
        setLoadAccessDenied(false)
        setDocumentsByDataset((prev) => ({ ...prev, [datasetId]: docs }))
        if (activeDatasetIdRef.current === datasetId) {
          setActiveDocumentId((prevDoc) => {
            if (prevDoc && docs.some((d) => d.documentId === prevDoc)) return prevDoc
            return docs[0]?.documentId ?? null
          })
        }
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err)
        if (isKnowledgeAccessDeniedError(err) || /401|forbidden|permission|unauthorized|denied/i.test(msg)) {
          kbClient.purgeCachedContent(datasetId)
          setDocumentsByDataset((prev) => ({ ...prev, [datasetId]: [] }))
          setActiveDocDetail(null)
          setSearchResult((prev) => stripRevokedDatasetFromSearchResult(prev, datasetId))
          setLoadAccessDenied(true)
        }
        onToastRef.current(msg)
      }
    },
    [kbClient],
  )

  const syncManager = useKnowledgeSyncManager({
    kbClient,
    onRefreshDatasets,
    onLoadDocuments: loadDocuments,
    onToast,
  })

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
      .then((detail) => { if (!cancelled) { setLoadAccessDenied(false); setActiveDocDetail(detail) } })
      .catch((err) => {
        if (cancelled) return
        setActiveDocDetail(null)
        if (isKnowledgeAccessDeniedError(err)) {
          kbClient.purgeCachedContent(activeDatasetId, activeDocumentId)
          setLoadAccessDenied(true)
        }
      })
      .finally(() => { if (!cancelled) setDocLoading(false) })
    return () => { cancelled = true }
  }, [canFetchDocDetail, activeDatasetId, activeDocumentId, kbClient])

  const handleCreateDataset = async (input: CreateDatasetInput) => {
    try {
      const created = await kbClient.createDataset(input)
      await onRefreshDatasets()
      applySelectDataset(created.id)
      if (created.linkedFolderPath && canMutateDataset(created)) {
        void syncManager.startSync(created.id)
      }
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
      throw err
    }
  }

  const handleUploadFiles = async (datasetId: string, files: FileList) => {
    setUploadingDatasetId(datasetId)
    try {
      const res = await uploadKnowledgeFilesBatch(
        {
          uploadDocument: (id, payload) => kbClient.uploadDocument(id, payload),
          refreshDatasets: onRefreshDatasets,
          loadDocuments,
        },
        datasetId,
        files,
      )
      if (res.errorMessage) {
        onToast(
          res.uploadedCount > 0
            ? t("knowledge.modals.uploadPartialFailedToast", {
                uploaded: res.uploadedCount,
                total: res.totalCount,
                message: res.errorMessage,
              })
            : res.errorMessage,
        )
      } else if (res.uploadedCount > 0) {
        onToast(t("knowledge.modals.uploadSuccessToast", { count: res.uploadedCount }))
      }
    } finally {
      setUploadingDatasetId(null)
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

  const clearActiveDataset = useCallback(() => {
    setActiveDatasetId(null)
    setActiveDocumentId(null)
    setActiveDocDetail(null)
  }, [])
  const clearActiveDocument = useCallback(() => {
    setActiveDocumentId(null)
    setActiveDocDetail(null)
  }, [])
  const deleteManager = useKnowledgeDelete({
    kbClient,
    activeDatasetId,
    activeDocumentId,
    onClearActiveDataset: clearActiveDataset,
    onClearActiveDocument: clearActiveDocument,
    onRefreshDatasets,
    onLoadDocuments: loadDocuments,
    onToast,
  })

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

  const clearLivePreview = useCallback(() => setLivePreview(null), [])
  const reindexManager = useKnowledgeReindex({
    kbClient,
    activeDatasetId,
    activeDocumentId,
    onRefreshDatasets,
    onLoadDocuments: loadDocuments,
    onSetActiveDocDetail: setActiveDocDetail,
    onClearLivePreview: clearLivePreview,
    onToast,
  })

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
      if (isKnowledgeAccessDeniedError(err)) {
        for (const id of targetIds) kbClient.purgeCachedContent(id)
        setSearchResult(null)
        setActiveDocDetail(null)
        setLoadAccessDenied(true)
      }
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setSearching(false)
    }
  }

  const handleSelectHit = (hit: KnowledgeSearchHit) => {
    const switchingDoc = hit.datasetId !== activeDatasetId || hit.documentId !== activeDocumentId
    guardUnsaved(switchingDoc && canvasDirty, () => {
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
    })
  }

  const v3Actions = useKnowledgeV3Actions({
    kbClient, activeDatasetId, onRefreshDatasets, onLoadDocuments: loadDocuments,
    onSyncDataset: syncManager.startSync, onSelectDataset: applySelectDataset,
    onSetActiveDocumentId: setActiveDocumentId, onSetCanvasTab: setCanvasTab,
    onSetHighlightedChunkId: setHighlightedChunkId, onSetHighlightedRange: setHighlightedRange,
    onSetRightDrawer: setRightDrawer, onSetXrayQuery: setXrayQuery,
    onRunSearch: handleRunSearch, onToast,
  })

  const isMounted = Boolean(activeDataset && mountedDatasetIds.includes(activeDataset.id))
  const firstSyncId = Object.keys(syncManager.syncingByDataset)[0] ?? null
  const activeSyncId = syncManager.isSyncing(activeDatasetId) ? activeDatasetId : firstSyncId
  const activeSyncProgress = syncManager.getProgress(activeSyncId)

  return (
    <div className="flex h-full min-h-0 w-full overflow-hidden bg-[var(--ai4j-surface-0)]">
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

      {/* D29: In-stage collapsible KnowledgeTreeSidebar (no Back-to-Workbench; main LeftSidebar stays persistent) */}
      {treeOpen ? (
        <>
          <div className="flex h-full min-h-0 shrink-0 flex-col">
            <div className="min-h-0 flex-1 overflow-hidden">
              <KnowledgeTreeSidebar
                width={treePane.size} embeddedInPane={embeddedInPane} datasets={datasets} activeDatasetId={activeDatasetId} activeDocumentId={activeDocumentId}
                documentsByDataset={documentsByDataset} syncingDatasetId={activeSyncId} syncingByDataset={syncManager.syncingByDataset}
                uploadingDatasetId={uploadingDatasetId} onSelectDataset={handleSelectDataset}
                onSelectDocument={(dsId, docId) => {
                  if (dsId === activeDatasetId && docId === activeDocumentId) return
                  guardUnsaved(canvasDirty || (dsId !== activeDatasetId && evalDirty), () => {
                    setActiveDatasetId(dsId); setActiveDocumentId(docId); setHighlightedChunkId(null); setHighlightedRange(null)
                  })
                }}
                onOpenCreateDataset={() => setCreateOpen(true)} onOpenLinkFolder={() => setLinkFolderOpen(true)}
                onOpenCreateNote={(dsId) => setNoteDatasetId(dsId)} onOpenConnectRemote={() => setConnectRemoteOpen(true)}
                onUploadFiles={(dsId, files) => void handleUploadFiles(dsId, files)}
                onSyncDataset={(dsId) => void syncManager.startSync(dsId)} onCancelSyncDataset={syncManager.cancelSync}
                onRequestDeleteDataset={(ds) => deleteManager.requestDelete({ kind: "dataset", dataset: ds })}
                onRequestDeleteDocument={(ds, doc) => deleteManager.requestDelete({ kind: "document", dataset: ds, doc })}
              />
            </div>
            <button
              type="button" data-testid="knowledge-tree-toggle" onClick={() => setTreeOpen(false)}
              aria-label={t("sidebar.collapseSidebar")} title={t("sidebar.collapseSidebar")}
              className="flex h-8 shrink-0 items-center justify-center gap-1.5 border-t border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <PanelLeftClose className="h-3.5 w-3.5" /><span>{t("sidebar.collapseSidebar")}</span>
            </button>
          </div>
          <ResizeHandle direction="horizontal" edge="grow-right" currentSize={treePane.size} minSize={210} maxSize={400} onResize={treePane.setSize} onReset={treePane.resetSize} />
        </>
      ) : (
        <div className="flex h-full w-9 shrink-0 flex-col items-center border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] py-2.5">
          <button
            type="button" data-testid="knowledge-tree-toggle" onClick={() => setTreeOpen(true)}
            aria-label={t("sidebar.expandSidebar")} title={t("sidebar.expandSidebar")}
            className="flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <PanelLeftOpen className="h-4 w-4" />
          </button>
        </div>
      )}

      {/* Right Contextual Header + Canvas + Right Drawer */}
      <div className="flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        <KnowledgeHeaderBar
          activeDataset={activeDataset} isMounted={isMounted} rightDrawer={rightDrawer} syncingDatasetId={activeSyncId}
          syncProgress={activeSyncProgress} syncingByDataset={syncManager.syncingByDataset} kbV3Client={kbV3Client} isMac={isMac} embeddedInPane={embeddedInPane}
          onToggleMount={(id) => void onToggleMountDataset(id)} onToggleAutoMountWorkspace={(ds) => void v3Actions.handleToggleAutoMountWorkspace(ds)}
          onRequestReindex={(ds) => reindexManager.requestReindex(ds.profile)} onCancelSync={syncManager.cancelSync}
          onRefreshDatasets={onRefreshDatasets} onRefreshSettings={onRefreshSettings} onOpenRagModelsSettings={onOpenRagModelsSettings}
          onToggleDrawer={(target) => {
            const next = rightDrawer === target ? "none" : target
            guardUnsaved(rightDrawer === "autotune" && next !== "autotune" && evalDirty, () => setRightDrawer(next))
          }}
          onOpenMcpModal={kbV2Client ? () => setMcpModalOpen(true) : undefined} onToast={onToast}
        />

        <div className="flex min-h-0 flex-1 overflow-hidden">
          <KnowledgeDocCanvas
            dataset={activeDataset} document={activeDocDetail} loading={docLoading} activeTab={canvasTab} onTabChange={setCanvasTab}
            livePreview={livePreview} previewLoading={previewLoading} highlightedChunkId={highlightedChunkId} highlightedRange={highlightedRange}
            kbClient={kbClient} kbV3Client={kbV3Client} wikiCompileManager={wikiCompileManager} isLocalTarget={isLocalTarget}
            connected={connected} accessDenied={Boolean(accessDenied || loadAccessDenied)}
            onReconnect={onReconnect ?? (() => void onRefreshDatasets())}
            onRequestAccess={onRequestAccess ?? (() => onToast(t("knowledge.empty.noPermToast")))}
            onOpenSearchTest={() => setRightDrawer("xray")}
            resolveMediaUrl={(url) => kbClient.resolveMediaUrl(url)} onSaveInlineNote={handleSaveInlineNote}
            onOpenCreateNote={() => activeDatasetId && setNoteDatasetId(activeDatasetId)} onTriggerUpload={() => hiddenUploadRef.current?.click()}
            onOpenCreateDataset={() => setCreateOpen(true)} onOpenLinkFolder={() => setLinkFolderOpen(true)}
            onDropAutoCreate={v3Actions.handleDropAutoCreate} onNativeLocalDrop={v3Actions.handleNativeLocalPathsDrop}
            onJumpToWikiSource={v3Actions.handleJumpToWikiSource} onTestStarterQuestion={v3Actions.handleTestStarterQuestion}
            onAskStarterInChat={onAskInChat ? (q) => onAskInChat(activeDatasetId, q) : undefined}
            onRefreshDatasets={onRefreshDatasets} onDirtyChange={setCanvasDirty} onToast={onToast} onZoomImage={onZoomImage}
            onOpenVersionCompare={(dsId, docId, ver) => setVersionCompareTarget({ datasetId: dsId, documentId: docId, pinnedVersion: ver })}
          />

          <KnowledgeRightDrawerHost
            rightDrawer={rightDrawer} width={drawerPane.size} onResize={drawerPane.setSize} onResetSize={drawerPane.resetSize}
            activeDataset={activeDataset} allDatasetIds={datasets.map((d) => d.id)} selectedHitChunkId={highlightedChunkId}
            searching={searching} searchResult={searchResult} externalXrayQuery={xrayQuery} previewLoading={previewLoading}
            savingPipeline={savingPipeline} kbV2Client={kbV2Client} resolveMediaUrl={(url) => kbClient.resolveMediaUrl(url)}
            onRunSearch={handleRunSearch} onSelectHit={handleSelectHit} onPreviewPipeline={(draft) => void handlePreviewPipeline(draft)}
            onApplyHotProfile={handleApplyHotProfile} onRequestShadowReindex={(draft) => reindexManager.requestReindex(draft)}
            onRefreshDatasets={onRefreshDatasets} onOpenAutoTune={() => setRightDrawer("autotune")}
            onEvalDirtyChange={setEvalDirty} onToast={onToast} onClose={() => setRightDrawer("none")}
          />
        </div>
      </div>

      <KnowledgeModalsHost
        createOpen={createOpen} onCreateOpenChange={setCreateOpen} linkFolderOpen={linkFolderOpen} onLinkFolderOpenChange={setLinkFolderOpen}
        isLocalTarget={isLocalTarget} browseDirectory={(p) => kbClient.browseDirectory(p)} onCreateDataset={handleCreateDataset}
        noteOpen={noteDatasetId !== null} onNoteOpenChange={(open) => !open && setNoteDatasetId(null)} onCreateNote={handleCreateNote}
        connectRemoteOpen={connectRemoteOpen} onConnectRemoteOpenChange={setConnectRemoteOpen}
        deleteManager={deleteManager} reindexManager={reindexManager} reindexDocCount={activeDataset?.documentCount ?? 0}
        unsavedOpen={pendingDiscardAction !== null} onStayUnsaved={() => setPendingDiscardAction(null)}
        onDiscardUnsaved={() => { const next = pendingDiscardAction; setPendingDiscardAction(null); setCanvasDirty(false); setEvalDirty(false); next?.() }}
        kbV2Client={kbV2Client} mcpModalOpen={mcpModalOpen} onMcpModalOpenChange={setMcpModalOpen} activeSessionId={activeSessionId} onToast={onToast}
      />

      {versionCompareTarget && (
        <KnowledgeVersionCompareDialog
          open
          onOpenChange={(open) => { if (!open) setVersionCompareTarget(null) }}
          kbClient={kbClient}
          datasetId={versionCompareTarget.datasetId}
          documentId={versionCompareTarget.documentId}
          pinnedVersion={versionCompareTarget.pinnedVersion}
          passageId={versionCompareTarget.passageId ?? null}
        />
      )}
    </div>
  )
}
