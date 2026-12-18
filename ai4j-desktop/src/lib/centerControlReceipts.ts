import type { CenterSseEventFrame } from "@/api/centerTypes"

export type ControlReceiptKind = "steer" | "cancel"
export type ControlReceiptStatus = "queued" | "applied" | "rejected"

export interface CenterControlReceipt {
  id: string
  kind: ControlReceiptKind
  executionId: string
  taskId?: string | null
  status: ControlReceiptStatus
  reason?: string | null
  step?: number
  updatedAtEpochMs: number
}

const str = (value: unknown): string | undefined =>
  typeof value === "string" && value.trim() ? value.trim() : undefined

const num = (value: unknown): number | undefined =>
  typeof value === "number" && Number.isFinite(value) ? value : undefined

export function normalizeReceiptStatus(raw: unknown): ControlReceiptStatus {
  const upper = (str(raw) || "").toUpperCase()
  if (upper === "APPLIED" || upper === "ACKED" || upper === "ACKNOWLEDGED" || upper === "DIRECT") return "applied"
  if (upper === "REJECTED" || upper === "CANCELLED" || upper === "CANCELED" || upper === "FAILED") return "rejected"
  return "queued"
}

export function upsertControlReceipts(
  list: ReadonlyArray<CenterControlReceipt>,
  incoming: CenterControlReceipt | null | undefined,
  max = 30,
): CenterControlReceipt[] {
  if (!incoming || !incoming.id) return [...list]
  const idx = list.findIndex((r) => r.id === incoming.id)
  const merged: CenterControlReceipt = idx >= 0
    ? {
        ...list[idx],
        ...incoming,
        kind: incoming.kind || list[idx].kind,
        executionId: incoming.executionId || list[idx].executionId,
        taskId: incoming.taskId ?? list[idx].taskId,
        reason: incoming.reason ?? list[idx].reason,
        step: incoming.step ?? list[idx].step,
      }
    : incoming
  const rest = idx >= 0 ? list.filter((_, i) => i !== idx) : [...list]
  return [merged, ...rest].slice(0, max)
}

/** Maps a Hub POST /executions/{id}/steer response body ({ steer: SteerRecord }) into a receipt. */
export function parseSteerResponseReceipt(body: unknown, fallbackExecutionId = ""): CenterControlReceipt | null {
  if (!body || typeof body !== "object") return null
  const root = body as Record<string, unknown>
  const steer = (root.steer && typeof root.steer === "object" ? root.steer : root.receipt && typeof root.receipt === "object" ? root.receipt : root) as Record<string, unknown>
  const id = str(steer.steerId) || str(steer.directiveId) || str(steer.id)
  if (!id) return null
  const receiptObj = root.receipt && typeof root.receipt === "object" ? (root.receipt as Record<string, unknown>) : {}
  const statusRaw = str(receiptObj.status) || str(steer.ackStatus) || str(steer.status) || "PENDING"
  return {
    id,
    kind: "steer",
    executionId: str(steer.executionId) || str(root.executionId) || fallbackExecutionId,
    taskId: str(steer.taskId) || str(root.taskId) || null,
    status: normalizeReceiptStatus(statusRaw),
    reason: str(receiptObj.reason) || str(steer.reason) || null,
    step: num(receiptObj.step) ?? num(steer.appliedStep),
    updatedAtEpochMs: Date.now(),
  }
}

/** Maps a Hub POST /executions/{id}/cancel response ({ cancelId, cancel, direct }) into a receipt. */
export function parseCancelResponseReceipt(body: unknown, fallbackExecutionId = ""): CenterControlReceipt | null {
  if (!body || typeof body !== "object") return null
  const root = body as Record<string, unknown>
  const cancel = (root.cancel && typeof root.cancel === "object" ? root.cancel : root) as Record<string, unknown>
  const id = str(cancel.cancelId) || str(root.cancelId) || str(cancel.directiveId) || str(cancel.id)
  if (!id) return null
  const direct = root.direct === true
  const statusRaw = str(cancel.ackStatus) || (direct ? "APPLIED" : str(cancel.status))
  return {
    id,
    kind: "cancel",
    executionId: str(cancel.executionId) || fallbackExecutionId,
    taskId: str(cancel.taskId) || null,
    status: normalizeReceiptStatus(statusRaw),
    reason: str(cancel.ackReason) || str(cancel.reason) || null,
    updatedAtEpochMs: Date.now(),
  }
}

/** Applies Hub SSE control lifecycle events into the live receipt ledger. */
export function applyControlReceiptEvent(
  list: ReadonlyArray<CenterControlReceipt>,
  frame: CenterSseEventFrame,
): CenterControlReceipt[] {
  const eventType = (frame.eventType || "").toLowerCase()
  const payload = frame.payload || {}
  const directiveId = str(payload.directiveId) || str(payload.steerId) || str(payload.cancelId) || str(frame.entityId)
  const executionId = str(payload.executionId) || ""
  const taskId = str(payload.taskId) || null
  const reason = str(payload.reason) || str(payload.message) || null
  const step = num(payload.step)
  const build = (kind: ControlReceiptKind, status: ControlReceiptStatus): CenterControlReceipt | null =>
    directiveId ? { id: directiveId, kind, executionId, taskId, status, reason, step, updatedAtEpochMs: frame.timestampEpochMs ?? Date.now() } : null

  if (eventType === "steer.injected") return upsertControlReceipts(list, build("steer", "queued"))
  if (eventType === "steer.applied") return upsertControlReceipts(list, build("steer", "applied"))
  if (eventType === "steer.rejected" || eventType === "steer.cancelled") return upsertControlReceipts(list, build("steer", "rejected"))
  if (eventType === "edge.cancel_requested") return upsertControlReceipts(list, build("cancel", "queued"))
  if (eventType === "edge.cancel_applied_direct") return upsertControlReceipts(list, build("cancel", "applied"))
  if (eventType === "edge.control_acked") {
    const kindRaw = (str(payload.kind) || "").toUpperCase()
    const kind: ControlReceiptKind = kindRaw === "CANCEL" ? "cancel" : "steer"
    return upsertControlReceipts(list, build(kind, normalizeReceiptStatus(payload.status)))
  }
  return [...list]
}

export function receiptsForExecution(
  list: ReadonlyArray<CenterControlReceipt>,
  executionId?: string | null,
): CenterControlReceipt[] {
  const id = (executionId || "").trim()
  if (!id) return []
  return list.filter((r) => r.executionId === id)
}
