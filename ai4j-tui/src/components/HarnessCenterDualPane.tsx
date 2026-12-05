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
import {
  type TuiCenterProfile,
  upsertCenterProfileInFile,
} from "../client/centerProfileStore.js"
import { buildUpdatedSessionProfile } from "../client/centerRuntimeController.js"
import type { TuiMeshStatus } from "../commands/meshCommand.js"
import type { ResolvedTheme } from "../theme/themes.js"
import {
  type CenterDualPaneKeyEffect,
  type CenterDualPaneState,
  type CenterPaneSection,
  type CenterPromptMode,
  type VisibleWindow,
  computeVisibleWindow,
  createCenterDualPaneState,
  reduceCenterDualPaneKey,
} from "./centerDualPaneState.js"
import { CenterDualPaneInspector, CenterDualPaneList } from "./CenterDualPaneInspector.js"

export {
  computeVisibleWindow,
  createCenterDualPaneState,
  reduceCenterDualPaneKey,
  type CenterDualPaneKeyEffect,
  type CenterDualPaneState,
  type CenterPaneSection,
  type CenterPromptMode,
  type VisibleWindow,
}

const VIEWPORT_ROWS = 18

export interface HarnessCenterDualPaneProps {
  open: boolean
  theme: ResolvedTheme
  profile: TuiCenterProfile | null
  client: TuiCenterClient | null
  initialTasks?: TuiCenterTask[]
  initialWorks?: TuiCenterWork[]
  initialExecutions?: TuiCenterExecution[]
  initialAgenda?: TuiSupervisoryAgenda | null
  initialNodes?: TuiFleetNode[]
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
  const [sseStatus, setSseStatus] = createSignal<TuiSseStatus>("disconnected")
  const [lastSeq, setLastSeq] = createSignal(0)
  const [authEpoch, setAuthEpoch] = createSignal(0)
  const [authMethods, setAuthMethods] = createSignal<TuiAuthCapabilityManifest[]>([])
  const [pendingDevice, setPendingDevice] = createSignal<DeviceCodeStartResult | null>(null)
  const [conflictBanner, setConflictBanner] = createSignal<string | null>(null)
  const [statusLine, setStatusLine] = createSignal<string | null>(null)
  const [loading, setLoading] = createSignal(false)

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
    if (session.accessToken) {
      client.setSession(session.accessToken, session.principal?.tenantId)
    }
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
      props.onSnapshotUpdated?.({
        works: nextWorks,
        tasks: nextTasks,
        executions: nextExecs,
        agenda: ag,
      })
      setPane((prev) => ({
        ...prev,
        nextCursor: tasksPage.nextCursor ?? null,
        hasMore: Boolean(tasksPage.hasMore),
      }))
      setConflictBanner(null)
    } catch (err) {
      recordError(err)
      if (err instanceof TuiCenterApiError && err.status === 401) {
        await discoverAuth(client)
      }
    } finally {
      setLoading(false)
    }
  }

  const applySseFrame = (frame: TuiCenterSseFrame) => {
    const nextSeq = frame.seq > lastSeq() ? frame.seq : lastSeq()
    if (nextSeq !== lastSeq()) {
      updateSseState(sseStatus(), nextSeq)
    }
    if (frame.eventType === "connected") return
    const entity = (frame.entityType || "").toUpperCase()
    if (entity === "TASK" && frame.entityId) {
      setTasks((prev) =>
        prev.map((t) =>
          t.taskId === frame.entityId
            ? {
                ...t,
                status: typeof frame.payload.status === "string" ? frame.payload.status : t.status,
                version: frame.entityVersion ?? t.version,
              }
            : t,
        ),
      )
    } else if (entity === "FLEET_NODE" && frame.entityId) {
      setNodes((prev) =>
        prev.map((n) =>
          n.nodeId === frame.entityId
            ? {
                ...n,
                status: typeof frame.payload.status === "string" ? frame.payload.status : n.status,
              }
            : n,
        ),
      )
    }
  }

  createEffect(() => {
    void authEpoch()
    if (!props.open) return
    untrack(() => {
      if (props.initialTasks) setTasks(props.initialTasks)
      if (props.initialWorks) setWorks(props.initialWorks)
      if (props.initialExecutions) setExecutions(props.initialExecutions)
      if (props.initialAgenda !== undefined) setAgenda(props.initialAgenda ?? null)
      if (props.initialNodes) setNodes(props.initialNodes)
      if (props.client) void fetchCurrentPage(null)
    })

    const client = props.client
    if (!client || !client.token) {
      updateSseState("disconnected", lastSeq())
      return
    }
    const sub = client.subscribeEvents({
      afterSeq: lastSeq(),
      onStatus: (st) => updateSseState(st, lastSeq()),
      onEvent: applySseFrame,
      onError: recordError,
    })
    onCleanup(() => sub.close())
  })

  const activeItemsLen = createMemo(() => {
    switch (pane().section) {
      case "tasks":
        return tasks().length
      case "agenda":
        return agenda()?.awaitingRuling?.length ?? 0
      case "works":
        return works().length
      case "fleet":
        return nodes().length
    }
  })

  const taskWindow = createMemo(() => computeVisibleWindow(tasks(), pane().selectedIndex, VIEWPORT_ROWS))
  const agendaWindow = createMemo(() =>
    computeVisibleWindow(agenda()?.awaitingRuling ?? [], pane().selectedIndex, VIEWPORT_ROWS),
  )
  const workWindow = createMemo(() => computeVisibleWindow(works(), pane().selectedIndex, VIEWPORT_ROWS))
  const nodeWindow = createMemo(() => computeVisibleWindow(nodes(), pane().selectedIndex, VIEWPORT_ROWS))

  const selectedTask = createMemo(() => tasks()[pane().selectedIndex] ?? tasks()[0] ?? null)
  const selectedAgendaItem = createMemo(
    () => (agenda()?.awaitingRuling ?? [])[pane().selectedIndex] ?? agenda()?.awaitingRuling?.[0] ?? null,
  )
  const selectedWork = createMemo(() => works()[pane().selectedIndex] ?? works()[0] ?? null)
  const selectedNode = createMemo(() => nodes()[pane().selectedIndex] ?? nodes()[0] ?? null)

  const handleLoginKey = async (client: TuiCenterClient) => {
    const existingDevice = pendingDevice()
    if (existingDevice && existingDevice.mode === "device_code" && existingDevice.deviceCode) {
      const session = await client.completeDeviceCodeExchange(existingDevice, {
        tenantId: props.profile?.tenantId,
      })
      persistSignedInSession(client, session, existingDevice.providerId)
      setStatusLine(`Signed in via Device Code (${session.principal.principalId})`)
      return
    }
    let methods = authMethods()
    if (methods.length === 0) {
      const disc = await client.discoverAuthMethods()
      methods = disc.methods ?? []
      setAuthMethods(methods)
    }
    const primary =
      methods.find((m) => m.authMode === "LOCAL_SINGLE_OWNER") ||
      methods.find((m) => m.authMode === "OIDC_SSO") ||
      methods.find((m) => m.authMode === "PASSWORD_TOKEN") ||
      methods[0]

    if (!primary) {
      setPane((p) => ({ ...p, promptMode: "login_token", promptBuffer: "" }))
      return
    }
    if (primary.authMode === "LOCAL_SINGLE_OWNER") {
      const session = await client.login({
        providerId: primary.providerId,
        type: "LOCAL",
        tenantId: props.profile?.tenantId,
      })
      persistSignedInSession(client, session, primary.providerId)
      setStatusLine(`Signed in (${primary.providerId}: ${session.principal.principalId})`)
      return
    }
    if (primary.authMode === "OIDC_SSO") {
      const started = await client.startDeviceOrOidcLogin(primary)
      setPendingDevice(started)
      if (started.mode === "device_code") {
        setStatusLine(
          `Device Code: open ${started.verificationUriComplete || started.verificationUri} code=${started.userCode || "-"} then press 'l' again`,
        )
        return
      }
      setStatusLine(`OIDC: open ${started.verificationUri} then paste Bearer token below`)
      setPane((p) => ({ ...p, promptMode: "login_token", promptBuffer: "" }))
      return
    }
    setStatusLine(`Enter username:password or Bearer token for ${primary.providerId}`)
    setPane((p) => ({ ...p, promptMode: "login_token", promptBuffer: "" }))
  }

  const handleAction = async (
    action: NonNullable<CenterDualPaneKeyEffect["action"]>,
    nextState: CenterDualPaneState,
  ) => {
    if (action === "close") {
      props.onClose()
      return
    }
    const client = props.client
    if (action === "refresh") {
      await fetchCurrentPage(nextState.cursorStack[nextState.pageIndex] ?? null)
      return
    }
    if (action === "next_page" || action === "prev_page") {
      setStatusLine(`Loading page ${nextState.pageIndex + 1}...`)
      await fetchCurrentPage(nextState.cursorStack[nextState.pageIndex] ?? null)
      setStatusLine(`Page ${nextState.pageIndex + 1}`)
      return
    }
    if (!client) return

    try {
      if (action === "login") {
        await handleLoginKey(client)
      } else if (action === "submit_login_token") {
        const raw = nextState.promptBuffer.trim()
        setPane((p) => ({ ...p, promptMode: null, promptBuffer: "" }))
        if (!raw) return
        const primary = authMethods()[0]
        const colonIdx = raw.indexOf(":")
        if (colonIdx > 0 && !raw.includes(".") && primary?.authMode === "PASSWORD_TOKEN") {
          const session = await client.login({
            providerId: primary.providerId,
            type: "PASSWORD",
            tenantId: props.profile?.tenantId,
            username: raw.slice(0, colonIdx),
            password: raw.slice(colonIdx + 1),
          })
          persistSignedInSession(client, session, primary.providerId)
          setStatusLine(`Signed in as ${session.principal.principalId}`)
        } else {
          client.setSession(raw, props.profile?.tenantId)
          const principal = await client.me()
          persistSignedInSession(
            client,
            { principal, accessToken: raw, tokenType: "Bearer" },
            primary?.providerId,
          )
          setStatusLine(`Authenticated as ${principal.displayName || principal.principalId}`)
        }
      } else if (action === "approve") {
        if (nextState.section === "fleet" && selectedNode()?.status === "PENDING_APPROVAL") {
          const n = selectedNode()!
          await client.approveNode(n.nodeId)
          setStatusLine(`Approved node ${n.nodeId}`)
          await fetchCurrentPage(nextState.cursorStack[nextState.pageIndex] ?? null)
          return
        }
        const ag = selectedAgendaItem()
        const task = selectedTask()
        const subId = nextState.section === "agenda" ? ag?.submissionId : task?.submissionId
        const taskId = nextState.section === "agenda" ? ag?.taskId : task?.taskId
        if (subId && taskId) {
          await client.approveAndCompleteSubmission(taskId, subId)
          setStatusLine(`Approved & completed ${taskId}`)
          await fetchCurrentPage(nextState.cursorStack[nextState.pageIndex] ?? null)
        }
      } else if (action === "reject") {
        const subId =
          nextState.section === "agenda" ? selectedAgendaItem()?.submissionId : selectedTask()?.submissionId
        if (subId) {
          await client.requestChangesOnSubmission(subId)
          setStatusLine(`Requested changes on ${subId}`)
          await fetchCurrentPage(nextState.cursorStack[nextState.pageIndex] ?? null)
        }
      } else if (action === "submit_steer") {
        const instr = nextState.promptBuffer.trim()
        const task = selectedTask()
        const exec = executions().find((e) => e.taskId === task?.taskId)
        const execId = exec?.executionId || task?.lastExecutionId
        if (instr && execId) {
          await client.steerExecution(execId, {
            expectedTaskId: task?.taskId,
            expectedVersion: exec?.version,
            instructions: instr,
          })
          setStatusLine(`Steered ${execId}`)
        }
        setPane((p) => ({ ...p, promptMode: null, promptBuffer: "" }))
      } else if (action === "submit_escalation") {
        const item = selectedAgendaItem()
        const escId = item?.escalationId || item?.itemId
        const ans = (nextState.promptBuffer.trim() || item?.recommend || "").trim()
        if (escId && ans) {
          await client.answerEscalation(escId, { answer: ans })
          setStatusLine(`Answered escalation ${escId}`)
          await fetchCurrentPage(nextState.cursorStack[nextState.pageIndex] ?? null)
        }
        setPane((p) => ({ ...p, promptMode: null, promptBuffer: "" }))
      }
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
    const win =
      pane().section === "tasks"
        ? taskWindow()
        : pane().section === "agenda"
          ? agendaWindow()
          : pane().section === "works"
            ? workWindow()
            : nodeWindow()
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
        {/* Top Status Header */}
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

        {/* Section Tabs */}
        <box flexDirection="row" gap={2} marginTop={1} marginBottom={1}>
          {(
            [
              ["tasks", `1:Tasks(${tasks().length})`],
              ["agenda", `2:Agenda(${agenda()?.awaitingRuling?.length ?? 0})`],
              ["works", `3:Works(${works().length})`],
              ["fleet", `4:Fleet(${nodes().length})`],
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

        {/* Dual-Pane Body */}
        <box flexDirection="row" flexGrow={1} gap={2}>
          {/* Left Pane: Sliding-Window Paginated List */}
          <CenterDualPaneList
            section={pane().section}
            theme={props.theme}
            selectedIndex={pane().selectedIndex}
            taskWindow={taskWindow()}
            agendaWindow={agendaWindow()}
            workWindow={workWindow()}
            nodeWindow={nodeWindow()}
          />

          {/* Right Pane: Inspector & Actions */}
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

        {/* Inline Prompt Bar for Steer (s), Escalation Answer (a), or Auth Login (l) */}
        <Show when={pane().promptMode !== null}>
          <box flexDirection="row" gap={1} marginTop={1} backgroundColor={props.theme.backgroundElement} paddingLeft={1}>
            <text fg={props.theme.warning}>
              <b>
                {pane().promptMode === "steer"
                  ? "Steer >"
                  : pane().promptMode === "escalation"
                    ? "Answer Escalation >"
                    : "Auth (token or user:pass) >"}
              </b>
            </text>
            <text fg={props.theme.text}>
              {pane().promptMode === "login_token"
                ? "*".repeat(pane().promptBuffer.length)
                : pane().promptBuffer}
              _
            </text>
            <text fg={props.theme.textDim}>(Enter submit · Esc cancel)</text>
          </box>
        </Show>

        <Show when={statusLine()}>
          <text fg={props.theme.success} marginTop={1}>{statusLine()}</text>
        </Show>

        <text fg={props.theme.textDim} marginTop={1}>
          f fullscreen · 1-4/Tab · j/k scroll · n/p cursor page · y approve · x reject · s steer · a answer · l login · r refresh · Esc close
        </text>
      </box>
    </Show>
  )
}
