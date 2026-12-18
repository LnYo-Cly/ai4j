/**
 * Task-scoped collaboration routes for `collab-bare-git-harness.mjs`.
 * Kept in a companion module so the server entry stays below its line ceiling.
 */

function taskView(task) {
  if (!task) return null
  const copy = { ...task, execution: { ...task.execution } }
  if (copy.diff) { const { preview, ...meta } = copy.diff; copy.diff = meta }
  return copy
}

export async function handleTaskRoute(ctx) {
  const {
    req, res, method, taskId, action, body, auth, edge, state,
    helpers, git, gitStatus, writeFile, sendJson,
    createWorktreeForTask, ensureLeaseAllowed, computeDiffSummary,
    pushBranchAndOpenPr, applyReworkOrCircuitBreaker, gcWorktrees,
  } = ctx
  const { upsertEntity, appendEvent, upsertNode } = helpers

  if (method === "GET" && !action) {
    const task = state.tasks.get(taskId)
    if (!task) return sendJson(res, 404, { errorCode: "TASK_NOT_FOUND" })
    return sendJson(res, 200, { task: taskView(task) })
  }
  const route = action === "edit" || action === "claim" || action === "cancel" || action === "steer" ? action : null

  const task = state.tasks.get(taskId)
  if (!task) return sendJson(res, 404, { errorCode: "TASK_NOT_FOUND" })
  if (!route && !["review", "consent", "complete", "gc", "takeover", "recovery"].includes(action)) {
    return sendJson(res, 404, { errorCode: "NOT_FOUND", action })
  }

  const blocked = route === "edit" ? ensureLeaseAllowed(state, edge, task) : null
  if (blocked) {
    upsertEntity("EXECUTION", task.execution.executionId, "FENCED", { edgeId: edge.edgeId, errorCode: blocked.errorCode }, { taskId })
    appendEvent({ entityType: "EXECUTION", entityId: task.execution.executionId, eventType: "execution.fenced", actor: auth.personId, payload: { errorCode: blocked.errorCode } })
    return sendJson(res, blocked.status, { errorCode: blocked.errorCode, message: blocked.message, edgeId: edge.edgeId, taskId })
  }

  if (route === "claim") {
    const wt = createWorktreeForTask(state, edge, task)
    task.status = "IN_PROGRESS"
    task.execution.state = "RUNNING"
    task.execution.leaseOwner = edge.edgeId
    task.execution.leaseFencingToken = (task.execution.leaseFencingToken || 0) + 1
    task.execution.leaseEdgeDir = edge.edgeDir
    const markerFile = path.join(wt, "task-claim.txt")
    writeFile(markerFile, `claimed by ${edge.edgeId} for ${task.taskId}\n`)
    upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
    upsertEntity("EXECUTION", task.execution.executionId, "RUNNING", { taskId, edgeId: edge.edgeId, fencingToken: task.execution.leaseFencingToken }, { taskId, executionId: task.execution.executionId })
    appendEvent({ entityType: "EXECUTION", entityId: task.execution.executionId, eventType: "execution.claimed", actor: auth.personId, payload: { edgeId: edge.edgeId, worktreeDir: wt } })
    return sendJson(res, 200, { task: taskView(task), worktreeDir: wt, leaseFencingToken: task.execution.leaseFencingToken })
  }

  if (route === "edit") {
    const wt = task.worktreeDir
    if (!wt || !fs.existsSync(wt)) return sendJson(res, 409, { errorCode: "WORKTREE_MISSING" })
    const relPath = String(body.relPath || "src/app.txt").replace(/\\/g, "/")
    const target = path.join(wt, relPath)
    if (body.mode === "truncation") {
      const count = Number(body.lineCount || 2300)
      const lines = []
      for (let i = 1; i <= count; i++) lines.push(`line ${i}: collaboration range payload ${taskId} value=${i * 7}`)
      writeFile(target, lines.join("\n") + "\n")
    } else {
      writeFile(target, body.content !== undefined ? String(body.content) : `edited by ${edge.edgeId} at ${Date.now()}\n`)
    }
    if (body.commit !== false) {
      const pr = pushBranchAndOpenPr(state, edge, task, body.commitMessage || `feat(${task.taskId}): update ${relPath}`)
      if (task.status !== "DONE") {
        task.status = "IN_REVIEW"
        task.execution.state = "COMPLETED"
      }
      task.diff = computeDiffSummary(edge.repoDir, wt, task.branch)
      upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
      upsertEntity("SUBMISSION", `${taskId}-sub`, "SUBMITTED", { taskId, headCommitSha: pr.headCommitSha, prId: pr.prId, branch: task.branch, diffSummary: { totalLines: task.diff.totalLines, truncated: task.diff.truncated } }, { taskId })
      appendEvent({ entityType: "SUBMISSION", entityId: `${taskId}-sub`, eventType: "submission.pushed", actor: auth.personId, payload: { headCommitSha: pr.headCommitSha, prId: pr.prId, diffLines: task.diff.totalLines, truncated: task.diff.truncated } })
      return sendJson(res, 200, { task: taskView(task), pr, diff: task.diff })
    }
    return sendJson(res, 200, { task: taskView(task), relPath, absolutePath: target })
  }

  if (route === "steer") {
    const steer = { steerId: `steer-${taskId}-${state.steers.length + 1}`, message: body.message || "focus", edgeId: edge.edgeId, createdAtEpochMs: Date.now() }
    state.steers.push(steer)
    task.execution.steers.push(steer)
    appendEvent({ entityType: "STEER", entityId: steer.steerId, eventType: "steer.injected", actor: auth.personId, payload: steer })
    return sendJson(res, 200, { steer, steers: task.execution.steers.length, preempted: Boolean(task.execution.cancelRequested) })
  }

  if (route === "cancel") {
    const key = String(body.idempotencyKey || "").trim()
    if (key && state.cancelReceipts.has(key)) {
      const receipt = state.cancelReceipts.get(key)
      return sendJson(res, 200, { ...receipt, replayed: true })
    }
    if (task.execution.cancelRequested) {
      const prior = { taskId, executionId: task.execution.executionId, cancelled: true, replayed: false, preemptedSteers: task.execution.steers.length, status: "CANCELLED" }
      if (key) state.cancelReceipts.set(key, prior)
      return sendJson(res, 200, prior)
    }
    task.execution.cancelRequested = true
    task.execution.state = "CANCELLED"
    task.status = "CANCELLED"
    task.execution.cancelledAtEpochMs = Date.now()
    const receipt = { taskId, executionId: task.execution.executionId, cancelled: true, replayed: false, preemptedSteers: task.execution.steers.length, status: "CANCELLED", writerEpoch: edge.stewardshipEpoch }
    if (key) state.cancelReceipts.set(key, receipt)
    upsertEntity("EXECUTION", task.execution.executionId, "CANCELLED", { taskId, reason: "CANCEL_PREEMPTED", preemptedSteers: task.execution.steers.length }, { taskId, executionId: task.execution.executionId })
    upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
    appendEvent({ entityType: "STEER", entityId: `cancel-${taskId}`, eventType: "cancel.preempted", actor: auth.personId, idempotencyKey: key || null, payload: receipt })
    return sendJson(res, 200, receipt)
  }

  if (method === "GET" && action === "recovery") {
    if (!task.recovery) return sendJson(res, 404, { errorCode: "RECOVERY_NOT_FOUND" })
    return sendJson(res, 200, task.recovery)
  }

  if (action === "takeover") {
    if (auth.role !== "OWNER") return sendJson(res, 403, { errorCode: "AUTH_OWNER_ONLY" })
    const prev = task.stewardshipEpoch || 1
    const requiredEpoch = Number(body.requiredEpoch || prev + 1)
    task.stewardshipEpoch = Math.max(prev + 1, requiredEpoch)
    task.execution.leaseOwner = null
    const fencedEdge = state.edges[task.worktreeEdgeId || "edge-a"]
    if (fencedEdge) fencedEdge.fencedEpoch = task.stewardshipEpoch
    task.recovery = { taskId, errorCode: "EPOCH_FENCED", storedState: "RECOVERY", stewardshipEpoch: task.stewardshipEpoch, previousEpoch: prev, previousOwnerPersonId: task.ownerPersonId, worktreePreserved: false, dirtyFileExists: false, worktreePath: task.worktreeDir || "", actions: ["VIEW_DIFF", "EXPORT_PATCH", "CLEAN_DRAFT"], bannerText: `EPOCH_FENCED: stewardshipEpoch ${prev} -> ${task.stewardshipEpoch}; local worktree preserved for recovery` }
    if (task.worktreeDir && fs.existsSync(task.worktreeDir)) {
      task.recovery.worktreePreserved = true
      const dirtyFile = path.join(task.worktreeDir, "recovery-draft.txt")
      task.recovery.dirtyFileExists = fs.existsSync(dirtyFile)
    }
    state.recoveryBanner = task.recovery
    upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
    upsertEntity("RECOVERY", `${taskId}-recovery`, "EPOCH_FENCED", task.recovery, { taskId })
    appendEvent({ entityType: "TASK", entityId: taskId, eventType: "takeover.confirmed", actor: auth.personId, payload: task.recovery })
    return sendJson(res, 200, { task: taskView(task), recovery: task.recovery, stewardshipEpoch: task.stewardshipEpoch })
  }
  if (action === "review") {
    const reviewerId = String(body.reviewerAgentId || "reviewer-readonly").trim()
    if (reviewerId === `worker:${edge.personId}` || body.selfReview === true) {
      return sendJson(res, 403, { errorCode: "AUTH_SELF_REVIEW_DENIED" })
    }
    const verdict = String(body.verdict || "APPROVED").toUpperCase()
    if (verdict === "CHANGES_REQUESTED") {
      const findings = Array.isArray(body.findings) ? body.findings : [{ severity: "BLOCKING", message: "missing test coverage" }]
      const rework = applyReworkOrCircuitBreaker(state, task, findings)
      reviewRecord(task, verdict)
      upsertEntity("REVIEW", `${taskId}-review-${task.reviewCount}`, verdict, { taskId, reviewerId, verdict, findings, rework }, { taskId })
      upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
      appendEvent({ entityType: "REVIEW", entityId: `${taskId}-review-${task.reviewCount}`, eventType: rework.circuitBreakerTripped ? "rework.circuit_breaker_tripped" : "review.changes_requested", actor: auth.personId, payload: { verdict, rework } })
      return sendJson(res, 200, { task: taskView(task), rework })
    }
    reviewRecord(task, verdict)
    task.status = "SUBMITTED"
    task.reviewApproved = true
    upsertEntity("REVIEW", `${taskId}-review-${task.reviewCount}`, verdict, { taskId, reviewerId, verdict }, { taskId })
    upsertEntity("TASK", taskId, task.status, taskView(task), { scopeKey: task.scopeKey, taskId })
    appendEvent({ entityType: "REVIEW", entityId: `${taskId}-review-${task.reviewCount}`, eventType: "review.approved", actor: auth.personId, payload: { reviewerId, verdict } })
    return sendJson(res, 200, { task: taskView(task), review: { reviewerId, verdict, reviewIndex: task.reviewCount } })
  }

  if (action === "consent") {
    if (task.ownerPersonId !== auth.personId) return sendJson(res, 403, { errorCode: "AUTH_OWNER_CONSENT_REQUIRED" })
    if (!task.reviewApproved) return sendJson(res, 409, { errorCode: "REVIEW_NOT_APPROVED" })
    if (task.reviewerAgentId === auth.personId) return sendJson(res, 403, { errorCode: "AUTH_SELF_REVIEW_DENIED" })
    const consent = { consentId: `consent-${taskId}`, taskId, personId: auth.personId, contentSha256: task.pr ? task.pr.headCommitSha : "none", signedAtEpochMs: Date.now(), pinnedDiffLines: task.diff ? task.diff.totalLines : 0 }
    task.consent = consent
    upsertEntity("CONSENT", consent.consentId, "SIGNED", consent, { taskId })
    appendEvent({ entityType: "CONSENT", entityId: consent.consentId, eventType: "consent.signed", actor: auth.personId, payload: consent })
    return sendJson(res, 200, { task: taskView(task), consent })
  }

  if (action === "complete") {
    if (task.ownerPersonId !== auth.personId) return sendJson(res, 403, { errorCode: "AUTH_OWNER_ONLY" })
    if (!task.consent) return sendJson(res, 409, { errorCode: "CONSENT_REQUIRED" })
    task.status = "DONE"
    task.completedAtEpochMs = Date.now()
    upsertEntity("TASK", taskId, "DONE", taskView(task), { scopeKey: task.scopeKey, taskId })
    appendEvent({ entityType: "TASK", entityId: taskId, eventType: "task.completed", actor: auth.personId, payload: { consentId: task.consent.consentId } })
    return sendJson(res, 200, { task: taskView(task), completed: true, httpStatusNote: "200_NO_403" })
  }

  if (action === "gc") {
    const result = gcWorktrees(state, edge, task)
    upsertEntity("GC", `${taskId}-gc`, result.cleanWorktreeRemoved ? "CLEAN_REMOVED" : "DIRTY_PRESERVED", result, { taskId })
    appendEvent({ entityType: "GC", entityId: `${taskId}-gc`, eventType: "worktree.gc", actor: auth.personId, payload: result })
    return sendJson(res, 200, { taskId, ...result })
  }

  return sendJson(res, 404, { errorCode: "ROUTE_NOT_FOUND", action })
}

function reviewRecord(task, verdict) {
  task.reviewCount = (task.reviewCount || 0) + 1
  task.reviewerAgentId = "reviewer-readonly"
  task.lastReviewVerdict = verdict
}

import fs from "node:fs"
import path from "node:path"
