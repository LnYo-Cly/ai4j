import { LocalTaskClient } from "./localTaskClient.js"
import { findJavaExecutable, locateAi4jCliJar } from "./jarLocator.js"
import type {
  Ai4jBackendClient,
  BackendEvent,
  CompactSessionResult,
  FetchModelsInput,
  FetchModelsResult,
  FileSearchItem,
  InitializeResult,
  ProviderConfigSnapshot,
  SaveProviderInput,
  SessionListItem,
  SessionSnapshot,
} from "./types.js"

export interface StdioClientOptions {
  workspace: string
  jarPath?: string
  extraJavaArgs?: string[]
}

interface PendingRpc {
  resolve: (value: unknown) => void
  reject: (err: Error) => void
}

export class StdioBackendClient implements Ai4jBackendClient {
  public readonly transportLabel = "STDIO · isolated JVM"
  private readonly options: StdioClientOptions
  private readonly listeners = new Set<(ev: BackendEvent) => void>()
  private readonly pending = new Map<string, PendingRpc>()
  private proc: Bun.Subprocess<"pipe", "pipe", "pipe"> | null = null
  private reqSeq = 1
  private readyResolve: ((init: InitializeResult) => void) | null = null
  private readyReject: ((err: Error) => void) | null = null

  constructor(options: StdioClientOptions) {
    this.options = options
  }

  onEvent(handler: (event: BackendEvent) => void): () => void {
    this.listeners.add(handler)
    return () => this.listeners.delete(handler)
  }

  private emit(event: string, data: Record<string, unknown>) {
    for (const listener of this.listeners) {
      try {
        listener({ event, data })
      } catch {
        // ignore
      }
    }
  }

  async connect(): Promise<InitializeResult> {
    const javaExe = findJavaExecutable()
    const jarPath = this.options.jarPath ?? locateAi4jCliJar()
    const args = [
      javaExe,
      "-Dfile.encoding=UTF-8",
      "-Dai4j.terminal.encoding=UTF-8",
      "-Djava.net.useSystemProxies=true",
      "-jar",
      jarPath,
      "rpc",
      "--workspace",
      this.options.workspace,
      ...(this.options.extraJavaArgs ?? []),
    ]

    const readyPromise = new Promise<InitializeResult>((resolve, reject) => {
      this.readyResolve = resolve
      this.readyReject = reject
    })

    this.proc = Bun.spawn(args, {
      cwd: this.options.workspace,
      stdin: "pipe",
      stdout: "pipe",
      stderr: "pipe",
    })

    this.pumpStdout(this.proc.stdout)
    const timeout = Bun.sleep(20000).then(() => {
      throw new Error("Timed out waiting for ai4j-cli rpc ready event")
    })
    return Promise.race([readyPromise, timeout])
  }

  private pumpStdout(stdout: ReadableStream<Uint8Array>) {
    ;(async () => {
      const reader = stdout.getReader()
      const decoder = new TextDecoder()
      let buffer = ""
      try {
        while (true) {
          const { done, value } = await reader.read()
          if (done) break
          buffer += decoder.decode(value, { stream: true })
          const lines = buffer.split(/\r?\n/)
          buffer = lines.pop() ?? ""
          for (const line of lines) {
            const trimmed = line.trim()
            if (!trimmed.startsWith("{")) continue
            this.handleLine(trimmed)
          }
        }
      } catch (err) {
        this.readyReject?.(err instanceof Error ? err : new Error(String(err)))
      } finally {
        reader.releaseLock()
        for (const [, pending] of this.pending) {
          pending.reject(new Error("RPC backend process exited"))
        }
        this.pending.clear()
      }
    })()
  }

