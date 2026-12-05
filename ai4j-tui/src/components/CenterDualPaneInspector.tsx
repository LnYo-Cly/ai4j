import { For, Show } from "solid-js"
import type {
  TuiCenterAgendaItem,
  TuiCenterTask,
  TuiCenterWork,
  TuiFleetNode,
} from "../client/centerClient.js"
import type { TuiMeshStatus } from "../commands/meshCommand.js"
import type { ResolvedTheme } from "../theme/themes.js"
import type { CenterPaneSection, VisibleWindow } from "./centerDualPaneState.js"

export interface CenterDualPaneListProps {
  section: CenterPaneSection
  theme: ResolvedTheme
  selectedIndex: number
  taskWindow: VisibleWindow<TuiCenterTask>
  agendaWindow: VisibleWindow<TuiCenterAgendaItem>
  workWindow: VisibleWindow<TuiCenterWork>
  nodeWindow: VisibleWindow<TuiFleetNode>
}

export function CenterDualPaneList(props: CenterDualPaneListProps) {
  return (
    <box flexDirection="column" width="52%" border={true} borderColor={props.theme.border} padding={1}>
      <Show when={props.section === "tasks"}>
        <For each={props.taskWindow.items}>
          {(t, idx) => {
            const absIdx = () => props.taskWindow.start + idx()
            return (
              <box
                flexDirection="row"
                gap={1}
                backgroundColor={absIdx() === props.selectedIndex ? props.theme.backgroundElement : undefined}
              >
                <text fg={absIdx() === props.selectedIndex ? props.theme.primary : props.theme.textDim}>
                  {absIdx() === props.selectedIndex ? "▶" : "·"}
                </text>
                <text fg={t.status === "BLOCKED" ? props.theme.error : props.theme.info}>
                  [{t.status}]
                </text>
                <text fg={props.theme.text}>{(t.title || t.taskId).slice(0, 38)}</text>
              </box>
            )
          }}
        </For>
      </Show>
      <Show when={props.section === "agenda"}>
        <For each={props.agendaWindow.items}>
          {(item, idx) => {
            const absIdx = () => props.agendaWindow.start + idx()
            return (
              <box
                flexDirection="row"
                gap={1}
                backgroundColor={absIdx() === props.selectedIndex ? props.theme.backgroundElement : undefined}
              >
                <text fg={absIdx() === props.selectedIndex ? props.theme.warning : props.theme.textDim}>
                  {absIdx() === props.selectedIndex ? "▶" : "·"}
                </text>
                <text fg={props.theme.warning}>[{item.kind}]</text>
                <text fg={props.theme.text}>
                  {(item.title || item.question || item.itemId).slice(0, 38)}
                </text>
              </box>
            )
          }}
        </For>
      </Show>
      <Show when={props.section === "works"}>
        <For each={props.workWindow.items}>
          {(w, idx) => {
            const absIdx = () => props.workWindow.start + idx()
            return (
              <box
                flexDirection="row"
                gap={1}
                backgroundColor={absIdx() === props.selectedIndex ? props.theme.backgroundElement : undefined}
              >
                <text fg={absIdx() === props.selectedIndex ? props.theme.primary : props.theme.textDim}>
                  {absIdx() === props.selectedIndex ? "▶" : "·"}
                </text>
                <text fg={props.theme.success}>[{w.status}]</text>
                <text fg={props.theme.text}>{(w.title || w.workId).slice(0, 38)}</text>
              </box>
            )
          }}
        </For>
      </Show>
      <Show when={props.section === "fleet"}>
        <For each={props.nodeWindow.items}>
          {(n, idx) => {
            const absIdx = () => props.nodeWindow.start + idx()
            return (
              <box
                flexDirection="row"
                gap={1}
                backgroundColor={absIdx() === props.selectedIndex ? props.theme.backgroundElement : undefined}
              >
                <text fg={absIdx() === props.selectedIndex ? props.theme.primary : props.theme.textDim}>
                  {absIdx() === props.selectedIndex ? "▶" : "·"}
                </text>
                <text fg={n.status === "ACTIVE" ? props.theme.success : props.theme.warning}>
                  [{n.status}]
                </text>
                <text fg={props.theme.text}>{n.nodeId}</text>
              </box>
            )
          }}
        </For>
      </Show>
    </box>
  )
}

