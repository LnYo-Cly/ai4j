import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
import type { DecisionsApiClient } from "../client/decisionsClient.js"
import type { HarnessOverviewPayload } from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { HarnessDecisionsTab } from "./HarnessDecisionsTab.js"
import { HarnessRuntimesTab } from "./HarnessRuntimesTab.js"

type HarnessModalTab = "tasks" | "reviews" | "knowledge" | "fleet" | "runtimes" | "assets" | "decisions"
const TAB_KEYS: Record<string, HarnessModalTab> = {
  "1": "tasks", "2": "reviews", "3": "knowledge", "4": "fleet", "5": "runtimes", "6": "assets", "7": "decisions",
}

const LIFECYCLE_STAGES = ["Plan", "Exec", "Submit", "Review", "Done"] as const

export interface HarnessModalProps {
  open: boolean
  theme: ResolvedTheme
  overview: HarnessOverviewPayload | null
  workspaceLabel?: string
  onRefresh?: () => Promise<HarnessOverviewPayload | null>
  onApproveAndComplete?: (taskId: string, submissionId: string, submissionDigest?: string) => Promise<void>
  onRequestChanges?: (submissionId: string) => Promise<void>
  onDecideDecision?: (decisionId: string, status: "ACCEPTED" | "REJECTED") => Promise<void>
  onToggleCloseoutProfile?: (nextProfile: "standard" | "strict") => Promise<void>
  onProbeNode?: (nodeId: string) => Promise<void>
  onProbeRuntime?: (runtimeId: string) => Promise<void>
  onDetectRuntimes?: () => Promise<void>
  onToggleInboundA2a?: (running: boolean) => Promise<void>
  decisionsClient?: DecisionsApiClient | null
  onOpenCenterDualPane?: () => void
  onEnterHarnessMode?: () => void
  onClose: () => void
}

export function computeTaskLifecycleStage(
  overview: HarnessOverviewPayload | null,
  task: NonNullable<HarnessOverviewPayload["tasks"]>[number] | null,
): number {
  if (!task) return 0
  if (task.status === "DONE") return 4
  const sub = task.submissionId
    ? (overview?.submissions ?? []).find((s) => s.submissionId === task.submissionId) ?? null
    : null
  const hasReview = Boolean(
    sub &&
      ((overview?.executionReviews ?? []).some((r) => r.submissionId === sub.submissionId) ||
        (overview?.consents ?? []).some((c) => c.submissionId === sub.submissionId)),
  )
  if (hasReview) return 3
  if (sub || task.status === "IN_REVIEW") return 2
  const hasExecution = (overview?.executions ?? []).some((e) => e.taskId === task.taskId)
  if (task.status === "ACTIVE" || hasExecution) return 1
  return 0
}

const TASK_GROUP_ORDER = [
  { id: "IN_REVIEW", label: "IN REVIEW", match: (s: string) => s === "IN_REVIEW" },
  { id: "BLOCKED", label: "BLOCKED", match: (s: string) => s === "BLOCKED" },
  { id: "ACTIVE", label: "IN PROGRESS", match: (s: string) => s === "ACTIVE" },
  { id: "WAITING", label: "WAITING", match: (s: string) => s === "WAITING" },
  {
    id: "PLANNED",
    label: "PLANNED",
    match: (s: string) =>
      s !== "IN_REVIEW" && s !== "BLOCKED" && s !== "ACTIVE" && s !== "WAITING" && s !== "DONE" && s !== "CANCELLED",
  },
  { id: "DONE", label: "DONE", match: (s: string) => s === "DONE" || s === "CANCELLED" },
] as const

export interface GroupedHarnessTaskBucket<T> {
  id: string
  label: string
  items: T[]
}

export function groupHarnessTasksByStatus<T extends { status: string }>(
  tasks: T[],
): GroupedHarnessTaskBucket<T>[] {
  return TASK_GROUP_ORDER.map((g) => ({
    id: g.id,
    label: g.label,
    items: tasks.filter((t) => g.match(t.status)),
  })).filter((g) => g.items.length > 0)
}

