/**
 * OpenTUI M2 Control Plane slash command executor & transcript formatters:
 * `/packages`, `/dispatch`, `/dispatch-review`, `/recover`, and `/peers`.
 */

import type { TuiCenterM2Client } from "./centerDispatchClient.js"
import {
  type CenterM2SlashCommand,
  isCenterM2SlashCommand,
  parseCenterM2SlashCommand,
  tokenizeSlashArgs,
} from "./centerDispatchParser.js"
import {
  type TuiAgentBlueprintRecord,
  type TuiDispatchCandidateMatch,
  type TuiPeerMessageRecord,
  type TuiSquadPackageRecord,
  formatTuiM2Error,
} from "./centerDispatchTypes.js"
import { TuiCenterApiError } from "./centerTypes.js"

export {
  type CenterM2SlashCommand,
  isCenterM2SlashCommand,
  parseCenterM2SlashCommand,
  tokenizeSlashArgs,
}

export interface CenterM2CommandResult {
  text: string
  level: "info" | "success" | "error"
}

function normalizePeerStatusFilter(status?: string): string | undefined {
  if (!status) return undefined
  const upper = status.trim().toUpperCase()
  return upper === "PENDING" ? "UNREAD" : upper
}

function formatAgents(packages: TuiAgentBlueprintRecord[]): string[] {
  if (packages.length === 0) return ["  Agent Packages (0): none installed."]
  const lines = [`  Agent Packages (${packages.length}):`]
  for (const pkg of packages.slice(0, 12)) {
    const rev = pkg.metadata?.reviewEligible ? " [review-eligible]" : ""
    const model = pkg.model ? ` model=${pkg.model}` : ""
    lines.push(`    • ${pkg.name} v${pkg.version}${model}${rev}`)
  }
  return lines
}

function formatSquads(packages: TuiSquadPackageRecord[]): string[] {
  if (packages.length === 0) return ["  Squad Packages (0): none installed."]
  const lines = [`  Squad Packages (${packages.length}):`]
  for (const pkg of packages.slice(0, 12)) {
    const leader = pkg.leaderAgentId ? ` leader=${pkg.leaderAgentId}` : ""
    const members = pkg.memberAgentIds?.length ? ` members=${pkg.memberAgentIds.length}` : ""
    lines.push(`    • ${pkg.name} v${pkg.version}${leader}${members}`)
  }
  return lines
}

function formatCandidates(candidates: TuiDispatchCandidateMatch[], eligible: number, total: number): string {
  const lines = [`Dispatch Candidates (${eligible}/${total} eligible):`]
  if (candidates.length === 0) {
    lines.push("  No fleet nodes registered for this tenant.")
    return lines.join("\n")
  }
  for (const c of candidates.slice(0, 12)) {
    const badge = c.eligible ? "[ELIGIBLE]" : c.stale ? "[STALE]" : "[INELIGIBLE]"
    const tags = c.tags?.length ? ` tags=[${c.tags.join(",")}]` : ""
    const reasons = c.mismatchReasons?.length ? ` reasons=${c.mismatchReasons.join("; ")}` : ""
    lines.push(
      `  ${badge} ${c.nodeId} (${c.activeExecutions}/${c.maxConcurrentExecutions}, rem=${c.remainingCapacity})${tags}${reasons}`,
    )
  }
  return lines.join("\n")
}

function formatPeerRow(msg: TuiPeerMessageRecord): string {
  const subj = msg.topic || (typeof msg.metadata?.subject === "string" ? msg.metadata.subject : "")
  const corr = msg.correlationId ? ` corr=${msg.correlationId}` : ""
  const snippet = (msg.body || JSON.stringify(msg.payload || {})).replace(/\s+/g, " ").slice(0, 64)
  return `  [${msg.status}] ${msg.messageId} ${msg.senderActorId} -> ${msg.recipientActorId}${subj ? ` (${subj})` : ""}${corr}: ${snippet}`
}

