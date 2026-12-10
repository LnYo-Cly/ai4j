import type { CreateHarnessScheduleInput } from "./scheduleTypes"
import type {
  AcpPresetItem,
  ActiveGoal,
  AgentMode,
  AgentsSnapshot,
  BackgroundJobItem,
  ChannelReceiverHealth,
  CheckpointListResponse,
  CloseoutSettings,
  DeliveryCertificate,
  DoctorExportResponse,
  DoctorReportResponse,
  DocumentPreviewPayload,
  ExternalAppTarget,
  FileReadResult, FileSearchItem, FileTreeEntry, WorkspaceFolderItem,
  FsBrowseResult,
  HarnessBlockerExplanation,
  HarnessOverview,
  InitializePayload,
  JobsSnapshot,
  McpGatewaySnapshot,
  MemoryDeleteResponse,
  MemoryEntryType,
  MemoryImportClaudeResponse,
  MemoryListResponse,
  MemorySaveRequest,
  MemorySaveResponse,
  MemoryScope,
  ModelDescriptor,
  OpenInAppResult,
  PluginCatalogItem,
  PluginRegistriesResponse,
  PluginRegistrySource,
  PluginsPayload,
  ProviderConfigSnapshot,
  QueuedPromptItem,
  RemoteAccessStatus,
  RemoteChannelsResponse,
  RemoteConfigRequest,
  RemoteDeviceRevokeResponse,
  RemoteDevicesResponse,
  RemoteNodeConnection,
  RemotePairedDevice,
  RemotePairingCreateResponse,
  RemotePairingRedeemResponse,
  RewindMode,
  RuntimeInstanceItem,
  SessionExportMarkdownResponse,
  SessionForkRequest,
  SessionForkResponse,
  SessionListItem,
  SessionRedoResponse,
  SessionRewindResponse,
  SessionSnapshot,
  SettingsSnapshot,
  SkillItem,
  SshPresetsResult,
  SshTestResult,
  StatsHeatmapResponse,
  TeamBoardSnapshot,
  TrajectoryPayload,
  TypedBlock,
  UploadedFileResult,
  WorkspaceCreateResponse,
} from "../types"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export const DEVICE_TOKEN_STORAGE_KEY = "ai4j_studio_device_token"

export function readStoredDeviceToken(): string {
  if (typeof window === "undefined") return ""
  try {
    return (window.localStorage.getItem(DEVICE_TOKEN_STORAGE_KEY) || "").trim()
  } catch {
    return ""
  }
}

export function writeStoredDeviceToken(token: string | null) {
  if (typeof window === "undefined") return
  try {
    const cleaned = (token || "").trim()
    if (cleaned) {
      window.localStorage.setItem(DEVICE_TOKEN_STORAGE_KEY, cleaned)
    } else {
      window.localStorage.removeItem(DEVICE_TOKEN_STORAGE_KEY)
    }
  } catch {
    // ignore storage errors
  }
}

export interface SseEvent {
  event: string
  data: Record<string, unknown>
}

interface Ai4jWindowBootstrap {
  baseUrl?: string
  token?: string
  workspace?: string | null
}

function readWindowBootstrap(): Ai4jWindowBootstrap {
  if (typeof window === "undefined") return {}
  const raw = (window as unknown as { __AI4J_BOOTSTRAP__?: Ai4jWindowBootstrap }).__AI4J_BOOTSTRAP__
  return raw && typeof raw === "object" ? raw : {}
}

export class DesktopDaemonClient {
  private baseUrl: string
  private token: string
  private workspace: string | null

  private defaultBaseUrl: string
  private defaultToken: string

  constructor(baseUrl?: string, token?: string, workspace?: string | null) {
    const boot = readWindowBootstrap()
    this.defaultBaseUrl = (baseUrl ?? boot.baseUrl ?? "/api").replace(/\/+$/, "")
    const storedDeviceToken = readStoredDeviceToken()
    this.defaultToken = token ?? boot.token ?? storedDeviceToken ?? ""
    this.baseUrl = this.defaultBaseUrl
    this.token = this.defaultToken
    this.workspace = workspace !== undefined ? workspace : (boot.workspace ?? null)
  }

