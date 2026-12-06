import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { executeShadowReindex, fileToBase64 } from "@/lib/knowledgeUtils"
import type {
  DatasetView,
  KnowledgeDocumentDetail,
  KnowledgeDocumentSummary,
  KnowledgeProgressEvent,
  RagPipelineProfile,
} from "@/types/knowledge"

export interface UploadKnowledgeBatchDeps {
  uploadDocument: (
    datasetId: string,
    payload: {
      fileName: string
      title: string
      contentBase64: string
      mimeType?: string
    },
  ) => Promise<unknown>
  refreshDatasets: () => Promise<void>
  loadDocuments: (datasetId: string) => Promise<void>
  readFileBase64?: (file: File) => Promise<string>
}

export interface UploadKnowledgeBatchResult {
  uploadedCount: number
  totalCount: number
  errorMessage: string | null
}

/**
 * Uploads multiple files sequentially and ALWAYS refreshes dataset/document listings
 * when at least one file succeeded before a later file failed (prevents stale counts).
 */
export async function uploadKnowledgeFilesBatch(
  deps: UploadKnowledgeBatchDeps,
  datasetId: string,
  files: ArrayLike<File>,
): Promise<UploadKnowledgeBatchResult> {
  const totalCount = files.length
  const encode = deps.readFileBase64 ?? fileToBase64
  let uploadedCount = 0
  let errorMessage: string | null = null

  try {
    for (let i = 0; i < totalCount; i++) {
      const file = files[i]
      const base64 = await encode(file)
      await deps.uploadDocument(datasetId, {
        fileName: file.name,
        title: file.name,
        contentBase64: base64,
        mimeType: file.type || undefined,
      })
      uploadedCount += 1
    }
  } catch (err) {
    errorMessage = err instanceof Error ? err.message : String(err)
  } finally {
    if (uploadedCount > 0) {
      await deps.refreshDatasets().catch(() => {})
      await deps.loadDocuments(datasetId).catch(() => {})
    }
  }

  return { uploadedCount, totalCount, errorMessage }
}

export interface KnowledgeSyncManager {
  syncingByDataset: Record<string, KnowledgeProgressEvent | null>
  isSyncing: (datasetId: string | null | undefined) => boolean
  getProgress: (datasetId: string | null | undefined) => KnowledgeProgressEvent | null
  startSync: (datasetId: string) => Promise<void>
  cancelSync: (datasetId: string) => void
}

export function useKnowledgeSyncManager({
  kbClient,
  onRefreshDatasets,
  onLoadDocuments,
  onToast,
}: {
  kbClient: Pick<KnowledgeApiClient, "syncDatasetStream">
  onRefreshDatasets: () => Promise<void>
  onLoadDocuments: (datasetId: string) => Promise<void>
  onToast: (msg: string) => void
}): KnowledgeSyncManager {
  const { t } = useTranslation()
  const [syncingByDataset, setSyncingByDataset] = useState<
    Record<string, KnowledgeProgressEvent | null>
  >({})
  const controllersRef = useRef<Map<string, AbortController>>(new Map())
  const depsRef = useRef({ kbClient, onRefreshDatasets, onLoadDocuments, onToast, t })
  depsRef.current = { kbClient, onRefreshDatasets, onLoadDocuments, onToast, t }

  useEffect(() => {
    const map = controllersRef.current
    return () => {
      for (const ctrl of map.values()) {
        ctrl.abort()
      }
      map.clear()
    }
  }, [])

  const startSync = useCallback(async (datasetId: string) => {
    if (!datasetId || controllersRef.current.has(datasetId)) return
    const ctrl = new AbortController()
    controllersRef.current.set(datasetId, ctrl)
    setSyncingByDataset((prev) => ({ ...prev, [datasetId]: null }))
    try {
      await depsRef.current.kbClient.syncDatasetStream(
        datasetId,
        (ev) => {
          if (controllersRef.current.get(datasetId) !== ctrl || ctrl.signal.aborted) return
          setSyncingByDataset((prev) =>
            datasetId in prev ? { ...prev, [datasetId]: ev } : prev,
          )
        },
        ctrl.signal,
      )
      await depsRef.current.onRefreshDatasets()
      await depsRef.current.onLoadDocuments(datasetId)
    } catch (err) {
      const isAbort =
        ctrl.signal.aborted ||
        (typeof err === "object" && err !== null && (err as { name?: string }).name === "AbortError")
      if (isAbort) {
        await depsRef.current.onRefreshDatasets().catch(() => {})
        await depsRef.current.onLoadDocuments(datasetId).catch(() => {})
        depsRef.current.onToast(depsRef.current.t("knowledge.modals.syncCancelled"))
      } else {
        depsRef.current.onToast(err instanceof Error ? err.message : String(err))
      }
    } finally {
      if (controllersRef.current.get(datasetId) === ctrl) {
        controllersRef.current.delete(datasetId)
      }
      setSyncingByDataset((prev) => {
        if (!(datasetId in prev)) return prev
        const next = { ...prev }
        delete next[datasetId]
        return next
      })
    }
  }, [])

  const cancelSync = useCallback((datasetId: string) => {
    const ctrl = controllersRef.current.get(datasetId)
    if (ctrl) {
      ctrl.abort()
    }
  }, [])

  const isSyncing = useCallback(
    (datasetId: string | null | undefined) => Boolean(datasetId && datasetId in syncingByDataset),
    [syncingByDataset],
  )

  const getProgress = useCallback(
    (datasetId: string | null | undefined) =>
      datasetId && datasetId in syncingByDataset ? syncingByDataset[datasetId] ?? null : null,
    [syncingByDataset],
  )

  return {
    syncingByDataset,
    isSyncing,
    getProgress,
    startSync,
    cancelSync,
  }
}

