import type * as T from "../types"
import type { SurfaceOverlapAdvisory, SurfaceOverlapReport } from "../types/surfaceOverlap"
import { getTauriInvoke } from "../lib/tauriBridge"
import type { StartInboundA2aRequest } from "./a2aClient"
import {
  DEVICE_TOKEN_STORAGE_KEY, buildQuery, drainSseBuffer, enc, extractErrorMessage,
  normalizeBaseUrl, readStoredDeviceToken, readWindowBootstrap, requestJson,
  writeStoredDeviceToken, type DaemonAuthMode, type QueryParams,
} from "./http"
import { consumeSseResponseBody } from "./knowledgeSse"
import type { CreateHarnessScheduleInput } from "./scheduleTypes"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export { DEVICE_TOKEN_STORAGE_KEY, readStoredDeviceToken, writeStoredDeviceToken }

export interface SseEvent { event: string; data: Record<string, unknown> }
interface SideQuestionPayload {
  question: string; quote?: string; contextExcerpt?: string
  history?: Array<{ role: "user" | "assistant"; text: string }>
}
interface SideQuestionResponse {
  answer: string; model?: string; durationMs?: number; inputTokens?: number; outputTokens?: number
}
interface SshConnectInput {
  host: string; port?: number; username: string; remotePath?: string
  authType?: string; identityFile?: string; password?: string
}

const EMPTY_HEATMAP: T.StatsHeatmapResponse = { days: [], streakDays: 0, peakTokens: 0, totalTokens30d: 0, totalCost30dUsd: 0 }
const EMPTY_REMOTE_STATUS: T.RemoteAccessStatus = {
  enabled: false, bindHost: "127.0.0.1", port: 0, lanUrls: [], allowedHosts: [], pairingActive: false, pairedDeviceCount: 0,
}

interface ClientSecretSlot { current: string; defaultToken: string }
const clientSecretVault = new WeakMap<DesktopDaemonClient, ClientSecretSlot>()
let activeDesktopClient: DesktopDaemonClient | null = null
export const getActiveDesktopDaemonClient = (): DesktopDaemonClient | null => activeDesktopClient

export class DesktopDaemonClient {
  private baseUrl: string
  private workspace: string | null
  private defaultBaseUrl: string
  private authMode: DaemonAuthMode

  constructor(baseUrl?: string, token?: string, workspace?: string | null) {
    const boot = readWindowBootstrap()
    this.defaultBaseUrl = normalizeBaseUrl(baseUrl ?? boot.baseUrl, "/api")
    const explicitToken = (token ?? "").trim()
    const initialToken = explicitToken || readStoredDeviceToken().trim()
    clientSecretVault.set(this, { current: initialToken, defaultToken: initialToken })
    this.authMode = initialToken ? "bearer" : (boot.authMode ?? "cookie")
    this.baseUrl = this.defaultBaseUrl
    this.workspace = workspace !== undefined ? workspace : (boot.workspace ?? null)
    activeDesktopClient = this
  }

  private readSecretSlot(): ClientSecretSlot {
    let slot = clientSecretVault.get(this)
    if (!slot) {
      slot = { current: "", defaultToken: "" }
      clientSecretVault.set(this, slot)
    }
    return slot
  }

  private fetchCredentials(): RequestCredentials | undefined {
    const isLocal = this.baseUrl === this.defaultBaseUrl
    if (isLocal && this.authMode === "cookie" && !this.readSecretSlot().current) {
      return "include"
    }
    return undefined
  }