  private handleLine(line: string) {
    let msg: Record<string, unknown>
    try {
      msg = JSON.parse(line) as Record<string, unknown>
    } catch {
      return
    }
    if (msg.type === "event") {
      const name = String(msg.event ?? "")
      const data = (msg.data ?? {}) as Record<string, unknown>
      if (name === "ready" && this.readyResolve) {
        const res = this.readyResolve
        this.readyResolve = null
        this.readyReject = null
        res(data as unknown as InitializeResult)
      }
      this.emit(name, data)
      return
    }
    if (msg.type === "response") {
      const id = String(msg.id ?? "")
      const pending = this.pending.get(id)
      if (!pending) return
      this.pending.delete(id)
      if (msg.ok === true) {
        pending.resolve(msg.result)
      } else {
        pending.reject(new Error(String(msg.error ?? "RPC error")))
      }
    }
  }

  private call<T>(method: string, params?: Record<string, unknown>): Promise<T> {
    if (!this.proc?.stdin) {
      return Promise.reject(new Error("RPC backend is not connected"))
    }
    const id = String(this.reqSeq++)
    const line = JSON.stringify({ id, method, params }) + "\n"
    return new Promise<T>((resolve, reject) => {
      this.pending.set(id, {
        resolve: (v) => resolve(v as T),
        reject,
      })
      try {
        this.proc!.stdin.write(line)
        this.proc!.stdin.flush()
      } catch (err) {
        this.pending.delete(id)
        reject(err instanceof Error ? err : new Error(String(err)))
      }
    })
  }

  saveProvider(input: SaveProviderInput): Promise<{
    configured: boolean
    config: ProviderConfigSnapshot
    session: SessionSnapshot
  }> {
    return this.call("config.saveProvider", input as unknown as Record<string, unknown>)
  }

  fetchModels(input: FetchModelsInput): Promise<FetchModelsResult> {
    return this.call("config.fetchModels", input as unknown as Record<string, unknown>)
  }

  async searchFiles(query: string, limit = 16): Promise<FileSearchItem[]> {
    const res = await this.call<{ files?: FileSearchItem[] }>("files.search", { query, limit })
    return res.files ?? []
  }

  async listSessions(): Promise<SessionListItem[]> {
    const res = await this.call<{ sessions?: SessionListItem[] }>("session.list", {})
    return res.sessions ?? []
  }

  resumeSession(sessionId: string): Promise<{ session: SessionSnapshot; turns: unknown[] }> {
    return this.call("session.resume", { sessionId })
  }

  async deleteSession(sessionId: string): Promise<void> {
    await this.call("session.delete", { sessionId })
  }

  compactSession(): Promise<CompactSessionResult> {
    return this.call("session.compact", {})
  }

  sendPrompt(input: string, behavior: "queue" | "steer" = "queue"): Promise<{ accepted: boolean; queued?: boolean; steered?: boolean; sessionId?: string }> {
    return this.call("session.prompt", { input, behavior })
  }

  abort(): Promise<{ aborted: boolean }> {
    return this.call("session.abort", {})
  }

  setMode(mode: import("./types.js").AgentMode): Promise<SessionSnapshot> {
    return this.call("session.setMode", { mode })
  }

  setPlanMode(enabled?: boolean): Promise<SessionSnapshot> {
    return this.call("session.setPlanMode", enabled !== undefined ? { enabled } : {})
  }

  listJobs(): Promise<{ jobs: Array<{ jobId: string; command: string; status: string; durationMs: number }>; runningCount: number; totalCount: number }> {
    return this.call("jobs.list", {})
  }

  async killJob(jobId: string): Promise<void> {
    await this.call("jobs.kill", { jobId })
  }

  getSettings(): Promise<Record<string, unknown>> {
    return this.call("settings.get", {})
  }

  updateSettings(namespace: string, patch: Record<string, unknown>): Promise<Record<string, unknown>> {
    return this.call("settings.update", { namespace, patch })
  }

  setReasoning(effort: string | null): Promise<SessionSnapshot> {
    return this.call("session.setReasoning", { effort: effort ?? "off" })
  }

