import type { HarnessActorInfo } from "@/types"

/**
 * Readable identity card helpers: render "姓名 · 节点名 · Agent" instead of raw machine IDs,
 * and format Hub-provided relative durations without depending on local wall clocks.
 */
export interface IdentityCardInput {
  displayName?: string | null
  name?: string | null
  personName?: string | null
  nodeName?: string | null
  nodeId?: string | null
  agentName?: string | null
  agentId?: string | null
  kind?: string | null
  id?: string | null
}

export interface ReadableIdentity {
  displayName: string
  nodeName: string
  agentName: string
  label: string
}

const MACHINE_ID_RE = /^(?:human|agent|node|worker|runtime|session|principal|edge)[:_]/i

export function isMachineLikeId(raw?: string | null): boolean {
  const s = (raw || "").trim()
  if (!s) return false
  if (MACHINE_ID_RE.test(s)) return true
  return /^[0-9a-f]{8,}(?:-[0-9a-f]{4,})*$/i.test(s)
}

const clean = (raw?: string | null): string => (typeof raw === "string" ? raw.trim() : "")

export function humanizeMachineId(raw?: string | null): string {
  const s = clean(raw)
  if (!s) return ""
  return s
    .replace(/^(?:human|agent|node|worker|runtime|session|principal|edge):_?/i, "")
    .replace(/_+/g, " ")
    .replace(/\s+/g, " ")
    .trim()
}

/**
 * Compose a readable 姓名 · 节点名 · Agent card. Raw kind:id machine identifiers are only used as
 * a humanized fallback when no friendly name is present.
 */
export function formatIdentityCard(input: IdentityCardInput): ReadableIdentity {
  const explicitName = clean(input.displayName) || clean(input.name) || clean(input.personName)
  const displayName = explicitName || humanizeMachineId(input.id)
  const nodeName = clean(input.nodeName) || humanizeMachineId(input.nodeId)
  const agentName = clean(input.agentName) || clean(input.agentId)
  const label = [displayName, nodeName, agentName].filter(Boolean).join(" · ")
  return { displayName, nodeName, agentName, label }
}

export function formatActorIdentity(actor?: HarnessActorInfo | string | null, extras?: { nodeName?: string | null; agentName?: string | null }): string {
  if (!actor) return extras?.nodeName || extras?.agentName || "-"
  if (typeof actor === "string") {
    return formatIdentityCard({ id: actor, nodeName: extras?.nodeName, agentName: extras?.agentName }).label || actor
  }
  const anyActor = actor as HarnessActorInfo & Record<string, unknown>
  const display = clean(anyActor.displayName as string | undefined) || clean(anyActor.name as string | undefined)
  const kind = clean(anyActor.kind)
  const id = clean(anyActor.id)
  const card = formatIdentityCard({
    displayName: display,
    name: kind && id && !isMachineLikeId(id) ? id : undefined,
    id,
    kind,
    nodeName: (anyActor.nodeName as string | undefined) || extras?.nodeName,
    nodeId: (anyActor.nodeId as string | undefined) || undefined,
    agentName: (anyActor.agentName as string | undefined) || extras?.agentName,
    agentId: kind?.toLowerCase() === "agent" ? id : (anyActor.agentId as string | undefined),
  })
  if (card.label) return card.label
  return [kind, id].filter(Boolean).join(":") || "-"
}

/**
 * Formats a Hub-provided relative duration (runningForMs / idleForMs / remainingMs). Never takes
 * an absolute epoch timestamp so cross-machine clock skew cannot distort countdowns.
 */
export function formatHubRelativeDuration(ms?: number | null): string {
  if (typeof ms !== "number" || !Number.isFinite(ms)) return ""
  const totalSec = Math.max(0, Math.floor(Math.abs(ms) / 1000))
  if (totalSec < 1) return ms > 0 ? "<1s" : "0s"
  const days = Math.floor(totalSec / 86400)
  const hours = Math.floor((totalSec % 86400) / 3600)
  const minutes = Math.floor((totalSec % 3600) / 60)
  const seconds = totalSec % 60
  if (days > 0) return `${days}d ${hours}h`
  if (hours > 0) return `${hours}h ${String(minutes).padStart(2, "0")}m`
  if (minutes > 0) return `${minutes}m ${String(seconds).padStart(2, "0")}s`
  return `${seconds}s`
}

export function formatHubLivenessParts(parts: { runningForMs?: number | null; idleForMs?: number | null; remainingMs?: number | null }): string {
  const out: string[] = []
  const running = formatHubRelativeDuration(parts.runningForMs)
  const idle = formatHubRelativeDuration(parts.idleForMs)
  const remaining = formatHubRelativeDuration(parts.remainingMs)
  if (running) out.push(running)
  if (idle) out.push(idle)
  if (remaining) out.push(remaining)
  return out.join(" · ")
}
