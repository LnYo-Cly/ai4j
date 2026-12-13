import { For, Show, createMemo } from "solid-js"
import type { TuiCenterExecution, TuiCenterTask } from "../client/centerClient.js"
import type { TuiAgentBlueprintRecord, TuiSquadPackageRecord } from "../client/centerDispatchTypes.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { computeVisibleWindow } from "./centerDualPaneState.js"

export type DispatchRowItem =
  | { kind: "agent"; key: string; pkg: TuiAgentBlueprintRecord }
  | { kind: "squad"; key: string; pkg: TuiSquadPackageRecord }
  | { kind: "review_task"; key: string; task: TuiCenterTask }
  | { kind: "execution"; key: string; execution: TuiCenterExecution }

export function buildDispatchRowItems(
  agentPackages: readonly TuiAgentBlueprintRecord[],
  squadPackages: readonly TuiSquadPackageRecord[],
  tasks: readonly TuiCenterTask[],
  executions: readonly TuiCenterExecution[],
): DispatchRowItem[] {
  const rows: DispatchRowItem[] = []
  for (const pkg of agentPackages) {
    rows.push({ kind: "agent", key: `agent:${pkg.blueprintId || pkg.name}`, pkg })
  }
  for (const pkg of squadPackages) {
    rows.push({ kind: "squad", key: `squad:${pkg.squadPackageId || pkg.name}`, pkg })
  }
  for (const task of tasks) {
    if ((task.status || "").toUpperCase() === "IN_REVIEW") {
      rows.push({ kind: "review_task", key: `review:${task.taskId}`, task })
    }
  }
  for (const execution of executions) {
    rows.push({ kind: "execution", key: `exec:${execution.executionId}`, execution })
  }
  return rows
}

export interface CenterDispatchPaneProps {
  theme: ResolvedTheme
  selectedIndex: number
  viewportRows?: number
  agentPackages: TuiAgentBlueprintRecord[]
  squadPackages: TuiSquadPackageRecord[]
  tasks: TuiCenterTask[]
  executions: TuiCenterExecution[]
  feedbackBanner?: string | null
}

function rowLabel(row: DispatchRowItem): { badge: string; title: string } {
  if (row.kind === "agent") {
    const model = row.pkg.model ? ` · ${row.pkg.model}` : ""
    return { badge: "[AGENT]", title: `${row.pkg.name} v${row.pkg.version}${model}` }
  }
  if (row.kind === "squad") {
    const leader = row.pkg.leaderAgentId ? ` · leader=${row.pkg.leaderAgentId}` : ""
    return { badge: "[SQUAD]", title: `${row.pkg.name} v${row.pkg.version}${leader}` }
  }
  if (row.kind === "review_task") {
    return { badge: "[IN_REVIEW]", title: `${row.task.taskId} ${row.task.title}` }
  }
  const kindTag = row.execution.executionKind === "REVIEW" ? ":REV" : ""
  return {
    badge: `[${row.execution.status}${kindTag}]`,
    title: `${row.execution.executionId} · ${row.execution.taskId}`,
  }
}