  async ensureTauriDaemonReady(timeoutMs = 20000): Promise<string | null> {
    if (typeof window === "undefined") return null
    const invoke = getTauriInvoke()
    if (!invoke) return null
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      try {
        let info: { url?: string; port?: number; running?: boolean; ready?: boolean; authToken?: string | null } | null = null
        try {
          info = await invoke<{ url?: string; port?: number; running?: boolean; ready?: boolean; authToken?: string | null }>("get_daemon_session_token")
        } catch {
          info = await invoke<{ url?: string; port?: number; running?: boolean; ready?: boolean; authToken?: string | null }>("get_daemon_info")
        }
        const url = normalizeBaseUrl(info?.url, "")
        if (url && (info?.ready || info?.running)) {
          const isReady = info?.ready ? true : await fetch(`${url}/health`).then((r) => r.ok).catch(() => false)
          if (isReady) {
            const sessionToken = (info?.authToken ?? "").trim()
            if (sessionToken) {
              this.setTauriSessionAuth(url, sessionToken)
            } else {
              const isLocal = this.baseUrl === this.defaultBaseUrl
              this.defaultBaseUrl = url
              if (isLocal) this.baseUrl = url
            }
            return url
          }
        }
      } catch { /* retry while sidecar boots */ }
      await new Promise((resolve) => window.setTimeout(resolve, 200))
    }
    return null
  }

  setTauriSessionAuth(url: string, token: string) {
    const normalized = normalizeBaseUrl(url, this.defaultBaseUrl)
    const cleaned = (token || "").trim()
    const isLocal = this.baseUrl === this.defaultBaseUrl
    this.defaultBaseUrl = normalized
    const slot = this.readSecretSlot()
    if (cleaned) {
      slot.defaultToken = cleaned
      this.authMode = "tauri"
    }
    if (isLocal) {
      this.baseUrl = normalized
      if (cleaned) slot.current = cleaned
    }
  }

  setDeviceToken(token: string | null) {
    writeStoredDeviceToken(token)
    const cleaned = (token || "").trim()
    const isLocal = this.baseUrl === this.defaultBaseUrl
    const slot = this.readSecretSlot()
    slot.defaultToken = cleaned
    if (cleaned) this.authMode = "bearer"
    else if (readWindowBootstrap().authMode === "cookie") this.authMode = "cookie"
    if (isLocal) slot.current = slot.defaultToken
  }

  getAuthMode(): DaemonAuthMode { return this.authMode }
  getAuthToken(): string { return this.readSecretSlot().current }
  getDeviceToken(): string { return readStoredDeviceToken() }
  hasPairedDeviceToken(): boolean { return Boolean(readStoredDeviceToken()) }
  getTarget(): { baseUrl: string; isLocal: boolean } { return { baseUrl: this.baseUrl, isLocal: this.baseUrl === this.defaultBaseUrl } }
  setWorkspace(workspace: string | null) { this.workspace = workspace }
  getWorkspace(): string | null { return this.workspace }

  setTarget(baseUrl: string | null, token?: string) {
    const slot = this.readSecretSlot()
    if (!baseUrl || !baseUrl.trim()) {
      this.baseUrl = this.defaultBaseUrl
      slot.current = slot.defaultToken
      return
    }
    this.baseUrl = normalizeBaseUrl(baseUrl)
    slot.current = (token ?? "").trim()
  }

  private headers(): Record<string, string> {
    const tok = this.readSecretSlot().current
    const h: Record<string, string> = { "Content-Type": "application/json", ...(tok ? { Authorization: `Bearer ${tok}` } : {}) }
    return applyWorkspaceHeaders(h, this.workspace)
  }

  request<R>(method: string, path: string, body?: unknown, options?: { signal?: AbortSignal }): Promise<R> {
    const credentials = this.fetchCredentials()
    return requestJson<R>(appendWorkspaceQuery(`${this.baseUrl}${path}`, this.workspace), {
      method, headers: this.headers(), body, signal: options?.signal, ...(credentials ? { credentials } : {}), retryGet: true, strictJson: true,
    })
  }

  private get<R>(path: string, params?: QueryParams): Promise<R> { return this.request<R>("GET", `${path}${buildQuery(params)}`) }
  private post<R>(path: string, body: unknown = {}): Promise<R> { return this.request<R>("POST", path, body) }
  private async pickArray<Item>(method: "GET" | "POST", path: string, key: string, body?: unknown): Promise<Item[]> {
    const res = await this.request<Record<string, Item[] | undefined>>(method, path, body)
    return Array.isArray(res[key]) ? (res[key] as Item[]) : []
  }

  // ---- Workspace, Files & Sessions ----
  initialize(): Promise<T.InitializePayload> { return this.get("/initialize") }
  getSession(): Promise<T.SessionSnapshot> { return this.get("/session/current") }
  listWorkspaces(): Promise<T.SessionSnapshot[]> { return this.pickArray("GET", "/workspaces", "workspaces") }
  addWorkspace(path: string, name?: string, additionalFolders?: T.WorkspaceFolderItem[]): Promise<T.WorkspaceCreateResponse> {
    return this.post("/workspaces/add", { path, ...(name ? { name } : {}), ...(additionalFolders?.length ? { additionalFolders } : {}) })
  }
  updateWorkspace(payload: { path: string; name?: string; primaryPath?: string; additionalFolders?: T.WorkspaceFolderItem[] }): Promise<T.WorkspaceCreateResponse> {
    return this.post("/workspaces/update", payload)
  }
  removeWorkspace(path: string): Promise<T.SessionSnapshot[]> { return this.pickArray("POST", "/workspaces/remove", "workspaces", { path }) }
  browseDirectory(path?: string): Promise<T.FsBrowseResult> { return this.get("/fs/browse", { path }) }
  createDirectory(parentPath: string, name: string): Promise<{ path: string; name: string }> { return this.post("/fs/mkdir", { parentPath, name }) }
  cloneWorkspace(payload: { repoUrl: string; branch?: string; name?: string; targetDir?: string; shallow?: boolean; token?: string }): Promise<T.WorkspaceCreateResponse> {
    return this.post("/workspaces/clone", payload)
  }
  importCloudWorkspace(payload: { provider: "gdrive" | "onedrive" | "dropbox" | "url"; url: string; name?: string; targetDir?: string }): Promise<T.WorkspaceCreateResponse> {
    return this.post("/workspaces/cloud", payload)
  }
  uploadWorkspace(payload: { name?: string; targetDir?: string; extractZip?: boolean; files: Array<{ relativePath: string; base64: string }> }): Promise<T.WorkspaceCreateResponse> {
    return this.post("/workspaces/upload", payload)
  }
  getSshPresets(): Promise<T.SshPresetsResult> { return this.get("/workspaces/ssh/presets") }
  testSshConnection(payload: SshConnectInput): Promise<T.SshTestResult> { return this.post("/workspaces/ssh/test", payload) }
  createSshWorkspace(payload: SshConnectInput & { name?: string; savePassword?: boolean }): Promise<T.WorkspaceCreateResponse> {
    return this.post("/workspaces/ssh/create", payload)
  }
  listSessions(): Promise<T.SessionListItem[]> { return this.pickArray("GET", "/sessions", "sessions") }
  renameSession(sessionId: string, title: string): Promise<T.SessionListItem[]> { return this.pickArray("POST", "/session/rename", "sessions", { sessionId, title }) }
  pinSession(sessionId: string, pinned: boolean): Promise<T.SessionListItem[]> { return this.pickArray("POST", "/session/pin", "sessions", { sessionId, pinned }) }
  archiveSession(sessionId: string, archived: boolean): Promise<T.SessionListItem[]> { return this.pickArray("POST", "/session/archive", "sessions", { sessionId, archived }) }
  autoTitleSession(sessionId?: string): Promise<{ scheduled: boolean; sessionId: string }> { return this.post("/session/autotitle", sessionId ? { sessionId } : {}) }
  resumeSession(sessionId: string): Promise<{ session: T.SessionSnapshot; turns: unknown[] }> { return this.post("/session/resume", { sessionId }) }
  clearSession(): Promise<T.SessionSnapshot> { return this.post("/session/clear") }
  deleteSession(sessionId: string): Promise<{ deleted: boolean; sessionId: string }> { return this.post("/session/delete", { sessionId }) }
  compactSession(instructions?: string): Promise<Partial<T.CompactCheckpointInfo> & { beforeTokens: number; afterTokens: number; session: T.SessionSnapshot }> {
    const trimmed = instructions?.trim()
    return this.post("/session/compact", trimmed ? { instructions: trimmed } : {})
  }
  askSideQuestion(payload: SideQuestionPayload): Promise<SideQuestionResponse> { return this.post("/session/sideQuestion", payload) }

  async askSideQuestionStream(payload: SideQuestionPayload, callbacks: { onDelta?: (text: string) => void }, signal?: AbortSignal): Promise<SideQuestionResponse> {
    const credentials = this.fetchCredentials()
    const res = await fetch(appendWorkspaceQuery(`${this.baseUrl}/session/sideQuestion/stream`, this.workspace), {
      method: "POST", headers: this.headers(), body: JSON.stringify(payload), ...(credentials ? { credentials } : {}), signal,
    })
    if (!res.ok) throw new Error(extractErrorMessage(await res.text().catch(() => ""), res.status))
    if (!(res.headers.get("content-type") || "").includes("text/event-stream") || !res.body) {
      const data = (await res.json()) as Partial<SideQuestionResponse>
      if (data.answer) callbacks.onDelta?.(data.answer)
      return { answer: data.answer || "", model: data.model, durationMs: data.durationMs, inputTokens: data.inputTokens, outputTokens: data.outputTokens }
    }
    let accumulated = ""
    let finalMeta: Partial<SideQuestionResponse> | null = null
    await consumeSseResponseBody(
      res.body,
      ({ eventName, rawData }) => {
        let p: Record<string, unknown>
        try { p = JSON.parse(rawData) as Record<string, unknown> } catch { return }
        if (eventName === "delta" && typeof p.text === "string" && p.text) {
          accumulated += p.text
          callbacks.onDelta?.(p.text)
        } else if (eventName === "done") {
          finalMeta = {
            answer: typeof p.answer === "string" ? p.answer : accumulated,
            model: typeof p.model === "string" ? p.model : undefined,
            durationMs: typeof p.durationMs === "number" ? p.durationMs : undefined,
            inputTokens: typeof p.inputTokens === "number" ? p.inputTokens : undefined,
            outputTokens: typeof p.outputTokens === "number" ? p.outputTokens : undefined,
          }
        } else if (eventName === "error") {
          throw new Error(typeof p.error === "string" ? p.error : "Side question stream failed")
        }
      },
      signal,
    )
    const meta = finalMeta as Partial<SideQuestionResponse> | null
    return { answer: meta?.answer ?? accumulated, model: meta?.model, durationMs: meta?.durationMs, inputTokens: meta?.inputTokens, outputTokens: meta?.outputTokens }
  }

  searchFiles(query: string, limit = 12): Promise<T.FileSearchItem[]> { return this.pickArray("GET", `/files/search${buildQuery({ q: query || undefined, limit })}`, "files") }
  getTrajectory(): Promise<T.TrajectoryPayload> { return this.get("/session/trajectory") }
  sendPrompt(input: string, attachments?: T.TypedBlock[], behavior: "queue" | "steer" = "queue", clientRequestId?: string): Promise<{ accepted: boolean; queued?: boolean; steered?: boolean; commandHandled?: boolean; planMode?: boolean; clientRequestId?: string; duplicate?: boolean; status?: string; turnId?: string; sessionId?: string; partialOutput?: boolean; output?: string | null; error?: string | null }> {
    return this.post("/session/prompt", { input, behavior, ...(clientRequestId ? { clientRequestId } : {}), ...(attachments?.length ? { attachments } : {}) })
  }
  async getPromptStatus(clientRequestId: string): Promise<T.PromptRequestStatusResponse> {
    try {
      return await this.get<T.PromptRequestStatusResponse>(`/session/prompt/${enc(clientRequestId)}`)
    } catch (err) {
      if (err && typeof err === "object" && "status" in err && (err as { status?: number }).status === 404) {
        return { found: false, accepted: false, clientRequestId, status: "not_found" }
      }
      throw err
    }
  }
  abort(): Promise<{ aborted: boolean }> { return this.post("/session/abort") }
  setMode(mode: T.AgentMode): Promise<T.SessionSnapshot> { return this.post("/session/mode", { mode }) }
  setApprovalMode(approvalMode: "manual" | "safe" | "auto"): Promise<T.SessionSnapshot> { return this.post("/session/approvalMode", { approvalMode }) }
  setPlanMode(enabled?: boolean): Promise<T.SessionSnapshot> { return this.post("/session/planMode", enabled !== undefined ? { enabled } : {}) }
  clearQueue(): Promise<{ cleared: boolean }> { return this.post("/session/queue/clear") }
  removeQueuedPrompt(id: string): Promise<{ removed?: boolean; queuedPrompts?: T.QueuedPromptItem[] }> { return this.post("/session/queue/remove", { id }) }
  steerQueuedPrompt(id: string): Promise<{ steered?: boolean; queuedPrompts?: T.QueuedPromptItem[] }> { return this.post("/session/queue/steer", { id }) }
  listFileTree(dir = "", root?: string): Promise<{ dir: string; root?: string; entries: T.FileTreeEntry[] }> { return this.get("/files/tree", { dir: dir || undefined, root }) }
  readWorkspaceFile(path: string): Promise<T.FileReadResult> { return this.get("/files/read", { path }) }
  readWorkspaceFileDiff(path: string): Promise<{ path: string; hasDiff: boolean; patch: string; source: string }> { return this.get("/files/diff", { path }) }
  previewWorkspaceFile(path: string): Promise<T.DocumentPreviewPayload> { return this.get("/files/preview", { path }) }
  getSkills(): Promise<T.SkillItem[]> { return this.pickArray<T.SkillItem>("GET", "/skills", "skills").catch(() => []) }
  uploadFile(payload: { name: string; mimeType: string; contentBase64: string }): Promise<T.UploadedFileResult> { return this.post("/files/upload", payload) }
  openInApp(path: string, app: T.ExternalAppTarget, line?: number): Promise<T.OpenInAppResult> {
    return this.post<T.OpenInAppResult>("/files/open-in-app", { path, app, ...(line && line > 0 ? { line } : {}) }).catch((err) => ({
      opened: false, app, path, error: err instanceof Error ? err.message : String(err),
    }))
  }
  getStatsHeatmap(days = 371): Promise<T.StatsHeatmapResponse> {
    return this.get<Partial<T.StatsHeatmapResponse>>("/stats/heatmap", { days }).then((r) => ({
      days: Array.isArray(r.days) ? r.days : [], allDays: Array.isArray(r.allDays) ? r.allDays : undefined,
      rolling24h: r.rolling24h && typeof r.rolling24h === "object" ? r.rolling24h : undefined,
      streakDays: typeof r.streakDays === "number" ? r.streakDays : 0, peakDate: typeof r.peakDate === "string" ? r.peakDate : undefined,
      peakTokens: typeof r.peakTokens === "number" ? r.peakTokens : 0, totalTokens30d: typeof r.totalTokens30d === "number" ? r.totalTokens30d : 0, totalCost30dUsd: typeof r.totalCost30dUsd === "number" ? r.totalCost30dUsd : 0,
    })).catch(() => EMPTY_HEATMAP)
  }
  getDoctorReport(): Promise<T.DoctorReportResponse> { return this.get("/doctor") }
  exportDoctorBundle(): Promise<T.DoctorExportResponse> { return this.post("/doctor/export") }
  getTeamBoard(): Promise<T.TeamBoardSnapshot> { return this.get("/team/board") }
  setTeamEnabled(enabled: boolean): Promise<T.TeamBoardSnapshot> { return this.post("/team/enabled", { enabled }) }
  listJobs(): Promise<T.JobsSnapshot> { return this.get("/jobs") }
  getJobOutput(jobId: string, offset?: number): Promise<T.BackgroundJobItem> { return this.post("/jobs/output", offset !== undefined ? { jobId, offset } : { jobId }) }
  killJob(jobId: string): Promise<T.BackgroundJobItem> { return this.post("/jobs/kill", { jobId }) }
  getSettings(): Promise<T.SettingsSnapshot> { return this.get("/settings") }
  updateSettings(namespace: string, patch: Record<string, unknown>): Promise<T.SettingsSnapshot> { return this.post("/settings", { namespace, patch }) }
  resolvePluginAssetUrl(entryUrl: string): string {
    activeDesktopClient = this
    return entryUrl.startsWith("/api/") ? `${this.baseUrl}${entryUrl.slice(4)}` : entryUrl.startsWith("/") ? `${this.baseUrl}${entryUrl}` : entryUrl
  }
  resolveRawFileUrl(filePath: string, download = false): string {
    const tok = this.getAuthToken()
    return `${this.baseUrl}/files/raw${buildQuery({ path: filePath, workspace: this.workspace || undefined, token: tok || undefined, download: download ? "1" : undefined })}`
  }
  setReasoning(effort: string | null): Promise<T.SessionSnapshot> { return this.post("/session/reasoning", { effort: effort ?? "off" }) }
  setSessionRuntime(runtimeId: string | null, model?: string | null): Promise<T.SessionSnapshot> {
    return this.post("/session/runtime", { runtimeId: runtimeId || "sdk-default", ...(model ? { model } : {}) })
  }
  approve(approvalId: string, decision: "allow" | "always" | "reject"): Promise<void> { return this.post("/session/approve", { approvalId, decision }) }
  answerQuestion(questionId: string, answer: string): Promise<void> { return this.post("/session/answer", { questionId, answer }) }
  undoSession(): Promise<{ undone: boolean; restoredFiles: string[]; message?: string; session?: T.SessionSnapshot }> { return this.post("/session/undo") }

  // ---- Memory, Checkpoints, Fork & Export ----
  listMemories(scope: "all" | T.MemoryScope = "all", type: "all" | T.MemoryEntryType = "all"): Promise<T.MemoryListResponse> {
    return this.get<Partial<T.MemoryListResponse>>("/memory/list", { scope, type }).then((r) => ({
      memories: Array.isArray(r.memories) ? r.memories : [],
      indexLines: typeof r.indexLines === "number" ? r.indexLines : 0,
      globalDir: typeof r.globalDir === "string" ? r.globalDir : "",
      projectDir: typeof r.projectDir === "string" ? r.projectDir : "",
      forbidGlobalMemory: Boolean(r.forbidGlobalMemory),
    })).catch(() => ({ memories: [], indexLines: 0, globalDir: "", projectDir: "", forbidGlobalMemory: false }))
  }
  saveMemory(payload: T.MemorySaveRequest): Promise<T.MemorySaveResponse> { return this.post("/memory/save", payload) }
  deleteMemory(id: string, scope: T.MemoryScope): Promise<T.MemoryDeleteResponse> { return this.post("/memory/delete", { id, scope }) }
  importClaudeMemories(dryRun?: boolean): Promise<T.MemoryImportClaudeResponse> { return this.post("/memory/import-claude", dryRun !== undefined ? { dryRun } : {}) }
  listCheckpoints(): Promise<T.CheckpointListResponse> {
    return this.get<Partial<T.CheckpointListResponse>>("/session/checkpoints")
      .then((r) => ({ checkpoints: Array.isArray(r.checkpoints) ? r.checkpoints : [], canRedo: Boolean(r.canRedo) }))
      .catch(() => ({ checkpoints: [], canRedo: false }))
  }
  rewindSession(targetTurnId: string, mode: T.RewindMode = "both"): Promise<T.SessionRewindResponse> { return this.post("/session/rewind", { targetTurnId, mode }) }
  redoSession(): Promise<T.SessionRedoResponse> { return this.post("/session/redo") }
  forkSession(payload: T.SessionForkRequest = {}): Promise<T.SessionForkResponse> { return this.post("/session/fork", payload) }
  dismissInterruptedTurn(sessionId: string, turnId: string): Promise<{ dismissed: boolean }> { return this.post<{ dismissed: boolean }>("/session/dismiss-interrupted", { sessionId, turnId }).catch(() => ({ dismissed: false })) }
  exportSessionMarkdown(includeTools = false): Promise<T.SessionExportMarkdownResponse> { return this.get("/session/export", { includeTools }) }

  // ---- Providers, Plugins, MCP & Remote Access ----
  fetchModels(input: { profileName?: string; provider?: string; baseUrl: string; apiKey?: string }): Promise<{ url: string; count: number; models: string[]; items?: T.ModelDescriptor[] }> { return this.post("/config/models", input) }
  probeModel(input: { profileName?: string; provider?: string; protocol?: string; baseUrl?: string; apiKey?: string; model?: string }): Promise<{ ok: boolean; model?: string; testedModel?: string; latencyMs?: number; reply?: string; error?: string }> { return this.post("/config/probe", input) }
  saveProvider(input: {
    provider: string; protocol?: string; model?: string; baseUrl?: string; apiKey?: string; customModels?: string[]; enabledModels?: string[]
    profileName?: string; previousProfileName?: string; createNew?: boolean; activate?: boolean; reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number
  }): Promise<{ configured: boolean; config: T.ProviderConfigSnapshot; session: T.SessionSnapshot }> {
    return this.post("/config/provider", input)
  }
  deleteProvider(profileName: string): Promise<{ deleted: boolean; deletedProfile: string; configured: boolean; config: T.ProviderConfigSnapshot; session: T.SessionSnapshot }> {
    return this.post("/config/provider/delete", { profileName })
  }
  listPlugins(): Promise<T.PluginsPayload> { return this.get("/plugins") }
  installPlugin(source: string): Promise<T.PluginsPayload> { return this.post("/plugins/install", { source }) }
  togglePlugin(id: string, enabled: boolean): Promise<T.PluginsPayload> { return this.post("/plugins/toggle", { id, enabled }) }
  reloadPlugins(id?: string): Promise<T.PluginsPayload> { return this.post("/plugins/reload", id ? { id } : {}) }
  updatePlugin(id: string): Promise<T.PluginsPayload> { return this.post("/plugins/update", { id }) }
  removePlugin(id: string): Promise<T.PluginsPayload> { return this.post("/plugins/remove", { id }) }
  getMcpGateway(): Promise<T.McpGatewaySnapshot> { return this.get("/mcp/gateway") }
  toggleMcpServer(server: string, enabled: boolean): Promise<T.McpGatewaySnapshot> { return this.post("/mcp/toggle", { server, enabled }) }
  resetMcpGateway(): Promise<T.McpGatewaySnapshot> { return this.post("/mcp/gateway/reset") }
  setMcpToolMode(mode: "gateway" | "eager"): Promise<T.McpGatewaySnapshot> { return this.post("/mcp/mode", { mode }) }
  saveMcpServer(payload: { name?: string; type?: "stdio" | "sse" | "streamable_http"; url?: string; command?: string; args?: string[]; enabled?: boolean; json?: string }): Promise<T.McpGatewaySnapshot> {
    return this.post("/mcp/save", payload)
  }
  deleteMcpServer(server: string): Promise<T.McpGatewaySnapshot> { return this.post("/mcp/delete", { server }) }
  private normReg = (r: Partial<T.PluginRegistriesResponse>): T.PluginRegistriesResponse => ({
    sources: Array.isArray(r.sources) ? r.sources : [], catalog: Array.isArray(r.catalog) ? r.catalog : [],
  })
  listPluginRegistries(): Promise<T.PluginRegistriesResponse> {
    return this.get<Partial<T.PluginRegistriesResponse>>("/plugins/registries").then(this.normReg).catch(() => ({ sources: [], catalog: [] }))
  }
  mutatePluginRegistries(payload: { action: "add" | "remove" | "refresh"; url?: string; name?: string; id?: string }): Promise<T.PluginRegistriesResponse> {
    return this.post<Partial<T.PluginRegistriesResponse>>("/plugins/registries", payload).then(this.normReg)
  }
  getRemoteStatus(): Promise<T.RemoteAccessStatus> {
    return this.get<Partial<T.RemoteAccessStatus>>("/remote/status").then((r) => ({
      enabled: Boolean(r.enabled),
      bindHost: typeof r.bindHost === "string" ? r.bindHost : "127.0.0.1",
      port: typeof r.port === "number" ? r.port : 0,
      publicUrl: typeof r.publicUrl === "string" ? r.publicUrl : undefined,
      lanUrls: Array.isArray(r.lanUrls) ? r.lanUrls : [],
      allowedHosts: Array.isArray(r.allowedHosts) ? r.allowedHosts : [],
      pairingActive: Boolean(r.pairingActive),
      pairedDeviceCount: typeof r.pairedDeviceCount === "number" ? r.pairedDeviceCount : 0,
    })).catch(() => EMPTY_REMOTE_STATUS)
  }
  updateRemoteConfig(payload: T.RemoteConfigRequest): Promise<T.RemoteAccessStatus> { return this.post("/remote/config", payload) }
  createRemotePairing(payload?: { ttlSeconds?: number; label?: string }): Promise<T.RemotePairingCreateResponse> { return this.post("/remote/pair/create", payload ?? {}) }
  redeemRemotePairing(payload: { pairingToken: string; deviceName?: string; userAgent?: string }): Promise<T.RemotePairingRedeemResponse> { return this.post("/remote/pair/redeem", payload) }
  listRemoteDevices(): Promise<T.RemoteDevicesResponse> { return this.pickArray<T.RemotePairedDevice>("GET", "/remote/devices", "devices").then((devices) => ({ devices })).catch(() => ({ devices: [] })) }
  revokeRemoteDevice(deviceId: string): Promise<T.RemoteDeviceRevokeResponse> { return this.post("/remote/devices/revoke", { deviceId }) }
  listRemoteChannels(): Promise<T.RemoteChannelsResponse> { return this.pickArray<T.ChannelReceiverHealth>("GET", "/remote/channels", "channels").then((channels) => ({ channels })).catch(() => ({ channels: [] })) }

  // ---- Harness Control Plane, Runtimes, Ambient & Fleet ----
  getHarnessOverview(actorId = "owner"): Promise<T.HarnessOverview> { return this.get("/harness/overview", { actorId }) }
  getCloseoutSettings(): Promise<T.CloseoutSettings> { return this.get("/harness/settings") }
  updateCloseoutSettings(input: { profile?: "standard" | "strict"; reviewOverride?: boolean | null; consentOverride?: boolean | null; autoReviewer?: boolean }): Promise<T.CloseoutSettings> {
    return this.post("/harness/settings", input)
  }
  getHarnessTaskDocs(taskId: string): Promise<T.HarnessTaskDocsResponse> { return this.post("/harness/task/docs", { taskId }) }
  inspectHarnessEntity(kind: "agent" | "squad" | "preset", id: string): Promise<T.HarnessInspectResponse> { return this.post("/harness/inspect", { kind, id }) }
  manageActiveGoal(input: {
    operation: "get" | "set" | "pause" | "resume" | "complete" | "block" | "configure" | "clear"
    title?: string; details?: string; autoContinue?: boolean; maxGoalRounds?: number; reason?: string
  }): Promise<{ goal: T.ActiveGoal | null; cleared?: boolean }> { return this.post("/harness/goal", input) }
  getAgentsSnapshot(): Promise<T.AgentsSnapshot> { return this.get("/harness/agents") }
  listRuntimeInstances(refresh = false): Promise<{ runtimes: T.RuntimeInstanceItem[]; acpPresets: T.AcpPresetItem[]; detectedInstallations?: T.DetectedCliInstallation[] }> {
    return this.get("/harness/runtimes", refresh ? { refresh: true } : undefined)
  }
  createRuntimeInstance(input: {
    id?: string; name: string; runtimeType: "ai4j-sdk" | "acp" | "a2a"; providerId?: string; model?: string
    command?: string; args?: string[]; baseUrl?: string; token?: string; apiKey?: string; description?: string
  }): Promise<{ runtime: T.RuntimeInstanceItem }> { return this.post("/harness/runtime/create", input) }
  removeRuntimeInstance(id: string): Promise<{ id: string; removed: boolean }> { return this.post("/harness/runtime/remove", { id }) }
  probeRuntimeInstance(id: string): Promise<{ runtime: T.RuntimeInstanceItem }> { return this.post("/harness/runtime/probe", { id }) }
  getInboundA2aStatus(): Promise<T.InboundA2aServerStatus> { return this.get("/a2a/server/status") }
  startInboundA2aServer(input: StartInboundA2aRequest = {}): Promise<T.InboundA2aServerStatus> { return this.post("/a2a/server/start", input) }
  stopInboundA2aServer(): Promise<T.InboundA2aServerStatus> { return this.post("/a2a/server/stop") }
  runSubagent(input: { role?: string; prompt: string; context?: string; runtimeInstanceId?: string }): Promise<Record<string, unknown>> { return this.post("/harness/subagent/run", input) }
  runTeam(input: { objective: string; leaderId?: string; memberIds?: string[]; taskId?: string; runtimeInstanceId?: string }): Promise<Record<string, unknown>> { return this.post("/harness/team/run", input) }
  dispatchWorker(input: {
    taskId?: string; title?: string; verticalKind?: string; agentId?: string; instructions: string
    runtimeInstanceId?: string; worktree?: boolean; branch?: string; async?: boolean; maxSteps?: number
    verifyCommand?: string; autoSubmit?: boolean; autoReview?: boolean; primarySessionId?: string
  }): Promise<Record<string, unknown>> { return this.post("/harness/worker/dispatch", input) }
  waitWorkers(input: { activityIds?: string[]; activityId?: string; mode?: "all" | "any"; timeoutSeconds?: number }): Promise<Record<string, unknown>> { return this.post("/harness/worker/wait", input) }
  dispatchReviewer(input: { taskId?: string; submissionId?: string; runtimeInstanceId?: string; verifyCommand?: string; focus?: string }): Promise<Record<string, unknown>> { return this.post("/harness/reviewer/dispatch", input) }
  previewHarnessOverlaps(input: { scopeKey?: string; title?: string; goal?: string; plan?: string; parentTaskId?: string }): Promise<SurfaceOverlapReport> { return this.post("/harness/overlaps/preview", input) }
  addHarnessRelation(input: { type?: string; fromId: string; toId: string; scopeKey?: string }): Promise<{ relation: Record<string, unknown>; surfaceOverlaps?: SurfaceOverlapAdvisory[]; surfaceOverlapsTruncated?: boolean }> {
    return this.post("/harness/relation/add", input)
  }
  createHarnessTask(input: T.CreateHarnessTaskInput): Promise<{ task: T.HarnessTask; execution?: unknown }> { return this.post("/harness/task/create", input) }
  startHarnessTask(taskId: string, targetNodeId?: string, primarySessionId?: string): Promise<{ task: unknown; execution: unknown }> {
    return this.post("/harness/task/start", { taskId, targetNodeId, ...(primarySessionId ? { primarySessionId } : {}) })
  }
  transitionHarnessTask(taskId: string, status: string, reason?: string, primarySessionId?: string): Promise<{ task: unknown }> {
    return this.post("/harness/task/transition", { taskId, status, reason, ...(primarySessionId ? { primarySessionId } : {}) })
  }
  recordTaskEvidence(taskId: string, executionId: string, location: string, summary: string): Promise<{ evidence: { evidenceId: string } }> {
    return this.post("/harness/evidence/record", { taskId, executionId, kind: "verification", location, summary })
  }
  submitHarnessTask(input: { taskId: string; executionId?: string; evidenceIds?: string[]; completionClaim: string; verificationNotes?: string }): Promise<{ submission: unknown; task: unknown }> { return this.post("/harness/task/submit", input) }
  submitExecutionReview(input: { submissionId: string; verdict: "APPROVED" | "CHANGES_REQUESTED" | "REJECTED"; rationale?: string; findingsSummary?: string; actor?: string }): Promise<{ review: unknown }> {
    const { actor: _ignored, ...payload } = input
    return this.post("/harness/review/submit", payload)
  }
  signHarnessConsent(input: { submissionId: string; submissionDigest?: string; approved: boolean; rationale?: string; actor?: string }): Promise<{ consent: unknown }> {
    const { actor: _ignored, ...payload } = input
    return this.post("/harness/consent/sign", payload)
  }
  completeHarnessTask(taskId: string, submissionId?: string, _actor?: string): Promise<{ task: unknown; deliveryCertificate: T.DeliveryCertificate }> {
    return this.post("/harness/task/complete", { taskId, submissionId })
  }
  issueHarnessDelegation(input: { runtimeSessionId: string; allowedActions: string[]; ttlMillis?: number; expiresAtEpochMs?: number; taskId?: string; executionId?: string; rationale?: string }): Promise<{ ok: boolean; tokenId: string; delegation: unknown }> {
    return this.post("/harness/delegations", input)
  }
  listHarnessDelegations(runtimeSessionId?: string): Promise<{ ok: boolean; count: number; delegations: unknown[] }> {
    return this.get("/harness/delegations", runtimeSessionId ? { runtimeSessionId } : undefined)
  }
  revokeHarnessDelegation(tokenId: string, reason?: string): Promise<{ ok: boolean; revoked: boolean; tokenId: string }> {
    return this.post("/harness/delegations/revoke", { tokenId, ...(reason ? { reason } : {}) })
  }
  getDeliveryCertificate(taskId: string, submissionId?: string): Promise<T.DeliveryCertificate> { return this.post("/harness/delivery/certificate", { taskId, submissionId }) }
  answerEscalation(input: { escalationId: string; answer?: string; selectedOption?: string; rationale?: string }): Promise<{ escalation: unknown }> { return this.post("/harness/escalation/answer", input) }
  steerExecution(executionId: string, instructions: string, expectedVersion?: number): Promise<{ steer: unknown }> { return this.post("/harness/steer", { executionId, instructions, expectedVersion }) }
  resolveSyncConflict(conflictId: string, payload: Record<string, unknown>): Promise<Record<string, unknown>> { return this.post("/harness/conflict/resolve", { conflictId, ...payload }) }
  explainEntity(entityRef: string): Promise<{ explanation: T.HarnessBlockerExplanation | null }> { return this.post("/harness/explain", { entityRef }) }
  createHarnessWork(title: string, goal?: string, verticalKind?: string): Promise<{ work: unknown }> { return this.post("/harness/work/create", { title, goal, verticalKind }) }
  createHarnessTodo(title: string, notes?: string, verticalKind?: string): Promise<{ todo: unknown }> { return this.post("/harness/todo/create", { title, notes, verticalKind }) }
  promoteHarnessTodo(todoId: string, verticalKind?: string, primarySessionId?: string): Promise<{ task: unknown }> {
    return this.post("/harness/todo/promote", { todoId, verticalKind, ...(primarySessionId ? { primarySessionId } : {}) })
  }
  recordHarnessFact(statement: string, source = "control-plane", taskId?: string): Promise<{ fact: unknown }> { return this.post("/harness/fact/record", { statement, source, taskId }) }
  proposeHarnessDecision(question: string, chosenOption: string, rationale?: string, taskId?: string): Promise<{ decision: unknown }> { return this.post("/harness/decision/propose", { question, chosenOption, rationale, taskId }) }
  resolveHarnessDecision(decisionId: string, status: "ACCEPTED" | "REJECTED", rationale?: string): Promise<{ decision: unknown }> { return this.post("/harness/decision/resolve", { decisionId, status, rationale }) }
  reckonHarnessDecision(input: { decisionId: string; satisfied: boolean; summary?: string; autoRevokeRules?: boolean }): Promise<{ result: unknown; decision: unknown }> { return this.post("/harness/decision/reckon", input) }
  mergeTaskWorktree(input: { taskId?: string; branch?: string; strategy?: "merge" | "squash"; cleanup?: boolean; dryRun?: boolean; commitMessage?: string }): Promise<T.WorktreeMergeResult> { return this.post("/harness/worktree/merge", input) }
  rollbackAgentBlueprint(input: { name: string; targetVersion: number; reason?: string }): Promise<{ blueprint: unknown }> { return this.post("/harness/blueprint/rollback", input) }
  createHarnessSchedule(input: CreateHarnessScheduleInput): Promise<{ schedule: unknown }> { return this.post("/harness/schedule/create", input) }
  toggleHarnessSchedule(scheduleId: string, enabled: boolean): Promise<{ schedule: unknown }> { return this.post("/harness/schedule/toggle", { scheduleId, enabled }) }
  triggerHarnessSchedule(scheduleId: string): Promise<{ run: unknown }> { return this.post("/harness/schedule/trigger", { scheduleId }) }
  updateAmbientConfig(input: {
    enabled?: boolean; heartbeatIntervalSeconds?: number; dreamEnabled?: boolean; dreamMinEpisodes?: number; morningBriefAutoSend?: boolean
    systemOne?: { enabled?: boolean; apiHost?: string; apiKey?: string; model?: string; allowLlmFallback?: boolean; dailyAlertBudget?: number }
    quietHours?: { enabled?: boolean; startHour?: number; endHour?: number; zoneId?: string; bypassForCritical?: boolean }
  }): Promise<T.AmbientStatusSnapshot> { return this.post("/harness/ambient/update", input) }
  runDreamNow(): Promise<{ ok: boolean; consolidation?: unknown; morningBrief?: unknown }> { return this.post("/harness/dream/run") }
  sendMorningBriefNow(): Promise<{ ok: boolean; morningBrief?: unknown; deliveredToChannels?: boolean }> { return this.post("/harness/dream/brief") }
  adoptDreamProposal(proposalId: string): Promise<{ proposal: unknown }> { return this.post("/harness/dream/proposal/adopt", { proposalId }) }
  dismissDreamProposal(proposalId: string): Promise<{ proposal: unknown }> { return this.post("/harness/dream/proposal/dismiss", { proposalId }) }
  recordMemoryNote(input: { statement: string; subjectKey?: string; taskId?: string }): Promise<unknown> { return this.post("/harness/memory/note", input) }
  recordProactiveFeedback(source: string, mute = false): Promise<unknown> { return this.post("/harness/proactive/feedback", { source, mute }) }
  triggerAmbientTick(): Promise<Record<string, unknown>> { return this.post("/harness/ambient/tick") }
  saveAmbientChannel(input: {
    id?: string; type: "feishu" | "dingtalk" | "telegram" | "webhook"; displayName: string; enabled?: boolean
    webhookUrl?: string; webhookSecret?: string; appId?: string; appSecret?: string; botToken?: string; defaultChatId?: string; verificationToken?: string
  }): Promise<T.AmbientStatusSnapshot> { return this.post("/harness/channel/save", input) }
  removeAmbientChannel(id: string): Promise<T.AmbientStatusSnapshot> { return this.post("/harness/channel/remove", { id }) }
  testAmbientChannel(id: string, message?: string): Promise<{ ok: boolean; messageId?: string }> { return this.post("/harness/channel/test", { id, message }) }
  registerAgentBlueprint(input: { name: string; model?: string; description?: string; capabilities?: string[] }): Promise<{ blueprint: unknown }> { return this.post("/harness/blueprint/register", input) }
  startSquadRun(input: { objective: string; leaderId?: string; memberIds?: string[]; leaderTurnBudget?: number; taskId?: string; primarySessionId?: string }): Promise<{ squadRun: unknown }> { return this.post("/harness/squad/start", input) }
  rebuildHarnessProjection(): Promise<{ rebuiltEntities: number; writerEpoch: number }> { return this.post("/harness/ledger/rebuild") }
  listRemoteNodes(): Promise<T.RemoteNodeConnection[]> { return this.pickArray("GET", "/harness/nodes", "nodes") }
  addRemoteNode(input: { name: string; baseUrl: string; token?: string; tags?: string[] }): Promise<{ node: T.RemoteNodeConnection }> { return this.post("/harness/node/add", input) }
  removeRemoteNode(id: string): Promise<{ id: string; removed: boolean }> { return this.post("/harness/node/remove", { id }) }
  probeRemoteNode(id: string): Promise<{ node: T.RemoteNodeConnection }> { return this.post("/harness/node/probe", { id }) }
  joinFleetEdge(input: { nodeId: string; displayName?: string; topology?: string; maxConcurrentExecutions?: number; tags?: string[] }): Promise<{ join: unknown }> { return this.post("/harness/fleet/join", input) }
  unregisterFleetNode(nodeId: string, force = false): Promise<{ unregister: unknown }> { return this.post("/harness/fleet/unregister", { nodeId, force }) }

  // ---- Short-Lived Tickets (SSE & Sandboxed Plugin Assets) ----
  private async postTicket<R>(path: string, body: Record<string, unknown>, signal?: AbortSignal): Promise<R | null> {
    try {
      const credentials = this.fetchCredentials()
      const res = await fetch(appendWorkspaceQuery(`${this.baseUrl}${path}`, this.workspace), {
        method: "POST", headers: this.headers(), body: JSON.stringify(body), ...(credentials ? { credentials } : {}), signal,
      })
      return res.ok ? ((await res.json().catch(() => null)) as R | null) : null
    } catch { return null }
  }
  async issuePluginAssetTicket(pluginId: string, ttlSeconds?: number, signal?: AbortSignal): Promise<{ assetTicket: string; expiresAtEpochMs?: number; ttlSeconds?: number } | null> {
    const pid = (pluginId || "").trim()
    if (!pid) return null
    const p = await this.postTicket<{ assetTicket?: unknown; ticket?: unknown; expiresAtEpochMs?: unknown; ttlSeconds?: unknown }>(`/plugins/${enc(pid)}/asset-ticket`, ttlSeconds ? { ttlSeconds } : {}, signal)
    const tok = typeof p?.assetTicket === "string" && p.assetTicket.trim() ? p.assetTicket.trim() : typeof p?.ticket === "string" && p.ticket.trim() ? p.ticket.trim() : ""
    return tok ? { assetTicket: tok, expiresAtEpochMs: typeof p?.expiresAtEpochMs === "number" ? p.expiresAtEpochMs : undefined, ttlSeconds: typeof p?.ttlSeconds === "number" ? p.ttlSeconds : undefined } : null
  }
  async requestSseTicket(signal?: AbortSignal): Promise<string | null> {
    const p = await this.postTicket<{ ticket?: unknown }>("/events/ticket", this.workspace ? { workspace: this.workspace } : {}, signal)
    return typeof p?.ticket === "string" && p.ticket.trim() ? p.ticket.trim() : null
  }

  subscribeEvents(
    onEvent: (ev: SseEvent) => void,
    onError?: (err: Error) => void,
    onReconnected?: () => void,
    onReconnecting?: (info: { attempt: number; delayMs: number; reason: string }) => void,
  ): () => void {
    const controller = new AbortController()
    ;(async () => {
      let attempt = 0
      let hadDisconnect = false
      let lastEventId = ""
      while (!controller.signal.aborted) {
        try {
          const ticket = await this.requestSseTicket(controller.signal)
          const credentials = this.fetchCredentials()
          const reqHeaders = { ...this.headers(), ...(lastEventId ? { "Last-Event-ID": lastEventId } : {}) }
          const qs = buildQuery({ workspace: this.workspace || undefined, ticket: ticket || undefined, lastEventId: lastEventId || undefined })
          const res = await fetch(`${this.baseUrl}/event${qs}`, {
            headers: reqHeaders,
            ...(credentials ? { credentials } : {}),
            signal: controller.signal,
          })
          if (!res.ok || !res.body) throw new Error(`SSE HTTP ${res.status}`)
          attempt = 0
          if (hadDisconnect) {
            hadDisconnect = false
            onReconnected?.()
          }
          const reader = res.body.getReader()
          const decoder = new TextDecoder()
          let buffer = ""
          while (!controller.signal.aborted) {
            const { done, value } = await reader.read()
            if (done) break
            buffer += decoder.decode(value, { stream: true })
            const { events, remainder } = drainSseBuffer(buffer, "message")
            buffer = remainder
            for (const ev of events) {
              if (ev.id?.trim()) lastEventId = ev.id.trim()
              try { onEvent({ event: ev.event, data: JSON.parse(ev.data) as Record<string, unknown> }) } catch { /* malformed */ }
            }
          }
          if (!controller.signal.aborted) throw new Error("SSE stream closed by server")
        } catch (err) {
          if (controller.signal.aborted) break
          hadDisconnect = true
          attempt++
          const errObj = err instanceof Error ? err : new Error(String(err))
          if (attempt === 1) onError?.(errObj)
          const delayMs = Math.min(12000, Math.round(Math.min(12000, 1000 * Math.pow(2, Math.min(4, attempt - 1))) * (0.8 + 0.4 * Math.random())))
          onReconnecting?.({ attempt, delayMs, reason: errObj.message })
          await new Promise<void>((resolve) => {
            const timer = setTimeout(resolve, delayMs)
            controller.signal.addEventListener("abort", () => {
              clearTimeout(timer)
              resolve()
            }, { once: true })
          })
        }
      }
    })()
    return () => controller.abort()
  }
}
