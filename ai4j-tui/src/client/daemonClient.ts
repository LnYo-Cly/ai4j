import { LocalTaskClient } from "./localTaskClient.js"
import { closeSync, existsSync, mkdirSync, openSync, readFileSync } from "node:fs"
import { dirname, join } from "node:path"
import {
  buildWorkspaceHeaders,
  loopbackFetch as sharedLoopbackFetch,
  parseJsonResponse,
} from "./httpClientUtils.js"
import { defaultDaemonInfoPath, findJavaExecutable, locateAi4jCliJar } from "./jarLocator.js"
import { HttpA2uiClient, type A2uiApiClient } from "./a2uiClient.js"
import { HttpDutyGovernanceClient, type DutyGovernanceApiClient } from "./dutyAndGovernanceClient.js"
import { HttpKnowledgeClient, type KnowledgeApiClient } from "./knowledgeClient.js"
import { HttpNativeHaClient, type NativeHaApiClient } from "./nativeHaClient.js"
import type {
  Ai4jBackendClient,
  BackendEvent,
  CompactSessionResult,
  ExportSessionResult,
  FetchModelsInput,
  FetchModelsResult,
  FileSearchItem,
  ForkSessionOptions,
  ForkSessionResult,
  InitializeResult,
  MemoryListPayload,
  ProviderConfigSnapshot,
  RedoSessionResult,
  RewindMode,
  RewindSessionResult,
  SaveProviderInput,
  SessionCheckpointsPayload,
  SessionListItem,
  SessionSnapshot,
} from "./types.js"

interface DaemonInfoFile {
  url?: string
  host?: string
  port?: number
  token?: string
}

export interface DaemonClientOptions {
  workspace: string
  attachUrl?: string
  attachToken?: string
  daemonInfoFile?: string
  jarPath?: string
  extraJavaArgs?: string[]
  spawnDaemonIfNeeded?: boolean
}

function loopbackFetch(url: string, init: RequestInit = {}): Promise<Response> {
  return sharedLoopbackFetch(fetch, url, init)
}

export class DaemonBackendClient implements Ai4jBackendClient {
  private readonly options: DaemonClientOptions
  private readonly listeners = new Set<(ev: BackendEvent) => void>()
  private url = ""
  private token: string | undefined
  private sseAbort: AbortController | null = null
  private disposed = false

  public transportLabel = "Daemon · shared JVM"
  public readonly knowledgeClient: KnowledgeApiClient; public readonly a2uiClient: A2uiApiClient; public readonly dutyGovernanceClient: DutyGovernanceApiClient; public readonly nativeHaClient: NativeHaApiClient

  constructor(options: DaemonClientOptions) {
    this.options = options
    if (options.attachUrl) this.transportLabel = "Attach · HTTP/SSE"
    const getConnection = () => (this.url ? { baseUrl: this.url, workspace: this.options.workspace, token: this.token } : null)
    this.knowledgeClient = new HttpKnowledgeClient({ getConnection }); this.a2uiClient = new HttpA2uiClient({ getConnection }); this.dutyGovernanceClient = new HttpDutyGovernanceClient({ getConnection }); this.nativeHaClient = new HttpNativeHaClient({ getConnection })
  }

  get daemonUrl(): string { return this.url } get daemonToken(): string | undefined { return this.token }

  onEvent(handler: (event: BackendEvent) => void): () => void {
    this.listeners.add(handler)
    return () => this.listeners.delete(handler)
  }

  private emit(event: string, data: Record<string, unknown>) {
    for (const listener of this.listeners) {
      try {
        listener({ event, data })
      } catch {
        // ignore listener errors
      }
    }
  }

