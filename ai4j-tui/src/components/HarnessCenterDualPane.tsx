import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { Show, createEffect, createMemo, createSignal, onCleanup, untrack } from "solid-js"
import {
  type DeviceCodeStartResult,
  type TuiAuthCapabilityManifest,
  TuiCenterApiError,
  type TuiCenterClient,
  type TuiCenterExecution,
  type TuiCenterSseFrame,
  type TuiCenterTask,
  type TuiCenterWork,
  type TuiFleetNode,
  type TuiSseStatus,
  type TuiSupervisoryAgenda,
} from "../client/centerClient.js"
import { TuiCenterM2Client } from "../client/centerDispatchClient.js"
import type {
  TuiAgentBlueprintRecord,
  TuiPeerMessageRecord,
  TuiSquadPackageRecord,
} from "../client/centerDispatchTypes.js"
import { type TuiCenterProfile, upsertCenterProfileInFile } from "../client/centerProfileStore.js"
import {
  applyCenterM2SseEvent,
  buildUpdatedSessionProfile,
  syncCenterM2SseIncrementally,
} from "../client/centerRuntimeController.js"
import type { TuiMeshStatus } from "../commands/meshCommand.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { CenterDispatchPane, buildDispatchRowItems } from "./CenterDispatchPane.js"
import { CenterDualPaneInspector, CenterDualPaneList } from "./CenterDualPaneInspector.js"
import { CenterPeerInboxPane } from "./CenterPeerInboxPane.js"
import { runDualPaneCoreAction, runDualPaneM2Action } from "./centerDualPaneActions.js"
import {
  type CenterDualPaneKeyEffect,
  type CenterDualPaneState,
  type CenterPaneSection,
  type CenterPromptMode,
  type CenterViewMode,
  type VisibleWindow,
  computeVisibleWindow,
  createCenterDualPaneState,
  getCenterViewMode,
  reduceCenterDualPaneKey,
} from "./centerDualPaneState.js"

export {
  computeVisibleWindow,
  createCenterDualPaneState,
  getCenterViewMode,
  reduceCenterDualPaneKey,
  type CenterDualPaneKeyEffect,
  type CenterDualPaneState,
  type CenterPaneSection,
  type CenterPromptMode,
  type CenterViewMode,
  type VisibleWindow,
}

const VIEWPORT_ROWS = 18

export interface HarnessCenterDualPaneProps {
  open: boolean
  theme: ResolvedTheme
  profile: TuiCenterProfile | null
  client: TuiCenterClient | null
  m2Client?: TuiCenterM2Client | null
  initialTasks?: TuiCenterTask[]
  initialWorks?: TuiCenterWork[]
  initialExecutions?: TuiCenterExecution[]
  initialAgenda?: TuiSupervisoryAgenda | null
  initialNodes?: TuiFleetNode[]
  initialAgentPackages?: TuiAgentBlueprintRecord[]
  initialSquadPackages?: TuiSquadPackageRecord[]
  initialPeerMessages?: TuiPeerMessageRecord[]
  meshStatus?: TuiMeshStatus | null
  onSseStateChange?: (status: TuiSseStatus, lastSeq: number) => void
  onSessionUpdated?: (profile: TuiCenterProfile) => void
  onSnapshotUpdated?: (snapshot: {
    works: TuiCenterWork[]
    tasks: TuiCenterTask[]
    executions: TuiCenterExecution[]
    agenda: TuiSupervisoryAgenda | null
  }) => void
  onClose: () => void
}

