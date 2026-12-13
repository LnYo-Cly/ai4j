/**
 * Action helpers for `HarnessCenterDualPane` keeping the primary TSX view lean
 * (`<= 600` lines) while handling login, governance, and M2 dispatch/recovery/PeerInbox actions.
 */

import type {
  DeviceCodeStartResult,
  TuiAuthCapabilityManifest,
  TuiAuthSession,
  TuiCenterAgendaItem,
  TuiCenterClient,
  TuiCenterExecution,
  TuiCenterTask,
  TuiFleetNode,
} from "../client/centerClient.js"
import type { TuiCenterM2Client } from "../client/centerDispatchClient.js"
import type { TuiPeerMessageRecord } from "../client/centerDispatchTypes.js"
import type { TuiCenterProfile } from "../client/centerProfileStore.js"
import type { DispatchRowItem } from "./CenterDispatchPane.js"
import type { CenterDualPaneKeyEffect, CenterDualPaneState } from "./centerDualPaneState.js"

export async function runDualPaneLoginKey(opts: {
  client: TuiCenterClient
  profile: TuiCenterProfile | null
  pendingDevice: DeviceCodeStartResult | null
  authMethods: TuiAuthCapabilityManifest[]
  setAuthMethods: (methods: TuiAuthCapabilityManifest[]) => void
  setPendingDevice: (pending: DeviceCodeStartResult | null) => void
  persistSignedInSession: (client: TuiCenterClient, session: TuiAuthSession, providerId?: string) => void
  setStatusLine: (msg: string | null) => void
  openLoginPrompt: () => void
}): Promise<void> {
  const { client, pendingDevice } = opts
  if (pendingDevice && pendingDevice.mode === "device_code" && pendingDevice.deviceCode) {
    const session = await client.completeDeviceCodeExchange(pendingDevice, {
      tenantId: opts.profile?.tenantId,
    })
    opts.persistSignedInSession(client, session, pendingDevice.providerId)
    opts.setStatusLine(`Signed in via Device Code (${session.principal.principalId})`)
    return
  }
  let methods = opts.authMethods
  if (methods.length === 0) {
    const disc = await client.discoverAuthMethods()
    methods = disc.methods ?? []
    opts.setAuthMethods(methods)
  }
  const primary =
    methods.find((m) => m.authMode === "LOCAL_SINGLE_OWNER") ||
    methods.find((m) => m.authMode === "OIDC_SSO") ||
    methods.find((m) => m.authMode === "PASSWORD_TOKEN") ||
    methods[0]

  if (!primary) {
    opts.openLoginPrompt()
    return
  }
  if (primary.authMode === "LOCAL_SINGLE_OWNER") {
    const session = await client.login({
      providerId: primary.providerId,
      type: "LOCAL",
      tenantId: opts.profile?.tenantId,
    })
    opts.persistSignedInSession(client, session, primary.providerId)
    opts.setStatusLine(`Signed in (${primary.providerId}: ${session.principal.principalId})`)
    return
  }
  if (primary.authMode === "OIDC_SSO") {
    const started = await client.startDeviceOrOidcLogin(primary)
    opts.setPendingDevice(started)
    if (started.mode === "device_code") {
      opts.setStatusLine(
        `Device Code: open ${started.verificationUriComplete || started.verificationUri} code=${started.userCode || "-"} then press 'l' again`,
      )
      return
    }
    opts.setStatusLine(`OIDC: open ${started.verificationUri} then paste Bearer token below`)
    opts.openLoginPrompt()
    return
  }
  opts.setStatusLine(`Enter username:password or Bearer token for ${primary.providerId}`)
  opts.openLoginPrompt()
}