  async connect(): Promise<InitializeResult> {
    if (this.options.attachUrl) {
      this.url = this.options.attachUrl.replace(/\/+$/, "")
      this.token = this.options.attachToken
      const healthy = await this.probeHealth(this.url)
      if (!healthy) {
        throw new Error(`Unable to connect to ai4j daemon at ${this.url}`)
      }
    } else {
      const existing = await this.discoverExistingDaemon()
      if (existing) {
        this.url = existing.url
        this.token = existing.token
      } else if (this.options.spawnDaemonIfNeeded !== false) {
        const spawned = await this.spawnSharedDaemon()
        this.url = spawned.url
        this.token = spawned.token
      } else {
        throw new Error("No running ai4j daemon found")
      }
    }

    const init = await this.requestJson<InitializeResult>("GET", "/initialize")
    this.startSseLoop()
    return init
  }

  private async discoverExistingDaemon(): Promise<{ url: string; token?: string } | null> {
    const infoPath = this.options.daemonInfoFile ?? defaultDaemonInfoPath()
    if (!existsSync(infoPath)) {
      return null
    }
    try {
      const raw = readFileSync(infoPath, "utf8")
      const parsed = JSON.parse(raw) as DaemonInfoFile
      const candidateUrl = parsed.url?.replace(/\/+$/, "")
      if (!candidateUrl) return null
      const alive = await this.probeHealth(candidateUrl)
      if (!alive) return null
      // Verify auth token actually matches this live daemon
      const authCheck = await loopbackFetch(`${candidateUrl}/config`, {
        method: "GET",
        headers: this.buildHeaders(parsed.token),
        signal: AbortSignal.timeout(1500),
      })
      if (!authCheck.ok) return null
      return { url: candidateUrl, token: parsed.token }
    } catch {
      return null
    }
  }

  private async probeHealth(baseUrl: string): Promise<boolean> {
    try {
      const res = await loopbackFetch(`${baseUrl}/health`, {
        method: "GET",
        signal: AbortSignal.timeout(1200),
      })
      if (!res.ok) return false
      const body = (await res.json()) as { ok?: boolean }
      return body.ok === true
    } catch {
      return false
    }
  }

  private async spawnSharedDaemon(): Promise<{ url: string; token?: string }> {
    const javaExe = findJavaExecutable()
    const jarPath = this.options.jarPath ?? locateAi4jCliJar()
    const infoPath = this.options.daemonInfoFile ?? defaultDaemonInfoPath()
    const logDir = dirname(infoPath)
    const logPath = join(logDir, "tui-daemon.log")
    const args = [
      javaExe,
      "-Dfile.encoding=UTF-8",
      "-Dai4j.terminal.encoding=UTF-8",
      "-Djava.net.useSystemProxies=true",
      "-jar", jarPath, "serve",
      "--host", "127.0.0.1", "--port", "0",
      "--workspace", this.options.workspace,
      "--daemon-file", infoPath,
      ...(this.options.extraJavaArgs ?? []),
    ]

    // Redirect detached daemon stdout/stderr to a log file (or "ignore" fallback) instead of
    // unread pipes so daemon logs never fill the OS pipe buffer and stall the shared JVM.
    let logFd: number | undefined
    try {
      mkdirSync(logDir, { recursive: true })
      logFd = openSync(logPath, "w")
    } catch { logFd = undefined }

    let proc: ReturnType<typeof Bun.spawn>
    try {
      proc = Bun.spawn(args, {
        cwd: this.options.workspace,
        stdin: "ignore",
        stdout: logFd ?? "ignore",
        stderr: logFd ?? "ignore",
        env: { ...process.env, NO_PROXY: "127.0.0.1,localhost", no_proxy: "127.0.0.1,localhost" },
      })
    } finally {
      if (logFd !== undefined) {
        try { closeSync(logFd) } catch { /* ignore close errors */ }
      }
    }

    const ready = await this.waitForDaemonReady(proc, logPath)
    // Detach so this shared JVM daemon stays warm for other open terminal windows
    proc.unref()
    return ready
  }