  async ensureTauriDaemonReady(timeoutMs = 20000): Promise<string | null> {
    if (typeof window === "undefined") return null
    const tauriInvoke = (
      window as unknown as {
        __TAURI__?: {
          core?: {
            invoke?: <T>(cmd: string, args?: Record<string, unknown>) => Promise<T>
          }
        }
      }
    ).__TAURI__?.core?.invoke
    if (typeof tauriInvoke !== "function") return null

    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      try {
        const info = await tauriInvoke<{
          url?: string
          port?: number
          running?: boolean
          ready?: boolean
        }>("get_daemon_info")
        const url = (info?.url || "").trim().replace(/\/+$/, "")
        if (url && (info?.ready || info?.running)) {
          const isReady = info?.ready
            ? true
            : await fetch(`${url}/health`)
                .then((r) => r.ok)
                .catch(() => false)
          if (isReady) {
            const isLocal = this.baseUrl === this.defaultBaseUrl
            this.defaultBaseUrl = url
            if (isLocal) {
              this.baseUrl = url
            }
            return url
          }
        }
      } catch {
        // retry while sidecar boots
      }
      await new Promise((resolve) => window.setTimeout(resolve, 200))
    }
    return null
  }

  setDeviceToken(token: string | null) {
    writeStoredDeviceToken(token)
    const cleaned = (token || "").trim()
    const isLocal = this.baseUrl === this.defaultBaseUrl
    if (cleaned) {
      this.defaultToken = cleaned
      if (isLocal) this.token = cleaned
    } else {
      const boot = readWindowBootstrap()
      this.defaultToken = boot.token ?? ""
      if (isLocal) this.token = this.defaultToken
    }
  }

  getAuthToken(): string { return this.token || "" }
  getDeviceToken(): string { return readStoredDeviceToken() }

  hasPairedDeviceToken(): boolean {
    return Boolean(readStoredDeviceToken())
  }

  setTarget(baseUrl: string | null, token?: string) {
    if (!baseUrl || !baseUrl.trim()) {
      this.baseUrl = this.defaultBaseUrl
      this.token = this.defaultToken
      return
    }
    this.baseUrl = baseUrl.trim().replace(/\/+$/, "")
    this.token = token ?? ""
  }

  getTarget(): { baseUrl: string; isLocal: boolean } {
    return { baseUrl: this.baseUrl, isLocal: this.baseUrl === this.defaultBaseUrl }
  }

  setWorkspace(workspace: string | null) {
    this.workspace = workspace
  }

  getWorkspace(): string | null {
    return this.workspace
  }

  private headers(): Record<string, string> {
    const h: Record<string, string> = { "Content-Type": "application/json" }
    if (this.token) h.Authorization = `Bearer ${this.token}`
    return applyWorkspaceHeaders(h, this.workspace)
  }

  async request<T>(method: string, path: string, body?: unknown, options?: { signal?: AbortSignal }): Promise<T> {
    const maxAttempts = method === "GET" ? 3 : 1
    let lastError: unknown = null
    const requestUrl = appendWorkspaceQuery(`${this.baseUrl}${path}`, this.workspace)
    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        const res = await fetch(requestUrl, {
          method,
          headers: this.headers(),
          body: body !== undefined ? JSON.stringify(body) : undefined, signal: options?.signal,
        })
        if (method === "GET" && attempt < maxAttempts && (res.status === 502 || res.status === 503 || res.status === 504)) {
          await new Promise((r) => setTimeout(r, 300 * attempt))
          continue
        }
        const text = await res.text()
        let parsed: Record<string, unknown> = {}
        if (text.trim()) {
          try {
            parsed = JSON.parse(text) as Record<string, unknown>
          } catch {
            throw new Error(`HTTP ${res.status}: ${text.slice(0, 160)}`)
          }
        }
        if (!res.ok) {
          throw new Error(typeof parsed.error === "string" ? parsed.error : `HTTP ${res.status}`)
        }
        return parsed as unknown as T
      } catch (err) {
        lastError = err
        const isTransientNetwork = err instanceof TypeError
        if (method === "GET" && attempt < maxAttempts && isTransientNetwork) {
          await new Promise((r) => setTimeout(r, 300 * attempt))
          continue
        }
        throw err
      }
    }
    throw lastError instanceof Error ? lastError : new Error("Request failed")
  }

  initialize(): Promise<InitializePayload> {
    return this.request("GET", "/initialize")
  }

  getSession(): Promise<SessionSnapshot> {
    return this.request("GET", "/session/current")
  }

  async listWorkspaces(): Promise<SessionSnapshot[]> {
    const res = await this.request<{ workspaces?: SessionSnapshot[] }>("GET", "/workspaces")
    return res.workspaces ?? []
  }

  async addWorkspace(path: string, name?: string, additionalFolders?: WorkspaceFolderItem[]): Promise<WorkspaceCreateResponse> {
    const body: Record<string, unknown> = { path, ...(name ? { name } : {}), ...(additionalFolders?.length ? { additionalFolders } : {}) }
    return this.request<WorkspaceCreateResponse>("POST", "/workspaces/add", body)
  }

  updateWorkspace(payload: { path: string; name?: string; primaryPath?: string; additionalFolders?: WorkspaceFolderItem[] }): Promise<WorkspaceCreateResponse> {
    return this.request<WorkspaceCreateResponse>("POST", "/workspaces/update", payload)
  }

  async removeWorkspace(path: string): Promise<SessionSnapshot[]> {
    const res = await this.request<{ workspaces?: SessionSnapshot[] }>("POST", "/workspaces/remove", { path })
    return res.workspaces ?? []
  }

  browseDirectory(path?: string): Promise<FsBrowseResult> {
    return this.request<FsBrowseResult>("GET", `/fs/browse${path ? `?path=${encodeURIComponent(path)}` : ""}`)
  }

  createDirectory(parentPath: string, name: string): Promise<{ path: string; name: string }> {
    return this.request("POST", "/fs/mkdir", { parentPath, name })
  }

  cloneWorkspace(payload: { repoUrl: string; branch?: string; name?: string; targetDir?: string; shallow?: boolean; token?: string }): Promise<WorkspaceCreateResponse> {
    return this.request<WorkspaceCreateResponse>("POST", "/workspaces/clone", payload)
  }

  importCloudWorkspace(payload: { provider: "gdrive" | "onedrive" | "dropbox" | "url"; url: string; name?: string; targetDir?: string }): Promise<WorkspaceCreateResponse> {
    return this.request<WorkspaceCreateResponse>("POST", "/workspaces/cloud", payload)
  }

  uploadWorkspace(payload: {
    name?: string
    targetDir?: string
    extractZip?: boolean
    files: Array<{ relativePath: string; base64: string }>
  }): Promise<WorkspaceCreateResponse> {
    return this.request<WorkspaceCreateResponse>("POST", "/workspaces/upload", payload)
  }

  getSshPresets(): Promise<SshPresetsResult> {
    return this.request<SshPresetsResult>("GET", "/workspaces/ssh/presets")
  }

  testSshConnection(payload: {
    host: string
    port?: number
    username: string
    remotePath?: string
    authType?: string
    identityFile?: string
    password?: string
  }): Promise<SshTestResult> {
    return this.request<SshTestResult>("POST", "/workspaces/ssh/test", payload)
  }

  createSshWorkspace(payload: {
    name?: string
    host: string
    port?: number
    username: string
    remotePath?: string
    authType?: string
    identityFile?: string
    password?: string
    savePassword?: boolean
  }): Promise<WorkspaceCreateResponse> {
    return this.request<WorkspaceCreateResponse>("POST", "/workspaces/ssh/create", payload)
  }

  async listSessions(): Promise<SessionListItem[]> {
    const res = await this.request<{ sessions?: SessionListItem[] }>("GET", "/sessions")
    return res.sessions ?? []
  }

  async renameSession(sessionId: string, title: string): Promise<SessionListItem[]> {
    const res = await this.request<{ sessions?: SessionListItem[] }>("POST", "/session/rename", { sessionId, title })
    return res.sessions ?? []
  }

  async pinSession(sessionId: string, pinned: boolean): Promise<SessionListItem[]> {
    const res = await this.request<{ sessions?: SessionListItem[] }>("POST", "/session/pin", { sessionId, pinned })
    return res.sessions ?? []
  }

  askSideQuestion(payload: {
    question: string
    quote?: string
    contextExcerpt?: string
    history?: Array<{ role: "user" | "assistant"; text: string }>
  }): Promise<{
    answer: string
    model?: string
    durationMs?: number
    inputTokens?: number
    outputTokens?: number
  }> {
    return this.request("POST", "/session/sideQuestion", payload)
  }

  async askSideQuestionStream(
    payload: {
      question: string
      quote?: string
      contextExcerpt?: string
      history?: Array<{ role: "user" | "assistant"; text: string }>
    },
    callbacks: { onDelta?: (text: string) => void },
    signal?: AbortSignal,
  ): Promise<{
    answer: string
    model?: string
    durationMs?: number
    inputTokens?: number
    outputTokens?: number
  }> {
    const res = await fetch(appendWorkspaceQuery(`${this.baseUrl}/session/sideQuestion/stream`, this.workspace), {
      method: "POST",
      headers: this.headers(),
      body: JSON.stringify(payload),
      signal,
    })
    if (!res.ok) {
      const errText = await res.text().catch(() => "")
      try {
        const parsed = JSON.parse(errText) as { error?: string }
        if (parsed.error) throw new Error(parsed.error)
      } catch (e) {
        if (e instanceof Error && e.message && !e.message.startsWith("Unexpected")) throw e
      }
      throw new Error(errText.trim() || `HTTP ${res.status}`)
    }

    const contentType = res.headers.get("content-type") || ""
    if (!contentType.includes("text/event-stream") || !res.body) {
      const data = (await res.json()) as {
        answer?: string
        model?: string
        durationMs?: number
        inputTokens?: number
        outputTokens?: number
      }
      if (data.answer) callbacks.onDelta?.(data.answer)
      return {
        answer: data.answer || "",
        model: data.model,
        durationMs: data.durationMs,
        inputTokens: data.inputTokens,
        outputTokens: data.outputTokens,
      }
    }

    const reader = res.body.getReader()
    const decoder = new TextDecoder("utf-8")
    let buffer = ""
    let accumulated = ""
    const finalMeta: {
      value: {
        answer?: string
        model?: string
        durationMs?: number
        inputTokens?: number
        outputTokens?: number
      } | null
    } = { value: null }

    const processBlock = (rawBlock: string) => {
      const lines = rawBlock.split(/\r?\n/)
      let eventName = "message"
      const dataLines: string[] = []
      for (const line of lines) {
        if (line.startsWith("event:")) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith("data:")) {
          dataLines.push(line.slice(5).trimStart())
        }
      }
      if (dataLines.length === 0) return
      const dataStr = dataLines.join("\n")
      let parsed: Record<string, unknown> = {}
      try {
        parsed = JSON.parse(dataStr) as Record<string, unknown>
      } catch {
        return
      }
      if (eventName === "delta") {
        const chunk = typeof parsed.text === "string" ? parsed.text : ""
        if (chunk) {
          accumulated += chunk
          callbacks.onDelta?.(chunk)
        }
      } else if (eventName === "done") {
        finalMeta.value = {
          answer: typeof parsed.answer === "string" ? parsed.answer : accumulated,
          model: typeof parsed.model === "string" ? parsed.model : undefined,
          durationMs: typeof parsed.durationMs === "number" ? parsed.durationMs : undefined,
          inputTokens: typeof parsed.inputTokens === "number" ? parsed.inputTokens : undefined,
          outputTokens: typeof parsed.outputTokens === "number" ? parsed.outputTokens : undefined,
        }
      } else if (eventName === "error") {
        const msg = typeof parsed.error === "string" ? parsed.error : "旁白提问请求失败"
        throw new Error(msg)
      }
    }

    try {
      while (true) {
        const { value, done } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const parts = buffer.split(/\r?\n\r?\n/)
        buffer = parts.pop() ?? ""
        for (const part of parts) {
          if (part.trim()) processBlock(part)
        }
      }
      if (buffer.trim()) processBlock(buffer)
    } finally {
      reader.releaseLock()
    }

    return {
      answer: finalMeta.value?.answer ?? accumulated,
      model: finalMeta.value?.model,
      durationMs: finalMeta.value?.durationMs,
      inputTokens: finalMeta.value?.inputTokens,
      outputTokens: finalMeta.value?.outputTokens,
    }
  }

  async archiveSession(sessionId: string, archived: boolean): Promise<SessionListItem[]> {
    const res = await this.request<{ sessions?: SessionListItem[] }>("POST", "/session/archive", { sessionId, archived })
    return res.sessions ?? []
  }

  autoTitleSession(sessionId?: string): Promise<{ scheduled: boolean; sessionId: string }> {
    return this.request("POST", "/session/autotitle", sessionId ? { sessionId } : {})
  }

  resumeSession(sessionId: string): Promise<{ session: SessionSnapshot; turns: unknown[] }> {
    return this.request("POST", "/session/resume", { sessionId })
  }

  clearSession(): Promise<SessionSnapshot> {
    return this.request("POST", "/session/clear", {})
  }

  deleteSession(sessionId: string): Promise<{ deleted: boolean; sessionId: string }> {
    return this.request("POST", "/session/delete", { sessionId })
  }

  compactSession(instructions?: string): Promise<{
    compactionId?: string
    beforeTokens: number
    afterTokens: number
    beforeItemCount?: number
    afterItemCount?: number
    strategy?: string
    fallbackSummary?: boolean
    automatic?: boolean
    forkedPrefix?: boolean
    summary?: string
    session: SessionSnapshot
  }> {
    const trimmed = instructions?.trim()
    return this.request("POST", "/session/compact", trimmed ? { instructions: trimmed } : {})
  }

  async searchFiles(query: string, limit = 12): Promise<FileSearchItem[]> {
    const params = new URLSearchParams()
    if (query) params.set("q", query)
    params.set("limit", String(limit))
    const res = await this.request<{ files?: FileSearchItem[] }>("GET", `/files/search?${params.toString()}`)
    return res.files ?? []
  }

  getTrajectory(): Promise<TrajectoryPayload> {
    return this.request("GET", "/session/trajectory")
  }

  sendPrompt(
    input: string,
    attachments?: TypedBlock[],
    behavior: "queue" | "steer" = "queue",
  ): Promise<{ accepted: boolean; queued?: boolean; steered?: boolean; commandHandled?: boolean; planMode?: boolean }> {
    return this.request("POST", "/session/prompt", {
      input,
      behavior,
      ...(attachments && attachments.length > 0 ? { attachments } : {}),
    })
  }

  abort(): Promise<{ aborted: boolean }> {
    return this.request("POST", "/session/abort", {})
  }

  setMode(mode: AgentMode): Promise<SessionSnapshot> {
    return this.request("POST", "/session/mode", { mode })
  }

  setApprovalMode(approvalMode: "manual" | "safe" | "auto"): Promise<SessionSnapshot> {
    return this.request("POST", "/session/approvalMode", { approvalMode })
  }

  setPlanMode(enabled?: boolean): Promise<SessionSnapshot> {
    return this.request("POST", "/session/planMode", enabled !== undefined ? { enabled } : {})
  }

  clearQueue(): Promise<{ cleared: boolean }> {
    return this.request("POST", "/session/queue/clear", {})
  }

  removeQueuedPrompt(id: string): Promise<{ removed?: boolean; queuedPrompts?: QueuedPromptItem[] }> {
    return this.request("POST", "/session/queue/remove", { id })
  }

  steerQueuedPrompt(id: string): Promise<{ steered?: boolean; queuedPrompts?: QueuedPromptItem[] }> {
    return this.request("POST", "/session/queue/steer", { id })
  }

  async listFileTree(dir = "", root?: string): Promise<{ dir: string; root?: string; entries: FileTreeEntry[] }> {
    const params = new URLSearchParams()
    if (dir) params.set("dir", dir)
    if (root) params.set("root", root)
    const qs = params.toString()
    return this.request("GET", `/files/tree${qs ? `?${qs}` : ""}`)
  }

  readWorkspaceFile(path: string): Promise<FileReadResult> {
    return this.request("GET", `/files/read?path=${encodeURIComponent(path)}`)
  }

  readWorkspaceFileDiff(
    path: string,
  ): Promise<{ path: string; hasDiff: boolean; patch: string; source: string }> {
    return this.request("GET", `/files/diff?path=${encodeURIComponent(path)}`)
  }

  previewWorkspaceFile(path: string): Promise<DocumentPreviewPayload> {
    return this.request("GET", `/files/preview?path=${encodeURIComponent(path)}`)
  }

  async getSkills(): Promise<SkillItem[]> {
    try {
      const res = await this.request<{ skills?: SkillItem[] }>("GET", "/skills")
      return Array.isArray(res.skills) ? res.skills : []
    } catch {
      return []
    }
  }

  uploadFile(payload: {
    name: string
    mimeType: string
    contentBase64: string
  }): Promise<UploadedFileResult> {
    return this.request<UploadedFileResult>("POST", "/files/upload", payload)
  }

  async openInApp(
    path: string,
    app: ExternalAppTarget,
    line?: number,
  ): Promise<OpenInAppResult> {
    try {
      return await this.request<OpenInAppResult>("POST", "/files/open-in-app", {
        path,
        app,
        ...(line && line > 0 ? { line } : {}),
      })
    } catch (err) {
      return {
        opened: false,
        app,
        path,
        error: err instanceof Error ? err.message : String(err),
      }
    }
  }

  async getStatsHeatmap(days = 182): Promise<StatsHeatmapResponse> {
    try {
      const res = await this.request<Partial<StatsHeatmapResponse>>(
        "GET",
        `/stats/heatmap?days=${encodeURIComponent(String(days))}`,
      )
      return {
        days: Array.isArray(res.days) ? res.days : [],
        streakDays: typeof res.streakDays === "number" ? res.streakDays : 0,
        peakDate: typeof res.peakDate === "string" ? res.peakDate : undefined,
        peakTokens: typeof res.peakTokens === "number" ? res.peakTokens : 0,
        totalTokens30d: typeof res.totalTokens30d === "number" ? res.totalTokens30d : 0,
        totalCost30dUsd: typeof res.totalCost30dUsd === "number" ? res.totalCost30dUsd : 0,
      }
    } catch {
      return {
        days: [],
        streakDays: 0,
        peakTokens: 0,
        totalTokens30d: 0,
        totalCost30dUsd: 0,
      }
    }
  }

  async getDoctorReport(): Promise<DoctorReportResponse> {
    return this.request<DoctorReportResponse>("GET", "/doctor")
  }

  async exportDoctorBundle(): Promise<DoctorExportResponse> {
    return this.request<DoctorExportResponse>("POST", "/doctor/export", {})
  }

  getTeamBoard(): Promise<TeamBoardSnapshot> {
    return this.request("GET", "/team/board")
  }

  setTeamEnabled(enabled: boolean): Promise<TeamBoardSnapshot> {
    return this.request("POST", "/team/enabled", { enabled })
  }

  listJobs(): Promise<JobsSnapshot> {
    return this.request("GET", "/jobs")
  }

  getJobOutput(jobId: string, offset?: number): Promise<BackgroundJobItem> {
    return this.request("POST", "/jobs/output", offset !== undefined ? { jobId, offset } : { jobId })
  }

  killJob(jobId: string): Promise<BackgroundJobItem> {
    return this.request("POST", "/jobs/kill", { jobId })
  }

  getSettings(): Promise<SettingsSnapshot> {
    return this.request("GET", "/settings")
  }

  updateSettings(namespace: string, patch: Record<string, unknown>): Promise<SettingsSnapshot> {
    return this.request("POST", "/settings", { namespace, patch })
  }

  resolvePluginAssetUrl(entryUrl: string): string {
    const clean = entryUrl.startsWith("/api/")
      ? `${this.baseUrl}${entryUrl.slice(4)}`
      : entryUrl.startsWith("/")
        ? `${this.baseUrl}${entryUrl}`
        : entryUrl
    if (!this.token) return clean
    return `${clean}${clean.includes("?") ? "&" : "?"}token=${encodeURIComponent(this.token)}`
  }

  resolveRawFileUrl(filePath: string, download = false): string {
    const params = new URLSearchParams()
    params.set("path", filePath)
    if (this.workspace) params.set("workspace", this.workspace)
    if (this.token) params.set("token", this.token)
    if (download) params.set("download", "1")
    return `${this.baseUrl}/files/raw?${params.toString()}`
  }

  setReasoning(effort: string | null): Promise<SessionSnapshot> {
    return this.request("POST", "/session/reasoning", { effort: effort ?? "off" })
  }

  approve(approvalId: string, decision: "allow" | "always" | "reject"): Promise<void> {
    return this.request("POST", "/session/approve", { approvalId, decision })
  }

  answerQuestion(questionId: string, answer: string): Promise<void> {
    return this.request("POST", "/session/answer", { questionId, answer })
  }

  undoSession(): Promise<{ undone: boolean; restoredFiles: string[]; message?: string; session?: SessionSnapshot }> {
    return this.request("POST", "/session/undo", {})
  }

  // ---- Wave 2: Memory Explorer, Checkpoint Rewind/Redo, Session Fork, Crash Recovery & Export ----

  async listMemories(
    scope: "all" | MemoryScope = "all",
    type: "all" | MemoryEntryType = "all",
  ): Promise<MemoryListResponse> {
    try {
      const params = new URLSearchParams()
      params.set("scope", scope)
      params.set("type", type)
      const res = await this.request<Partial<MemoryListResponse>>("GET", `/memory/list?${params.toString()}`)
      return {
        memories: Array.isArray(res.memories) ? res.memories : [],
        indexLines: typeof res.indexLines === "number" ? res.indexLines : 0,
        globalDir: typeof res.globalDir === "string" ? res.globalDir : "",
        projectDir: typeof res.projectDir === "string" ? res.projectDir : "",
        forbidGlobalMemory: Boolean(res.forbidGlobalMemory),
      }
    } catch {
      return { memories: [], indexLines: 0, globalDir: "", projectDir: "", forbidGlobalMemory: false }
    }
  }

  saveMemory(payload: MemorySaveRequest): Promise<MemorySaveResponse> {
    return this.request<MemorySaveResponse>("POST", "/memory/save", payload)
  }

  deleteMemory(id: string, scope: MemoryScope): Promise<MemoryDeleteResponse> {
    return this.request<MemoryDeleteResponse>("POST", "/memory/delete", { id, scope })
  }

  importClaudeMemories(dryRun?: boolean): Promise<MemoryImportClaudeResponse> {
    return this.request<MemoryImportClaudeResponse>(
      "POST",
      "/memory/import-claude",
      dryRun !== undefined ? { dryRun } : {},
    )
  }

  async listCheckpoints(): Promise<CheckpointListResponse> {
    try {
      const res = await this.request<Partial<CheckpointListResponse>>("GET", "/session/checkpoints")
      return {
        checkpoints: Array.isArray(res.checkpoints) ? res.checkpoints : [],
        canRedo: Boolean(res.canRedo),
      }
    } catch {
      return {
        checkpoints: [],
        canRedo: false,
      }
    }
  }

  rewindSession(targetTurnId: string, mode: RewindMode = "both"): Promise<SessionRewindResponse> {
    return this.request<SessionRewindResponse>("POST", "/session/rewind", { targetTurnId, mode })
  }

  redoSession(): Promise<SessionRedoResponse> {
    return this.request<SessionRedoResponse>("POST", "/session/redo", {})
  }

  forkSession(payload: SessionForkRequest = {}): Promise<SessionForkResponse> {
    return this.request<SessionForkResponse>("POST", "/session/fork", payload)
  }

  async dismissInterruptedTurn(): Promise<{ ok: boolean }> {
    try {
      return await this.request<{ ok: boolean }>("POST", "/session/dismiss-interrupted", {})
    } catch {
      return { ok: false }
    }
  }

  exportSessionMarkdown(includeTools = false): Promise<SessionExportMarkdownResponse> {
    return this.request<SessionExportMarkdownResponse>(
      "GET",
      `/session/export?includeTools=${includeTools ? "true" : "false"}`,
    )
  }

  fetchModels(input: { provider?: string; baseUrl: string; apiKey?: string }): Promise<{
    url: string
    count: number
    models: string[]
    items?: ModelDescriptor[]
  }> {
    return this.request("POST", "/config/models", input)
  }

  saveProvider(input: {
    provider: string
    protocol?: string
    model: string
    baseUrl?: string
    apiKey?: string
    profileName?: string
    reasoningEffort?: string
    contextWindow?: number
    maxOutputTokens?: number
  }): Promise<{ configured: boolean; config: ProviderConfigSnapshot; session: SessionSnapshot }> {
    return this.request("POST", "/config/provider", input)
  }

  listPlugins(): Promise<PluginsPayload> {
    return this.request("GET", "/plugins")
  }

  installPlugin(source: string): Promise<PluginsPayload> {
    return this.request("POST", "/plugins/install", { source })
  }

  togglePlugin(id: string, enabled: boolean): Promise<PluginsPayload> {
    return this.request("POST", "/plugins/toggle", { id, enabled })
  }

  getMcpGateway(): Promise<McpGatewaySnapshot> {
    return this.request("GET", "/mcp/gateway")
  }

  toggleMcpServer(server: string, enabled: boolean): Promise<McpGatewaySnapshot> {
    return this.request("POST", "/mcp/toggle", { server, enabled })
  }

  resetMcpGateway(): Promise<McpGatewaySnapshot> {
    return this.request("POST", "/mcp/gateway/reset", {})
  }

  setMcpToolMode(mode: "gateway" | "eager"): Promise<McpGatewaySnapshot> {
    return this.request("POST", "/mcp/mode", { mode })
  }

  saveMcpServer(payload: {
    name?: string
    type?: "stdio" | "sse" | "streamable_http"
    url?: string
    command?: string
    args?: string[]
    enabled?: boolean
    json?: string
  }): Promise<McpGatewaySnapshot> {
    return this.request("POST", "/mcp/save", payload)
  }

  deleteMcpServer(server: string): Promise<McpGatewaySnapshot> {
    return this.request("POST", "/mcp/delete", { server })
  }

  reloadPlugins(id?: string): Promise<PluginsPayload> {
    return this.request("POST", "/plugins/reload", id ? { id } : {})
  }

  updatePlugin(id: string): Promise<PluginsPayload> {
    return this.request("POST", "/plugins/update", { id })
  }

  removePlugin(id: string): Promise<PluginsPayload> {
    return this.request("POST", "/plugins/remove", { id })
  }

  // ---- Wave 3: Decentralized Plugin Registries & Mobile Remote Access ----

  async listPluginRegistries(): Promise<PluginRegistriesResponse> {
    try {
      const res = await this.request<Partial<PluginRegistriesResponse>>("GET", "/plugins/registries")
      return {
        sources: Array.isArray(res.sources) ? (res.sources as PluginRegistrySource[]) : [],
        catalog: Array.isArray(res.catalog) ? (res.catalog as PluginCatalogItem[]) : [],
      }
    } catch {
      return { sources: [], catalog: [] }
    }
  }

  async mutatePluginRegistries(payload: {
    action: "add" | "remove" | "refresh"
    url?: string
    name?: string
    id?: string
  }): Promise<PluginRegistriesResponse> {
    const res = await this.request<Partial<PluginRegistriesResponse>>("POST", "/plugins/registries", payload)
    return {
      sources: Array.isArray(res.sources) ? (res.sources as PluginRegistrySource[]) : [],
      catalog: Array.isArray(res.catalog) ? (res.catalog as PluginCatalogItem[]) : [],
    }
  }

  async getRemoteStatus(): Promise<RemoteAccessStatus> {
    try {
      const res = await this.request<Partial<RemoteAccessStatus>>("GET", "/remote/status")
      return {
        enabled: Boolean(res.enabled),
        bindHost: typeof res.bindHost === "string" ? res.bindHost : "127.0.0.1",
        port: typeof res.port === "number" ? res.port : 0,
        publicUrl: typeof res.publicUrl === "string" ? res.publicUrl : undefined,
        lanUrls: Array.isArray(res.lanUrls) ? res.lanUrls : [],
        allowedHosts: Array.isArray(res.allowedHosts) ? res.allowedHosts : [],
        pairingActive: Boolean(res.pairingActive),
        pairedDeviceCount: typeof res.pairedDeviceCount === "number" ? res.pairedDeviceCount : 0,
      }
    } catch {
      return {
        enabled: false,
        bindHost: "127.0.0.1",
        port: 0,
        lanUrls: [],
        allowedHosts: [],
        pairingActive: false,
        pairedDeviceCount: 0,
      }
    }
  }

  updateRemoteConfig(payload: RemoteConfigRequest): Promise<RemoteAccessStatus> {
    return this.request<RemoteAccessStatus>("POST", "/remote/config", payload)
  }

  createRemotePairing(payload?: { ttlSeconds?: number; label?: string }): Promise<RemotePairingCreateResponse> {
    return this.request<RemotePairingCreateResponse>("POST", "/remote/pair/create", payload ?? {})
  }

  redeemRemotePairing(payload: {
    pairingToken: string
    deviceName?: string
    userAgent?: string
  }): Promise<RemotePairingRedeemResponse> {
    return this.request<RemotePairingRedeemResponse>("POST", "/remote/pair/redeem", payload)
  }

  async listRemoteDevices(): Promise<RemoteDevicesResponse> {
    try {
      const res = await this.request<Partial<RemoteDevicesResponse>>("GET", "/remote/devices")
      return {
        devices: Array.isArray(res.devices) ? (res.devices as RemotePairedDevice[]) : [],
      }
    } catch {
      return { devices: [] }
    }
  }

  revokeRemoteDevice(deviceId: string): Promise<RemoteDeviceRevokeResponse> {
    return this.request<RemoteDeviceRevokeResponse>("POST", "/remote/devices/revoke", { deviceId })
  }

  async listRemoteChannels(): Promise<RemoteChannelsResponse> {
    try {
      const res = await this.request<Partial<RemoteChannelsResponse>>("GET", "/remote/channels")
      return {
        channels: Array.isArray(res.channels) ? (res.channels as ChannelReceiverHealth[]) : [],
      }
    } catch {
      return { channels: [] }
    }
  }

  // ---- Harness 2.0 Control Plane, 3-Kind Multi-Agent & Pluggable Runtimes ----

  getHarnessOverview(actorId = "owner"): Promise<HarnessOverview> {
    return this.request("GET", `/harness/overview?actorId=${encodeURIComponent(actorId)}`)
  }

  getCloseoutSettings(): Promise<CloseoutSettings> {
    return this.request("GET", "/harness/settings")
  }

  updateCloseoutSettings(input: {
    profile?: "standard" | "strict"
    reviewOverride?: boolean | null
    consentOverride?: boolean | null
    autoReviewer?: boolean
  }): Promise<CloseoutSettings> {
    return this.request("POST", "/harness/settings", input)
  }

  getHarnessTaskDocs(taskId: string): Promise<import("@/types").HarnessTaskDocsResponse> {
    return this.request("POST", "/harness/task/docs", { taskId })
  }

  inspectHarnessEntity(
    kind: "agent" | "squad" | "preset",
    id: string,
  ): Promise<import("@/types").HarnessInspectResponse> {
    return this.request("POST", "/harness/inspect", { kind, id })
  }

  manageActiveGoal(input: {
    operation: "get" | "set" | "pause" | "resume" | "complete" | "block" | "configure" | "clear"
    title?: string
    details?: string
    autoContinue?: boolean
    maxGoalRounds?: number
    reason?: string
  }): Promise<{ goal: ActiveGoal | null; cleared?: boolean }> {
    return this.request("POST", "/harness/goal", input)
  }

  getAgentsSnapshot(): Promise<AgentsSnapshot> {
    return this.request("GET", "/harness/agents")
  }

  listRuntimeInstances(refresh = false): Promise<{ runtimes: RuntimeInstanceItem[]; acpPresets: AcpPresetItem[]; detectedInstallations?: import("@/types").DetectedCliInstallation[] }> {
    return this.request("GET", refresh ? "/harness/runtimes?refresh=true" : "/harness/runtimes")
  }

  createRuntimeInstance(input: {
    id?: string
    name: string
    runtimeType: "ai4j-sdk" | "acp" | "a2a"
    providerId?: string
    model?: string
    command?: string
    args?: string[]
    baseUrl?: string
    token?: string
    apiKey?: string
    description?: string
  }): Promise<{ runtime: RuntimeInstanceItem }> {
    return this.request("POST", "/harness/runtime/create", input)
  }

  removeRuntimeInstance(id: string): Promise<{ id: string; removed: boolean }> {
    return this.request("POST", "/harness/runtime/remove", { id })
  }

  probeRuntimeInstance(id: string): Promise<{ runtime: RuntimeInstanceItem }> { return this.request("POST", "/harness/runtime/probe", { id }) }
  getInboundA2aStatus(): Promise<import("@/types").InboundA2aServerStatus> { return this.request("GET", "/a2a/server/status") }
  startInboundA2aServer(input: import("./a2aClient").StartInboundA2aRequest = {}): Promise<import("@/types").InboundA2aServerStatus> { return this.request("POST", "/a2a/server/start", input) }
  stopInboundA2aServer(): Promise<import("@/types").InboundA2aServerStatus> { return this.request("POST", "/a2a/server/stop", {}) }

  runSubagent(input: {
    role?: string
    prompt: string
    context?: string
    runtimeInstanceId?: string
  }): Promise<Record<string, unknown>> {
    return this.request("POST", "/harness/subagent/run", input)
  }

  runTeam(input: {
    objective: string
    leaderId?: string
    memberIds?: string[]
    taskId?: string
    runtimeInstanceId?: string
  }): Promise<Record<string, unknown>> {
    return this.request("POST", "/harness/team/run", input)
  }

  dispatchWorker(input: {
    taskId?: string; title?: string; verticalKind?: string; agentId?: string; instructions: string
    runtimeInstanceId?: string; worktree?: boolean; branch?: string; async?: boolean; maxSteps?: number
    verifyCommand?: string; autoSubmit?: boolean; autoReview?: boolean; primarySessionId?: string
  }): Promise<Record<string, unknown>> {
    return this.request("POST", "/harness/worker/dispatch", input)
  }

  waitWorkers(input: {
    activityIds?: string[]
    activityId?: string
    mode?: "all" | "any"
    timeoutSeconds?: number
  }): Promise<Record<string, unknown>> {
    return this.request("POST", "/harness/worker/wait", input)
  }

  dispatchReviewer(input: {
    taskId?: string
    submissionId?: string
    runtimeInstanceId?: string
    verifyCommand?: string
    focus?: string
  }): Promise<Record<string, unknown>> {
    return this.request("POST", "/harness/reviewer/dispatch", input)
  }

  previewHarnessOverlaps(input: { scopeKey?: string; title?: string; goal?: string; plan?: string; parentTaskId?: string }): Promise<import("@/types/surfaceOverlap").SurfaceOverlapReport> {
    return this.request("POST", "/harness/overlaps/preview", input)
  }
  addHarnessRelation(input: { type?: string; fromId: string; toId: string; scopeKey?: string }): Promise<{ relation: Record<string, unknown>; surfaceOverlaps?: import("@/types/surfaceOverlap").SurfaceOverlapAdvisory[]; surfaceOverlapsTruncated?: boolean }> {
    return this.request("POST", "/harness/relation/add", input)
  }

  createHarnessTask(input: {
    title: string; goal?: string; plan?: string; verticalKind?: string; workId?: string
    targetNodeId?: string; assignedAgentId?: string; requiredTags?: string[]; tags?: string[]
    autoStart?: boolean; primarySessionId?: string
  }): Promise<{ task: unknown; execution?: unknown }> {
    return this.request("POST", "/harness/task/create", input)
  }

  startHarnessTask(taskId: string, targetNodeId?: string, primarySessionId?: string): Promise<{ task: unknown; execution: unknown }> {
    return this.request("POST", "/harness/task/start", { taskId, targetNodeId, ...(primarySessionId ? { primarySessionId } : {}) })
  }

  transitionHarnessTask(taskId: string, status: string, reason?: string, primarySessionId?: string): Promise<{ task: unknown }> {
    return this.request("POST", "/harness/task/transition", { taskId, status, reason, ...(primarySessionId ? { primarySessionId } : {}) })
  }

  submitHarnessTask(input: {
    taskId: string
    completionClaim: string
    verificationNotes?: string
  }): Promise<{ submission: unknown; task: unknown }> {
    return this.request("POST", "/harness/task/submit", input)
  }

  submitExecutionReview(input: {
    submissionId: string
    verdict: "APPROVED" | "CHANGES_REQUESTED" | "REJECTED"
    rationale?: string
    findingsSummary?: string
    actor?: string
  }): Promise<{ review: unknown }> {
    return this.request("POST", "/harness/review/submit", input)
  }

  signHarnessConsent(input: {
    submissionId: string
    submissionDigest?: string
    approved: boolean
    rationale?: string
    actor?: string
  }): Promise<{ consent: unknown }> {
    return this.request("POST", "/harness/consent/sign", input)
  }

  completeHarnessTask(taskId: string, submissionId?: string, actor = "human:owner"): Promise<{
    task: unknown
    deliveryCertificate: DeliveryCertificate
  }> {
    return this.request("POST", "/harness/task/complete", { taskId, submissionId, actor })
  }

  getDeliveryCertificate(taskId: string, submissionId?: string): Promise<DeliveryCertificate> {
    return this.request("POST", "/harness/delivery/certificate", { taskId, submissionId })
  }

  answerEscalation(input: {
    escalationId: string
    answer?: string
    selectedOption?: string
    rationale?: string
  }): Promise<{ escalation: unknown }> {
    return this.request("POST", "/harness/escalation/answer", input)
  }

  steerExecution(executionId: string, instructions: string, expectedVersion?: number): Promise<{ steer: unknown }> {
    return this.request("POST", "/harness/steer", { executionId, instructions, expectedVersion })
  }

  explainEntity(entityRef: string): Promise<{ explanation: HarnessBlockerExplanation | null }> {
    return this.request("POST", "/harness/explain", { entityRef })
  }

  createHarnessWork(title: string, goal?: string, verticalKind?: string): Promise<{ work: unknown }> {
    return this.request("POST", "/harness/work/create", { title, goal, verticalKind })
  }

  createHarnessTodo(title: string, notes?: string, verticalKind?: string): Promise<{ todo: unknown }> {
    return this.request("POST", "/harness/todo/create", { title, notes, verticalKind })
  }

  promoteHarnessTodo(todoId: string, verticalKind?: string, primarySessionId?: string): Promise<{ task: unknown }> {
    return this.request("POST", "/harness/todo/promote", { todoId, verticalKind, ...(primarySessionId ? { primarySessionId } : {}) })
  }

  recordHarnessFact(statement: string, source = "control-plane", taskId?: string): Promise<{ fact: unknown }> {
    return this.request("POST", "/harness/fact/record", { statement, source, taskId })
  }

  proposeHarnessDecision(question: string, chosenOption: string, rationale?: string, taskId?: string): Promise<{ decision: unknown }> {
    return this.request("POST", "/harness/decision/propose", { question, chosenOption, rationale, taskId })
  }

  resolveHarnessDecision(decisionId: string, status: "ACCEPTED" | "REJECTED", rationale?: string): Promise<{ decision: unknown }> {
    return this.request("POST", "/harness/decision/resolve", { decisionId, status, rationale })
  }

  reckonHarnessDecision(input: {
    decisionId: string
    satisfied: boolean
    summary?: string
    autoRevokeRules?: boolean
  }): Promise<{ result: unknown; decision: unknown }> {
    return this.request("POST", "/harness/decision/reckon", input)
  }

  mergeTaskWorktree(input: {
    taskId?: string
    branch?: string
    strategy?: "merge" | "squash"
    cleanup?: boolean
    dryRun?: boolean
    commitMessage?: string
  }): Promise<import("@/types").WorktreeMergeResult> {
    return this.request("POST", "/harness/worktree/merge", input)
  }

  rollbackAgentBlueprint(input: {
    name: string
    targetVersion: number
    reason?: string
  }): Promise<{ blueprint: unknown }> {
    return this.request("POST", "/harness/blueprint/rollback", input)
  }

  createHarnessSchedule(input: CreateHarnessScheduleInput): Promise<{ schedule: unknown }> {
    return this.request("POST", "/harness/schedule/create", input)
  }

  toggleHarnessSchedule(scheduleId: string, enabled: boolean): Promise<{ schedule: unknown }> {
    return this.request("POST", "/harness/schedule/toggle", { scheduleId, enabled })
  }

  triggerHarnessSchedule(scheduleId: string): Promise<{ run: unknown }> {
    return this.request("POST", "/harness/schedule/trigger", { scheduleId })
  }

  updateAmbientConfig(input: {
    enabled?: boolean
    heartbeatIntervalSeconds?: number
    dreamEnabled?: boolean
    dreamMinEpisodes?: number
    morningBriefAutoSend?: boolean
    systemOne?: {
      enabled?: boolean
      apiHost?: string
      apiKey?: string
      model?: string
      allowLlmFallback?: boolean
      dailyAlertBudget?: number
    }
    quietHours?: {
      enabled?: boolean
      startHour?: number
      endHour?: number
      zoneId?: string
      bypassForCritical?: boolean
    }
  }): Promise<import("@/types").AmbientStatusSnapshot> {
    return this.request("POST", "/harness/ambient/update", input)
  }

  runDreamNow(): Promise<{ ok: boolean; consolidation?: unknown; morningBrief?: unknown }> {
    return this.request("POST", "/harness/dream/run", {})
  }

  sendMorningBriefNow(): Promise<{ ok: boolean; morningBrief?: unknown; deliveredToChannels?: boolean }> {
    return this.request("POST", "/harness/dream/brief", {})
  }

  adoptDreamProposal(proposalId: string): Promise<{ proposal: unknown }> {
    return this.request("POST", "/harness/dream/proposal/adopt", { proposalId })
  }

  dismissDreamProposal(proposalId: string): Promise<{ proposal: unknown }> {
    return this.request("POST", "/harness/dream/proposal/dismiss", { proposalId })
  }

  recordMemoryNote(input: { statement: string; subjectKey?: string; taskId?: string }): Promise<unknown> {
    return this.request("POST", "/harness/memory/note", input)
  }

  recordProactiveFeedback(source: string, mute = false): Promise<unknown> {
    return this.request("POST", "/harness/proactive/feedback", { source, mute })
  }

  triggerAmbientTick(): Promise<Record<string, unknown>> {
    return this.request("POST", "/harness/ambient/tick", {})
  }

  saveAmbientChannel(input: {
    id?: string
    type: "feishu" | "dingtalk" | "telegram" | "webhook"
    displayName: string
    enabled?: boolean
    webhookUrl?: string
    webhookSecret?: string
    appId?: string
    appSecret?: string
    botToken?: string
    defaultChatId?: string
    verificationToken?: string
  }): Promise<import("@/types").AmbientStatusSnapshot> {
    return this.request("POST", "/harness/channel/save", input)
  }

  removeAmbientChannel(id: string): Promise<import("@/types").AmbientStatusSnapshot> {
    return this.request("POST", "/harness/channel/remove", { id })
  }

  testAmbientChannel(id: string, message?: string): Promise<{ ok: boolean; messageId?: string }> {
    return this.request("POST", "/harness/channel/test", { id, message })
  }

  registerAgentBlueprint(input: {
    name: string
    model?: string
    description?: string
    capabilities?: string[]
  }): Promise<{ blueprint: unknown }> {
    return this.request("POST", "/harness/blueprint/register", input)
  }

  startSquadRun(input: {
    objective: string; leaderId?: string; memberIds?: string[]; leaderTurnBudget?: number; taskId?: string; primarySessionId?: string
  }): Promise<{ squadRun: unknown }> {
    return this.request("POST", "/harness/squad/start", input)
  }

  rebuildHarnessProjection(): Promise<{ rebuiltEntities: number; writerEpoch: number }> {
    return this.request("POST", "/harness/ledger/rebuild", {})
  }

  async listRemoteNodes(): Promise<RemoteNodeConnection[]> {
    const res = await this.request<{ nodes?: RemoteNodeConnection[] }>("GET", "/harness/nodes")
    return res.nodes ?? []
  }

  addRemoteNode(input: {
    name: string
    baseUrl: string
    token?: string
    tags?: string[]
  }): Promise<{ node: RemoteNodeConnection }> {
    return this.request("POST", "/harness/node/add", input)
  }

  removeRemoteNode(id: string): Promise<{ id: string; removed: boolean }> {
    return this.request("POST", "/harness/node/remove", { id })
  }

  probeRemoteNode(id: string): Promise<{ node: RemoteNodeConnection }> {
    return this.request("POST", "/harness/node/probe", { id })
  }

  joinFleetEdge(input: {
    nodeId: string
    displayName?: string
    topology?: string
    maxConcurrentExecutions?: number
    tags?: string[]
  }): Promise<{ join: unknown }> {
    return this.request("POST", "/harness/fleet/join", input)
  }

  unregisterFleetNode(nodeId: string, force = false): Promise<{ unregister: unknown }> {
    return this.request("POST", "/harness/fleet/unregister", { nodeId, force })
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
          const reqHeaders: Record<string, string> = { ...this.headers() }
          if (lastEventId) {
            reqHeaders["Last-Event-ID"] = lastEventId
          }
          const params = new URLSearchParams()
          if (this.workspace) params.set("workspace", this.workspace)
          if (this.token) params.set("token", this.token)
          if (lastEventId) params.set("lastEventId", lastEventId)
          const qs = params.toString()
          const connectUrl = `${this.baseUrl}/event${qs ? `?${qs}` : ""}`
          const res = await fetch(connectUrl, {
            headers: reqHeaders,
            signal: controller.signal,
          })
          if (!res.ok || !res.body) {
            throw new Error(`SSE HTTP ${res.status}`)
          }
          attempt = 0
          if (hadDisconnect) {
            hadDisconnect = false
            onReconnected?.()
          }
          const reader = res.body.getReader()
          const decoder = new TextDecoder()
          let buffer = ""
          let evName = "message"
          let dataLines: string[] = []
          while (!controller.signal.aborted) {
            const { done, value } = await reader.read()
            if (done) break
            buffer += decoder.decode(value, { stream: true })
            const lines = buffer.split(/\r?\n/)
            buffer = lines.pop() ?? ""
            for (const line of lines) {
              if (line.startsWith(":")) continue
              if (line.startsWith("id:")) {
                const parsedId = line.slice(3).trim()
                if (parsedId) lastEventId = parsedId
              } else if (line.startsWith("event:")) {
                evName = line.slice(6).trim()
              } else if (line.startsWith("data:")) {
                dataLines.push(line.slice(5).trim())
              } else if (line === "") {
                if (dataLines.length > 0) {
                  try {
                    onEvent({
                      event: evName,
                      data: JSON.parse(dataLines.join("\n")) as Record<string, unknown>,
                    })
                  } catch {
                    // ignore malformed frame
                  }
                }
                evName = "message"
                dataLines = []
              }
            }
          }
          if (!controller.signal.aborted) {
            throw new Error("SSE stream closed by server")
          }
        } catch (err) {
          if (controller.signal.aborted) break
          hadDisconnect = true
          attempt++
          const errObj = err instanceof Error ? err : new Error(String(err))
          if (attempt === 1 && onError) {
            onError(errObj)
          }
          const expMs = Math.min(12000, 1000 * Math.pow(2, Math.min(4, attempt - 1)))
          const jitter = 0.8 + 0.4 * Math.random()
          const delayMs = Math.min(12000, Math.round(expMs * jitter))
          onReconnecting?.({ attempt, delayMs, reason: errObj.message })
          await new Promise<void>((resolve) => {
            const timer = setTimeout(resolve, delayMs)
            controller.signal.addEventListener(
              "abort",
              () => {
                clearTimeout(timer)
                resolve()
              },
              { once: true },
            )
          })
        }
      }
    })()

    return () => controller.abort()
  }
}
