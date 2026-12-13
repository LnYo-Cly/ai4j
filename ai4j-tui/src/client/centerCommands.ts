/**
 * OpenTUI context inspection slash commands (`/decisions`, `/readset`, `/facts`, `/blockers`, `/center`).
 *
 * Pure parser & formatter working cleanly over both Center Control Plane paginated state
 * and local `HarnessOverviewPayload` fallback.
 */

import type {
  TuiCenterExecution,
  TuiCenterTask,
  TuiCenterWork,
  TuiSseStatus,
  TuiSupervisoryAgenda,
} from "./centerClient.js"
import { parseMeshSlashCommand, type MeshSlashCommand } from "../commands/meshCommand.js"
import { parseCenterM2SlashCommand, type CenterM2SlashCommand } from "./centerDispatchCommands.js"
import type { TuiCenterProfile } from "./centerProfileStore.js"
import type { HarnessOverviewPayload } from "./types.js"

export type CenterSlashCommand =
  | { kind: "decisions"; filter?: string }
  | { kind: "readset"; executionId?: string }
  | { kind: "facts"; query?: string }
  | { kind: "blockers"; targetId?: string }
  | { kind: "center"; subcommand?: string; args: string[] }
  | CenterM2SlashCommand
  | MeshSlashCommand

export interface ReadSetSummaryEntry {
  readId?: string
  executionId: string
  entityKind: string
  entityId: string
  observedVersion?: number
  currentVersion?: number
  stale?: boolean
  reconfirmedAtEpochMs?: number
}

export interface CenterContextSnapshot {
  overview?: HarnessOverviewPayload | null
  works?: TuiCenterWork[]
  tasks?: TuiCenterTask[]
  executions?: TuiCenterExecution[]
  agenda?: TuiSupervisoryAgenda | null
  readSets?: ReadSetSummaryEntry[]
  activeProfile?: TuiCenterProfile | null
  sseStatus?: TuiSseStatus
  lastSeq?: number
}

export function parseCenterSlashCommand(rawInput: string): CenterSlashCommand | null {
  const trimmed = rawInput.trim()
  if (!trimmed.startsWith("/")) return null
  const parts = trimmed.split(/\s+/)
  const head = parts[0].toLowerCase()
  const rest = parts.slice(1)
  const joinedRest = rest.join(" ").trim() || undefined

  if (head === "/decisions" || head === "/decision") {
    return { kind: "decisions", filter: joinedRest }
  }
  if (head === "/readset" || head === "/readsets") {
    return { kind: "readset", executionId: rest[0] }
  }
  if (head === "/facts" || head === "/fact") {
    return { kind: "facts", query: joinedRest }
  }
  if (head === "/blockers" || head === "/blocker") {
    return { kind: "blockers", targetId: rest[0] }
  }
  if (head === "/center") {
    return { kind: "center", subcommand: rest[0]?.toLowerCase(), args: rest.slice(1) }
  }
  const m2Cmd = parseCenterM2SlashCommand(trimmed)
  if (m2Cmd) return m2Cmd
  return parseMeshSlashCommand(trimmed)
}

export function formatDecisionsLookup(
  snapshot: CenterContextSnapshot,
  filter?: string,
): string {
  const all = snapshot.overview?.decisions ?? []
  const q = (filter || "").trim().toLowerCase()
  const matched = q
    ? all.filter(
        (d) =>
          (d.status || "").toLowerCase().includes(q) ||
          (d.question || "").toLowerCase().includes(q) ||
          (d.decisionId || "").toLowerCase().includes(q) ||
          (d.chosenOption || "").toLowerCase().includes(q),
      )
    : all

  if (matched.length === 0) {
    return q
      ? `Decisions (0 matched "${filter}"): no architecture decisions match this query.`
      : "Decisions (0): no recorded architecture decisions in current ledger."
  }

  const lines = [`Decisions (${matched.length}${q ? ` matching "${filter}"` : ""}):`]
  for (const d of matched.slice(0, 12)) {
    const chosen = d.chosenOption ? ` -> ${d.chosenOption}` : ""
    const reason = d.rationale ? ` | ${d.rationale.slice(0, 64)}` : ""
    lines.push(`  [${d.status || "PROPOSED"}] ${d.decisionId}: ${d.question}${chosen}${reason}`)
  }
  if (matched.length > 12) {
    lines.push(`  ... +${matched.length - 12} more decision(s)`)
  }
  return lines.join("\n")
}

export function formatFactsLookup(
  snapshot: CenterContextSnapshot,
  query?: string,
): string {
  const all = snapshot.overview?.facts ?? []
  const q = (query || "").trim().toLowerCase()
  const matched = q
    ? all.filter(
        (f) =>
          (f.statement || "").toLowerCase().includes(q) ||
          (f.source || "").toLowerCase().includes(q) ||
          (f.factId || "").toLowerCase().includes(q),
      )
    : all

  if (matched.length === 0) {
    return q
      ? `Facts (0 matched "${query}"): no verified facts match this query.`
      : "Facts (0): no verified facts recorded yet."
  }

  const lines = [`Verified Facts (${matched.length}${q ? ` matching "${query}"` : ""}):`]
  for (const f of matched.slice(0, 12)) {
    const src = f.source ? `[${f.source}] ` : ""
    lines.push(`  • ${f.factId} ${src}${f.statement.slice(0, 100)}`)
  }
  if (matched.length > 12) {
    lines.push(`  ... +${matched.length - 12} more fact(s)`)
  }
  return lines.join("\n")
}

