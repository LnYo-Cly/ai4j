import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, onCleanup, untrack } from "solid-js"
import {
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
import type { TuiCenterProfile } from "../client/centerProfileStore.js"
import type { ResolvedTheme } from "../theme/themes.js"

export type CenterPaneSection = "tasks" | "agenda" | "works" | "fleet"
export type CenterPromptMode = null | "steer" | "escalation"

export interface CenterDualPaneState {
  fullscreen: boolean
  section: CenterPaneSection
  selectedIndex: number
  pageIndex: number
  cursorStack: Array<string | null>
  nextCursor: string | null
  hasMore: boolean
  promptMode: CenterPromptMode
  promptBuffer: string
}

export interface CenterDualPaneKeyEffect {
  state: CenterDualPaneState
  action?:
    | "close"
    | "refresh"
    | "next_page"
    | "prev_page"
    | "approve"
    | "reject"
    | "submit_steer"
    | "submit_escalation"
}

export function createCenterDualPaneState(): CenterDualPaneState {
  return {
    fullscreen: true,
    section: "tasks",
    selectedIndex: 0,
    pageIndex: 0,
    cursorStack: [null],
    nextCursor: null,
    hasMore: false,
    promptMode: null,
    promptBuffer: "",
  }
}

const SECTION_ORDER: CenterPaneSection[] = ["tasks", "agenda", "works", "fleet"]

/**
 * Pure deterministic keyboard state machine for the OpenTUI Center Dual-Pane console:
 * - `f`: toggle fullscreen dual-pane vs split modal
 * - `1`-`4` / `tab`: switch section (`tasks` / `agenda` / `works` / `fleet`)
 * - `j`/`k` / `up`/`down`: navigate list
 * - `n`/`p`: server-side cursor pagination next/previous page
 * - `y`: single-key approve (submission or pending fleet node)
 * - `x`: single-key reject / request changes
 * - `s`: trigger inline `steer` prompt for selected task/execution
 * - `a`: trigger inline `escalation` answer prompt
 */
export function reduceCenterDualPaneKey(
  state: CenterDualPaneState,
  key: { name?: string; sequence?: string; ctrl?: boolean },
  listLength: number,
): CenterDualPaneKeyEffect {
  const name = (key.name || "").toLowerCase()

  if (state.promptMode !== null) {
    if (name === "escape") {
      return { state: { ...state, promptMode: null, promptBuffer: "" } }
    }
    if (name === "return" || name === "enter") {
      const action = state.promptMode === "steer" ? "submit_steer" : "submit_escalation"
      return { state, action }
    }
    if (name === "backspace") {
      return { state: { ...state, promptBuffer: state.promptBuffer.slice(0, -1) } }
    }
    if (key.sequence && key.sequence.length === 1 && !key.ctrl && key.sequence >= " ") {
      return { state: { ...state, promptBuffer: state.promptBuffer + key.sequence } }
    }
    return { state }
  }

  if (name === "escape") return { state, action: "close" }
  if (name === "f") return { state: { ...state, fullscreen: !state.fullscreen } }
  if (name === "r") return { state, action: "refresh" }
  if (name === "1") return { state: { ...state, section: "tasks", selectedIndex: 0 } }
  if (name === "2") return { state: { ...state, section: "agenda", selectedIndex: 0 } }
  if (name === "3") return { state: { ...state, section: "works", selectedIndex: 0 } }
  if (name === "4") return { state: { ...state, section: "fleet", selectedIndex: 0 } }
  if (name === "tab") {
    const nextIdx = (SECTION_ORDER.indexOf(state.section) + 1) % SECTION_ORDER.length
    return { state: { ...state, section: SECTION_ORDER[nextIdx], selectedIndex: 0 } }
  }
  if (name === "up" || name === "k") {
    return { state: { ...state, selectedIndex: Math.max(0, state.selectedIndex - 1) } }
  }
  if (name === "down" || name === "j") {
    return {
      state: {
        ...state,
        selectedIndex: Math.min(Math.max(0, listLength - 1), state.selectedIndex + 1),
      },
    }
  }
  if (name === "n" && state.hasMore && state.nextCursor) {
    return {
      state: {
        ...state,
        pageIndex: state.pageIndex + 1,
        cursorStack: [...state.cursorStack, state.nextCursor],
        selectedIndex: 0,
      },
      action: "next_page",
    }
  }
  if (name === "p" && state.pageIndex > 0) {
    return {
      state: {
        ...state,
        pageIndex: state.pageIndex - 1,
        cursorStack: state.cursorStack.slice(0, -1),
        selectedIndex: 0,
      },
      action: "prev_page",
    }
  }
  if (name === "y") return { state, action: "approve" }
  if (name === "x") return { state, action: "reject" }
  if (name === "s") return { state: { ...state, promptMode: "steer", promptBuffer: "" } }
  if (name === "a") return { state: { ...state, promptMode: "escalation", promptBuffer: "" } }
  return { state }
}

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
  const [conflictBanner, setConflictBanner] = createSignal<string | null>(null)
  const [statusLine, setStatusLine] = createSignal<string | null>(null)
  const [loading, setLoading] = createSignal(false)

  const recordError = (err: unknown) => {
    if (err instanceof TuiCenterApiError) {
      setConflictBanner(`[${err.errorCode} HTTP ${err.status}] ${err.upgradeGuidance || err.message}`)
    } else {
      setConflictBanner(err instanceof Error ? err.message : String(err))
    }
  }

  const fetchCurrentPage = async (cursor?: string | null) => {
    const client = props.client
    if (!client) return
    setLoading(true)
    try {
      const [tasksPage, worksPage, execPage, ag, fleet] = await Promise.all([
        client.listTasks({ cursor: cursor ?? undefined, limit: 50 }),
        client.listWorks({ limit: 50 }),
        client.listExecutions({ limit: 50 }),
        client.getAgenda(),
        client.listNodes().catch(() => []),
      ])
      setTasks(tasksPage.items ?? [])
      setWorks(worksPage.items ?? [])
      setExecutions(execPage.items ?? [])
      setAgenda(ag)
      setNodes(fleet)
      setPane((prev) => ({
        ...prev,
        nextCursor: tasksPage.nextCursor ?? null,
        hasMore: Boolean(tasksPage.hasMore),
      }))
      setConflictBanner(null)
    } catch (err) {
      recordError(err)
    } finally {
      setLoading(false)
    }
  }

  const applySseFrame = (frame: TuiCenterSseFrame) => {
    if (frame.seq > lastSeq()) setLastSeq(frame.seq)
    if (frame.eventType === "connected") return
    const entity = (frame.entityType || "").toUpperCase()
    if (entity === "TASK" && frame.entityId) {
      setTasks((prev) =>
        prev.map((t) =>
          t.taskId === frame.entityId
            ? {
                ...t,
                status:
                  typeof frame.payload.status === "string" ? frame.payload.status : t.status,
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
                status:
                  typeof frame.payload.status === "string" ? frame.payload.status : n.status,
              }
            : n,
        ),
      )
    }
  }

  createEffect(() => {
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
    if (!client || !client.token) return
    const sub = client.subscribeEvents({
      afterSeq: lastSeq(),
      onStatus: setSseStatus,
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

  const selectedTask = createMemo(() => tasks()[pane().selectedIndex] ?? tasks()[0] ?? null)
  const selectedAgendaItem = createMemo(
    () => (agenda()?.awaitingRuling ?? [])[pane().selectedIndex] ?? agenda()?.awaitingRuling?.[0] ?? null,
  )
  const selectedNode = createMemo(() => nodes()[pane().selectedIndex] ?? nodes()[0] ?? null)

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
      const curCursor = nextState.cursorStack[nextState.pageIndex] ?? null
      await fetchCurrentPage(curCursor)
      return
    }
    if (action === "next_page" || action === "prev_page") {
      const curCursor = nextState.cursorStack[nextState.pageIndex] ?? null
      setStatusLine(`Loading page ${nextState.pageIndex + 1}...`)
      await fetchCurrentPage(curCursor)
      setStatusLine(`Page ${nextState.pageIndex + 1}`)
      return
    }
    if (!client) return

    try {
      if (action === "approve") {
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
    if (res.action) {
      void handleAction(res.action, res.state)
    }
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
            {pane().hasMore ? "+" : ""}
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
          {/* Left Pane: Paginated List */}
          <box flexDirection="column" width="52%" border={true} borderColor={props.theme.border} padding={1}>
            <Show when={pane().section === "tasks"}>
              <For each={tasks().slice(0, 18)}>
                {(t, idx) => (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={idx() === pane().selectedIndex ? props.theme.backgroundElement : undefined}
                  >
                    <text fg={idx() === pane().selectedIndex ? props.theme.primary : props.theme.textDim}>
                      {idx() === pane().selectedIndex ? "▶" : "·"}
                    </text>
                    <text fg={t.status === "BLOCKED" ? props.theme.error : props.theme.info}>
                      [{t.status}]
                    </text>
                    <text fg={props.theme.text}>{(t.title || t.taskId).slice(0, 38)}</text>
                  </box>
                )}
              </For>
            </Show>
            <Show when={pane().section === "agenda"}>
              <For each={(agenda()?.awaitingRuling ?? []).slice(0, 18)}>
                {(item, idx) => (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={idx() === pane().selectedIndex ? props.theme.backgroundElement : undefined}
                  >
                    <text fg={idx() === pane().selectedIndex ? props.theme.warning : props.theme.textDim}>
                      {idx() === pane().selectedIndex ? "▶" : "·"}
                    </text>
                    <text fg={props.theme.warning}>[{item.kind}]</text>
                    <text fg={props.theme.text}>
                      {(item.title || item.question || item.itemId).slice(0, 38)}
                    </text>
                  </box>
                )}
              </For>
            </Show>
            <Show when={pane().section === "works"}>
              <For each={works().slice(0, 18)}>
                {(w, idx) => (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={idx() === pane().selectedIndex ? props.theme.backgroundElement : undefined}
                  >
                    <text fg={idx() === pane().selectedIndex ? props.theme.primary : props.theme.textDim}>
                      {idx() === pane().selectedIndex ? "▶" : "·"}
                    </text>
                    <text fg={props.theme.success}>[{w.status}]</text>
                    <text fg={props.theme.text}>{(w.title || w.workId).slice(0, 38)}</text>
                  </box>
                )}
              </For>
            </Show>
            <Show when={pane().section === "fleet"}>
              <For each={nodes().slice(0, 18)}>
                {(n, idx) => (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={idx() === pane().selectedIndex ? props.theme.backgroundElement : undefined}
                  >
                    <text fg={idx() === pane().selectedIndex ? props.theme.primary : props.theme.textDim}>
                      {idx() === pane().selectedIndex ? "▶" : "·"}
                    </text>
                    <text fg={n.status === "ACTIVE" ? props.theme.success : props.theme.warning}>
                      [{n.status}]
                    </text>
                    <text fg={props.theme.text}>{n.nodeId}</text>
                  </box>
                )}
              </For>
            </Show>
          </box>

          {/* Right Pane: Inspector & Actions */}
          <box flexDirection="column" flexGrow={1} border={true} borderColor={props.theme.border} padding={1}>
            <Show when={pane().section === "tasks" && selectedTask()}>
              {(t) => (
                <box flexDirection="column" gap={0}>
                  <text fg={props.theme.text}><b>{t().title}</b></text>
                  <text fg={props.theme.textDim}>
                    ID: {t().taskId} · Work: {t().workId || "-"} · Status: {t().status}
                  </text>
                  <Show when={t().blockedReason}>
                    <text fg={props.theme.error}>Blocker: {t().blockedReason}</text>
                  </Show>
                  <Show when={t().budgetUsage?.circuitBroken}>
                    <text fg={props.theme.error}>
                      Circuit Tripped: {t().budgetUsage?.trippedReason || "budget exceeded"}
                    </text>
                  </Show>
                  <text fg={props.theme.textMuted} marginTop={1}>
                    Submission: {t().submissionId || "none"} · Exec: {t().lastExecutionId || "none"}
                  </text>
                </box>
              )}
            </Show>
            <Show when={pane().section === "agenda" && selectedAgendaItem()}>
              {(a) => (
                <box flexDirection="column">
                  <text fg={props.theme.warning}><b>[{a().kind}] {a().title || a().itemId}</b></text>
                  <text fg={props.theme.text}>Question: {a().question || a().reason || "-"}</text>
                  <text fg={props.theme.success}>Recommend: {a().recommend || "-"}</text>
                  <Show when={(a().options?.length ?? 0) > 0}>
                    <text fg={props.theme.textMuted}>Options: {(a().options ?? []).join(" | ")}</text>
                  </Show>
                </box>
              )}
            </Show>
            <Show when={pane().section === "fleet" && selectedNode()}>
              {(n) => (
                <box flexDirection="column">
                  <text fg={props.theme.text}><b>Node {n().nodeId}</b></text>
                  <text fg={props.theme.info}>
                    Status: {n().status} · Active: {n().activeExecutions ?? 0}/{n().maxConcurrentExecutions ?? 4}
                  </text>
                  <text fg={props.theme.textDim}>
                    Proto: v{n().protocolVersion || "1"} · Tags: {(n().tags ?? []).join(", ") || "none"}
                  </text>
                </box>
              )}
            </Show>
          </box>
        </box>

        {/* Inline Prompt Bar for Steer (s) or Escalation Answer (a) */}
        <Show when={pane().promptMode !== null}>
          <box flexDirection="row" gap={1} marginTop={1} backgroundColor={props.theme.backgroundElement} paddingLeft={1}>
            <text fg={props.theme.warning}>
              <b>{pane().promptMode === "steer" ? "Steer >" : "Answer Escalation >"}</b>
            </text>
            <text fg={props.theme.text}>{pane().promptBuffer}_</text>
            <text fg={props.theme.textDim}>(Enter submit · Esc cancel)</text>
          </box>
        </Show>

        <Show when={statusLine()}>
          <text fg={props.theme.success} marginTop={1}>{statusLine()}</text>
        </Show>

        <text fg={props.theme.textDim} marginTop={1}>
          f fullscreen · 1-4/Tab section · n/p cursor page · y approve · x reject · s steer · a answer · r refresh · Esc close
        </text>
      </box>
    </Show>
  )
}