export function useKnowledgeReindex({
  kbClient,
  activeDatasetId,
  activeDocumentId,
  onRefreshDatasets,
  onLoadDocuments,
  onSetActiveDocDetail,
  onClearLivePreview,
  onToast,
}: {
  kbClient: Pick<KnowledgeApiClient, "updateDataset" | "reindexDatasetStream" | "getDocumentDetail">
  activeDatasetId: string | null
  activeDocumentId: string | null
  onRefreshDatasets: () => Promise<void>
  onLoadDocuments: (datasetId: string) => Promise<void>
  onSetActiveDocDetail: (detail: KnowledgeDocumentDetail) => void
  onClearLivePreview: () => void
  onToast: (msg: string) => void
}) {
  const { t } = useTranslation()
  const [pendingProfile, setPendingProfile] = useState<RagPipelineProfile | null>(null)
  const [reindexing, setReindexing] = useState(false)
  const [progress, setProgress] = useState<KnowledgeProgressEvent | null>(null)
  const [error, setError] = useState<string | null>(null)
  const abortRef = useRef<AbortController | null>(null)

  useEffect(() => () => { abortRef.current?.abort() }, [])

  const requestReindex = useCallback((profile: RagPipelineProfile) => {
    setError(null)
    setPendingProfile(profile)
  }, [])

  const handleOpenChange = useCallback((open: boolean) => {
    if (!open) {
      setPendingProfile(null)
      setError(null)
    }
  }, [])

  const confirmReindex = useCallback(async () => {
    if (!activeDatasetId || !pendingProfile) return
    setReindexing(true)
    setProgress(null)
    setError(null)
    const ctrl = new AbortController()
    abortRef.current = ctrl
    try {
      const outcome = await executeShadowReindex(
        {
          updateDataset: (id, patch) => kbClient.updateDataset(id, patch),
          reindexDatasetStream: (id, onProg, sig) => kbClient.reindexDatasetStream(id, onProg, sig),
          refreshDatasets: onRefreshDatasets,
          refreshDocuments: onLoadDocuments,
          refreshActiveDoc: activeDocumentId
            ? async () => {
                const refreshed = await kbClient.getDocumentDetail(activeDatasetId, activeDocumentId)
                onSetActiveDocDetail(refreshed)
              }
            : undefined,
        },
        activeDatasetId,
        pendingProfile,
        (ev) => setProgress(ev),
        ctrl.signal,
      )
      if (outcome.status === "completed") {
        onClearLivePreview()
        setPendingProfile(null)
      } else if (outcome.status === "cancelled") {
        const msg = t("knowledge.modals.reindexCancelled")
        setError(msg)
        onToast(msg)
      } else {
        setError(outcome.message)
        onToast(outcome.message)
      }
    } finally {
      setReindexing(false)
      setProgress(null)
      abortRef.current = null
    }
  }, [
    activeDatasetId,
    activeDocumentId,
    kbClient,
    onClearLivePreview,
    onLoadDocuments,
    onRefreshDatasets,
    onSetActiveDocDetail,
    onToast,
    pendingProfile,
    t,
  ])

  const cancelReindex = useCallback(() => {
    abortRef.current?.abort()
  }, [])

  return {
    open: pendingProfile !== null,
    reindexing,
    progress,
    error,
    requestReindex,
    handleOpenChange,
    confirmReindex,
    cancelReindex,
  }
}

export type KnowledgeDeleteItem =
  | { kind: "dataset"; dataset: DatasetView }
  | { kind: "document"; dataset: DatasetView; doc: KnowledgeDocumentSummary }

export function useKnowledgeDelete({
  kbClient,
  activeDatasetId,
  activeDocumentId,
  onClearActiveDataset,
  onClearActiveDocument,
  onRefreshDatasets,
  onLoadDocuments,
  onToast,
}: {
  kbClient: Pick<KnowledgeApiClient, "deleteDataset" | "deleteDocument">
  activeDatasetId: string | null
  activeDocumentId: string | null
  onClearActiveDataset: () => void
  onClearActiveDocument: () => void
  onRefreshDatasets: () => Promise<void>
  onLoadDocuments: (datasetId: string) => Promise<void>
  onToast: (msg: string) => void
}) {
  const [target, setTarget] = useState<KnowledgeDeleteItem | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [deleting, setDeleting] = useState(false)

  const requestDelete = useCallback((item: KnowledgeDeleteItem) => {
    setError(null)
    setTarget(item)
  }, [])

  const closeDelete = useCallback(() => {
    setTarget(null)
    setError(null)
  }, [])

  const confirmDelete = useCallback(async () => {
    if (!target) return
    setDeleting(true)
    setError(null)
    try {
      if (target.kind === "dataset") {
        await kbClient.deleteDataset(target.dataset.id)
        if (activeDatasetId === target.dataset.id) onClearActiveDataset()
        await onRefreshDatasets()
      } else {
        await kbClient.deleteDocument(target.dataset.id, target.doc.documentId)
        if (activeDocumentId === target.doc.documentId) onClearActiveDocument()
        await onRefreshDatasets()
        await onLoadDocuments(target.dataset.id)
      }
      setTarget(null)
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      setError(msg)
      onToast(msg)
    } finally {
      setDeleting(false)
    }
  }, [
    activeDatasetId,
    activeDocumentId,
    kbClient,
    onClearActiveDataset,
    onClearActiveDocument,
    onLoadDocuments,
    onRefreshDatasets,
    onToast,
    target,
  ])

  return { target, error, deleting, requestDelete, closeDelete, confirmDelete }
}