export function CenterDispatchPane(props: CenterDispatchPaneProps) {
  const rows = createMemo(() =>
    buildDispatchRowItems(props.agentPackages, props.squadPackages, props.tasks, props.executions),
  )
  const visible = createMemo(() =>
    computeVisibleWindow(rows(), props.selectedIndex, props.viewportRows ?? 16),
  )
  const selected = createMemo(() => rows()[props.selectedIndex] ?? rows()[0] ?? null)
  const inReviewCount = createMemo(
    () => props.tasks.filter((t) => (t.status || "").toUpperCase() === "IN_REVIEW").length,
  )
  const recoverableCount = createMemo(
    () =>
      props.executions.filter((e) => {
        const st = (e.status || "").toUpperCase()
        return st === "RUNNING" || st === "CLAIMED" || st === "UNKNOWN" || st === "WAITING"
      }).length,
  )

  return (
    <box flexDirection="row" flexGrow={1} gap={2}>
      {/* Left Pane: Packages, IN_REVIEW Tasks & Active Executions */}
      <box flexDirection="column" width="52%" border={true} borderColor={props.theme.border} padding={1}>
        <text fg={props.theme.info}>
          <b>
            Dispatch · Agents({props.agentPackages.length}) Squads({props.squadPackages.length}) · Review({inReviewCount()}) Execs({props.executions.length})
          </b>
        </text>
        <Show
          when={visible().items.length > 0}
          fallback={
            <text fg={props.theme.textDim} marginTop={1}>
              No Agent/Squad packages, IN_REVIEW tasks, or executions in current scope.
            </text>
          }
        >
          <box flexDirection="column" marginTop={1}>
            <For each={visible().items}>
              {(item, idx) => {
                const absIdx = () => visible().start + idx()
                const label = rowLabel(item)
                const badgeColor =
                  item.kind === "agent"
                    ? props.theme.info
                    : item.kind === "squad"
                      ? props.theme.accent
                      : item.kind === "review_task"
                        ? props.theme.warning
                        : item.execution.status === "UNKNOWN"
                          ? props.theme.error
                          : props.theme.success
                return (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={absIdx() === props.selectedIndex ? props.theme.backgroundElement : undefined}
                  >
                    <text fg={absIdx() === props.selectedIndex ? props.theme.primary : props.theme.textDim}>
                      {absIdx() === props.selectedIndex ? "▶" : "·"}
                    </text>
                    <text fg={badgeColor}>{label.badge}</text>
                    <text fg={props.theme.text}>{label.title.slice(0, 38)}</text>
                  </box>
                )
              }}
            </For>
          </box>
        </Show>
      </box>

      {/* Right Pane: Inspector + Quick Dispatch-Review & Recovery Controls */}
      <box flexDirection="column" flexGrow={1} border={true} borderColor={props.theme.border} padding={1}>
        <Show when={props.feedbackBanner}>
          <box backgroundColor={props.theme.backgroundElement} paddingLeft={1} paddingRight={1} marginBottom={1}>
            <text fg={props.theme.success}>M2: {props.feedbackBanner}</text>
          </box>
        </Show>

        <Show
          when={selected()}
          fallback={<text fg={props.theme.textDim}>Select a package, IN_REVIEW task, or execution to inspect.</text>}
        >
          {(sel) => (
            <box flexDirection="column">
              <Show when={sel().kind === "agent" ? (sel() as Extract<DispatchRowItem, { kind: "agent" }>).pkg : null}>
                {(pkg) => {
                  const tags = () =>
                    Array.isArray(pkg().metadata?.requiredTags)
                      ? (pkg().metadata?.requiredTags as string[]).join(", ")
                      : "-"
                  return (
                    <box flexDirection="column">
                      <text fg={props.theme.info}>
                        <b>Agent Package: {pkg().name} (v{pkg().version})</b>
                      </text>
                      <text fg={props.theme.textDim}>
                        Model: {pkg().model || "-"} · ReviewEligible: {Boolean(pkg().metadata?.reviewEligible) ? "yes" : "no"}
                      </text>
                      <text fg={props.theme.textMuted}>Required Tags: {tags()}</text>
                      <text fg={props.theme.textMuted}>
                        Capabilities: {(pkg().capabilities ?? []).join(", ") || "-"}
                      </text>
                      <Show when={pkg().description}>
                        <text fg={props.theme.text} marginTop={1}>{pkg().description}</text>
                      </Show>
                    </box>
                  )
                }}
              </Show>

              <Show when={sel().kind === "squad" ? (sel() as Extract<DispatchRowItem, { kind: "squad" }>).pkg : null}>
                {(pkg) => (
                  <box flexDirection="column">
                    <text fg={props.theme.accent}>
                      <b>Squad Package: {pkg().name} (v{pkg().version})</b>
                    </text>
                    <text fg={props.theme.textDim}>
                      Leader: {pkg().leaderAgentId || "-"} · Members: {(pkg().memberAgentIds ?? []).join(", ") || "-"}
                    </text>
                    <text fg={props.theme.textMuted}>
                      Required Tags: {(pkg().requiredTags ?? []).join(", ") || "-"}
                    </text>
                    <text fg={props.theme.textMuted}>
                      Review Policy: {pkg().reviewPolicy || "-"}
                    </text>
                  </box>
                )}
              </Show>

              <Show when={sel().kind === "review_task" ? (sel() as Extract<DispatchRowItem, { kind: "review_task" }>).task : null}>
                {(task) => (
                  <box flexDirection="column">
                    <text fg={props.theme.warning}>
                      <b>IN_REVIEW Task: {task().title}</b>
                    </text>
                    <text fg={props.theme.textDim}>
                      Task: {task().taskId} · Submission: {task().submissionId || "latest"} · Node: {task().targetNodeId || "auto"}
                    </text>
                    <text fg={props.theme.success} marginTop={1}>
                      Action: press 'v' to dispatch independent review (self-review blocked)
                    </text>
                  </box>
                )}
              </Show>

              <Show when={sel().kind === "execution" ? (sel() as Extract<DispatchRowItem, { kind: "execution" }>).execution : null}>
                {(ex) => (
                  <box flexDirection="column">
                    <text fg={props.theme.text}>
                      <b>Execution: {ex().executionId} [{ex().status}]</b>
                    </text>
                    <text fg={props.theme.textDim}>
                      Task: {ex().taskId} · Kind: {ex().executionKind || "IMPLEMENTATION"} · Agent: {ex().agentId || "-"}
                    </text>
                    <text fg={props.theme.textMuted}>
                      Node: {ex().assignedNodeId || ex().targetNodeId || "-"} · Lease: {ex().leaseId || "-"} · Fence: {ex().fencingToken ?? 0}
                    </text>
                    <Show when={(ex().requiredTags?.length ?? 0) > 0}>
                      <text fg={props.theme.textMuted}>Tags: {(ex().requiredTags ?? []).join(", ")}</text>
                    </Show>
                    <text fg={props.theme.warning} marginTop={1}>
                      Action: press 'R' (Shift+R) to recover execution · 'u' stale sweep
                    </text>
                  </box>
                )}
              </Show>
            </box>
          )}
        </Show>

        <box flexDirection="column" marginTop={1}>
          <text fg={props.theme.textDim}>
            Summary: {inReviewCount()} IN_REVIEW task(s) · {recoverableCount()} recoverable exec(s)
          </text>
          <text fg={props.theme.textDim}>
            Keys: v dispatch-review · R recover exec · u stale sweep · /dispatch &lt;taskId&gt; --preview
          </text>
        </box>
      </box>
    </box>
  )
}