  private async waitForDaemonReady(
    proc: ReturnType<typeof Bun.spawn>,
    logPath: string,
  ): Promise<{ url: string; token?: string }> {
    const deadline = Date.now() + 20000
    while (Date.now() < deadline) {
      const ready = await this.discoverExistingDaemon()
      if (ready) return ready
      if (proc.exitCode !== null) break
      await Bun.sleep(Math.min(100, Math.max(10, deadline - Date.now())))
    }

    let errSnippet = ""
    try {
      if (existsSync(logPath)) {
        const raw = readFileSync(logPath, "utf8").trim()
        errSnippet = raw.length > 600 ? raw.slice(-600) : raw
      }
    } catch { /* ignore log read errors */ }
    const reason = proc.exitCode !== null
      ? `ai4j-cli serve exited with code ${proc.exitCode}`
      : "Timed out waiting for ai4j-cli serve daemon readiness"
    throw new Error(`${reason}${errSnippet ? `: ${errSnippet}` : ""}`)
  }

  private async requestSseTicket(signal?: AbortSignal): Promise<string | undefined> {
    try {
      const res = await loopbackFetch(`${this.url}/events/ticket`, {
        method: "POST",
        headers: { "Content-Type": "application/json; charset=UTF-8", ...this.buildHeaders(this.token) },
        body: JSON.stringify({ workspace: this.options.workspace }),
        signal,
      })
      if (!res.ok) return undefined
      const parsed = (await res.json().catch(() => null)) as { ticket?: unknown } | null
      return typeof parsed?.ticket === "string" && parsed.ticket.trim() ? parsed.ticket.trim() : undefined
    } catch { return undefined }
  }

  private buildEventUrl(ticket?: string): string {
    const params = new URLSearchParams()
    params.set("workspace", this.options.workspace)
    if (ticket) params.set("ticket", ticket)
    return `${this.url}/event?${params.toString()}`
  }

  private startSseLoop() {
    this.sseAbort?.abort()
    const abort = new AbortController()
    this.sseAbort = abort

    ;(async () => {
      let attempt = 0
      let hadDisconnect = false
      while (!this.disposed && !abort.signal.aborted) {
        try {
          const ticket = await this.requestSseTicket(abort.signal)
          const eventUrl = this.buildEventUrl(ticket)
          const res = await loopbackFetch(eventUrl, {
            method: "GET",
            headers: {
              Accept: "text/event-stream",
              ...this.buildHeaders(ticket ? undefined : this.token),
            },
            signal: abort.signal,
          })
          if (!res.ok || !res.body) {
            throw new Error(`SSE HTTP ${res.status}`)
          }
          if (hadDisconnect) {
            const recoveredAttempts = attempt
            hadDisconnect = false
            attempt = 0
            this.emit("daemon.reconnected", { attempts: recoveredAttempts })
            try {
              const snap = await this.requestJson<Record<string, unknown>>("GET", "/session/current")
              this.emit("session.status", snap)
            } catch {
              // ignore resync race
            }
          } else {
            attempt = 0
          }
          const reader = res.body.getReader()
          const decoder = new TextDecoder()
          let buf = ""
          let currentEvent = "message"
          let dataLines: string[] = []

          while (!this.disposed && !abort.signal.aborted) {
            const { done, value } = await reader.read()
            if (done) break
            buf += decoder.decode(value, { stream: true })
            const lines = buf.split(/\r?\n/)
            buf = lines.pop() ?? ""
            for (const line of lines) {
              if (line.startsWith(":")) continue
              if (line.startsWith("event:")) {
                currentEvent = line.slice(6).trim()
              } else if (line.startsWith("data:")) {
                dataLines.push(line.slice(5).trim())
              } else if (line === "") {
                if (dataLines.length > 0) {
                  const rawData = dataLines.join("\n")
                  try {
                    const parsed = JSON.parse(rawData) as Record<string, unknown>
                    this.emit(currentEvent, parsed)
                  } catch {
                    // ignore malformed event payload
                  }
                }
                currentEvent = "message"
                dataLines = []
              }
            }
          }
          if (!this.disposed && !abort.signal.aborted) {
            throw new Error("SSE stream closed by server")
          }
        } catch (err) {
          if (this.disposed || abort.signal.aborted) return
          hadDisconnect = true
          attempt += 1
          const reason = err instanceof Error ? err.message : String(err)
          const expMs = Math.min(8000, 500 * Math.pow(2, Math.min(4, attempt - 1)))
          const delayMs = Math.min(8000, Math.round(expMs * (0.8 + 0.4 * Math.random())))
          this.emit("daemon.reconnecting", { attempt, delayMs, reason })
          // If local shared daemon died or restarted on a new port, re-discover or auto-respawn
          if (attempt >= 3 && !this.options.attachUrl) {
            try {
              const alive = this.url ? await this.probeHealth(this.url) : false
              if (!alive) {
                const existing = await this.discoverExistingDaemon()
                if (existing) {
                  this.url = existing.url
                  this.token = existing.token
                } else if (this.options.spawnDaemonIfNeeded !== false) {
                  const spawned = await this.spawnSharedDaemon()
                  this.url = spawned.url
                  this.token = spawned.token
                }
              }
            } catch {
              // continue backoff loop
            }
          }
          await Bun.sleep(delayMs)
        }
      }
    })()
  }