export function formatLifecycleRail(stage: number, isDone: boolean): string {
  return LIFECYCLE_STAGES.map((label, idx) => {
    const done = idx < stage || isDone
    const active = idx === stage && !isDone
    const mark = done ? "✓" : active ? "●" : "○"
    return `${mark} ${label}`
  }).join(" → ")
}

export function HarnessModal(props: HarnessModalProps) {
  const [tab, setTab] = createSignal<HarnessModalTab>("tasks")
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [statusMsg, setStatusMsg] = createSignal<string | null>(null)
  const [loading, setLoading] = createSignal(false)

  const refresh = () => {
    if (!props.onRefresh) return
    setLoading(true)
    void props.onRefresh().finally(() => setLoading(false))
  }

  createEffect(() => {
    if (!props.open) return
    untrack(() => {
      setSelectedIdx(0)
      setStatusMsg(null)
      refresh()
    })
  })

  const tasks = () => props.overview?.tasks ?? []
  const groupedTaskBuckets = createMemo(() => groupHarnessTasksByStatus(tasks()))
  const orderedTasks = createMemo(() => groupedTaskBuckets().flatMap((b) => b.items))
  const reviewTasks = () => tasks().filter((t) => t.status === "IN_REVIEW")
  const facts = () => props.overview?.facts ?? []
  const decisions = () => props.overview?.decisions ?? []
  const proposedDecisions = () => decisions().filter((d) => d.status === "PROPOSED")
  const openEscalations = () => (props.overview?.escalations ?? []).filter((e) => e.status === "OPEN")
  const remoteNodes = () => props.overview?.remoteNodes ?? []
  const fleetNodes = () => props.overview?.fleetNodes ?? []
  const runtimes = () => props.overview?.runtimes ?? []
  const blueprints = () => props.overview?.agentBlueprints ?? []
  const squadRuns = () => props.overview?.squadRuns ?? []
  const presets = () => props.overview?.presets ?? []
  const verticalCatalog = () => props.overview?.verticalCatalog ?? []
  const agents = () => props.overview?.agents
  const activeGoal = () => props.overview?.activeGoal
  const closeoutProfile = () => props.overview?.closeoutSettings?.profile ?? "standard"

  const pendingActionCounts = createMemo(() => {
    const reviews = reviewTasks().length
    const proposed = proposedDecisions().length
    const escalations = openEscalations().length || (props.overview?.stats?.openEscalations ?? 0)
    return {
      reviews,
      proposed,
      escalations,
      total: reviews + proposed + escalations,
    }
  })

  const selectedTask = createMemo(() => {
    const list = orderedTasks()
    if (list.length === 0) return null
    return list[selectedIdx()] ?? list[0] ?? null
  })

  const selectedTaskAudit = createMemo(() => {
    const task = selectedTask()
    if (!task) return null
    const sub = task.submissionId
      ? (props.overview?.submissions ?? []).find((s) => s.submissionId === task.submissionId) ?? null
      : (props.overview?.submissions ?? []).find((s) => s.taskId === task.taskId) ?? null
    const taskEvidence = (props.overview?.evidence ?? []).filter((e) => e.taskId === task.taskId)
    const evidenceCount = taskEvidence.length > 0 ? taskEvidence.length : (sub?.evidenceIds?.length ?? 0)
    const stage = computeTaskLifecycleStage(props.overview, task)
    return {
      task,
      sub,
      evidenceCount,
      stage,
      rail: formatLifecycleRail(stage, task.status === "DONE"),
    }
  })

  const currentLen = () => {
    switch (tab()) {
      case "tasks":
        return tasks().length
      case "reviews":
        return reviewTasks().length
      case "knowledge":
        return decisions().length
      case "fleet":
        return remoteNodes().length + fleetNodes().length
      case "runtimes":
        return runtimes().length
      case "assets":
        return blueprints().length + squadRuns().length + presets().length
      case "decisions":
        return 0
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape") {
      props.onClose()
      return
    }
    if (key.name && TAB_KEYS[key.name]) {
      setTab(TAB_KEYS[key.name])
      setSelectedIdx(0)
      return
    }
    if (key.name === "s" && props.onToggleCloseoutProfile) {
      const next = closeoutProfile() === "strict" ? "standard" : "strict"
      setStatusMsg(`Switching closeout profile to ${next}...`)
      void props
        .onToggleCloseoutProfile(next)
        .then(() => {
          setStatusMsg(`Closeout profile set to ${next.toUpperCase()}`)
          refresh()
        })
        .catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
      return
    }
    if (key.name === "r") {
      refresh()
      return
    }
    if (key.name === "m" && props.onEnterHarnessMode) {
      props.onEnterHarnessMode()
      props.onClose()
      return
    }
    if (key.name === "f" && props.onOpenCenterDualPane) {
      props.onClose(); props.onOpenCenterDualPane(); return
    }
    if (tab() === "decisions") return

    const len = currentLen()
    if (key.name === "up" || key.name === "k") {
      setSelectedIdx((i) => Math.max(0, i - 1))
      return
    }
    if (key.name === "down" || key.name === "j") {
      setSelectedIdx((i) => Math.min(Math.max(0, len - 1), i + 1))
      return
    }

    if (tab() === "reviews") {
      const target = reviewTasks()[selectedIdx()]
      if (!target || !target.submissionId) return
      const sub = (props.overview?.submissions ?? []).find((s) => s.submissionId === target.submissionId)
      if (key.name === "y" && props.onApproveAndComplete) {
        setStatusMsg(`Signing human consent & completing ${target.taskId}...`)
        void props
          .onApproveAndComplete(target.taskId, target.submissionId, sub?.submissionDigest)
          .then(() => {
            setStatusMsg(`Approved & completed ${target.taskId}`)
            refresh()
          })
          .catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
      } else if (key.name === "x" && props.onRequestChanges) {
        setStatusMsg(`Requesting changes on ${target.taskId}...`)
        void props
          .onRequestChanges(target.submissionId)
          .then(() => {
            setStatusMsg(`Returned ${target.taskId} for rework`)
            refresh()
          })
          .catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
      }
    } else if (tab() === "knowledge") {
      const target = decisions()[selectedIdx()]
      if (!target) return
      if ((key.name === "a" || key.name === "d") && props.onDecideDecision) {
        if (target.status !== "PROPOSED") {
          setStatusMsg(`Decision ${target.decisionId} is already ${target.status}`)
          return
        }
        const verdict: "ACCEPTED" | "REJECTED" = key.name === "a" ? "ACCEPTED" : "REJECTED"
        setStatusMsg(`${verdict === "ACCEPTED" ? "Accepting" : "Rejecting"} decision ${target.decisionId}...`)
        void props
          .onDecideDecision(target.decisionId, verdict)
          .then(() => {
            setStatusMsg(`${verdict === "ACCEPTED" ? "Accepted" : "Rejected"} decision ${target.decisionId}`)
            refresh()
          })
          .catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
      }
    } else if (tab() === "fleet" && key.name === "p" && props.onProbeNode) {
      const node = remoteNodes()[selectedIdx()]
      if (node) {
        setStatusMsg(`Probing ${node.name}...`)
        void props
          .onProbeNode(node.id)
          .then(() => {
            setStatusMsg(`Probed ${node.name}`)
            refresh()
          })
          .catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
      }
    } else if (tab() === "runtimes" && key.name === "p" && props.onProbeRuntime) {
      const rt = runtimes()[selectedIdx()]
      if (rt) {
        setStatusMsg(`Probing runtime ${rt.name}...`)
        void props
          .onProbeRuntime(rt.id)
          .then(() => {
            setStatusMsg(`Probed runtime ${rt.name}`)
            refresh()
          })
          .catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
      }
    } else if (tab() === "runtimes" && key.name === "d" && props.onDetectRuntimes) {
      setStatusMsg("Detecting local ACP agent CLIs & versions...")
      void props.onDetectRuntimes().then(() => { setStatusMsg("Updated local ACP agent CLI detection"); refresh() }).catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
    } else if (tab() === "runtimes" && key.name === "i" && props.onToggleInboundA2a) {
      const running = Boolean(props.overview?.a2aServer?.running)
      setStatusMsg(running ? "Stopping inbound A2A 1.0 server..." : "Starting inbound A2A 1.0 server...")
      void props.onToggleInboundA2a(running).then(() => { setStatusMsg(running ? "Inbound A2A server stopped" : "Inbound A2A server started"); refresh() }).catch((err) => setStatusMsg(`Error: ${err instanceof Error ? err.message : String(err)}`))
    }
  })

  const stats = () => props.overview?.stats

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={2}
        left={3}
        right={3}
        bottom={3}
        border={true}
        borderStyle="rounded"
        borderColor={props.theme.success}
        backgroundColor={props.theme.backgroundPanel}
        flexDirection="column"
        padding={1}
        zIndex={55}
      >
        {/* Header */}
        <box flexDirection="row" justifyContent="space-between" width="100%" marginBottom={0}>
          <box flexDirection="row" gap={1}>
            <text fg={props.theme.success}>
              <b>Harness 2.0 Control Plane · Owner Governance</b>
            </text>
            <Show when={props.workspaceLabel}>
              <text fg={props.theme.info}>@{props.workspaceLabel}</text>
            </Show>
            <Show when={props.overview?.ledgerBackend === "ha-cli"}>
              <text fg={props.theme.info}>
                [HA CLI{props.overview?.haVersion ? ` ${props.overview.haVersion}` : ""}]
              </text>
            </Show>
            <text fg={closeoutProfile() === "strict" ? props.theme.warning : props.theme.success}>
              [{closeoutProfile().toUpperCase()}]
            </text>
          </box>
          <text fg={props.theme.textMuted}>
            Sub:{agents()?.subagentTotal ?? 0} Team:{agents()?.teamTotal ?? 0} Wkr:{agents()?.workerTotal ?? 0} · v{stats()?.stateVersion ?? 0}
            {loading() ? " · syncing..." : ""}
          </text>
        </box>

        <Show when={activeGoal()}>
          <text fg={props.theme.info}>
            Goal [{activeGoal()?.status}]: {(activeGoal()?.title || "").slice(0, 84)}
          </text>
        </Show>

        {/* Owner Action Banner — rendered whenever pending human decisions exist */}
        <Show when={pendingActionCounts().total > 0}>
          <box
            flexDirection="row"
            justifyContent="space-between"
            backgroundColor={props.theme.backgroundElement}
            border={["left"]}
            borderColor={props.theme.warning}
            paddingLeft={1}
            paddingRight={1}
            marginTop={0}
            marginBottom={0}
          >
            <text fg={props.theme.warning}>
              <b>! Owner Action Required ({pendingActionCounts().total}):</b>{" "}
              {pendingActionCounts().reviews} review(s) · {pendingActionCounts().proposed} proposed decision(s) · {pendingActionCounts().escalations} open escalation(s)
            </text>
            <text fg={props.theme.textDim}>[2] Reviews · [3] Ledger</text>
          </box>
        </Show>

        {/* Sub-Tab Strip (explicit Workspace vs Global scope separation) */}
        <box flexDirection="row" gap={1} marginTop={1} marginBottom={1}>
          {(
            [
              ["tasks", `1:Tasks(${tasks().length})`],
              ["reviews", `2:Reviews(${reviewTasks().length})`],
              ["knowledge", `3:Ledger(${facts().length}F/${decisions().length}D)`],
              ["fleet", `4:Fleet[G](${fleetNodes().length}E/${remoteNodes().length}N)`],
              ["runtimes", `5:Runtimes[G](${runtimes().length})`],
              ["assets", `6:Assets(${blueprints().length}A/${squadRuns().length}S/${presets().length}P)`],
              ["decisions", "7:Decisions"],
            ] as const
          ).map(([id, label]) => (
            <text
              fg={tab() === id ? props.theme.background : props.theme.textMuted}
              bg={tab() === id ? props.theme.success : undefined}
            >
              <b> {label} </b>
            </text>
          ))}
        </box>

        {/* Tab Body */}
        <box flexDirection="column" flexGrow={1}>
          <Show when={tab() === "tasks"}>
            <Show
              when={tasks().length > 0}
              fallback={
                <text fg={props.theme.textDim}>
                  目前还没有 Harness 账本（{props.workspaceLabel || "当前工作区"}）。进入具体项目并切换至 Harness CEO 模式（/mode harness，或按 'm'）即可自动建立 Harness 约束。
                </text>
              }
            >
              <box flexDirection="column" flexGrow={1}>
                <For each={groupedTaskBuckets()}>
                  {(bucket) => {
                    const groupColor = () =>
                      bucket.id === "IN_REVIEW"
                        ? props.theme.warning
                        : bucket.id === "BLOCKED"
                          ? props.theme.error
                          : bucket.id === "DONE"
                            ? props.theme.success
                            : props.theme.info
                    return (
                      <box flexDirection="column">
                        <text fg={groupColor()}>
                          <b>▾ {bucket.label} ({bucket.items.length})</b>
                        </text>
                        <For each={bucket.items.slice(0, 4)}>
                          {(t) => {
                            const flatIdx = () => orderedTasks().findIndex((x) => x.taskId === t.taskId)
                            const isSel = () => flatIdx() === selectedIdx()
                            return (
                              <box
                                flexDirection="row"
                                gap={1}
                                backgroundColor={isSel() ? props.theme.backgroundElement : undefined}
                                paddingLeft={2}
                                paddingRight={1}
                              >
                                <text fg={isSel() ? props.theme.primary : props.theme.textDim}>
                                  {isSel() ? "▶" : "·"}
                                </text>
                                <text fg={props.theme.accent}>[{t.verticalKind || "general"}]</text>
                                <text fg={props.theme.text}>{(t.title || "").slice(0, 50)}</text>
                                <text fg={props.theme.textDim}>@{t.targetNodeId || "local"}</text>
                              </box>
                            )
                          }}
                        </For>
                      </box>
                    )
                  }}
                </For>
              </box>

              {/* Selected-Task Read-Only Audit Detail Pane */}
              <Show when={selectedTaskAudit()}>
                {(audit) => (
                  <box
                    flexDirection="column"
                    marginTop={1}
                    backgroundColor={props.theme.backgroundElement}
                    border={["left"]}
                    borderColor={props.theme.info}
                    paddingLeft={2}
                    paddingRight={2}
                    paddingTop={0}
                    paddingBottom={0}
                    gap={0}
                  >
                    <box flexDirection="row" justifyContent="space-between">
                      <text fg={props.theme.text}>
                        <b>Audit · {audit().task.title.slice(0, 48)}</b>
                      </text>
                      <text fg={props.theme.textDim}>
                        {audit().task.taskId} · Evidence: {audit().evidenceCount}
                      </text>
                    </box>
                    <text fg={audit().task.status === "DONE" ? props.theme.success : props.theme.primary}>
                      {audit().rail}
                    </text>
                    <text fg={props.theme.textMuted}>
                      Goal: {(audit().task.goal || "—").slice(0, 86)}
                    </text>
                    <text fg={props.theme.textDim}>
                      Submission:{" "}
                      {audit().sub
                        ? `${(audit().sub?.completionClaim || "submitted").slice(0, 58)}${audit().sub?.submissionDigest ? ` · #${audit().sub?.submissionDigest?.slice(0, 12)}` : ""}`
                        : "none yet"}
                    </text>
                  </box>
                )}
              </Show>
            </Show>
          </Show>

          <Show when={tab() === "reviews"}>
            <Show
              when={reviewTasks().length > 0}
              fallback={<text fg={props.theme.textDim}>No submissions awaiting human typed review & content-pinned consent.</text>}
            >
              <text fg={props.theme.warning} marginBottom={1}>
                Keys: [y] Review APPROVED + Sign Human Consent + Complete · [x] Request Changes
              </text>
              <For each={reviewTasks().slice(0, 10)}>
                {(t, idx) => {
                  const sub = () =>
                    (props.overview?.submissions ?? []).find((s) => s.submissionId === t.submissionId)
                  return (
                    <box
                      flexDirection="column"
                      backgroundColor={idx() === selectedIdx() ? props.theme.backgroundElement : undefined}
                      paddingLeft={1}
                      paddingRight={1}
                      marginBottom={1}
                    >
                      <box flexDirection="row" gap={1}>
                        <text fg={props.theme.text}>
                          <b>{t.title}</b>
                        </text>
                        <text fg={props.theme.textDim}>
                          ({t.taskId} · {t.verticalKind || "general"})
                        </text>
                      </box>
                      <text fg={props.theme.textMuted}>
                        Claim: {(sub()?.completionClaim || "ready for review").slice(0, 74)}
                      </text>
                      <text fg={props.theme.textDim}>
                        Digest: {(sub()?.submissionDigest || "pending").slice(0, 36)}
                      </text>
                    </box>
                  )
                }}
              </For>
            </Show>
          </Show>

          <Show when={tab() === "knowledge"}>
            <text fg={props.theme.info}>
              <b>Facts ({facts().length})</b>
            </text>
            <Show
              when={facts().length > 0}
              fallback={<text fg={props.theme.textDim}>  No recorded facts yet.</text>}
            >
              <For each={facts().slice(0, 5)}>
                {(f) => (
                  <text fg={props.theme.textMuted}>
                    • [{f.source || "agent"}] {f.statement.slice(0, 78)}
                  </text>
                )}
              </For>
            </Show>

            <box flexDirection="row" justifyContent="space-between" marginTop={1}>
              <text fg={props.theme.accent}>
                <b>Decisions ({decisions().length})</b>
              </text>
              <text fg={props.theme.warning}>
                Keys: ↑/↓ select · [a] Accept (采纳) · [d] Reject (拒绝)
              </text>
            </box>
            <Show
              when={decisions().length > 0}
              fallback={<text fg={props.theme.textDim}>  No decisions recorded yet.</text>}
            >
              <For each={decisions().slice(0, 7)}>
                {(d, idx) => {
                  const isSel = () => idx() === selectedIdx()
                  const statusColor = () =>
                    d.status === "ACCEPTED"
                      ? props.theme.success
                      : d.status === "REJECTED"
                        ? props.theme.error
                        : props.theme.warning
                  return (
                    <box
                      flexDirection="row"
                      gap={1}
                      backgroundColor={isSel() ? props.theme.backgroundElement : undefined}
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <text fg={isSel() ? props.theme.primary : props.theme.textDim}>
                        {isSel() ? "▶" : " "}
                      </text>
                      <text fg={statusColor()}>
                        <b>[{d.status.padEnd(8)}]</b>
                      </text>
                      <text fg={isSel() ? props.theme.text : props.theme.textMuted}>
                        {d.question.slice(0, 40)} → {(d.chosenOption || "").slice(0, 28)}
                      </text>
                    </box>
                  )
                }}
              </For>
            </Show>
          </Show>

          <Show when={tab() === "fleet"}>
            <text fg={props.theme.success}>
              <b>Runtime Nodes (Press 'p' to probe /health)</b>
            </text>
            <For each={remoteNodes().slice(0, 6)}>
              {(n, idx) => (
                <box
                  flexDirection="row"
                  gap={1}
                  backgroundColor={idx() === selectedIdx() ? props.theme.backgroundElement : undefined}
                  paddingLeft={1}
                >
                  <text fg={n.status === "online" ? props.theme.success : props.theme.error}>
                    [{n.status.toUpperCase()}]
                  </text>
                  <text fg={props.theme.text}>{n.name}</text>
                  <text fg={props.theme.textDim}>
                    {n.isLocal ? "loopback" : n.baseUrl} {typeof n.latencyMs === "number" && n.latencyMs >= 0 ? `(${n.latencyMs}ms)` : ""}
                  </text>
                </box>
              )}
            </For>
            <text fg={props.theme.info} marginTop={1}>
              <b>Fleet Center Edges ({fleetNodes().length})</b>
            </text>
            <For each={fleetNodes().slice(0, 6)}>
              {(fn) => (
                <text fg={props.theme.textMuted}>
                  • @{fn.nodeId} [{fn.topology}] {fn.activeExecutions ?? 0}/{fn.maxConcurrentExecutions ?? 4} tags:{(fn.tags ?? []).join(",")}
                </text>
              )}
            </For>
          </Show>

          <Show when={tab() === "runtimes"}>
            <HarnessRuntimesTab
              theme={props.theme}
              runtimes={runtimes()}
              acpPresets={props.overview?.acpPresets ?? []}
              detectedInstallations={props.overview?.detectedInstallations ?? []}
              a2aServer={props.overview?.a2aServer ?? null}
              activities={agents()?.activities ?? []}
              selectedIdx={selectedIdx()}
            />
          </Show>
          <Show when={tab() === "assets"}>
            <text fg={props.theme.info}>
              <b>Agents ({blueprints().length}) · Squads ({squadRuns().length})</b>
            </text>
            <For each={blueprints().slice(0, 6)}>
              {(bp) => (
                <text fg={props.theme.text}>
                  • [Agent] {bp.name} {bp.description ? `— ${bp.description.slice(0, 48)}` : ""}
                </text>
              )}
            </For>
            <For each={squadRuns().slice(0, 4)}>
              {(sq) => (
                <text fg={props.theme.accent}>
                  • [Squad] {sq.objective} (leader:{sq.leaderId}, members:{(sq.memberIds ?? []).join(",")})
                </text>
              )}
            </For>
            <text fg={props.theme.success} marginTop={1}>
              <b>Presets ({presets().length}) · Verticals ({verticalCatalog().length})</b>
            </text>
            <For each={presets().slice(0, 6)}>
              {(pr) => (
                <text fg={props.theme.textMuted}>
                  • {pr.id} ({pr.title}) {pr.version ? `v${pr.version}` : ""}
                </text>
              )}
            </For>
            <Show when={verticalCatalog().length > 0}>
              <text fg={props.theme.textDim}>
                Verticals: {verticalCatalog().map((v) => `${v.id}${v.isDefault ? "*" : ""}`).join(" · ")}
              </text>
            </Show>
          </Show>
          <Show when={tab() === "decisions"}>
            <HarnessDecisionsTab active={props.open && tab() === "decisions"} theme={props.theme} client={props.decisionsClient} overview={props.overview} onMutated={refresh} />
          </Show>
        </box>

        <Show when={statusMsg()}>
          <text fg={props.theme.warning} marginTop={1}>
            {statusMsg()}
          </text>
        </Show>

        <text fg={props.theme.textDim} marginTop={1}>
          1-7 tabs · f Center dual-pane · s std/strict · m HARNESS · r refresh · Esc close
        </text>
      </box>
    </Show>
  )
}
