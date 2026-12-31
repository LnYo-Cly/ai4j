/** Shared task operations for the daemon HTTP and stdio RPC transports. */
export class LocalTaskClient {
  constructor(private readonly post: <T>(path: string, body: Record<string, unknown>) => Promise<T>) {}

  createHarnessTask(title: string): Promise<{ task: { taskId: string; status: string } }> {
    return this.post("task/create", { title, goal: title })
  }

  startHarnessTask(taskId: string): Promise<{ execution: { executionId: string; status: string } }> {
    return this.post("task/start", { taskId })
  }

  async submitHarnessTask(taskId: string, executionId: string, location: string, completionClaim: string): Promise<{ submission: { submissionId: string; submissionDigest: string } }> {
    const record = { taskId, executionId, kind: "verification", location, summary: completionClaim }
    const { evidence } = await this.post<{ evidence: { evidenceId: string } }>("evidence/record", record)
    return this.post("task/submit", { taskId, executionId, completionClaim, evidenceIds: [evidence.evidenceId] })
  }

  reviewHarnessTask(submissionId: string, rationale: string): Promise<unknown> {
    return this.post("review/submit", { submissionId, verdict: "APPROVED", rationale, findingsSummary: rationale })
  }

  consentHarnessTask(submissionId: string, submissionDigest: string): Promise<unknown> {
    return this.post("consent/sign", { submissionId, submissionDigest, approved: true })
  }

  completeHarnessTask(taskId: string, submissionId: string): Promise<{ task: { taskId: string; status: string } }> {
    return this.post("task/complete", { taskId, submissionId })
  }
}