export function HarnessCenterDualPane(props: HarnessCenterDualPaneProps) {
  const [pane, setPane] = createSignal<CenterDualPaneState>(createCenterDualPaneState())
  const [tasks, setTasks] = createSignal<TuiCenterTask[]>(props.initialTasks ?? [])
  const [works, setWorks] = createSignal<TuiCenterWork[]>(props.initialWorks ?? [])
  const [executions, setExecutions] = createSignal<TuiCenterExecution[]>(props.initialExecutions ?? [])
  const [agenda, setAgenda] = createSignal<TuiSupervisoryAgenda | null>(props.initialAgenda ?? null)
  const [nodes, setNodes] = createSignal<TuiFleetNode[]>(props.initialNodes ?? [])
  const [agentPackages, setAgentPackages] = createSignal<TuiAgentBlueprintRecord[]>(props.initialAgentPackages ?? [])
  const [squadPackages, setSquadPackages] = createSignal<TuiSquadPackageRecord[]>(props.initialSquadPackages ?? [])
  const [peerMessages, setPeerMessages] = createSignal<TuiPeerMessageRecord[]>(props.initialPeerMessages ?? [])
  const [sseStatus, setSseStatus] = createSignal<TuiSseStatus>("disconnected")
  const [lastSeq, setLastSeq] = createSignal(0)
  const [authEpoch, setAuthEpoch] = createSignal(0)
  const [authMethods, setAuthMethods] = createSignal<TuiAuthCapabilityManifest[]>([])
  const [pendingDevice, setPendingDevice] = createSignal<DeviceCodeStartResult | null>(null)
  const [conflictBanner, setConflictBanner] = createSignal<string | null>(null)
  const [dispatchFeedback, setDispatchFeedback] = createSignal<string | null>(null)
  const [peerFeedback, setPeerFeedback] = createSignal<string | null>(null)
  const [statusLine, setStatusLine] = createSignal<string | null>(null)
  const [loading, setLoading] = createSignal(false)

  const resolvedM2Client = createMemo(() =>
    props.m2Client !== undefined ? props.m2Client : props.client ? TuiCenterM2Client.fromCenterClient(props.client) : null,
  )

  const updateSseState = (nextStatus: TuiSseStatus, nextSeq = lastSeq()) => {
    setSseStatus(nextStatus)
    setLastSeq(nextSeq)
    props.onSseStateChange?.(nextStatus, nextSeq)
  }

  const recordError = (err: unknown) => {
    if (err instanceof TuiCenterApiError) {
      setConflictBanner(`[${err.errorCode} HTTP ${err.status}] ${err.upgradeGuidance || err.message}`)
    } else {
      setConflictBanner(err instanceof Error ? err.message : String(err))
    }
  }

  const discoverAuth = async (client: TuiCenterClient) => {
    try {
      const disc = await client.discoverAuthMethods()
      setAuthMethods(disc.methods ?? [])
      const labels = (disc.methods ?? []).map((m) => `${m.providerId}[${m.authMode}]`).join(", ")
      setStatusLine(
        labels
          ? `Auth required (${labels}) — press 'l' to sign in or run /center login`
          : "Auth required — press 'l' to paste Bearer token or run /center login",
      )
    } catch (err) {
      recordError(err)
    }
  }

  const persistSignedInSession = (
    client: TuiCenterClient,
    session: Parameters<typeof buildUpdatedSessionProfile>[1],
    providerId?: string,
  ) => {
    if (session.accessToken) client.setSession(session.accessToken, session.principal?.tenantId)
    if (props.profile) {
      const updated = buildUpdatedSessionProfile(props.profile, session, providerId)
      props.onSessionUpdated?.(updated)
      try {
        upsertCenterProfileInFile(updated, { setActive: true })
      } catch {
        // Non-fatal in read-only test environments.
      }
    }
    setPendingDevice(null)
    setConflictBanner(null)
    setAuthEpoch((n) => n + 1)
  }

  let packagesLoaded = false
  let peersLoaded = false
  const activeSection = createMemo(() => pane().section)

  const fetchM2Packages = async () => {
    const m2 = resolvedM2Client()
    if (!m2) return
    packagesLoaded = true
    try {
      const [agentsRes, squadsRes] = await Promise.all([
        m2.listAgentPackages().catch(() => null),
        m2.listSquadPackages().catch(() => null),
      ])
      if (agentsRes) setAgentPackages(agentsRes.packages ?? [])
      if (squadsRes) setSquadPackages(squadsRes.packages ?? [])
    } catch (err) {
      recordError(err)
    }
  }

  const fetchPeerInbox = async () => {
    const m2 = resolvedM2Client()
    if (!m2) return
    peersLoaded = true
    try {
      const page = await m2.listPeerInbox({ limit: 50 })
      setPeerMessages(page.items ?? [])
    } catch (err) {
      recordError(err)
    }
  }

  const fetchCurrentPage = async (cursor?: string | null) => {
    const client = props.client
    if (!client) return
    if (!client.token) {
      await discoverAuth(client)
      return
    }
    setLoading(true)
    try {
      const [tasksPage, worksPage, execPage, ag, fleet] = await Promise.all([
        client.listTasks({ cursor: cursor ?? undefined, limit: 50 }),
        client.listWorks({ limit: 50 }),
        client.listExecutions({ limit: 50 }),
        client.getAgenda(),
        client.listNodes().catch(() => []),
      ])
      const nextTasks = tasksPage.items ?? []
      const nextWorks = worksPage.items ?? []
      const nextExecs = execPage.items ?? []
      setTasks(nextTasks)
      setWorks(nextWorks)
      setExecutions(nextExecs)
      setAgenda(ag)
      setNodes(fleet)
      props.onSnapshotUpdated?.({ works: nextWorks, tasks: nextTasks, executions: nextExecs, agenda: ag })
      setPane((prev) => ({ ...prev, nextCursor: tasksPage.nextCursor ?? null, hasMore: Boolean(tasksPage.hasMore) }))
      setConflictBanner(null)
    } catch (err) {
      recordError(err)
      if (err instanceof TuiCenterApiError && err.status === 401) await discoverAuth(client)
    } finally {
      setLoading(false)
    }
  }

  const applySseFrame = (frame: TuiCenterSseFrame) => {
    const prevSeq = lastSeq()
    const nextSeq = frame.seq > prevSeq ? frame.seq : prevSeq
    if (nextSeq !== prevSeq) updateSseState(sseStatus(), nextSeq)
    if (frame.eventType === "connected") return
    const entity = (frame.entityType || "").toUpperCase()
    if (entity === "TASK" && frame.entityId) {
      setTasks((prev) =>
        prev.map((t) =>
          t.taskId === frame.entityId
            ? { ...t, status: typeof frame.payload.status === "string" ? frame.payload.status : t.status, version: frame.entityVersion ?? t.version }
            : t,
        ),
      )
    } else if (entity === "FLEET_NODE" && frame.entityId) {
      setNodes((prev) =>
        prev.map((n) =>
          n.nodeId === frame.entityId
            ? { ...n, status: typeof frame.payload.status === "string" ? frame.payload.status : n.status }
            : n,
        ),
      )
    }
    const m2Patch = applyCenterM2SseEvent(
      { agentPackages: agentPackages(), squadPackages: squadPackages(), peerMessages: peerMessages(), executions: executions(), lastSeq: prevSeq },
      frame,
      props.profile?.tenantId,
    )
    if (m2Patch.handled) {
      setAgentPackages(m2Patch.state.agentPackages)
      setSquadPackages(m2Patch.state.squadPackages)
      setExecutions(m2Patch.state.executions)
      setPeerMessages(m2Patch.state.peerMessages)
      void syncCenterM2SseIncrementally({
        patch: m2Patch,
        activeSection: untrack(activeSection),
        m2Client: untrack(resolvedM2Client),
        onPackagesRefreshed: (agents, squads) => {
          if (agents !== undefined) setAgentPackages(agents)
          if (squads !== undefined) setSquadPackages(squads)
        },
        onPeerInboxRefreshed: (msgs) => setPeerMessages(msgs),
      })
    }
  }

  createEffect(() => {
    void authEpoch()
    const client = props.client
    if (!props.open) {
      packagesLoaded = false
      peersLoaded = false
      return
    }
    packagesLoaded = false
    peersLoaded = false
    untrack(() => {
      if (props.initialTasks) setTasks(props.initialTasks)
      if (props.initialWorks) setWorks(props.initialWorks)
      if (props.initialExecutions) setExecutions(props.initialExecutions)
      if (props.initialAgenda !== undefined) setAgenda(props.initialAgenda ?? null)
      if (props.initialNodes) setNodes(props.initialNodes)
      if (props.initialAgentPackages) setAgentPackages(props.initialAgentPackages)
      if (props.initialSquadPackages) setSquadPackages(props.initialSquadPackages)
      if (props.initialPeerMessages) setPeerMessages(props.initialPeerMessages)
      if (client) void fetchCurrentPage(null)
    })
    if (!client || !client.token) {
      untrack(() => updateSseState("disconnected", lastSeq()))
      return
    }
    const sub = untrack(() =>
      client.subscribeEvents({
        afterSeq: lastSeq(),
        onStatus: (st) => updateSseState(st, lastSeq()),
        onEvent: applySseFrame,
        onError: recordError,
      }),
    )
    onCleanup(() => sub.close())
  })

  createEffect(() => {
    void authEpoch()
    const sec = activeSection()
    const hasAuth = Boolean(props.client?.token || props.m2Client)
    if (!props.open || !hasAuth) return
    untrack(() => {
      if (sec === "dispatch" && !packagesLoaded && agentPackages().length === 0 && squadPackages().length === 0) {
        void fetchM2Packages()
      } else if (sec === "peers" && !peersLoaded && peerMessages().length === 0) {
        void fetchPeerInbox()
      }
    })
  })

  const dispatchRows = createMemo(() => buildDispatchRowItems(agentPackages(), squadPackages(), tasks(), executions()))
  const activeItemsLen = createMemo(() => {
    switch (pane().section) {
      case "tasks": return tasks().length
      case "agenda": return agenda()?.awaitingRuling?.length ?? 0
      case "works": return works().length
      case "fleet": return nodes().length
      case "dispatch": return dispatchRows().length
      case "peers": return peerMessages().length
    }
  })

  const taskWindow = createMemo(() => computeVisibleWindow(tasks(), pane().selectedIndex, VIEWPORT_ROWS))
  const agendaWindow = createMemo(() => computeVisibleWindow(agenda()?.awaitingRuling ?? [], pane().selectedIndex, VIEWPORT_ROWS))
  const workWindow = createMemo(() => computeVisibleWindow(works(), pane().selectedIndex, VIEWPORT_ROWS))
  const nodeWindow = createMemo(() => computeVisibleWindow(nodes(), pane().selectedIndex, VIEWPORT_ROWS))
  const dispatchWindow = createMemo(() => computeVisibleWindow(dispatchRows(), pane().selectedIndex, VIEWPORT_ROWS - 2))
  const peerWindow = createMemo(() => computeVisibleWindow(peerMessages(), pane().selectedIndex, VIEWPORT_ROWS - 2))

  const selectedTask = createMemo(() => tasks()[pane().selectedIndex] ?? tasks()[0] ?? null)
  const selectedAgendaItem = createMemo(() => (agenda()?.awaitingRuling ?? [])[pane().selectedIndex] ?? agenda()?.awaitingRuling?.[0] ?? null)
  const selectedWork = createMemo(() => works()[pane().selectedIndex] ?? works()[0] ?? null)
  const selectedNode = createMemo(() => nodes()[pane().selectedIndex] ?? nodes()[0] ?? null)
  const selectedDispatchRow = createMemo(() => dispatchRows()[pane().selectedIndex] ?? dispatchRows()[0] ?? null)
  const selectedPeerMessage = createMemo(() => peerMessages()[pane().selectedIndex] ?? peerMessages()[0] ?? null)

  const handleAction = async (
    action: NonNullable<CenterDualPaneKeyEffect["action"]>,
    nextState: CenterDualPaneState,
  ) => {
    if (action === "close") {
      props.onClose()
      return
    }
    const cursor = nextState.cursorStack[nextState.pageIndex] ?? null
    if (action === "refresh") {
      if (nextState.section === "dispatch") await fetchM2Packages()
      if (nextState.section === "peers") await fetchPeerInbox()
      await fetchCurrentPage(cursor)
      return
    }
    if (action === "next_page" || action === "prev_page") {
      setStatusLine(`Loading page ${nextState.pageIndex + 1}...`)
      await fetchCurrentPage(cursor)
      setStatusLine(`Page ${nextState.pageIndex + 1}`)
      return
    }
    try {
      const m2 = resolvedM2Client()
      if (m2) {
        const handledM2 = await runDualPaneM2Action({
          action,
          nextState,
          m2Client: m2,
          selectedTask: selectedTask(),
          selectedDispatchRow: selectedDispatchRow(),
          selectedPeerMessage: selectedPeerMessage(),
          allTasks: tasks(),
          allExecutions: executions(),
          onDispatchFeedback: (msg) => {
            setDispatchFeedback(msg)
            setStatusLine(msg)
          },
          onPeerFeedback: (msg) => {
            setPeerFeedback(msg)
            setStatusLine(msg)
          },
          onPeerMessageUpdated: (updated) =>
            setPeerMessages((prev) => prev.map((m) => (m.messageId === updated.messageId ? updated : m))),
          onRefreshCurrent: () => fetchCurrentPage(cursor),
          onRefreshPeers: () => fetchPeerInbox(),
          clearPrompt: () => setPane((p) => ({ ...p, promptMode: null, promptBuffer: "" })),
        })
        if (handledM2) {
          setConflictBanner(null)
          return
        }
      }
      if (!props.client) return
      await runDualPaneCoreAction({
        action,
        nextState,
        client: props.client,
        profile: props.profile,
        authMethods: authMethods(),
        pendingDevice: pendingDevice(),
        selectedTask: selectedTask(),
        selectedAgendaItem: selectedAgendaItem(),
        selectedNode: selectedNode(),
        executions: executions(),
        setAuthMethods,
        setPendingDevice,
        persistSignedInSession,
        setStatusLine,
        openLoginPrompt: () => setPane((p) => ({ ...p, promptMode: "login_token", promptBuffer: "" })),
        clearPrompt: () => setPane((p) => ({ ...p, promptMode: null, promptBuffer: "" })),
        onRefreshCurrent: () => fetchCurrentPage(cursor),
      })
    } catch (err) {
      recordError(err)
      setPane((p) => ({ ...p, promptMode: null, promptBuffer: "" }))
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    const res = reduceCenterDualPaneKey(pane(), key, activeItemsLen())
    setPane(res.state)
    if (res.action) void handleAction(res.action, res.state)
  })

  const activeWindowRange = createMemo(() => {
    const sec = pane().section
    const win =
      sec === "tasks" ? taskWindow()
        : sec === "agenda" ? agendaWindow()
          : sec === "works" ? workWindow()
            : sec === "fleet" ? nodeWindow()
              : sec === "dispatch" ? dispatchWindow()
                : peerWindow()
    return win.total > 0 ? `${win.start + 1}-${win.end}/${win.total}` : "0/0"
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={pane().fullscreen ? 0 : 2}
        left={pane().fullscreen ? 0 : 3}
        right={pane().fullscreen ? 0 : 3}
        bottom={pane().fullscreen ? 0 : 2}
        border={true}
        borderStyle="rounded"
        borderColor={props.theme.info}
        backgroundColor={props.theme.backgroundPanel}
        flexDirection="column"
        padding={1}
        zIndex={65}
      >
        <box flexDirection="row" justifyContent="space-between" width="100%">
          <box flexDirection="row" gap={1}>
            <text fg={props.theme.info}>
              <b>Center Control Plane · {pane().fullscreen ? "FULLSCREEN DUAL-PANE" : "OVERLAY"}</b>
            </text>
            <text fg={props.theme.accent}>
              [{props.profile?.name || "detached"} · tenant:{props.profile?.tenantId || "default"}]
            </text>
          </box>
          <text fg={sseStatus() === "connected" ? props.theme.success : props.theme.warning}>
            SSE:{sseStatus().toUpperCase()} #{lastSeq()} · Page {pane().pageIndex + 1}
            {pane().hasMore ? "+" : ""} · Rows {activeWindowRange()}
            {loading() ? " · loading..." : ""}
          </text>
        </box>

        <Show when={conflictBanner()}>
          <box backgroundColor={props.theme.backgroundElement} paddingLeft={1} paddingRight={1}>
            <text fg={props.theme.error}>! CONFLICT: {conflictBanner()}</text>
          </box>
        </Show>

        <box flexDirection="row" gap={2} marginTop={1} marginBottom={1}>
          {(
            [
              ["tasks", `1:Tasks(${tasks().length})`],
              ["agenda", `2:Agenda(${agenda()?.awaitingRuling?.length ?? 0})`],
              ["works", `3:Works(${works().length})`],
              ["fleet", `4:Fleet(${nodes().length})`],
              ["dispatch", `5:Dispatch(${dispatchRows().length})`],
              ["peers", `6:Peers(${peerMessages().length})`],
            ] as const
          ).map(([id, label]) => (
            <text
              fg={pane().section === id ? props.theme.background : props.theme.textMuted}
              bg={pane().section === id ? props.theme.info : undefined}
            >
              <b> {label} </b>
            </text>
          ))}
        </box>

        <Show
          when={pane().section !== "dispatch" && pane().section !== "peers"}
          fallback={
            <Show
              when={pane().section === "dispatch"}
              fallback={
                <CenterPeerInboxPane
                  theme={props.theme}
                  selectedIndex={pane().selectedIndex}
                  viewportRows={VIEWPORT_ROWS - 2}
                  messages={peerMessages()}
                  feedbackBanner={peerFeedback()}
                />
              }
            >
              <CenterDispatchPane
                theme={props.theme}
                selectedIndex={pane().selectedIndex}
                viewportRows={VIEWPORT_ROWS - 2}
                agentPackages={agentPackages()}
                squadPackages={squadPackages()}
                tasks={tasks()}
                executions={executions()}
                feedbackBanner={dispatchFeedback()}
              />
            </Show>
          }
        >
          <box flexDirection="row" flexGrow={1} gap={2}>
            <CenterDualPaneList
              section={pane().section}
              theme={props.theme}
              selectedIndex={pane().selectedIndex}
              taskWindow={taskWindow()}
              agendaWindow={agendaWindow()}
              workWindow={workWindow()}
              nodeWindow={nodeWindow()}
            />
            <CenterDualPaneInspector
              section={pane().section}
              theme={props.theme}
              selectedTask={selectedTask()}
              selectedAgendaItem={selectedAgendaItem()}
              selectedWork={selectedWork()}
              selectedNode={selectedNode()}
              allTasks={tasks()}
              meshStatus={props.meshStatus}
            />
          </box>
        </Show>

        <Show when={pane().promptMode !== null}>
          <box flexDirection="row" gap={1} marginTop={1} backgroundColor={props.theme.backgroundElement} paddingLeft={1}>
            <text fg={props.theme.warning}>
              <b>
                {pane().promptMode === "steer"
                  ? "Steer >"
                  : pane().promptMode === "escalation"
                    ? "Answer Escalation >"
                    : pane().promptMode === "peer_reply"
                      ? `Reply ${selectedPeerMessage()?.messageId || "peer"} >`
                      : "Auth (token or user:pass) >"}
              </b>
            </text>
            <text fg={props.theme.text}>
              {pane().promptMode === "login_token" ? "*".repeat(pane().promptBuffer.length) : pane().promptBuffer}_
            </text>
            <text fg={props.theme.textDim}>(Enter submit · Esc cancel)</text>
          </box>
        </Show>

        <Show when={statusLine()}>
          <text fg={props.theme.success} marginTop={1}>{statusLine()}</text>
        </Show>

        <text fg={props.theme.textDim} marginTop={1}>
          f fullscreen · 1-6/d/i/Tab · j/k scroll · n/p cursor page · y/x review · v dispatch-review · R/u recover · c/K ack · m reply · s/a/l/r · Esc
        </text>
      </box>
    </Show>
  )
}
