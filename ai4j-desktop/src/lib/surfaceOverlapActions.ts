import type { DesktopDaemonClient } from "@/api/client"
import type { HarnessExecution, HarnessOverview } from "@/types"
import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export const ACTIVE_OVERLAP_EXEC_STATUSES = new Set([
  "RUNNING",
  "LEASED",
  "CLAIMED",
  "ACTIVE",
  "READY",
])

export class OverlapNoActiveExecutionError extends Error {
  readonly targetTaskId: string

  constructor(targetTaskId: string) {
    super(`No active execution found for task ${targetTaskId}`)
    this.name = "OverlapNoActiveExecutionError"
    this.targetTaskId = targetTaskId
  }
}

/**
 * Resolves an active execution for {@code targetTaskId} from the current HarnessOverview snapshot.
 */
export function resolveTargetActiveExecution(
  overview: HarnessOverview | null | undefined,
  targetTaskId: string,
): HarnessExecution | null {
  if (!overview || !targetTaskId) return null
  const execs = overview.executions ?? []
  const direct = execs.find(
    (ex) =>
      ex.taskId === targetTaskId &&
      ACTIVE_OVERLAP_EXEC_STATUSES.has((ex.status || "").toUpperCase()),
  )
  if (direct) return direct

  const task = (overview.tasks ?? []).find((tk) => tk.taskId === targetTaskId)
  if (task?.lastExecutionId) {
    const byLast = execs.find(
      (ex) =>
        ex.executionId === task.lastExecutionId &&
        ACTIVE_OVERLAP_EXEC_STATUSES.has((ex.status || "").toUpperCase()),
    )
    if (byLast) return byLast
  }
  return null
}

/**
 * Fail-closed DEPENDS_ON serialization: awaits daemon persistence before callers refresh UI state.
 */
export async function executeOverlapDependsOn(
  client: Pick<DesktopDaemonClient, "addHarnessRelation">,
  fromTaskId: string,
  toTaskId: string,
): Promise<void> {
  await client.addHarnessRelation({
    type: "DEPENDS_ON",
    fromId: fromTaskId,
    toId: toTaskId,
  })
}

/**
 * Real live-mode steer dispatch for a surface overlap pair: resolves an active execution
 * for the target task and calls {@code client.steerExecution(...)}, failing honestly when
 * no active execution exists or when the RPC rejects.
 */
export async function executeOverlapSteer(
  client: Pick<DesktopDaemonClient, "steerExecution">,
  overview: HarnessOverview | null | undefined,
  overlap: SurfaceOverlapAdvisory,
  instructions: string,
): Promise<HarnessExecution> {
  const exec = resolveTargetActiveExecution(overview, overlap.targetTaskId)
  if (!exec) {
    throw new OverlapNoActiveExecutionError(overlap.targetTaskId)
  }
  await client.steerExecution(exec.executionId, instructions, exec.version)
  return exec
}
