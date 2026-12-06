import type {
  DatasetView,
  SessionMountConfig,
  SessionRetrievalMode,
} from "../types/knowledge"

export interface KnowledgeStateContext {
  workspaceKey: string
  sessionKey: string
}

export interface KnowledgeStateApi {
  listDatasets: () => Promise<DatasetView[]>
  getSessionMount: (sessionId: string) => Promise<SessionMountConfig>
  setSessionMount: (
    sessionId: string,
    mountedDatasetIds: string[],
    retrievalMode: SessionRetrievalMode,
  ) => Promise<SessionMountConfig>
}

export interface KnowledgeStateSinks {
  onDatasetsChange: (datasets: DatasetView[]) => void
  onLoadingChange: (loading: boolean) => void
  onSessionMountChange: (mount: SessionMountConfig) => void
  onMountSavingChange: (saving: boolean) => void
  onError: (message: string) => void
}

export function normalizeSessionMount(
  mount: Partial<SessionMountConfig> | null | undefined,
  fallbackSessionId: string,
): SessionMountConfig {
  return {
    sessionId: mount?.sessionId || fallbackSessionId,
    mountedDatasetIds: Array.isArray(mount?.mountedDatasetIds) ? [...mount.mountedDatasetIds] : [],
    retrievalMode: mount?.retrievalMode === "PRE_RETRIEVE" ? "PRE_RETRIEVE" : "TOOL_AUTO",
    updatedAt: mount?.updatedAt,
  }
}

export interface KnowledgeStateController {
  setContext: (next: KnowledgeStateContext) => void
  setConnected: (connected: boolean) => void
  getSessionMount: () => SessionMountConfig
  refreshDatasets: () => Promise<void>
  refreshSessionMount: () => Promise<void>
  updateSessionMount: (
    mountedDatasetIds: string[],
    retrievalMode: SessionRetrievalMode,
  ) => Promise<void>
  toggleDatasetMount: (datasetId: string) => Promise<void>
  ensureDatasetMounted: (datasetId: string) => Promise<void>
  setRetrievalMode: (mode: SessionRetrievalMode) => Promise<void>
}

/**
 * Pure async state coordinator for `useKnowledgeState`:
 * - Enforces monotonic sequence numbers scoped by `(workspaceKey, sessionKey)` on
 *   `refreshDatasets` and `refreshSessionMount` so delayed responses from a previous
 *   workspace or session NEVER overwrite current state.
 * - Serializes `toggleDatasetMount` / `ensureDatasetMounted` / `setRetrievalMode` /
 *   `updateSessionMount` through a FIFO queue reading live `currentMount` ref so rapid
 *   clicks never clobber each other via stale closures.
 */