export async function runDualPaneCoreAction(opts: {
  action: NonNullable<CenterDualPaneKeyEffect["action"]>
  nextState: CenterDualPaneState
  client: TuiCenterClient
  profile: TuiCenterProfile | null
  authMethods: TuiAuthCapabilityManifest[]
  pendingDevice: DeviceCodeStartResult | null
  selectedTask: TuiCenterTask | null
  selectedAgendaItem: TuiCenterAgendaItem | null
  selectedNode: TuiFleetNode | null
  executions: TuiCenterExecution[]
  setAuthMethods: (methods: TuiAuthCapabilityManifest[]) => void
  setPendingDevice: (pending: DeviceCodeStartResult | null) => void
  persistSignedInSession: (client: TuiCenterClient, session: TuiAuthSession, providerId?: string) => void
  setStatusLine: (msg: string | null) => void
  openLoginPrompt: () => void
  clearPrompt: () => void
  onRefreshCurrent: () => Promise<void>
}): Promise<void> {
  const { action, nextState, client } = opts
  if (action === "login") {
    await runDualPaneLoginKey(opts)
    return
  }
  if (action === "submit_login_token") {
    const raw = nextState.promptBuffer.trim()
    opts.clearPrompt()
    if (!raw) return
    const primary = opts.authMethods[0]
    const colonIdx = raw.indexOf(":")
    if (colonIdx > 0 && !raw.includes(".") && primary?.authMode === "PASSWORD_TOKEN") {
      const session = await client.login({
        providerId: primary.providerId,
        type: "PASSWORD",
        tenantId: opts.profile?.tenantId,
        username: raw.slice(0, colonIdx),
        password: raw.slice(colonIdx + 1),
      })
      opts.persistSignedInSession(client, session, primary.providerId)
      opts.setStatusLine(`Signed in as ${session.principal.principalId}`)
    } else {
      client.setSession(raw, opts.profile?.tenantId)
      const principal = await client.me()
      opts.persistSignedInSession(
        client,
        { principal, accessToken: raw, tokenType: "Bearer" },
        primary?.providerId,
      )
      opts.setStatusLine(`Authenticated as ${principal.displayName || principal.principalId}`)
    }
    return
  }
  if (action === "approve") {
    if (nextState.section === "fleet" && opts.selectedNode?.status === "PENDING_APPROVAL") {
      await client.approveNode(opts.selectedNode.nodeId)
      opts.setStatusLine(`Approved node ${opts.selectedNode.nodeId}`)
      await opts.onRefreshCurrent()
      return
    }
    const subId = nextState.section === "agenda" ? opts.selectedAgendaItem?.submissionId : opts.selectedTask?.submissionId
    const taskId = nextState.section === "agenda" ? opts.selectedAgendaItem?.taskId : opts.selectedTask?.taskId
    if (subId && taskId) {
      await client.approveAndCompleteSubmission(taskId, subId)
      opts.setStatusLine(`Approved & completed ${taskId}`)
      await opts.onRefreshCurrent()
    }
    return
  }
  if (action === "reject") {
    const subId = nextState.section === "agenda" ? opts.selectedAgendaItem?.submissionId : opts.selectedTask?.submissionId
    if (subId) {
      await client.requestChangesOnSubmission(subId)
      opts.setStatusLine(`Requested changes on ${subId}`)
      await opts.onRefreshCurrent()
    }
    return
  }
  if (action === "submit_steer") {
    const instr = nextState.promptBuffer.trim()
    const exec = opts.executions.find((e) => e.taskId === opts.selectedTask?.taskId)
    const execId = exec?.executionId || opts.selectedTask?.lastExecutionId
    if (instr && execId) {
      await client.steerExecution(execId, {
        expectedTaskId: opts.selectedTask?.taskId,
        expectedVersion: exec?.version,
        instructions: instr,
      })
      opts.setStatusLine(`Steered ${execId}`)
    }
    opts.clearPrompt()
    return
  }
  if (action === "submit_escalation") {
    const item = opts.selectedAgendaItem
    const escId = item?.escalationId || item?.itemId
    const ans = (nextState.promptBuffer.trim() || item?.recommend || "").trim()
    if (escId && ans) {
      await client.answerEscalation(escId, { answer: ans })
      opts.setStatusLine(`Answered escalation ${escId}`)
      await opts.onRefreshCurrent()
    }
    opts.clearPrompt()
  }
}

