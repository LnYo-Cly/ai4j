import type { DatasetView, SessionMountConfig, SessionRetrievalMode } from "../types/knowledge"
import { toErrorMessage } from "./knowledgeUtils"

export type KnowledgeStateContext = { workspaceKey: string; sessionKey: string }

export interface KnowledgeStateApi {
  listDatasets: () => Promise<DatasetView[]>
  getSessionMount: (sessionId: string) => Promise<SessionMountConfig>
  setSessionMount: (sessionId: string, mountedDatasetIds: string[], retrievalMode: SessionRetrievalMode) => Promise<SessionMountConfig>
}

export interface KnowledgeStateSinks {
  onDatasetsChange: (datasets: DatasetView[]) => void
  onLoadingChange: (loading: boolean) => void
  onSessionMountChange: (mount: SessionMountConfig) => void
  onMountSavingChange: (saving: boolean) => void
  onError: (message: string) => void
}

export const normalizeSessionMount = (
  mount: Partial<SessionMountConfig> | null | undefined, fallbackSessionId: string,
): SessionMountConfig => ({
  sessionId: mount?.sessionId || fallbackSessionId,
  mountedDatasetIds: Array.isArray(mount?.mountedDatasetIds) ? [...mount.mountedDatasetIds] : [],
  retrievalMode: mount?.retrievalMode === "PRE_RETRIEVE" ? "PRE_RETRIEVE" : "TOOL_AUTO",
  updatedAt: mount?.updatedAt,
})

export interface KnowledgeStateController {
  setContext: (next: KnowledgeStateContext) => void
  setConnected: (connected: boolean) => void
  getSessionMount: () => SessionMountConfig
  refreshDatasets: () => Promise<void>
  refreshSessionMount: () => Promise<void>
  updateSessionMount: (mountedDatasetIds: string[], retrievalMode: SessionRetrievalMode) => Promise<void>
  toggleDatasetMount: (datasetId: string) => Promise<void>
  ensureDatasetMounted: (datasetId: string) => Promise<void>
  setRetrievalMode: (mode: SessionRetrievalMode) => Promise<void>
}

export function createKnowledgeStateController(
  api: KnowledgeStateApi, sinks: KnowledgeStateSinks,
  initialContext: KnowledgeStateContext, initialConnected = false,
): KnowledgeStateController {
  let ctx: KnowledgeStateContext = { ...initialContext }
  let connected = initialConnected
  let datasetsSeq = 0
  let mountSeq = 0
  let pendingMountOps = 0
  let currentMount = normalizeSessionMount(null, initialContext.sessionKey)
  let mountQueue: Promise<void> = Promise.resolve()

  const isSameCtx = (c: KnowledgeStateContext) => ctx.workspaceKey === c.workspaceKey && ctx.sessionKey === c.sessionKey
  const applyMount = (next: SessionMountConfig) => {
    currentMount = next
    sinks.onSessionMountChange(next)
  }

  const enqueueMount = (
    computeNext: (latest: SessionMountConfig) => { mountedDatasetIds: string[]; retrievalMode: SessionRetrievalMode } | null,
  ): Promise<void> => {
    const captured = { ...ctx }
    mountQueue = mountQueue
      .catch(() => {})
      .then(async () => {
        if (!connected || !isSameCtx(captured)) return
        const plan = computeNext(currentMount)
        if (!plan) return
        const opSeq = ++mountSeq
        pendingMountOps += 1
        sinks.onMountSavingChange(true)
        try {
          const saved = await api.setSessionMount(captured.sessionKey, plan.mountedDatasetIds, plan.retrievalMode)
          if (mountSeq === opSeq && isSameCtx(captured)) applyMount(normalizeSessionMount(saved, captured.sessionKey))
        } catch (err) {
          if (isSameCtx(captured)) sinks.onError(toErrorMessage(err))
        } finally {
          pendingMountOps = Math.max(0, pendingMountOps - 1)
          if (pendingMountOps === 0) sinks.onMountSavingChange(false)
        }
      })
    return mountQueue
  }

  return {
    setContext(next) {
      const wsChanged = next.workspaceKey !== ctx.workspaceKey
      if (!wsChanged && next.sessionKey === ctx.sessionKey) return
      ctx = { ...next }
      if (wsChanged) {
        datasetsSeq += 1
        sinks.onDatasetsChange([])
        sinks.onLoadingChange(false)
      }
      mountSeq += 1
      applyMount(normalizeSessionMount(null, next.sessionKey))
    },
    setConnected: (next) => { connected = next },
    getSessionMount: () => currentMount,
    async refreshDatasets() {
      if (!connected) return
      const seq = ++datasetsSeq
      const ws = ctx.workspaceKey
      sinks.onLoadingChange(true)
      try {
        const list = await api.listDatasets()
        if (datasetsSeq === seq && ctx.workspaceKey === ws) sinks.onDatasetsChange(list)
      } catch {
        // Keep previous state on transient network error
      } finally {
        if (datasetsSeq === seq && ctx.workspaceKey === ws) sinks.onLoadingChange(false)
      }
    },
    async refreshSessionMount() {
      if (!connected) return
      const seq = ++mountSeq
      const captured = { ...ctx }
      try {
        const mount = await api.getSessionMount(captured.sessionKey)
        if (mountSeq === seq && isSameCtx(captured)) applyMount(normalizeSessionMount(mount, captured.sessionKey))
      } catch {
        // Ignore if daemon older or restarting
      }
    },
    updateSessionMount: (mountedDatasetIds, retrievalMode) =>
      enqueueMount(() => ({ mountedDatasetIds: [...mountedDatasetIds], retrievalMode })),
    toggleDatasetMount: (datasetId) =>
      enqueueMount((latest) => ({
        mountedDatasetIds: latest.mountedDatasetIds.includes(datasetId)
          ? latest.mountedDatasetIds.filter((id) => id !== datasetId)
          : [...latest.mountedDatasetIds, datasetId],
        retrievalMode: latest.retrievalMode,
      })),
    ensureDatasetMounted: (datasetId) =>
      enqueueMount((latest) =>
        latest.mountedDatasetIds.includes(datasetId)
          ? null
          : { mountedDatasetIds: [...latest.mountedDatasetIds, datasetId], retrievalMode: latest.retrievalMode },
      ),
    setRetrievalMode: (mode) =>
      enqueueMount((latest) =>
        latest.retrievalMode === mode ? null : { mountedDatasetIds: [...latest.mountedDatasetIds], retrievalMode: mode },
      ),
  }
}
