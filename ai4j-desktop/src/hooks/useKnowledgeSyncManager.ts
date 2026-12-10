import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { isAbortError, toErrMsg, useLatestRef } from "@/hooks/hookUtils"
import { executeShadowReindex, fileToBase64 } from "@/lib/knowledgeUtils"
import type { DropAnalysisResult } from "@/lib/knowledgeV3Utils"
import type { DatasetView, InspectedLocalPathItem, KnowledgeDocumentDetail, KnowledgeDocumentSummary, KnowledgeProgressEvent, RagPipelineProfile } from "@/types/knowledge"

export interface UploadKnowledgeBatchDeps {
  uploadDocument: (datasetId: string, payload: { fileName: string, title: string, contentBase64: string, mimeType?: string }) => Promise<unknown>
  refreshDatasets: () => Promise<void>, loadDocuments: (datasetId: string) => Promise<void>, readFileBase64?: (file: File) => Promise<string>
}
export interface UploadKnowledgeBatchResult { uploadedCount: number, totalCount: number, errorMessage: string | null }
export interface KnowledgeSyncManager {
  syncingByDataset: Record<string, KnowledgeProgressEvent | null>, isSyncing: (datasetId: string | null | undefined) => boolean
  getProgress: (datasetId: string | null | undefined) => KnowledgeProgressEvent | null
  startSync: (datasetId: string) => Promise<void>, cancelSync: (datasetId: string) => void
}
export type KnowledgeDeleteItem = { kind: "dataset", dataset: DatasetView } | { kind: "document", dataset: DatasetView, doc: KnowledgeDocumentSummary }

export const formatPathReasons = (items: Array<{ reason?: string | null, name?: string | null, path?: string | null }>, max: number) =>
  items.map((item) => item.reason || item.name || item.path).filter(Boolean).slice(0, max).join("; ")
export const createLinkedFolderDataset = (kbClient: Pick<KnowledgeApiClient, "createDataset">, dir: InspectedLocalPathItem) =>
  kbClient.createDataset({
    name: dir.name || "Linked Folder", scope: "PERSONAL", sourceType: "LINKED_FOLDER",
    linkedFolderPath: dir.path, preset: dir.isObsidianVault ? "TECH_DOC" : "AUTO_ROUTING", autoSync: true,
  })
export const buildFileUploadPayload = async (file: File, encode = fileToBase64, fileName?: string) => ({
  fileName: fileName || file.name, title: file.name, contentBase64: await encode(file), mimeType: file.type || undefined,
})

async function safeRefreshAndLoad(refresh: () => Promise<void>, load: (id: string) => Promise<void>, dsId: string) {
  await refresh().catch(() => {})
  await load(dsId).catch(() => {})
}

export async function uploadItemsToDataset<T>(opts: {
  kbClient?: Pick<KnowledgeApiClient, "createDataset">, items: T[], uploadOne: (datasetId: string, item: T) => Promise<unknown>
  targetDataset?: { id: string, name: string } | null, analysis?: DropAnalysisResult
  onPartialError?: (datasetId: string, uploadedCount: number) => Promise<void>
  onFinally?: (datasetId: string, uploadedCount: number) => Promise<void>
}): Promise<{ datasetId: string, datasetName: string, uploadedCount: number }> {
  let [datasetId, datasetName] = [opts.targetDataset?.id ?? "", opts.targetDataset?.name ?? ""]
  if (!datasetId && opts.kbClient) {
    const created = await opts.kbClient.createDataset({
      name: opts.analysis?.suggestedDatasetName || "Knowledge", scope: "PERSONAL", sourceType: "UPLOAD", preset: opts.analysis?.recommendedPreset,
    })
    datasetId = created.id
    datasetName = created.name
  }
  let uploadedCount = 0
  try {
    for (const item of opts.items) {
      await opts.uploadOne(datasetId, item)
      uploadedCount += 1
    }
  } catch (err) {
    await opts.onPartialError?.(datasetId, uploadedCount)
    throw err
  } finally { await opts.onFinally?.(datasetId, uploadedCount) }
  return { datasetId, datasetName, uploadedCount }
}