  async approve(approvalId: string, decision: "allow" | "always" | "reject"): Promise<void> {
    await this.call("session.approve", { approvalId, decision })
  }

  async answerQuestion(questionId: string, answer: string): Promise<void> {
    await this.call("session.answer", { questionId, answer })
  }

  undoSession(): Promise<import("./types.js").UndoSessionResult> {
    return this.call("session.undo", {})
  }

  listPlugins(): Promise<import("./types.js").PluginsPayload> {
    return this.call("plugins.list", {})
  }

  installPlugin(source: string): Promise<import("./types.js").PluginsPayload> {
    return this.call("plugins.install", { source })
  }

  togglePlugin(id: string, enabled: boolean): Promise<import("./types.js").PluginsPayload> {
    return this.call("plugins.toggle", { id, enabled })
  }

  reloadPlugins(id?: string): Promise<import("./types.js").PluginsPayload> {
    return this.call("plugins.reload", id ? { id } : {})
  }

  updatePlugin(id: string): Promise<import("./types.js").PluginsPayload> {
    return this.call("plugins.update", { id })
  }

  removePlugin(id: string): Promise<import("./types.js").PluginsPayload> {
    return this.call("plugins.remove", { id })
  }

  getTrajectory(): Promise<import("./types.js").TrajectoryPayload> {
    return this.call("session.trajectory", {})
  }

  readonly tasks = new LocalTaskClient((path, body) => this.call("harness." + path.replaceAll("/", "."), body))

  getHarnessOverview(): Promise<import("./types.js").HarnessOverviewPayload> {
    return this.call("harness.overview", {})
  }

  async setCloseoutProfile(profile: "standard" | "strict"): Promise<void> {
    await this.call("harness.settings.update", { profile })
  }

  async probeRuntimeInstance(id: string): Promise<void> {
    await this.call("harness.runtime.probe", { id })
  }

  async detectRuntimeClients(): Promise<void> {
    await this.call("harness.runtime.detect", {})
  }

  async approveAndCompleteHarnessTask(taskId: string, submissionId: string, submissionDigest?: string): Promise<void> {
    await this.call("harness.review.submit", {
      submissionId,
      verdict: "APPROVED",
      rationale: "Approved from OpenTUI Harness Control Modal",
    })
    await this.call("harness.consent.sign", {
      submissionId,
      submissionDigest,
      approved: true,
      rationale: "Owner consent signed from OpenTUI",
    })
    await this.call("harness.task.complete", {
      taskId,
      submissionId,
    })
  }

  async reworkHarnessSubmission(submissionId: string): Promise<void> {
    await this.call("harness.review.submit", {
      submissionId,
      verdict: "CHANGES_REQUESTED",
      rationale: "Changes requested from OpenTUI",
    })
  }

  async resolveHarnessDecision(
    decisionId: string,
    status: "ACCEPTED" | "REJECTED",
    rationale?: string,
  ): Promise<void> {
    await this.call("harness.decision.resolve", {
      decisionId,
      status,
      rationale,
    })
  }

  async answerHarnessEscalation(input: {
    escalationId: string
    answer?: string
    selectedOption?: string
    rationale?: string
  }): Promise<void> {
    await this.call("harness.escalation.answer", input as unknown as Record<string, unknown>)
  }

  async probeRemoteNode(id: string): Promise<void> {
    await this.call("harness.node.probe", { id })
  }

  clearSession(): Promise<SessionSnapshot> {
    return this.call("session.clear", {})
  }

  async disconnect(): Promise<void> {
    try {
      await Promise.race([this.call("shutdown", {}), Bun.sleep(400)])
    } catch {
      // ignore
    }
    try {
      this.proc?.stdin.end()
    } catch {
      // ignore
    }
    try {
      this.proc?.kill()
    } catch {
      // ignore
    }
    this.proc = null
    this.listeners.clear()
  }
}