export async function runDualPaneM2Action(opts: {
  action: NonNullable<CenterDualPaneKeyEffect["action"]>
  nextState: CenterDualPaneState
  m2Client: TuiCenterM2Client
  selectedTask: TuiCenterTask | null
  selectedDispatchRow: DispatchRowItem | null
  selectedPeerMessage: TuiPeerMessageRecord | null
  allTasks: TuiCenterTask[]
  allExecutions: TuiCenterExecution[]
  onDispatchFeedback: (msg: string) => void
  onPeerFeedback: (msg: string) => void
  onPeerMessageUpdated: (msg: TuiPeerMessageRecord) => void
  onRefreshCurrent: () => Promise<void>
  onRefreshPeers: () => Promise<void>
  clearPrompt: () => void
}): Promise<boolean> {
  const { action, nextState, m2Client } = opts
  if (action === "dispatch_review") {
    const targetTask =
      nextState.section === "dispatch" && opts.selectedDispatchRow?.kind === "review_task"
        ? opts.selectedDispatchRow.task
        : nextState.section === "tasks" && (opts.selectedTask?.status || "").toUpperCase() === "IN_REVIEW"
          ? opts.selectedTask
          : opts.allTasks.find((t) => (t.status || "").toUpperCase() === "IN_REVIEW") ?? null
    if (!targetTask) {
      opts.onDispatchFeedback("No IN_REVIEW task available to dispatch review.")
      return true
    }
    const res = await m2Client.dispatchReview(targetTask.taskId, {
      submissionId: targetTask.submissionId || undefined,
      strictNodeIsolation: true,
    })
    const execId = res.execution?.executionId || targetTask.taskId
    opts.onDispatchFeedback(
      res.alreadyDispatched
        ? `Review already dispatched (${execId}) for ${targetTask.taskId}`
        : `Dispatched independent review ${execId} for ${targetTask.taskId}`,
    )
    await opts.onRefreshCurrent()
    return true
  }
  if (action === "recover_dispatch") {
    const selectedExec =
      nextState.section === "dispatch" && opts.selectedDispatchRow?.kind === "execution"
        ? opts.selectedDispatchRow.execution
        : nextState.section === "tasks" && opts.selectedTask
          ? opts.allExecutions.find((e) => e.taskId === opts.selectedTask!.taskId) ?? null
          : null
    if (selectedExec) {
      const res = await m2Client.recoverExecution(selectedExec.executionId, { mode: "REQUEUE", force: true })
      opts.onDispatchFeedback(`Recovered ${selectedExec.executionId} -> ${res.execution?.status || res.recovery.mode}`)
      await opts.onRefreshCurrent()
      return true
    }
    const report = await m2Client.recoverStaleDispatches({ mode: "REQUEUE" })
    opts.onDispatchFeedback(
      `Recovered stale dispatches: ${report.recoveredCount} (requeued=${report.requeuedCount}, unknown=${report.markedUnknownCount})`,
    )
    await opts.onRefreshCurrent()
    return true
  }
  if (action === "recover_stale") {
    const report = await m2Client.recoverStaleDispatches({ mode: "REQUEUE" })
    opts.onDispatchFeedback(
      `Stale recovery: ${report.recoveredCount} (requeued=${report.requeuedCount}, unknown=${report.markedUnknownCount})`,
    )
    await opts.onRefreshCurrent()
    return true
  }
  if (action === "ack_peer") {
    const msg = opts.selectedPeerMessage
    if (!msg) return true
    const ack = await m2Client.ackPeerMessage(msg.messageId)
    opts.onPeerMessageUpdated(ack.message)
    opts.onPeerFeedback(`Acknowledged ${ack.messageId} [${ack.status}]`)
    return true
  }
  if (action === "submit_peer_reply") {
    const msg = opts.selectedPeerMessage
    const body = nextState.promptBuffer.trim()
    opts.clearPrompt()
    if (!msg || !body) return true
    const reply = await m2Client.replyPeerMessage(msg.messageId, {
      body,
      correlationId: msg.correlationId || undefined,
    })
    opts.onPeerFeedback(`Replied to ${msg.messageId} -> ${reply.messageId}`)
    await opts.onRefreshPeers()
    return true
  }
  return false
}