  private buildHeaders(tok?: string): Record<string, string> {
    return buildWorkspaceHeaders(this.options.workspace, tok)
  }

  private async requestJson<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
    const headers: Record<string, string> = {
      ...this.buildHeaders(this.token),
    }
    let bodyStr: string | undefined
    if (body !== undefined) {
      headers["Content-Type"] = "application/json; charset=UTF-8"
      bodyStr = JSON.stringify(body)
    }
    const res = await loopbackFetch(`${this.url}${path}`, {
      method,
      headers,
      body: bodyStr,
    })
    return parseJsonResponse<T>(res)
  }

  saveProvider(input: SaveProviderInput): Promise<{
    configured: boolean
    config: ProviderConfigSnapshot
    session: SessionSnapshot
  }> {
    return this.requestJson("POST", "/config/provider", input)
  }

  fetchModels(input: FetchModelsInput): Promise<FetchModelsResult> {
    return this.requestJson("POST", "/config/models", input)
  }

  async searchFiles(query: string, limit = 16): Promise<FileSearchItem[]> {
    const params = new URLSearchParams()
    if (query) params.set("q", query)
    params.set("limit", String(limit))
    const res = await this.requestJson<{ files?: FileSearchItem[] }>(
      "GET",
      `/files/search?${params.toString()}`,
    )
    return res.files ?? []
  }

  async listSessions(): Promise<SessionListItem[]> {
    const res = await this.requestJson<{ sessions?: SessionListItem[] }>("GET", "/sessions")
    return res.sessions ?? []
  }

  resumeSession(sessionId: string): Promise<{ session: SessionSnapshot; turns: unknown[] }> {
    return this.requestJson("POST", "/session/resume", { sessionId })
  }

  async deleteSession(sessionId: string): Promise<void> {
    await this.requestJson("POST", "/session/delete", { sessionId })
  }

  compactSession(): Promise<CompactSessionResult> {
    return this.requestJson("POST", "/session/compact", {})
  }

  sendPrompt(input: string, behavior: "queue" | "steer" = "queue"): Promise<{ accepted: boolean; queued?: boolean; steered?: boolean; sessionId?: string }> {
    return this.requestJson("POST", "/session/prompt", { input, behavior })
  }

  abort(): Promise<{ aborted: boolean }> {
    return this.requestJson("POST", "/session/abort", {})
  }

  setMode(mode: import("./types.js").AgentMode): Promise<SessionSnapshot> {
    return this.requestJson("POST", "/session/mode", { mode })
  }

  setPlanMode(enabled?: boolean): Promise<SessionSnapshot> {
    return this.requestJson("POST", "/session/planMode", enabled !== undefined ? { enabled } : {})
  }

  listJobs(): Promise<{ jobs: Array<{ jobId: string; command: string; status: string; durationMs: number }>; runningCount: number; totalCount: number }> {
    return this.requestJson("GET", "/jobs")
  }

  async killJob(jobId: string): Promise<void> {
    await this.requestJson("POST", "/jobs/kill", { jobId })
  }

  getSettings(): Promise<Record<string, unknown>> {
    return this.requestJson("GET", "/settings")
  }

  updateSettings(namespace: string, patch: Record<string, unknown>): Promise<Record<string, unknown>> {
    return this.requestJson("POST", "/settings", { namespace, patch })
  }

  getTeamBoard(): Promise<Record<string, unknown>> {
    return this.requestJson("GET", "/team/board")
  }

  setTeamEnabled(enabled: boolean): Promise<Record<string, unknown>> {
    return this.requestJson("POST", "/team/enabled", { enabled })
  }

  setReasoning(effort: string | null): Promise<SessionSnapshot> {
    return this.requestJson("POST", "/session/reasoning", { effort: effort ?? "off" })
  }

  async approve(approvalId: string, decision: "allow" | "always" | "reject"): Promise<void> {
    await this.requestJson("POST", "/session/approve", { approvalId, decision })
  }

  async answerQuestion(questionId: string, answer: string): Promise<void> {
    await this.requestJson("POST", "/session/answer", { questionId, answer })
  }

  undoSession(): Promise<import("./types.js").UndoSessionResult> {
    return this.requestJson("POST", "/session/undo", {})
  }

  async listCheckpoints(): Promise<SessionCheckpointsPayload> {
    try {
      const res = await this.requestJson<Partial<SessionCheckpointsPayload>>("GET", "/session/checkpoints")
      return {
        checkpoints: Array.isArray(res.checkpoints) ? res.checkpoints : [],
        canRedo: Boolean(res.canRedo),
      }
    } catch {
      return { checkpoints: [], canRedo: false }
    }
  }

  rewindSession(targetTurnId: string, mode: RewindMode): Promise<RewindSessionResult> {
    return this.requestJson("POST", "/session/rewind", { targetTurnId, mode })
  }

  redoSession(): Promise<RedoSessionResult> {
    return this.requestJson("POST", "/session/redo", {})
  }

  forkSession(opts: ForkSessionOptions = {}): Promise<ForkSessionResult> {
    return this.requestJson("POST", "/session/fork", opts)
  }

  async listMemories(): Promise<MemoryListPayload> {
    try {
      const res = await this.requestJson<Partial<MemoryListPayload>>("GET", "/memory/list")
      return {
        memories: Array.isArray(res.memories) ? res.memories : [],
        indexLines: typeof res.indexLines === "number" ? res.indexLines : 0,
      }
    } catch {
      return { memories: [], indexLines: 0 }
    }
  }

  exportSessionMarkdown(includeTools = false): Promise<ExportSessionResult> {
    const params = new URLSearchParams()
    params.set("includeTools", includeTools ? "true" : "false")
    return this.requestJson("GET", `/session/export?${params.toString()}`)
  }

  listPlugins(): Promise<import("./types.js").PluginsPayload> {
    return this.requestJson("GET", "/plugins")
  }

  installPlugin(source: string): Promise<import("./types.js").PluginsPayload> {
    return this.requestJson("POST", "/plugins/install", { source })
  }

  togglePlugin(id: string, enabled: boolean): Promise<import("./types.js").PluginsPayload> {
    return this.requestJson("POST", "/plugins/toggle", { id, enabled })
  }

  reloadPlugins(id?: string): Promise<import("./types.js").PluginsPayload> {
    return this.requestJson("POST", "/plugins/reload", id ? { id } : {})
  }

  updatePlugin(id: string): Promise<import("./types.js").PluginsPayload> {
    return this.requestJson("POST", "/plugins/update", { id })
  }

  removePlugin(id: string): Promise<import("./types.js").PluginsPayload> {
    return this.requestJson("POST", "/plugins/remove", { id })
  }

  getMcpGateway(): Promise<import("./types.js").McpGatewaySnapshot> {
    return this.requestJson("GET", "/mcp/gateway")
  }

  toggleMcpServer(server: string, enabled: boolean): Promise<import("./types.js").McpGatewaySnapshot> {
    return this.requestJson("POST", "/mcp/toggle", { server, enabled })
  }

  async getSkills(): Promise<import("./types.js").SkillsPayload> {
    try {
      const res = await this.requestJson<{ skills?: import("./types.js").SkillItem[] }>("GET", "/skills")
      return { skills: Array.isArray(res.skills) ? res.skills : [] }
    } catch {
      return { skills: [] }
    }
  }

  getTrajectory(): Promise<import("./types.js").TrajectoryPayload> {
    return this.requestJson("GET", "/session/trajectory")
  }

  readonly tasks = new LocalTaskClient((path, body) => this.requestJson("POST", "/harness/" + path, body))

  getHarnessOverview(): Promise<import("./types.js").HarnessOverviewPayload> {
    return this.requestJson("GET", "/harness/overview")
  }

  async setCloseoutProfile(profile: "standard" | "strict"): Promise<void> {
    await this.requestJson("POST", "/harness/settings", { profile })
  }

  async probeRuntimeInstance(id: string): Promise<void> { await this.requestJson("POST", "/harness/runtime/probe", { id }) }
  async detectRuntimeClients(): Promise<void> { await this.requestJson("POST", "/harness/runtime/detect", {}) }

  async approveAndCompleteHarnessTask(taskId: string, submissionId: string, submissionDigest?: string): Promise<void> {
    await this.requestJson("POST", "/harness/review/submit", { submissionId, verdict: "APPROVED", rationale: "Approved from OpenTUI Harness Control Modal" })
    await this.requestJson("POST", "/harness/consent/sign", { submissionId, submissionDigest, approved: true, rationale: "Owner consent signed from OpenTUI" })
    await this.requestJson("POST", "/harness/task/complete", { taskId, submissionId })
  }

  async reworkHarnessSubmission(submissionId: string): Promise<void> {
    await this.requestJson("POST", "/harness/review/submit", { submissionId, verdict: "CHANGES_REQUESTED", rationale: "Changes requested from OpenTUI" })
  }

  async resolveHarnessDecision(
    decisionId: string,
    status: "ACCEPTED" | "REJECTED",
    rationale?: string,
  ): Promise<void> {
    await this.requestJson("POST", "/harness/decision/resolve", {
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
    await this.requestJson("POST", "/harness/escalation/answer", input)
  }

  async probeRemoteNode(id: string): Promise<void> { await this.requestJson("POST", "/harness/node/probe", { id }) }
  getDutyStatus() { return this.dutyGovernanceClient.getDutyStatus() }
  pauseAllDuty(reason?: string) { return this.dutyGovernanceClient.pauseAllDuty(reason) }
  resumeAllDuty(reason?: string) { return this.dutyGovernanceClient.resumeAllDuty(reason) }
  listDelegations(opts?: { runtimeSessionId?: string; includeAll?: boolean }) { return this.dutyGovernanceClient.listDelegations(opts) }
  revokeDelegation(tokenId: string, reason?: string) { return this.dutyGovernanceClient.revokeDelegation(tokenId, reason) }
  getStorageStatus() { return this.dutyGovernanceClient.getStorageStatus() }

  clearSession(): Promise<SessionSnapshot> {
    return this.requestJson("POST", "/session/clear", {})
  }

  async shutdownDaemon(): Promise<void> {
    await this.requestJson("POST", "/shutdown", {})
  }

  async disconnect(): Promise<void> {
    this.disposed = true
    this.sseAbort?.abort()
    this.sseAbort = null
    this.listeners.clear()
  }
}
