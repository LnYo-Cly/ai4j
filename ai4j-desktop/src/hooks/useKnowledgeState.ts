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
  extractCitationsFromTrajectory,
  hydrateCitationState,
  loadPersistedTurnCitations,
  normalizeCitationSessionKey,
  savePersistedTurnCitations,
  syncCitationContext,
  type KnowledgeCitationState,
} from "@/lib/knowledgeCitations"
import {
  createKnowledgeStateController,
  normalizeSessionMount,
  type KnowledgeStateController,
} from "@/lib/knowledgeStateGuard"
import type { TrajectoryEntry } from "@/types"
import type {
  DatasetView,
  KnowledgeCitationFocusTarget,
  KnowledgeCitationsEventPayload,
  SessionMountConfig,
  SessionRetrievalMode,
} from "@/types/knowledge"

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
  const sessionKey = normalizeCitationSessionKey(activeSessionId)
  const workspaceKey = workspacePath?.trim() || ""

  const [datasets, setDatasets] = useState<DatasetView[]>([])
  const [loading, setLoading] = useState(false)
  const [sessionMount, setSessionMount] = useState<SessionMountConfig>(() =>
    normalizeSessionMount(null, sessionKey),
  )
  const [mountSaving, setMountSaving] = useState(false)
  const [citationState, setCitationState] = useState<KnowledgeCitationState>(() => {
    const initial = createCitationState(sessionKey, workspaceKey)
    const persisted = loadPersistedTurnCitations(workspaceKey, sessionKey)
    return hydrateCitationState(initial, persisted)
  })
  const [activeCitationTarget, setActiveCitationTarget] =
    useState<KnowledgeCitationFocusTarget | null>(null)

  const onToastRef = useRef(onToast)
  onToastRef.current = onToast

  const controllerRef = useRef<KnowledgeStateController | null>(null)
  const controllerClientRef = useRef(kbClient)
  if (!controllerRef.current || controllerClientRef.current !== kbClient) {
    controllerClientRef.current = kbClient
    controllerRef.current = createKnowledgeStateController(
      kbClient,
      {
        onDatasetsChange: setDatasets,
        onLoadingChange: setLoading,
        onSessionMountChange: setSessionMount,
        onMountSavingChange: setMountSaving,
        onError: (msg) => onToastRef.current(msg),
      },
      { workspaceKey, sessionKey },
      connected,
    )
  }

  const refreshDatasets = useCallback(async () => {
    await controllerRef.current?.refreshDatasets()
  }, [])

  const refreshSessionMount = useCallback(async () => {
    await controllerRef.current?.refreshSessionMount()
  }, [])

  useEffect(() => {
    controllerRef.current?.setConnected(connected)
    controllerRef.current?.setContext({ workspaceKey, sessionKey })
  }, [connected, workspaceKey, sessionKey, kbClient])

  const prevCitationCtxRef = useRef({ sessionKey, workspaceKey })
  useEffect(() => {
    const changed =
      prevCitationCtxRef.current.sessionKey !== sessionKey ||
      prevCitationCtxRef.current.workspaceKey !== workspaceKey
    if (changed) {
      prevCitationCtxRef.current = { sessionKey, workspaceKey }
      setActiveCitationTarget(null)
    }
    const persisted = loadPersistedTurnCitations(workspaceKey, sessionKey)
    setCitationState((prev) =>
      hydrateCitationState(syncCitationContext(prev, sessionKey, workspaceKey), persisted),
    )
  }, [sessionKey, workspaceKey])

  useEffect(() => {
    savePersistedTurnCitations(
      citationState.workspaceKey,
      citationState.sessionKey,
      citationState.byTurn,
    )
  }, [citationState.workspaceKey, citationState.sessionKey, citationState.byTurn])

  useEffect(() => {
    if (!connected) return
    void refreshDatasets()
  }, [connected, workspaceKey, kbClient, refreshDatasets])

  useEffect(() => {
    if (!connected) return
    void refreshSessionMount()
  }, [connected, workspaceKey, sessionKey, kbClient, refreshSessionMount])

  const updateSessionMount = useCallback(
    async (mountedDatasetIds: string[], retrievalMode: SessionRetrievalMode) => {
      await controllerRef.current?.updateSessionMount(mountedDatasetIds, retrievalMode)
    },
    [],
  )

  const toggleDatasetMount = useCallback(async (datasetId: string) => {
    await controllerRef.current?.toggleDatasetMount(datasetId)
  }, [])

  const ensureDatasetMounted = useCallback(async (datasetId: string) => {
    await controllerRef.current?.ensureDatasetMounted(datasetId)
  }, [])

  const setRetrievalMode = useCallback(async (mode: SessionRetrievalMode) => {
    await controllerRef.current?.setRetrievalMode(mode)
  }, [])

  const recordTurnCitations = useCallback(
    (payload: KnowledgeCitationsEventPayload, explicitTurnId?: string | null) => {
      setCitationState((prev) => applyKnowledgeCitationsEvent(prev, payload, explicitTurnId))
    },
    [],
  )

  const rehydrateFromTrajectory = useCallback((entries: TrajectoryEntry[]) => {
    const extracted = extractCitationsFromTrajectory(entries)
    if (Object.keys(extracted).length === 0) return
    setCitationState((prev) => hydrateCitationState(prev, extracted))
  }, [])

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
    rehydrateFromTrajectory,
    handleTurnStarted,
    handleTurnFinished,
  }
}