export function createKnowledgeStateController(
  api: KnowledgeStateApi,
  sinks: KnowledgeStateSinks,
  initialContext: KnowledgeStateContext,
  initialConnected = false,
): KnowledgeStateController {
  let ctx: KnowledgeStateContext = { ...initialContext }
  let connected = initialConnected
  let datasetsSeq = 0
  let mountSeq = 0
  let pendingMountOps = 0
  let currentMount: SessionMountConfig = normalizeSessionMount(null, initialContext.sessionKey)
  let mountQueue: Promise<void> = Promise.resolve()

  const applyMount = (next: SessionMountConfig) => {
    currentMount = next
    sinks.onSessionMountChange(next)
  }

  const enqueueMountMutation = (
    computeNext: (latest: SessionMountConfig) => {
      mountedDatasetIds: string[]
      retrievalMode: SessionRetrievalMode
    } | null,
  ): Promise<void> => {
    const capturedCtx = { ...ctx }
    const task = mountQueue
      .catch(() => {})
      .then(async () => {
        if (!connected) return
        if (ctx.workspaceKey !== capturedCtx.workspaceKey || ctx.sessionKey !== capturedCtx.sessionKey) {
          return
        }
        const plan = computeNext(currentMount)
        if (!plan) return

        const opSeq = ++mountSeq
        pendingMountOps += 1
        sinks.onMountSavingChange(true)
        try {
          const saved = await api.setSessionMount(
            capturedCtx.sessionKey,
            plan.mountedDatasetIds,
            plan.retrievalMode,
          )
          if (
            mountSeq === opSeq &&
            ctx.workspaceKey === capturedCtx.workspaceKey &&
            ctx.sessionKey === capturedCtx.sessionKey
          ) {
            applyMount(normalizeSessionMount(saved, capturedCtx.sessionKey))
          }
        } catch (err) {
          if (
            ctx.workspaceKey === capturedCtx.workspaceKey &&
            ctx.sessionKey === capturedCtx.sessionKey
          ) {
            sinks.onError(err instanceof Error ? err.message : String(err))
          }
        } finally {
          pendingMountOps = Math.max(0, pendingMountOps - 1)
          if (pendingMountOps === 0) {
            sinks.onMountSavingChange(false)
          }
        }
      })

    mountQueue = task
    return task
  }

  return {
    setContext(next) {
      const wsChanged = next.workspaceKey !== ctx.workspaceKey
      const sessionChanged = next.sessionKey !== ctx.sessionKey
      if (!wsChanged && !sessionChanged) return
      ctx = { ...next }
      if (wsChanged) {
        datasetsSeq += 1
        sinks.onDatasetsChange([])
        sinks.onLoadingChange(false)
      }
      if (wsChanged || sessionChanged) {
        mountSeq += 1
        applyMount(normalizeSessionMount(null, next.sessionKey))
      }
    },

    setConnected(next) {
      connected = next
    },

    getSessionMount() {
      return currentMount
    },

    async refreshDatasets() {
      if (!connected) return
      const seq = ++datasetsSeq
      const capturedWs = ctx.workspaceKey
      sinks.onLoadingChange(true)
      try {
        const list = await api.listDatasets()
        if (datasetsSeq !== seq || ctx.workspaceKey !== capturedWs) return
        sinks.onDatasetsChange(list)
      } catch {
        // Keep previous state on transient network error
      } finally {
        if (datasetsSeq === seq && ctx.workspaceKey === capturedWs) {
          sinks.onLoadingChange(false)
        }
      }
    },

    async refreshSessionMount() {
      if (!connected) return
      const seq = ++mountSeq
      const capturedWs = ctx.workspaceKey
      const capturedSession = ctx.sessionKey
      try {
        const mount = await api.getSessionMount(capturedSession)
        if (
          mountSeq !== seq ||
          ctx.workspaceKey !== capturedWs ||
          ctx.sessionKey !== capturedSession
        ) {
          return
        }
        applyMount(normalizeSessionMount(mount, capturedSession))
      } catch {
        // Ignore if daemon older or restarting
      }
    },

    updateSessionMount(mountedDatasetIds, retrievalMode) {
      return enqueueMountMutation(() => ({
        mountedDatasetIds: [...mountedDatasetIds],
        retrievalMode,
      }))
    },

    toggleDatasetMount(datasetId) {
      return enqueueMountMutation((latest) => {
        const exists = latest.mountedDatasetIds.includes(datasetId)
        const nextIds = exists
          ? latest.mountedDatasetIds.filter((id) => id !== datasetId)
          : [...latest.mountedDatasetIds, datasetId]
        return {
          mountedDatasetIds: nextIds,
          retrievalMode: latest.retrievalMode,
        }
      })
    },

    ensureDatasetMounted(datasetId) {
      return enqueueMountMutation((latest) => {
        if (latest.mountedDatasetIds.includes(datasetId)) return null
        return {
          mountedDatasetIds: [...latest.mountedDatasetIds, datasetId],
          retrievalMode: latest.retrievalMode,
        }
      })
    },

    setRetrievalMode(mode) {
      return enqueueMountMutation((latest) => {
        if (latest.retrievalMode === mode) return null
        return {
          mountedDatasetIds: [...latest.mountedDatasetIds],
          retrievalMode: mode,
        }
      })
    },
  }
}