export async function uploadKnowledgeFilesBatch(deps: UploadKnowledgeBatchDeps, datasetId: string, files: ArrayLike<File>): Promise<UploadKnowledgeBatchResult> {
  const list = Array.from(files)
  let uploadedCount = 0
  try {
    await uploadItemsToDataset({
      items: list, targetDataset: { id: datasetId, name: "" },
      uploadOne: async (dsId, file) => deps.uploadDocument(dsId, await buildFileUploadPayload(file, deps.readFileBase64 ?? fileToBase64)),
      onFinally: async (dsId, count) => {
        uploadedCount = count
        if (count > 0) await safeRefreshAndLoad(deps.refreshDatasets, deps.loadDocuments, dsId)
      },
    })
    return { uploadedCount, totalCount: list.length, errorMessage: null }
  } catch (err) { return { uploadedCount, totalCount: list.length, errorMessage: toErrMsg(err) } }
}

function useModalActionState<T>() {
  const [state, set] = useState<{ target: T | null, busy: boolean, error: string | null }>({ target: null, busy: false, error: null })
  const open = useCallback((target: T) => set({ target, busy: false, error: null }), [])
  const close = useCallback(() => set((s) => ({ ...s, target: null, error: null })), [])
  const fail = useCallback((error: string, onToast: (m: string) => void) => {
    set((s) => ({ ...s, error }))
    onToast(error)
  }, [])
  const setBusy = useCallback((busy: boolean) => set((s) => ({ ...s, busy, ...(busy ? { error: null } : {}) })), [])
  return { ...state, open, close, fail, setBusy }
}

export function useKnowledgeSyncManager(opts: {
  kbClient: Pick<KnowledgeApiClient, "syncDatasetStream">, onRefreshDatasets: () => Promise<void>
  onLoadDocuments: (datasetId: string) => Promise<void>, onToast: (msg: string) => void
}): KnowledgeSyncManager {
  const { t } = useTranslation()
  const [syncingByDataset, setSyncingByDataset] = useState<Record<string, KnowledgeProgressEvent | null>>({})
  const controllersRef = useRef<Map<string, AbortController>>(new Map())
  const depsRef = useLatestRef({ ...opts, t })
  useEffect(() => {
    const map = controllersRef.current
    return () => {
      for (const ctrl of map.values()) ctrl.abort()
      map.clear()
    }
  }, [])
  const startSync = useCallback(async (datasetId: string) => {
    if (!datasetId || controllersRef.current.has(datasetId)) return
    const ctrl = new AbortController()
    controllersRef.current.set(datasetId, ctrl)
    setSyncingByDataset((prev) => ({ ...prev, [datasetId]: null }))
    try {
      await depsRef.current.kbClient.syncDatasetStream(datasetId, (ev) => {
        if (controllersRef.current.get(datasetId) === ctrl && !ctrl.signal.aborted) {
          setSyncingByDataset((prev) => (datasetId in prev ? { ...prev, [datasetId]: ev } : prev))
        }
      }, ctrl.signal)
      await depsRef.current.onRefreshDatasets()
      await depsRef.current.onLoadDocuments(datasetId)
    } catch (err) {
      if (isAbortError(err, ctrl.signal)) {
        await safeRefreshAndLoad(depsRef.current.onRefreshDatasets, depsRef.current.onLoadDocuments, datasetId)
        depsRef.current.onToast(depsRef.current.t("knowledge.modals.syncCancelled"))
      } else depsRef.current.onToast(toErrMsg(err))
    } finally {
      if (controllersRef.current.get(datasetId) === ctrl) controllersRef.current.delete(datasetId)
      setSyncingByDataset((prev) => {
        if (!(datasetId in prev)) return prev
        const { [datasetId]: _removed, ...rest } = prev
        return rest
      })
    }
  }, [depsRef])
  const cancelSync = useCallback((datasetId: string) => controllersRef.current.get(datasetId)?.abort(), [])
  const isSyncing = useCallback((id: string | null | undefined) => Boolean(id && id in syncingByDataset), [syncingByDataset])
  const getProgress = useCallback((id: string | null | undefined) => (id && id in syncingByDataset ? syncingByDataset[id] ?? null : null), [syncingByDataset])
  return { syncingByDataset, isSyncing, getProgress, startSync, cancelSync }
}

