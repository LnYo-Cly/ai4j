import type { DesktopDaemonClient } from "@/api/client"
import type { HarnessExecution, HarnessOverview } from "@/types"
import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export const ACTIVE_OVERLAP_EXEC_STATUSES = new Set(["RUNNING", "LEASED", "CLAIMED", "ACTIVE", "READY"])

export class OverlapNoActiveExecutionError extends Error {
  readonly targetTaskId: string
  constructor(targetTaskId: string) {
    super(`No active execution found for task ${targetTaskId}`)
    this.name = "OverlapNoActiveExecutionError"
    this.targetTaskId = targetTaskId
  }
}

export function resolveTargetActiveExecution(
  overview: HarnessOverview | null | undefined, targetTaskId: string,
): HarnessExecution | null {
  if (!overview || !targetTaskId) return null
  const execs = overview.executions ?? []
  const isActive = (ex: HarnessExecution) => ACTIVE_OVERLAP_EXEC_STATUSES.has((ex.status || "").toUpperCase())
  const direct = execs.find((ex) => ex.taskId === targetTaskId && isActive(ex))
  if (direct) return direct
  const lastId = (overview.tasks ?? []).find((tk) => tk.taskId === targetTaskId)?.lastExecutionId
  return lastId ? execs.find((ex) => ex.executionId === lastId && isActive(ex)) ?? null : null
}

export async function executeOverlapDependsOn(
  client: Pick<DesktopDaemonClient, "addHarnessRelation">, fromTaskId: string, toTaskId: string,
): Promise<void> {
  await client.addHarnessRelation({ type: "DEPENDS_ON", fromId: fromTaskId, toId: toTaskId })
}

export async function executeOverlapSteer(
  client: Pick<DesktopDaemonClient, "steerExecution">,
  overview: HarnessOverview | null | undefined,
  overlap: SurfaceOverlapAdvisory,
  instructions: string,
): Promise<HarnessExecution> {
  const exec = resolveTargetActiveExecution(overview, overlap.targetTaskId)
  if (!exec) throw new OverlapNoActiveExecutionError(overlap.targetTaskId)
  await client.steerExecution(exec.executionId, instructions, exec.version)
  return exec
}
