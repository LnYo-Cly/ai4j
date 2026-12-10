import { useCallback } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { DocCanvasTab } from "@/components/knowledge/KnowledgeDocCanvas"
import type { RightDrawerMode } from "@/components/knowledge/KnowledgeHeaderBar"
import type { WikiSourceJumpTarget } from "@/components/knowledge/KnowledgeWikiMarkdown"
import type { DroppedKnowledgeFile } from "@/components/knowledge/KnowledgeZeroFrictionWelcome"
import { runWithToast, useLatestRef } from "@/hooks/hookUtils"
import { buildFileUploadPayload, createLinkedFolderDataset, formatPathReasons, uploadItemsToDataset } from "@/hooks/useKnowledgeSyncManager"
import { analyzeDroppedKnowledgeFiles, type DropAnalysisResult } from "@/lib/knowledgeV3Utils"
import { classifyInspectedLocalPaths } from "@/lib/tauriDragDrop"
import type { DatasetView } from "@/types/knowledge"

export function useKnowledgeV3Actions(opts: {
  kbClient: KnowledgeApiClient, activeDatasetId: string | null, onRefreshDatasets: () => Promise<void>
  onLoadDocuments: (datasetId: string) => Promise<void>, onSyncDataset?: (datasetId: string) => Promise<void>
  onSelectDataset: (datasetId: string) => void, onSetActiveDocumentId: (docId: string | null) => void
  onSetCanvasTab: (tab: DocCanvasTab) => void, onSetHighlightedChunkId?: (chunkId: string | null) => void
  onSetHighlightedRange: (range: { start: number, end: number } | null) => void
  onSetRightDrawer: (mode: RightDrawerMode) => void, onSetXrayQuery: (query: string) => void
  onRunSearch: (query: string, scope: "current" | "all", topK: number) => Promise<void>, onToast: (msg: string) => void
}) {
  const { t } = useTranslation()
  const latest = useLatestRef({ ...opts, t })

  const createAndUpload = useCallback(async <T,>(
    analysis: DropAnalysisResult, items: T[], uploadOne: (datasetId: string, item: T) => Promise<unknown>, alwaysRefresh: boolean,
  ) => {
    const cur = latest.current
    const syncUi = async (dsId: string, count: number) => {
      await cur.onRefreshDatasets().catch(() => {})
      cur.onSelectDataset(dsId)
      if (count > 0) await cur.onLoadDocuments(dsId).catch(() => {})
    }
    const { datasetId, datasetName, uploadedCount } = await uploadItemsToDataset({
      kbClient: cur.kbClient, items, analysis, uploadOne,
      onPartialError: !alwaysRefresh ? async (dsId, count) => { if (count > 0) await syncUi(dsId, count) } : undefined,
      onFinally: alwaysRefresh ? syncUi : undefined,
    })
    cur.onToast(cur.t("knowledgeV3.welcome.indexedIntoDatasetToast", { count: uploadedCount, name: datasetName }))
    return datasetId
  }, [latest])

  const handleDropAutoCreate = useCallback(async (files: DroppedKnowledgeFile[], analysis: DropAnalysisResult) => {
    await createAndUpload(analysis, files, async (dsId, item) =>
      latest.current.kbClient.uploadDocument(dsId, await buildFileUploadPayload(item.file, undefined, item.relativePath || item.file.name)), true)
  }, [createAndUpload, latest])
  const handleNativeLocalPathsDrop = useCallback(async (paths: string[]) => {
    if (!paths.length) return
    const cur = latest.current
    const { directories, supportedFiles, unsupported } = classifyInspectedLocalPaths(await cur.kbClient.inspectLocalPaths(paths))
    if (!directories.length && !supportedFiles.length) {
      const reasons = formatPathReasons(unsupported, 3)
      throw new Error(reasons ? cur.t("knowledgeV3.welcome.unsupportedPathsNotice", { count: unsupported.length, reasons }) : cur.t("knowledgeV3.welcome.noSupportedFilesError"))
    }
    let lastSelectedId: string | null = null
    for (const dir of directories) {
      const created = await createLinkedFolderDataset(cur.kbClient, dir)
      lastSelectedId = created.id
      cur.onToast(cur.t("knowledgeV3.welcome.linkedFolderToast", { name: created.name }))
      if (cur.onSyncDataset) void cur.onSyncDataset(created.id)
    }
    if (supportedFiles.length > 0) {
      const analysis = analyzeDroppedKnowledgeFiles(supportedFiles.map((item) => ({ name: item.name })))
      lastSelectedId = await createAndUpload(analysis, supportedFiles, (dsId, f) =>
        cur.kbClient.uploadDocument(dsId, { fileName: f.name, title: f.name, localFilePath: f.path }), false)
    }
    if (unsupported.length > 0) cur.onToast(cur.t("knowledgeV3.welcome.unsupportedPathsNotice", { count: unsupported.length, reasons: formatPathReasons(unsupported, 2) }))
    await cur.onRefreshDatasets()
    if (lastSelectedId) {
      cur.onSelectDataset(lastSelectedId)
      await cur.onLoadDocuments(lastSelectedId)
    }
  }, [createAndUpload, latest])
  const handleToggleAutoMountWorkspace = useCallback(async (dataset: DatasetView) => {
    const cur = latest.current
    const next = !dataset.autoMountWorkspace
    await runWithToast(async () => {
      await cur.kbClient.updateDataset(dataset.id, { autoMountWorkspace: next })
      await cur.onRefreshDatasets()
      cur.onToast(cur.t(next ? "knowledgeV3.modes.autoMountUpdatedOn" : "knowledgeV3.modes.autoMountUpdatedOff", { name: dataset.name }))
    }, cur.onToast)
  }, [latest])
  const handleJumpToWikiSource = useCallback((target: WikiSourceJumpTarget) => {
    if (!target.documentId) return
    const { onSetActiveDocumentId, onSetHighlightedChunkId, onSetHighlightedRange, onSetCanvasTab } = latest.current
    onSetActiveDocumentId(target.documentId)
    onSetHighlightedChunkId?.(null)
    const hasRange = typeof target.startOffset === "number" && typeof target.endOffset === "number" && target.endOffset > target.startOffset
    onSetHighlightedRange(hasRange ? { start: target.startOffset!, end: target.endOffset! } : null)
    onSetCanvasTab(hasRange ? "slices" : "source")
  }, [latest])
  const handleTestStarterQuestion = useCallback((question: string) => {
    const clean = question.trim()
    if (!clean) return
    const cur = latest.current
    cur.onSetRightDrawer("xray")
    cur.onSetXrayQuery(clean)
    void cur.onRunSearch(clean, cur.activeDatasetId ? "current" : "all", 6)
  }, [latest])
  return { handleDropAutoCreate, handleNativeLocalPathsDrop, handleToggleAutoMountWorkspace, handleJumpToWikiSource, handleTestStarterQuestion }
}
