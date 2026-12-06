import { useCallback, useEffect, useMemo, useRef, useState } from "react"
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
  const stateByDatasetRef = useRef(stateByDataset)
  stateByDatasetRef.current = stateByDataset
  const onRefreshDatasetsRef = useRef(onRefreshDatasets)
  onRefreshDatasetsRef.current = onRefreshDatasets
  const onToastRef = useRef(onToast)
  onToastRef.current = onToast
  const tRef = useRef(t)
  tRef.current = t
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
      setStateByDataset((prev) => {
        const next = {
          ...prev,
          [datasetId]: updater(prev[datasetId] ?? IDLE_STATE),
        }
        stateByDatasetRef.current = next
        return next
      })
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
          await onRefreshDatasetsRef.current()
          patchDataset(datasetId, (prev) => ({
            ...prev,
            completedSeq: prev.completedSeq + 1,
            lastResult: outcome.result,
          }))
          onToastRef.current(
            tRef.current("knowledgeV3.wiki.compileDoneToast", {
              rev: outcome.result.wikiRevision,
              pages: outcome.result.pageCount,
              preserved: outcome.result.preservedHumanPageCount,
            }),
          )
        } else {
          onToastRef.current(tRef.current("knowledgeV3.wiki.compileCancelledToast"))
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
    [kbV3Client, patchDataset],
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
    (datasetId: string): WikiCompileDatasetState =>
      stateByDatasetRef.current[datasetId] ?? IDLE_STATE,
    [],
  )

  const isAnyCompiling = useMemo(
    () => Object.values(stateByDataset).some((s) => s.compiling),
    [stateByDataset],
  )

  return useMemo(
    () => ({
      getDatasetState,
      isAnyCompiling,
      startCompile,
      cancelCompile,
      clearError,
    }),
    [getDatasetState, isAnyCompiling, startCompile, cancelCompile, clearError],
  )
}
