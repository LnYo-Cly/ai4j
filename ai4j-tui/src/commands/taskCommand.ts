import type { Ai4jBackendClient } from "../client/types.js"
import type { TuiCenterClient } from "../client/centerClient.js"

export const taskHelp = "/task local|hub create [hub-scope] <title> | bind <project> <node> <member> (hub) | start <task> | submit <task> <execution> <evidence-location> <claim> | review <submission> <approval reason> | accept <submission> <digest> <check> PASS|FAIL <result> (hub) | consent <submission> <digest> | complete <task> <submission>"

export async function runTaskCommand(raw: string, local?: Ai4jBackendClient, hub?: TuiCenterClient | null) {
  const [, target, action, ...args] = raw.trim().split(/\s+/)
  const client = target === "local" ? local?.tasks : target === "hub" ? hub : null
  if (!client) throw new Error(target === "hub" || target === "local" ? `Connect to ${target} first` : taskHelp)
  const [id, second] = args
  if (action === "create" && id && (target === "local" || second)) {
    const result = target === "hub"
      ? await hub!.createHarnessTask(args.slice(1).join(" "), id)
      : await local?.tasks?.createHarnessTask(args.join(" "))
    if (result) return `${result.task.status} ${result.task.taskId}`
  }
  if (action === "bind" && target === "hub" && hub && args.length === 3) {
    await hub.bindProjectDevice(id, second, args[2])
    return `Bound ${second} to ${args[2]} in ${id}`
  }
  if (action === "start" && args.length === 1 && client.startHarnessTask) {
    const { execution } = await client.startHarnessTask(id)
    return `${execution.status} ${execution.executionId} · ${id}`
  }
  if (action === "submit" && args.length >= 4 && client.submitHarnessTask) {
    const { submission } = await client.submitHarnessTask(id, second, args[2], args.slice(3).join(" "))
    return `Submitted ${submission.submissionId} · ${submission.submissionDigest}`
  }
  if (action === "review" && second && client.reviewHarnessTask) {
    await client.reviewHarnessTask(id, args.slice(1).join(" "))
    return `Approved review ${id}`
  }
  if (action === "accept" && target === "hub" && hub && args.length >= 5 && (args[3] === "PASS" || args[3] === "FAIL")) {
    await hub.acceptHarnessTask(id, second, args[2], args[3], args.slice(4).join(" "))
    return `Acceptance ${args[2]} ${args[3]} · ${id}`
  }
  if (action === "consent" && args.length === 2 && client.consentHarnessTask) {
    await client.consentHarnessTask(id, second)
    return `Consent recorded ${id}`
  }
  if (action === "complete" && args.length === 2 && client.completeHarnessTask) {
    const { task } = await client.completeHarnessTask(id, second)
    return `${task.status} ${task.taskId}`
  }
  throw new Error(taskHelp)
}

export function dispatchTaskCommand(raw: string, local: Ai4jBackendClient | undefined, hub: TuiCenterClient | null,
  report: (message: string, level: "success" | "error") => void, refresh: () => void) {
  if (!/^\/task(?:\s|$)/i.test(raw.trim())) return false
  void runTaskCommand(raw, local, hub).then(message => {
    report(message, "success")
    if (/^\/task\s+local\s/.test(raw.trim())) refresh()
  }).catch(error => report(error instanceof Error ? error.message : String(error), "error"))
  return true
}
