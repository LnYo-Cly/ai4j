import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import type { WikiCompileProgressEvent, WikiCompileResult } from "@/types/knowledgeV3"

export interface WikiCompileDatasetState {
  compiling: boolean
  cancelling: boolean
  progress: WikiCompileProgressEvent | null
  errorMsg: string | null
  completedSeq: number
  lastResult: WikiCompileResult | null
}

const IDLE_STATE: WikiCompileDatasetState = {
  compiling: false,
  cancelling: false,
  progress: null,
  errorMsg: null,
  completedSeq: 0,
  lastResult: null,
}

export interface WikiCompileManager {
  getDatasetState: (datasetId: string) => WikiCompileDatasetState
  isAnyCompiling: boolean
  startCompile: (params: {
    datasetId: string
    incremental: boolean
    language: string
  }) => Promise<void>
  cancelCompile: (datasetId: string) => void
  clearError: (datasetId: string) => void
}

/**
 * Lifts active Wiki compile SSE streams & AbortControllers to `KnowledgeView` so switching
 * between Source / Slices / Assets / Wiki tabs (or datasets) NEVER silently aborts a running
 * LLM Wiki compile task. Streams only cancel on explicit user cancel or `KnowledgeView` unmount.
 */
export function useWikiCompileManager({
  kbV3Client,
  onRefreshDatasets,
  onToast,
}: {
  kbV3Client?: KnowledgeV3ApiClient
  onRefreshDatasets: () => Promise<void>
  onToast: (msg: string) => void
}): WikiCompileManager {
  const { t } = useTranslation()
  const [stateByDataset, setStateByDataset] = useState<Record<string, WikiCompileDatasetState>>({})
  const controllersRef = useRef<Map<string, { abort: AbortController; runId: string | null }>>(
    new Map(),
  )
  const mountedRef = useRef(true)

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
      for (const [datasetId, entry] of controllersRef.current.entries()) {
        if (entry.runId && kbV3Client) {
          void kbV3Client.cancelWikiCompile(datasetId, entry.runId).catch(() => {})
        }
        entry.abort.abort()
      }
      controllersRef.current.clear()
    }
  }, [kbV3Client])

  const patchDataset = useCallback(
    (datasetId: string, updater: (prev: WikiCompileDatasetState) => WikiCompileDatasetState) => {
      if (!mountedRef.current) return
      setStateByDataset((prev) => ({
        ...prev,
        [datasetId]: updater(prev[datasetId] ?? IDLE_STATE),
      }))
    },
    [],
  )

  const startCompile = useCallback(
    async ({
      datasetId,
      incremental,
      language,
    }: {
      datasetId: string
      incremental: boolean
      language: string
    }) => {
      if (!kbV3Client || controllersRef.current.has(datasetId)) return
      const abort = new AbortController()
      const handle = { abort, runId: null as string | null }
      controllersRef.current.set(datasetId, handle)
      patchDataset(datasetId, (prev) => ({
        ...prev,
        compiling: true,
        cancelling: false,
        progress: null,
        errorMsg: null,
      }))

      try {
        const outcome = await kbV3Client.compileWikiStream(
          datasetId,
          { incremental, language },
          (ev) => {
            if (ev.runId) handle.runId = ev.runId
            patchDataset(datasetId, (prev) => ({ ...prev, progress: ev }))
          },
          abort.signal,
        )
        if (!mountedRef.current) return
        if (outcome.status === "completed") {
          await onRefreshDatasets()
          patchDataset(datasetId, (prev) => ({
            ...prev,
            completedSeq: prev.completedSeq + 1,
            lastResult: outcome.result,
          }))
          onToast(
            t("knowledgeV3.wiki.compileDoneToast", {
              rev: outcome.result.wikiRevision,
              pages: outcome.result.pageCount,
              preserved: outcome.result.preservedHumanPageCount,
            }),
          )
        } else {
          onToast(t("knowledgeV3.wiki.compileCancelledToast"))
        }
      } catch (err) {
        patchDataset(datasetId, (prev) => ({
          ...prev,
          errorMsg: err instanceof Error ? err.message : String(err),
        }))
      } finally {
        controllersRef.current.delete(datasetId)
        patchDataset(datasetId, (prev) => ({
          ...prev,
          compiling: false,
          cancelling: false,
        }))
      }
    },
    [kbV3Client, onRefreshDatasets, onToast, patchDataset, t],
  )

  const cancelCompile = useCallback(
    (datasetId: string) => {
      const entry = controllersRef.current.get(datasetId)
      if (!entry) return
      patchDataset(datasetId, (prev) => ({ ...prev, cancelling: true }))
      if (entry.runId && kbV3Client) {
        void kbV3Client.cancelWikiCompile(datasetId, entry.runId).catch(() => {})
      }
      entry.abort.abort()
    },
    [kbV3Client, patchDataset],
  )

  const clearError = useCallback(
    (datasetId: string) => {
      patchDataset(datasetId, (prev) => (prev.errorMsg ? { ...prev, errorMsg: null } : prev))
    },
    [patchDataset],
  )

  const getDatasetState = useCallback(
    (datasetId: string): WikiCompileDatasetState => stateByDataset[datasetId] ?? IDLE_STATE,
    [stateByDataset],
  )

  const isAnyCompiling = Object.values(stateByDataset).some((s) => s.compiling)

  return {
    getDatasetState,
    isAnyCompiling,
    startCompile,
    cancelCompile,
    clearError,
  }
}
