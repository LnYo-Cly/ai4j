import type { HarnessScheduleItem, HarnessScheduleRunItem } from "../types/harness"

export type DaScheduleStability = "stable_pass" | "flaky" | "stable_fail"

const STABILITY_WINDOW = 5
const str = (v: unknown): string => (typeof v === "string" ? v.trim() : "")

/** Report path declared in schedule metadata, or the one the last run summary recorded (` · report=<path>`). */
export function resolveScheduleReportPath(schedule: HarnessScheduleItem): string | null {
  const meta = schedule.metadata ?? {}
  const declared = str(meta.lastReportPath) || str(meta.reportPath)
  if (declared) return declared
  return str(schedule.lastRunSummary).match(/report=(\S+)/i)?.[1]?.trim() || null
}

/** Declared stability, or the verdict of the most recent finished runs of this schedule. */
export function resolveScheduleStability(schedule: HarnessScheduleItem, runs: HarnessScheduleRunItem[] = []): DaScheduleStability | null {
  const declared = str(schedule.metadata?.stability)
  if (declared === "stable_pass" || declared === "flaky" || declared === "stable_fail") return declared
  const recent = runs
    .filter((run) => run.scheduleId === schedule.scheduleId && str(run.status))
    .sort((a, b) => (b.createdAtEpochMs ?? 0) - (a.createdAtEpochMs ?? 0))
    .slice(0, STABILITY_WINDOW)
  if (!recent.length) return null
  const statuses = recent.map((run) => str(run.status).toUpperCase())
  const passed = statuses.filter((status) => status === "COMPLETED").length
  const failed = statuses.filter((status) => status === "FAILED").length
  if (passed === statuses.length) return "stable_pass"
  if (failed === statuses.length) return "stable_fail"
  return passed + failed === statuses.length ? "flaky" : null
}