export function useKnowledgeReindex(opts: {
  kbClient: Pick<KnowledgeApiClient, "updateDataset" | "reindexDatasetStream" | "getDocumentDetail">
  activeDatasetId: string | null, activeDocumentId: string | null
  onRefreshDatasets: () => Promise<void>, onLoadDocuments: (datasetId: string) => Promise<void>
  onSetActiveDocDetail: (detail: KnowledgeDocumentDetail) => void, onClearLivePreview: () => void, onToast: (msg: string) => void
}) {
  const { t } = useTranslation()
  const latest = useLatestRef({ ...opts, t })
  const modal = useModalActionState<RagPipelineProfile>()
  const [progress, setProgress] = useState<KnowledgeProgressEvent | null>(null)
  const abortRef = useRef<AbortController | null>(null)
  useEffect(() => () => { abortRef.current?.abort() }, [])
  const handleOpenChange = useCallback((open: boolean) => { if (!open) modal.close() }, [modal.close])
  const confirmReindex = useCallback(async () => {
    const cur = latest.current
    if (!cur.activeDatasetId || !modal.target) return
    modal.setBusy(true)
    setProgress(null)
    const ctrl = new AbortController()
    abortRef.current = ctrl
    try {
      const dsId = cur.activeDatasetId
      const outcome = await executeShadowReindex({
        updateDataset: (id, patch) => cur.kbClient.updateDataset(id, patch),
        reindexDatasetStream: (id, onProg, sig) => cur.kbClient.reindexDatasetStream(id, onProg, sig),
        refreshDatasets: cur.onRefreshDatasets, refreshDocuments: cur.onLoadDocuments,
        refreshActiveDoc: cur.activeDocumentId ? async () => cur.onSetActiveDocDetail(await cur.kbClient.getDocumentDetail(dsId, cur.activeDocumentId!)) : undefined,
      }, dsId, modal.target, setProgress, ctrl.signal)
      if (outcome.status === "completed") {
        cur.onClearLivePreview()
        modal.close()
      } else modal.fail(outcome.status === "cancelled" ? cur.t("knowledge.modals.reindexCancelled") : outcome.message, cur.onToast)
    } finally {
      modal.setBusy(false)
      setProgress(null)
      abortRef.current = null
    }
  }, [latest, modal.close, modal.fail, modal.setBusy, modal.target])
  const cancelReindex = useCallback(() => { abortRef.current?.abort() }, [])
  return { open: modal.target !== null, reindexing: modal.busy, progress, error: modal.error, requestReindex: modal.open, handleOpenChange, confirmReindex, cancelReindex }
}

export function useKnowledgeDelete(opts: {
  kbClient: Pick<KnowledgeApiClient, "deleteDataset" | "deleteDocument">
  activeDatasetId: string | null, activeDocumentId: string | null
  onClearActiveDataset: () => void, onClearActiveDocument: () => void
  onRefreshDatasets: () => Promise<void>, onLoadDocuments: (datasetId: string) => Promise<void>, onToast: (msg: string) => void
}) {
  const latest = useLatestRef(opts)
  const modal = useModalActionState<KnowledgeDeleteItem>()
  const confirmDelete = useCallback(async () => {
    const target = modal.target
    if (!target) return
    const cur = latest.current
    modal.setBusy(true)
    try {
      if (target.kind === "dataset") {
        await cur.kbClient.deleteDataset(target.dataset.id)
        if (cur.activeDatasetId === target.dataset.id) cur.onClearActiveDataset()
      } else {
        await cur.kbClient.deleteDocument(target.dataset.id, target.doc.documentId)
        if (cur.activeDocumentId === target.doc.documentId) cur.onClearActiveDocument()
      }
      await cur.onRefreshDatasets()
      if (target.kind === "document") await cur.onLoadDocuments(target.dataset.id)
      modal.close()
    } catch (err) { modal.fail(toErrMsg(err), cur.onToast) } finally { modal.setBusy(false) }
  }, [latest, modal.close, modal.fail, modal.setBusy, modal.target])
  return { target: modal.target, error: modal.error, deleting: modal.busy, requestDelete: modal.open, closeDelete: modal.close, confirmDelete }
}