export interface CenterDualPaneInspectorProps {
  section: CenterPaneSection
  theme: ResolvedTheme
  selectedTask: TuiCenterTask | null
  selectedAgendaItem: TuiCenterAgendaItem | null
  selectedWork: TuiCenterWork | null
  selectedNode: TuiFleetNode | null
  allTasks: TuiCenterTask[]
  meshStatus?: TuiMeshStatus | null
}

export function CenterDualPaneInspector(props: CenterDualPaneInspectorProps) {
  return (
    <box flexDirection="column" flexGrow={1} border={true} borderColor={props.theme.border} padding={1}>
      <Show when={props.section === "tasks" && props.selectedTask}>
        {(t) => (
          <box flexDirection="column" gap={0}>
            <text fg={props.theme.text}>
              <b>{t().title}</b>
            </text>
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
      <Show when={props.section === "agenda" && props.selectedAgendaItem}>
        {(a) => (
          <box flexDirection="column">
            <text fg={props.theme.warning}>
              <b>
                [{a().kind}] {a().title || a().itemId}
              </b>
            </text>
            <text fg={props.theme.text}>Question: {a().question || a().reason || "-"}</text>
            <text fg={props.theme.success}>Recommend: {a().recommend || "-"}</text>
            <Show when={(a().options?.length ?? 0) > 0}>
              <text fg={props.theme.textMuted}>Options: {(a().options ?? []).join(" | ")}</text>
            </Show>
          </box>
        )}
      </Show>
      <Show when={props.section === "works" && props.selectedWork}>
        {(w) => {
          const childTasks = () => props.allTasks.filter((t) => t.workId === w().workId)
          const blockedCount = () =>
            childTasks().filter((t) => t.status === "BLOCKED" || Boolean(t.blockedReason)).length
          return (
            <box flexDirection="column">
              <text fg={props.theme.text}>
                <b>{w().title}</b>
              </text>
              <text fg={props.theme.textDim}>
                Work: {w().workId} · Status: {w().status} · Scope: {w().scopeKey || "-"}
              </text>
              <Show when={w().goal}>
                <text fg={props.theme.textMuted}>Goal: {w().goal}</text>
              </Show>
              <text fg={blockedCount() > 0 ? props.theme.error : props.theme.success} marginTop={1}>
                Page Tasks: {childTasks().length} · Blocked: {blockedCount()}
              </text>
            </box>
          )
        }}
      </Show>
      <Show when={props.section === "fleet" && props.selectedNode}>
        {(n) => (
          <box flexDirection="column">
            <text fg={props.theme.text}>
              <b>Node {n().nodeId}</b>
            </text>
            <text fg={props.theme.info}>
              Status: {n().status} · Active: {n().activeExecutions ?? 0}/
              {n().maxConcurrentExecutions ?? 4}
            </text>
            <text fg={props.theme.textDim}>
              Proto: v{n().protocolVersion || "1"} · Tags: {(n().tags ?? []).join(", ") || "none"}
            </text>
          </box>
        )}
      </Show>
      <Show when={props.section === "fleet" && props.meshStatus}>
        {(mesh) => (
          <box flexDirection="column" marginTop={props.selectedNode ? 1 : 0}>
            <text fg={mesh().state === "CONNECTED" ? props.theme.success : mesh().state === "UNAVAILABLE" ? props.theme.warning : props.theme.info}>
              <b>EasyTier Mesh: [{mesh().state}]</b>
            </text>
            <Show
              when={mesh().installed && mesh().state !== "UNAVAILABLE"}
              fallback={
                <text fg={props.theme.warning}>
                  {mesh().message || "easytier-core not installed on host (use /mesh status for guidance)"}
                </text>
              }
            >
              <text fg={props.theme.textDim}>
                Net: {mesh().networkName || "ai4j-mesh"} · IPv4: {mesh().virtualIpv4 || "unassigned"} · Peers: {(mesh().peers ?? []).length}
              </text>
              <For each={(mesh().peers ?? []).slice(0, 4)}>
                {(peer) => (
                  <text fg={props.theme.textMuted}>
                    • {peer.hostname || peer.peerId || "peer"} ({peer.ipv4 || "-"})
                    {typeof peer.latencyMs === "number" ? ` ${peer.latencyMs.toFixed(1)}ms` : ""}
                  </text>
                )}
              </For>
            </Show>
          </box>
        )}
      </Show>
    </box>
  )
}
