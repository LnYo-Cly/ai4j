import { useEffect, useMemo, useRef, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import { createKnowledgeClient } from "@/api/knowledgeClient"
import { createKnowledgeV2Client } from "@/api/knowledgeV2Client"
import { createKnowledgeV3Client } from "@/api/knowledgeV3Client"
import { useLatestRef } from "@/hooks/hookUtils"
import {
  applyKnowledgeCitationsEvent, applyTurnFinished, applyTurnStarted, createCitationState,
  extractCitationsFromTrajectory, hydrateCitationState, loadPersistedTurnCitations,
  normalizeCitationSessionKey, savePersistedTurnCitations, syncCitationContext, type KnowledgeCitationState,
} from "@/lib/knowledgeCitations"
import { createKnowledgeStateController, normalizeSessionMount, type KnowledgeStateController } from "@/lib/knowledgeStateGuard"
import type { TrajectoryEntry } from "@/types"
import type { DatasetView, KnowledgeCitationFocusTarget, KnowledgeCitationsEventPayload, SessionMountConfig, SessionRetrievalMode } from "@/types/knowledge"

export function useKnowledgeState({
  client, connected, activeSessionId, workspacePath, onToast,
}: {
  client: DesktopDaemonClient, connected: boolean, activeSessionId: string | null
  workspacePath: string | null, onToast: (msg: string) => void
}) {
  const [kbClient, kbV2Client, kbV3Client] = useMemo(() => [createKnowledgeClient(client), createKnowledgeV2Client(client), createKnowledgeV3Client(client)], [client])
  const sessionKey = normalizeCitationSessionKey(activeSessionId)
  const workspaceKey = workspacePath?.trim() || ""
  const [datasets, setDatasets] = useState<DatasetView[]>([])
  const [loading, setLoading] = useState(false)
  const [sessionMount, setSessionMount] = useState<SessionMountConfig>(() => normalizeSessionMount(null, sessionKey))
  const [mountSaving, setMountSaving] = useState(false)
  const [citationState, setCitationState] = useState<KnowledgeCitationState>(() =>
    hydrateCitationState(createCitationState(sessionKey, workspaceKey), loadPersistedTurnCitations(workspaceKey, sessionKey)),
  )
  const [activeCitationTarget, setActiveCitationTarget] = useState<KnowledgeCitationFocusTarget | null>(null)
  const onToastRef = useLatestRef(onToast)
  const controllerRef = useRef<KnowledgeStateController | null>(null)
  const controllerClientRef = useRef(kbClient)
  if (!controllerRef.current || controllerClientRef.current !== kbClient) {
    controllerClientRef.current = kbClient
    controllerRef.current = createKnowledgeStateController(kbClient, {
      onDatasetsChange: setDatasets, onLoadingChange: setLoading, onSessionMountChange: setSessionMount,
      onMountSavingChange: setMountSaving, onError: (msg) => onToastRef.current(msg),
    }, { workspaceKey, sessionKey }, connected)
  }
  const actions = useMemo(() => ({
    refreshDatasets: async () => { await controllerRef.current?.refreshDatasets() },
    refreshSessionMount: async () => { await controllerRef.current?.refreshSessionMount() },
    updateSessionMount: async (ids: string[], mode: SessionRetrievalMode) => { await controllerRef.current?.updateSessionMount(ids, mode) },
    toggleDatasetMount: async (id: string) => { await controllerRef.current?.toggleDatasetMount(id) },
    ensureDatasetMounted: async (id: string) => { await controllerRef.current?.ensureDatasetMounted(id) },
    setRetrievalMode: async (mode: SessionRetrievalMode) => { await controllerRef.current?.setRetrievalMode(mode) },
    recordTurnCitations: (payload: KnowledgeCitationsEventPayload, explicitTurnId?: string | null) =>
      setCitationState((prev) => applyKnowledgeCitationsEvent(prev, payload, explicitTurnId)),
    rehydrateFromTrajectory: (entries: TrajectoryEntry[]) => {
      const extracted = extractCitationsFromTrajectory(entries)
      if (Object.keys(extracted).length > 0) setCitationState((prev) => hydrateCitationState(prev, extracted))
    },
    handleTurnStarted: (assistantTurnId: string, startedSessionId?: string | null) =>
      setCitationState((prev) => applyTurnStarted(prev, assistantTurnId, startedSessionId)),
    handleTurnFinished: (assistantTurnId?: string | null) => setCitationState((prev) => applyTurnFinished(prev, assistantTurnId)),
  }), [])

  useEffect(() => {
    controllerRef.current?.setConnected(connected)
    controllerRef.current?.setContext({ workspaceKey, sessionKey })
  }, [connected, workspaceKey, sessionKey, kbClient])
  const prevCitationCtxRef = useRef({ sessionKey, workspaceKey })
  useEffect(() => {
    if (prevCitationCtxRef.current.sessionKey !== sessionKey || prevCitationCtxRef.current.workspaceKey !== workspaceKey) {
      prevCitationCtxRef.current = { sessionKey, workspaceKey }
      setActiveCitationTarget(null)
    }
    setCitationState((prev) => hydrateCitationState(syncCitationContext(prev, sessionKey, workspaceKey), loadPersistedTurnCitations(workspaceKey, sessionKey)))
  }, [sessionKey, workspaceKey])
  useEffect(() => savePersistedTurnCitations(citationState.workspaceKey, citationState.sessionKey, citationState.byTurn), [citationState.workspaceKey, citationState.sessionKey, citationState.byTurn])
  useEffect(() => { if (connected) void actions.refreshDatasets() }, [connected, workspaceKey, kbClient, actions])
  useEffect(() => { if (connected) void actions.refreshSessionMount() }, [connected, workspaceKey, sessionKey, kbClient, actions])

  const totalDirtyCount = useMemo(() => datasets.reduce((sum, ds) => sum + (ds.dirtyCount || 0) + (ds.reindexRequired ? 1 : 0), 0), [datasets])
  return {
    kbClient, kbV2Client, kbV3Client, datasets, loading, sessionMount, mountSaving, totalDirtyCount,
    citationsByTurn: citationState.byTurn, activeCitationTarget, setActiveCitationTarget, ...actions,
  }
}
