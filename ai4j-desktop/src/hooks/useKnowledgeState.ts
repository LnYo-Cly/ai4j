import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import { createKnowledgeClient } from "@/api/knowledgeClient"
import { createKnowledgeV2Client } from "@/api/knowledgeV2Client"
import { createKnowledgeV3Client } from "@/api/knowledgeV3Client"
import {
  applyKnowledgeCitationsEvent,
  applyTurnFinished,
  applyTurnStarted,
  createCitationState,
  normalizeCitationSessionKey,
  syncCitationContext,
  type KnowledgeCitationState,
} from "@/lib/knowledgeCitations"
import type {
  DatasetView,
  KnowledgeCitationFocusTarget,
  KnowledgeCitationsEventPayload,
  SessionMountConfig,
  SessionRetrievalMode,
} from "@/types/knowledge"

const EMPTY_MOUNT: SessionMountConfig = {
  sessionId: "_default",
  mountedDatasetIds: [],
  retrievalMode: "TOOL_AUTO",
}

export function useKnowledgeState({
  client,
  connected,
  activeSessionId,
  workspacePath,
  onToast,
}: {
  client: DesktopDaemonClient
  connected: boolean
  activeSessionId: string | null
  workspacePath: string | null
  onToast: (msg: string) => void
}) {
  const kbClient = useMemo(() => createKnowledgeClient(client), [client])
  const kbV2Client = useMemo(() => createKnowledgeV2Client(client), [client])
  const kbV3Client = useMemo(() => createKnowledgeV3Client(client), [client])
  const [datasets, setDatasets] = useState<DatasetView[]>([])
  const [loading, setLoading] = useState(false)
  const [sessionMount, setSessionMount] = useState<SessionMountConfig>(EMPTY_MOUNT)
  const [mountSaving, setMountSaving] = useState(false)
  const sessionKey = normalizeCitationSessionKey(activeSessionId)
  const workspaceKey = workspacePath?.trim() || ""
  const [citationState, setCitationState] = useState<KnowledgeCitationState>(() =>
    createCitationState(sessionKey, workspaceKey),
  )
  const [activeCitationTarget, setActiveCitationTarget] =
    useState<KnowledgeCitationFocusTarget | null>(null)

  const refreshDatasets = useCallback(async () => {
    if (!connected) return
    setLoading(true)
    try {
      const list = await kbClient.listDatasets()
      setDatasets(list)
    } catch {
      // Keep previous state on transient network error
    } finally {
      setLoading(false)
    }
  }, [connected, kbClient])

  const refreshSessionMount = useCallback(async () => {
    if (!connected) return
    try {
      const mount = await kbClient.getSessionMount(sessionKey)
      setSessionMount({
        sessionId: mount.sessionId || sessionKey,
        mountedDatasetIds: Array.isArray(mount.mountedDatasetIds) ? mount.mountedDatasetIds : [],
        retrievalMode: mount.retrievalMode === "PRE_RETRIEVE" ? "PRE_RETRIEVE" : "TOOL_AUTO",
        updatedAt: mount.updatedAt,
      })
    } catch {
      // ignore if daemon older or restarting
    }
  }, [connected, kbClient, sessionKey])

  const prevCitationCtxRef = useRef({ sessionKey, workspaceKey })
  useEffect(() => {
    setCitationState((prev) => syncCitationContext(prev, sessionKey, workspaceKey))
    if (
      prevCitationCtxRef.current.sessionKey !== sessionKey ||
      prevCitationCtxRef.current.workspaceKey !== workspaceKey
    ) {
      prevCitationCtxRef.current = { sessionKey, workspaceKey }
      setActiveCitationTarget(null)
    }
  }, [sessionKey, workspaceKey])

  useEffect(() => {
    if (!connected) return
    void refreshDatasets()
  }, [connected, workspacePath, refreshDatasets])

  useEffect(() => {
    if (!connected) return
    void refreshSessionMount()
  }, [connected, sessionKey, refreshSessionMount])

  const updateSessionMount = useCallback(
    async (mountedDatasetIds: string[], retrievalMode: SessionRetrievalMode) => {
      if (!connected) return
      setMountSaving(true)
      try {
        const saved = await kbClient.setSessionMount(sessionKey, mountedDatasetIds, retrievalMode)
        setSessionMount(saved)
      } catch (err) {
        onToast(err instanceof Error ? err.message : String(err))
      } finally {
        setMountSaving(false)
      }
    },
    [connected, kbClient, onToast, sessionKey],
  )

  const toggleDatasetMount = useCallback(
    async (datasetId: string) => {
      const exists = sessionMount.mountedDatasetIds.includes(datasetId)
      const nextIds = exists
        ? sessionMount.mountedDatasetIds.filter((id) => id !== datasetId)
        : [...sessionMount.mountedDatasetIds, datasetId]
      await updateSessionMount(nextIds, sessionMount.retrievalMode)
    },
    [sessionMount, updateSessionMount],
  )

  const ensureDatasetMounted = useCallback(
    async (datasetId: string) => {
      if (sessionMount.mountedDatasetIds.includes(datasetId)) return
      await updateSessionMount(
        [...sessionMount.mountedDatasetIds, datasetId],
        sessionMount.retrievalMode,
      )
    },
    [sessionMount, updateSessionMount],
  )

  const setRetrievalMode = useCallback(
    async (mode: SessionRetrievalMode) => {
      if (sessionMount.retrievalMode === mode) return
      await updateSessionMount(sessionMount.mountedDatasetIds, mode)
    },
    [sessionMount, updateSessionMount],
  )

  const recordTurnCitations = useCallback(
    (payload: KnowledgeCitationsEventPayload, explicitTurnId?: string | null) => {
      setCitationState((prev) => applyKnowledgeCitationsEvent(prev, payload, explicitTurnId))
    },
    [],
  )

  const handleTurnStarted = useCallback(
    (assistantTurnId: string, startedSessionId?: string | null) => {
      setCitationState((prev) => applyTurnStarted(prev, assistantTurnId, startedSessionId))
    },
    [],
  )

  const handleTurnFinished = useCallback((assistantTurnId?: string | null) => {
    setCitationState((prev) => applyTurnFinished(prev, assistantTurnId))
  }, [])

  const totalDirtyCount = useMemo(
    () => datasets.reduce((sum, ds) => sum + (ds.dirtyCount || 0) + (ds.reindexRequired ? 1 : 0), 0),
    [datasets],
  )

  return {
    kbClient,
    kbV2Client,
    kbV3Client,
    datasets,
    loading,
    sessionMount,
    mountSaving,
    totalDirtyCount,
    citationsByTurn: citationState.byTurn,
    activeCitationTarget,
    setActiveCitationTarget,
    refreshDatasets,
    refreshSessionMount,
    updateSessionMount,
    toggleDatasetMount,
    ensureDatasetMounted,
    setRetrievalMode,
    recordTurnCitations,
    handleTurnStarted,
    handleTurnFinished,
  }
}