export async function executeCenterM2SlashCommand(
  cmd: CenterM2SlashCommand,
  m2Client: TuiCenterM2Client | null,
): Promise<CenterM2CommandResult> {
  if (cmd.kind === "packages" && cmd.action === "usage") return { text: cmd.error, level: "error" }
  if (cmd.kind === "dispatch" && cmd.error) return { text: cmd.error, level: "error" }
  if (cmd.kind === "dispatch_review" && cmd.error) return { text: cmd.error, level: "error" }
  if (cmd.kind === "recover" && cmd.error) return { text: cmd.error, level: "error" }
  if (cmd.kind === "peers" && cmd.action === "usage") return { text: cmd.error, level: "error" }

  if (!m2Client) {
    return {
      text: "No Harness Center attached. Start with `ai4j --attach https://center.host --profile prod --tenant <id>` to use M2 Center commands.",
      level: "error",
    }
  }

  try {
    if (cmd.kind === "packages") {
      if (cmd.action === "inspect") {
        if (cmd.packageKind === "agent") {
          const d = await m2Client.inspectAgentPackage(cmd.name)
          const act = d.active
          const tags = Array.isArray(act?.metadata?.requiredTags)
            ? (act?.metadata?.requiredTags as string[]).join(",")
            : "-"
          return {
            text: [
              `Agent Package: ${d.name} (active v${act?.version ?? 0}, ${d.versions?.length ?? 0} version(s))`,
              `  Model: ${act?.model || "-"} · ReviewEligible: ${Boolean(act?.metadata?.reviewEligible)} · Tags: ${tags}`,
              `  Capabilities: ${(act?.capabilities ?? []).join(", ") || "-"}`,
            ].join("\n"),
            level: "info",
          }
        }
        const d = await m2Client.inspectSquadPackage(cmd.name)
        const act = d.active
        return {
          text: [
            `Squad Package: ${d.name} (active v${act?.version ?? 0}, ${d.versions?.length ?? 0} version(s))`,
            `  Leader: ${act?.leaderAgentId || "-"} · Members: ${(act?.memberAgentIds ?? []).join(", ") || "-"}`,
            `  Tags: ${(act?.requiredTags ?? []).join(", ") || "-"} · ReviewPolicy: ${act?.reviewPolicy || "-"}`,
          ].join("\n"),
          level: "info",
        }
      }
      if (cmd.action === "agents") {
        const res = await m2Client.listAgentPackages({ scope: cmd.scope })
        return { text: [`Identity Packages (${res.tenantId}):`, ...formatAgents(res.packages ?? [])].join("\n"), level: "info" }
      }
      if (cmd.action === "squads") {
        const res = await m2Client.listSquadPackages({ scope: cmd.scope })
        return { text: [`Identity Packages (${res.tenantId}):`, ...formatSquads(res.packages ?? [])].join("\n"), level: "info" }
      }
      const [agents, squads] = await Promise.all([
        m2Client.listAgentPackages({ scope: cmd.scope }),
        m2Client.listSquadPackages({ scope: cmd.scope }),
      ])
      return {
        text: [
          `Identity Packages (${agents.tenantId || squads.tenantId || "default"}):`,
          ...formatAgents(agents.packages ?? []),
          ...formatSquads(squads.packages ?? []),
        ].join("\n"),
        level: "info",
      }
    }

    if (cmd.kind === "dispatch") {
      if (cmd.preview) {
        const res = await m2Client.previewDispatchCandidates({
          scope: cmd.scope,
          agentId: cmd.agentId,
          squadId: cmd.squadId,
          targetNodeId: cmd.nodeId,
          requiredTags: cmd.tags,
        })
        return { text: formatCandidates(res.candidates ?? [], res.eligibleCount, res.totalCount), level: "info" }
      }
      const res = await m2Client.dispatchTask({
        taskId: cmd.taskId!,
        scopeKey: cmd.scope,
        agentId: cmd.agentId,
        squadId: cmd.squadId,
        targetNodeId: cmd.nodeId,
        targetModel: cmd.model,
        requiredTags: cmd.tags,
        requireEligibleNode: cmd.strict || undefined,
      })
      const ex = res.execution
      const d = res.dispatch
      return {
        text: [
          `Dispatched ${ex.executionId} for task ${ex.taskId} [${ex.status}] (eligibleNodes=${d.eligibleNodeCount})`,
          `  Agent: ${d.resolvedAgentId || "-"} · Squad: ${d.resolvedSquadId || "-"} · Model: ${d.effectiveTargetModel || "-"}`,
          `  Tags: ${(d.effectiveRequiredTags ?? []).join(", ") || "-"}${ex.targetNodeId ? ` · TargetNode: ${ex.targetNodeId}` : ""}`,
        ].join("\n"),
        level: "success",
      }
    }

    if (cmd.kind === "dispatch_review") {
      const res = await m2Client.dispatchReview(cmd.taskId!, {
        submissionId: cmd.submissionId,
        reviewerAgentId: cmd.reviewerAgentId,
        strictNodeIsolation: cmd.strictNode || undefined,
        requiredTags: cmd.tags,
        targetNodeId: cmd.nodeId,
        targetModel: cmd.model,
      })
      const r = res.reviewDispatch
      const exId = res.execution?.executionId || r.execution?.executionId || "-"
      const status = res.alreadyDispatched ? "REUSED" : (res.execution?.status || "READY")
      return {
        text: [
          `Review Dispatch [${status}] task=${r.taskId} exec=${exId} submission=${r.submissionId || "-"}`,
          `  Reviewer: ${r.reviewerAgentId || "auto"} · Submitter: ${r.submitterActor || "-"} · EligibleNodes: ${r.eligibleNodeCount}`,
          `  ExcludedActors: ${(r.excludedActors ?? []).join(",") || "-"} · ExcludedNodes: ${(r.excludedNodeIds ?? []).join(",") || "-"}`,
        ].join("\n"),
        level: "success",
      }
    }

    if (cmd.kind === "recover") {
      if (cmd.stale) {
        const res = await m2Client.recoverStaleDispatches({
          mode: cmd.mode,
          staleNodeThresholdMs: cmd.staleMs,
          limit: cmd.limit,
          reason: cmd.reason,
        })
        return {
          text: [
            `Stale Dispatch Recovery: recovered=${res.recoveredCount} (requeued=${res.requeuedCount}, unknown=${res.markedUnknownCount})`,
            `  FencedLeases: ${res.fencedLeaseIds?.length ? res.fencedLeaseIds.join(", ") : "-"} · StaleNodes: ${res.staleNodeIds?.length ? res.staleNodeIds.join(", ") : "-"}`,
          ].join("\n"),
          level: res.recoveredCount > 0 ? "success" : "info",
        }
      }
      const res = await m2Client.recoverExecution(cmd.target!, {
        mode: cmd.mode,
        force: cmd.force || undefined,
        staleNodeThresholdMs: cmd.staleMs,
        targetNodeId: cmd.nodeId,
        requiredTags: cmd.tags,
        reason: cmd.reason,
      })
      const r = res.recovery
      return {
        text: [
          `Recovered execution ${cmd.target} -> [${res.execution?.status || r.mode}] (mode=${r.mode})`,
          `  PrevLease: ${r.previousLeaseId || "-"} (fence=${r.previousFencingToken ?? 0}) · PrevNode: ${r.previousNodeId || "-"}${r.recoveryReason ? ` · Reason: ${r.recoveryReason}` : ""}`,
        ].join("\n"),
        level: "success",
      }
    }

    if (cmd.action === "inbox") {
      const page = await m2Client.listPeerInbox({
        status: normalizePeerStatusFilter(cmd.status),
        recipient: cmd.recipient,
        correlationId: cmd.correlationId,
        includeExpired: cmd.includeExpired,
        limit: cmd.limit ?? 20,
      })
      const items = page.items ?? []
      if (items.length === 0) return { text: "PeerInbox (0): no messages match the filter.", level: "info" }
      return {
        text: [`PeerInbox (${items.length}${page.hasMore ? "+" : ""}):`, ...items.slice(0, 12).map(formatPeerRow)].join("\n"),
        level: "info",
      }
    }
    if (cmd.action === "send") {
      const res = await m2Client.sendPeerMessage({
        recipientActorId: cmd.toNode,
        topic: cmd.subject,
        correlationId: cmd.correlationId,
        body: cmd.message,
      })
      return {
        text: `Peer message sent: ${res.messageId} -> ${cmd.toNode} [${res.status}]${res.correlationId ? ` corr=${res.correlationId}` : ""}`,
        level: "success",
      }
    }
    if (cmd.action === "reply") {
      const res = await m2Client.replyPeerMessage(cmd.messageId, {
        topic: cmd.subject,
        correlationId: cmd.correlationId,
        body: cmd.message,
      })
      return {
        text: `Peer reply sent: ${res.messageId} (replyTo=${res.replyToMessageId}) [${res.status}]`,
        level: "success",
      }
    }
    const ack = await m2Client.ackPeerMessage(cmd.messageId)
    return {
      text: `Peer message acknowledged: ${ack.messageId} [${ack.status}]${ack.acknowledgedBy ? ` by ${ack.acknowledgedBy}` : ""}`,
      level: "success",
    }
  } catch (err) {
    if (err instanceof TuiCenterApiError && err.status === 401) {
      return {
        text: `Center requires authentication (${err.errorCode}). Run \`/center login\` or \`/center token <bearer>\` first.`,
        level: "error",
      }
    }
    return { text: `Center M2 error: ${formatTuiM2Error(err)}`, level: "error" }
  }
}