export function formatReadSetLookup(
  snapshot: CenterContextSnapshot,
  executionId?: string,
): string {
  const explicit = snapshot.readSets ?? []
  const targetExecId =
    executionId?.trim() ||
    snapshot.executions?.[0]?.executionId ||
    snapshot.overview?.executions?.[0]?.executionId

  const filtered = executionId
    ? explicit.filter((r) => r.executionId === executionId)
    : explicit

  if (filtered.length > 0) {
    const staleCount = filtered.filter((r) => r.stale).length
    const lines = [
      `Causal Read-Set (${filtered.length} entries, ${staleCount} stale${targetExecId ? ` · exec ${targetExecId}` : ""}):`,
    ]
    for (const r of filtered.slice(0, 14)) {
      const marker = r.stale ? "[STALE_READ_SET]" : "[FRESH]"
      const ver =
        typeof r.observedVersion === "number"
          ? ` v${r.observedVersion}${typeof r.currentVersion === "number" ? `->v${r.currentVersion}` : ""}`
          : ""
      lines.push(`  ${marker} ${r.executionId} read ${r.entityKind}/${r.entityId}${ver}`)
    }
    return lines.join("\n")
  }

  // Fallback summary from available executions, facts, and decisions when center/local has no readset rows yet
  const execs = snapshot.executions ?? snapshot.overview?.executions ?? []
  const factsCount = snapshot.overview?.facts?.length ?? 0
  const decCount = snapshot.overview?.decisions?.length ?? 0
  if (execs.length === 0) {
    return `Causal Read-Set (0): no active executions tracked yet (${factsCount} facts, ${decCount} decisions in scope).`
  }
  const focus = targetExecId ? execs.find((e) => e.executionId === targetExecId) ?? execs[0] : execs[0]
  return [
    `Causal Read-Set for ${focus.executionId} (task ${focus.taskId}, status=${focus.status}):`,
    `  No stale causal reads reported. Ledger context: ${factsCount} fact(s), ${decCount} decision(s).`,
  ].join("\n")
}

export function formatBlockersLookup(
  snapshot: CenterContextSnapshot,
  targetId?: string,
): string {
  const tasks: TuiCenterTask[] =
    snapshot.tasks && snapshot.tasks.length > 0
      ? snapshot.tasks
      : (snapshot.overview?.tasks ?? []).map((t) => ({
          taskId: t.taskId,
          title: t.title,
          status: t.status,
          scopeKey: snapshot.overview?.scopeKey ?? null,
          submissionId: t.submissionId,
          targetNodeId: t.targetNodeId,
        }))

  const worksById = new Map<string, TuiCenterWork>()
  for (const w of snapshot.works ?? []) worksById.set(w.workId, w)

  const openAgenda = snapshot.agenda?.awaitingRuling ?? []
  const openEsc = snapshot.overview?.escalations?.filter((e) => e.status === "OPEN") ?? []

  const filterKey = targetId?.trim().toLowerCase()
  const blockedTasks = tasks.filter((t) => {
    const blocked =
      t.status === "BLOCKED" ||
      Boolean(t.blockedReason) ||
      Boolean(t.budgetUsage?.circuitBroken) ||
      openAgenda.some((a) => a.taskId === t.taskId && a.kind === "ESCALATION")
    if (!blocked) return false
    if (!filterKey) return true
    return (
      t.taskId.toLowerCase().includes(filterKey) ||
      (t.workId || "").toLowerCase().includes(filterKey) ||
      t.title.toLowerCase().includes(filterKey)
    )
  })

  if (blockedTasks.length === 0 && openAgenda.length === 0 && openEsc.length === 0) {
    return filterKey
      ? `Blockers (0 for "${targetId}"): no blocked works, tasks, or open escalations.`
      : "Blockers (0): all works and tasks are clear; no open escalations or budget circuit-breakers."
  }

  const lines: string[] = [
    `Work -> Task Blockers (${blockedTasks.length} blocked task(s), ${openAgenda.length || openEsc.length} awaiting ruling):`,
  ]
  for (const t of blockedTasks.slice(0, 12)) {
    const workTitle = t.workId ? worksById.get(t.workId)?.title || t.workId : "Standalone"
    const reason =
      t.blockedReason ||
      t.budgetUsage?.trippedReason ||
      openAgenda.find((a) => a.taskId === t.taskId)?.question ||
      "Blocked awaiting resolution"
    const cb = t.budgetUsage?.circuitBroken ? " [CIRCUIT_BROKEN]" : ""
    lines.push(`  [BLOCKED] ${workTitle} -> ${t.taskId} (${t.title})${cb}: ${reason}`)
  }
  for (const item of openAgenda.slice(0, 6)) {
    lines.push(
      `  [AGENDA:${item.kind}] ${item.itemId} (task ${item.taskId || "-"}): ${item.question || item.title || item.reason || "Awaiting ruling"}`,
    )
  }
  return lines.join("\n")
}

export function formatCenterProfileStatus(
  profile: TuiCenterProfile | null,
  sseStatus: TuiSseStatus = "disconnected",
  lastSeq = 0,
): string {
  if (!profile) {
    return "Center Control Plane: not attached. Start with `ai4j --attach https://center.host --profile prod --tenant <id>` or press `f` inside Harness Control Plane."
  }
  const auth = profile.accessToken
    ? `authenticated (${profile.displayName || profile.principalId || "session"})`
    : "unauthenticated"
  return [
    `Center Profile: ${profile.name} (${profile.url}${profile.basePath})`,
    `  Tenant: ${profile.tenantId || "default"} · Auth: ${auth} · SSE: ${sseStatus} (#${lastSeq})`,
  ].join("\n")
}
