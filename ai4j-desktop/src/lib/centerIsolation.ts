import { CenterApiError, type ProjectBindingSpec } from "@/api/centerTypes"
import type { StorageLike } from "./centerProfiles"

export type LocalLedgerResolution = "KEEP_PERSONAL" | "PICK_ANOTHER_DIR" | "MIGRATE_PLANNED"
export type CenterConnectivityStatus = "connected" | "disconnected" | "unknown"
export type ProjectAuthorityMode = "REMOTE_CENTER_REQUIRED" | "LOCAL_PERSONAL"

export const LOCAL_LEDGER_CHOICES: readonly LocalLedgerResolution[] = [
  "KEEP_PERSONAL", "PICK_ANOTHER_DIR", "MIGRATE_PLANNED",
] as const
export const CENTER_DRAFTS_STORAGE_KEY = "ai4j:w08:scopedDrafts:v1"
export const CENTER_BINDINGS_STORAGE_KEY = "ai4j:w08:projectBindings:v1"

export interface ProjectScopeTuple {
  centerId?: string | null; tenantId?: string | null; projectId?: string | null; workspacePath: string
}

export interface ProjectBindingEntry {
  scopeKey: string; authority: ProjectAuthorityMode
  centerId?: string; centerName?: string; centerUrl?: string; tenantId?: string; projectId?: string
  workspacePath: string; localLedgerResolution?: LocalLedgerResolution; migrationStatus?: string
  allowedRepoRemotes?: string[]; repoFingerprint?: string; updatedAtEpochMs?: number
}

export interface ScopedWorkCandidate {
  scopeKey?: string | null; centerId?: string | null; tenantId?: string | null
  projectId?: string | null; workspacePath?: string | null; scope?: string | null
  visibility?: string | null; private?: boolean; privateSession?: boolean
  metadata?: Record<string, unknown> | null
}

export interface LocalLedgerChoiceRequiredPayload {
  code: "LOCAL_LEDGER_CHOICE_REQUIRED"; hasLocalLedger: true
  workspacePath?: string; detectedMarkers?: string[]
  choices: LocalLedgerResolution[]; message?: string
}

export class CenterDisconnectedError extends Error {
  readonly code = "CENTER_UNREACHABLE"
  readonly status = 503
  readonly degradedToLocal = false
  readonly authority: ProjectAuthorityMode = "REMOTE_CENTER_REQUIRED"
  readonly centerId: string
  readonly projectId?: string
  readonly workspacePath?: string

  constructor(centerId: string, projectId?: string, workspacePath?: string, message?: string) {
    super(message || `Center '${centerId}' is unreachable; remote-bound project will not fall back to local ledger`)
    this.name = "CenterDisconnectedError"
    this.centerId = centerId
    this.projectId = projectId
    this.workspacePath = workspacePath
  }
}

export function normalizeWorkspacePath(raw?: string | null): string {
  const trimmed = (raw || "").trim()
  if (!trimmed) return ""
  let p = (trimmed.startsWith("\\\\?\\") ? trimmed.slice(4) : trimmed).replace(/\\/g, "/").replace(/\/{2,}/g, "/")
  while (p.length > 1 && p.endsWith("/") && !(p.length === 3 && p[1] === ":")) p = p.slice(0, -1)
  return /^[A-Za-z]:/.test(p) ? p.toLowerCase() : p
}

export function workspaceBasename(raw?: string | null): string {
  const norm = normalizeWorkspacePath(raw)
  const idx = norm.lastIndexOf("/")
  return idx >= 0 ? norm.slice(idx + 1) : norm
}

export function buildProjectScopeKey(tuple: ProjectScopeTuple): string {
  const normPath = normalizeWorkspacePath(tuple.workspacePath)
  const centerId = (tuple.centerId || "").trim()
  if (!centerId) return `local::${normPath}`
  const normTenant = (tuple.tenantId || "").trim() || "_default_"
  const normProject = (tuple.projectId || "").trim() || "_default_"
  return `remote::${encodeURIComponent(centerId)}::${encodeURIComponent(normTenant)}::${encodeURIComponent(normProject)}::${normPath}`
}

export function buildProjectPrefix(centerId: string, tenantId: string | null | undefined, projectId?: string | null): string {
  const t = (tenantId || "").trim() || "_default_"
  const p = (projectId || "").trim() || "_default_"
  return `remote::${encodeURIComponent(centerId.trim())}::${encodeURIComponent(t)}::${encodeURIComponent(p)}::`
}

export function createProjectBindingEntry(params: {
  centerId?: string | null; centerName?: string | null; centerUrl?: string | null
  tenantId?: string | null; projectId?: string | null; workspacePath: string
  localLedgerResolution?: LocalLedgerResolution; migrationStatus?: string; spec?: ProjectBindingSpec | null
}): ProjectBindingEntry {
  const centerId = (params.centerId || params.spec?.centerId || "").trim() || undefined
  const tenantId = (params.tenantId || params.spec?.tenantId || "").trim() || (centerId ? "default" : undefined)
  const projectId = (params.projectId || params.spec?.projectId || "").trim() || undefined
  const isRemote = Boolean(centerId)
  return {
    scopeKey: buildProjectScopeKey({ centerId, tenantId, projectId, workspacePath: params.workspacePath }),
    authority: isRemote ? "REMOTE_CENTER_REQUIRED" : "LOCAL_PERSONAL",
    centerId, centerName: params.centerName?.trim() || centerId,
    centerUrl: params.centerUrl?.trim() || undefined, tenantId, projectId,
    workspacePath: params.workspacePath, localLedgerResolution: params.localLedgerResolution,
    migrationStatus: params.migrationStatus,
    allowedRepoRemotes: params.spec?.allowedRepoRemotes ? [...params.spec.allowedRepoRemotes] : undefined,
    repoFingerprint: params.spec?.repoFingerprint || undefined, updatedAtEpochMs: Date.now(),
  }
}

export function assertCenterAuthority(
  binding: ProjectBindingEntry | null | undefined,
  centerStatus: CenterConnectivityStatus | Record<string, CenterConnectivityStatus>,
): void {
  if (!binding || binding.authority === "LOCAL_PERSONAL" || !binding.centerId) return
  const status: CenterConnectivityStatus = typeof centerStatus === "string"
    ? centerStatus : (centerStatus[binding.centerId] ?? "unknown")
  if (status === "disconnected") {
    throw new CenterDisconnectedError(binding.centerId, binding.projectId, binding.workspacePath)
  }
}

const isPrivateTag = (val: unknown): boolean => {
  if (typeof val !== "string") return false
  const u = val.trim().toUpperCase()
  return u === "PRIVATE" || u === "PERSONAL" || u === "LOCAL_PRIVATE"
}

export function isPrivateWorkRecord(record: ScopedWorkCandidate | null | undefined): boolean {
  if (!record) return false
  if (record.private === true || record.privateSession === true) return true
  if (isPrivateTag(record.scope) || isPrivateTag(record.visibility)) return true
  const sk = (record.scopeKey || "").trim().toLowerCase()
  if (sk.startsWith("private:") || sk.startsWith("personal:") || sk.startsWith("local-private:") || sk.startsWith("local::")) {
    return true
  }
  const meta = record.metadata
  if (meta && typeof meta === "object") {
    if (meta.private === true || meta.privateSession === true || meta.private === "true" || meta.privateSession === "true") return true
    if (isPrivateTag(meta.visibility) || isPrivateTag(meta.scope) || isPrivateTag(meta.sessionScope)) return true
  }
  return false
}

export function filterRecordsByProjectScope<T extends ScopedWorkCandidate>(
  records: ReadonlyArray<T>,
  activeScope: ProjectScopeTuple | string,
  options: { excludePrivate?: boolean } = {},
): T[] {
  const excludePrivate = options.excludePrivate !== false
  const targetKey = typeof activeScope === "string" ? activeScope.trim() : buildProjectScopeKey(activeScope)
  const tuple = typeof activeScope === "string" ? null : activeScope
  const targetCenter = tuple?.centerId?.trim() || null
  const targetTenant = tuple?.tenantId?.trim() || null
  const targetProject = tuple?.projectId?.trim() || null
  const targetNormPath = tuple ? normalizeWorkspacePath(tuple.workspacePath) : null
  const isRemoteTarget = targetKey.startsWith("remote::")

  return records.filter((rec) => {
    if (!rec || (excludePrivate && isRemoteTarget && isPrivateWorkRecord(rec))) return false
    const recKey = (rec.scopeKey || "").trim()
    if (recKey.startsWith("remote::") || recKey.startsWith("local::")) return recKey === targetKey
    if (rec.centerId || rec.workspacePath) {
      if (rec.workspacePath) {
        return buildProjectScopeKey({
          centerId: rec.centerId, tenantId: rec.tenantId ?? targetTenant,
          projectId: rec.projectId ?? recKey, workspacePath: rec.workspacePath,
        }) === targetKey
      }
      if (targetCenter && rec.centerId && rec.centerId.trim() !== targetCenter) return false
      if (targetTenant && rec.tenantId && rec.tenantId.trim() !== targetTenant) return false
      if (targetProject && rec.projectId && rec.projectId.trim() !== targetProject) return false
      if (targetNormPath && rec.workspacePath && normalizeWorkspacePath(rec.workspacePath) !== targetNormPath) return false
    }
    if (targetProject) {
      if (!recKey && !rec.projectId) return false
      if (rec.projectId && rec.projectId.trim() !== targetProject) return false
      if (recKey && recKey !== targetProject && !recKey.startsWith(`${targetProject}/`)) return false
    }
    return true
  })
}

const REVOCATION_CODES = new Set([
  "MEMBER_NOT_ACTIVE", "AUTH_REVOKED", "AUTH_TOKEN_REVOKED", "AUTH_FORBIDDEN",
  "AUTH_UNAUTHENTICATED", "DEVICE_REVOKED", "MEMBER_REVOKED_REINVITE_REQUIRED",
])

export function extractErrorCode(err: unknown): string | null {
  if (err instanceof CenterApiError) return err.errorCode
  if (err && typeof err === "object") {
    const rec = err as Record<string, unknown>
    if (typeof rec.errorCode === "string" && rec.errorCode.trim()) return rec.errorCode.trim()
    if (typeof rec.code === "string" && rec.code.trim()) return rec.code.trim()
  }
  return null
}

export function isAuthRevocationError(err: unknown): boolean {
  if (err instanceof CenterApiError) {
    return err.status === 401 || err.status === 403 || REVOCATION_CODES.has(err.errorCode.toUpperCase())
  }
  if (err && typeof err === "object") {
    const rec = err as Record<string, unknown>
    const code = extractErrorCode(err)
    return rec.status === 401 || rec.status === 403 || Boolean(code && REVOCATION_CODES.has(code.toUpperCase()))
  }
  return false
}

export function parseLocalLedgerChoiceError(err: unknown): LocalLedgerChoiceRequiredPayload | null {
  if (!err || typeof err !== "object") return null
  let rec = err as Record<string, unknown>
  if (typeof rec.rawBody === "string" && rec.rawBody.trim()) {
    try {
      const parsed = JSON.parse(rec.rawBody) as unknown
      if (parsed && typeof parsed === "object") rec = { ...rec, ...(parsed as Record<string, unknown>) }
    } catch { /* ignore non-JSON rawBody */ }
  }
  const code = typeof rec.code === "string" ? rec.code : typeof rec.errorCode === "string" ? rec.errorCode : extractErrorCode(err)
  if (code !== "LOCAL_LEDGER_CHOICE_REQUIRED" && rec.hasLocalLedger !== true) return null
  const rawChoices = Array.isArray(rec.choices)
    ? rec.choices.filter((c): c is LocalLedgerResolution => LOCAL_LEDGER_CHOICES.includes(c as LocalLedgerResolution))
    : []
  return {
    code: "LOCAL_LEDGER_CHOICE_REQUIRED", hasLocalLedger: true,
    workspacePath: typeof rec.workspacePath === "string" ? rec.workspacePath : undefined,
    detectedMarkers: Array.isArray(rec.detectedMarkers)
      ? rec.detectedMarkers.filter((m): m is string => typeof m === "string") : undefined,
    choices: rawChoices.length > 0 ? rawChoices : [...LOCAL_LEDGER_CHOICES],
    message: typeof rec.message === "string" ? rec.message : undefined,
  }
}

export class ProjectScopedDraftStore {
  private readonly drafts = new Map<string, Record<string, string>>()
  private readonly storage: StorageLike | null

  constructor(storage?: StorageLike | null) {
    this.storage = storage !== undefined ? storage : (typeof window !== "undefined" ? safeLocalStorage() : null)
    this.hydrate()
  }

  getDraft(scope: ProjectScopeTuple | string, draftKey = "default"): string {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    return this.drafts.get(key)?.[draftKey] ?? ""
  }

  setDraft(scope: ProjectScopeTuple | string, value: string, draftKey = "default"): void {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    this.drafts.set(key, { ...(this.drafts.get(key) ?? {}), [draftKey]: value })
    this.persist()
  }

  clearScope(scope: ProjectScopeTuple | string): void {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    if (this.drafts.delete(key)) this.persist()
  }

  private hydrate(): void {
    if (!this.storage) return
    try {
      const parsed = JSON.parse(this.storage.getItem(CENTER_DRAFTS_STORAGE_KEY) || "null") as Record<string, Record<string, string>> | null
      if (parsed && typeof parsed === "object") {
        for (const [k, v] of Object.entries(parsed)) {
          if (v && typeof v === "object") this.drafts.set(k, { ...v })
        }
      }
    } catch { /* ignore */ }
  }

  private persist(): void {
    if (!this.storage) return
    try {
      const out: Record<string, Record<string, string>> = {}
      for (const [k, v] of this.drafts.entries()) out[k] = v
      this.storage.setItem(CENTER_DRAFTS_STORAGE_KEY, JSON.stringify(out))
    } catch { /* ignore */ }
  }
}

export class CenterScopedBodyCache {
  private readonly store = new Map<string, Map<string, unknown[]>>()

  set<T>(scope: ProjectScopeTuple | string, bucket: string, items: ReadonlyArray<T>): number {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    const isRemote = key.startsWith("remote::")
    const filtered = items.filter((item) => !isRemote || !isPrivateWorkRecord(item as ScopedWorkCandidate))
    let buckets = this.store.get(key)
    if (!buckets) {
      buckets = new Map<string, unknown[]>()
      this.store.set(key, buckets)
    }
    buckets.set(bucket, [...filtered])
    return filtered.length
  }

  get<T>(scope: ProjectScopeTuple | string, bucket: string): T[] {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    return [...(this.store.get(key)?.get(bucket) ?? [])] as T[]
  }

  search<T extends Record<string, unknown>>(scope: ProjectScopeTuple | string, query: string, buckets?: string[]): T[] {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    const scopeBuckets = this.store.get(key)
    if (!scopeBuckets) return []
    const q = query.trim().toLowerCase()
    const hits: T[] = []
    for (const name of buckets?.length ? buckets : Array.from(scopeBuckets.keys())) {
      for (const raw of scopeBuckets.get(name) ?? []) {
        if (!q || JSON.stringify(raw).toLowerCase().includes(q)) hits.push(raw as T)
      }
    }
    return hits
  }

  purgeScope(scope: ProjectScopeTuple | string): { purgedCount: number; purgedScopes: string[] } {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    const buckets = this.store.get(key)
    if (!buckets) return { purgedCount: 0, purgedScopes: [] }
    let purgedCount = 0
    for (const list of buckets.values()) purgedCount += list.length
    this.store.delete(key)
    return { purgedCount, purgedScopes: [key] }
  }

  purgeProject(centerId: string, tenantId: string | null | undefined, projectId?: string | null): { purgedCount: number; purgedScopes: string[] } {
    const prefix = buildProjectPrefix(centerId, tenantId, projectId)
    let purgedCount = 0
    const purgedScopes: string[] = []
    for (const [key, buckets] of Array.from(this.store.entries())) {
      if (key.startsWith(prefix)) {
        for (const list of buckets.values()) purgedCount += list.length
        purgedScopes.push(key)
        this.store.delete(key)
      }
    }
    return { purgedCount, purgedScopes }
  }

  sizeForScope(scope: ProjectScopeTuple | string): number {
    const key = typeof scope === "string" ? scope : buildProjectScopeKey(scope)
    const buckets = this.store.get(key)
    if (!buckets) return 0
    let total = 0
    for (const list of buckets.values()) total += list.length
    return total
  }
}

export function purgeScopeOnAuthFailure(
  cache: CenterScopedBodyCache,
  scope: ProjectScopeTuple | string,
  error: unknown,
): { purged: boolean; purgedCount: number; purgedScopes: string[]; errorCode: string | null } {
  const errorCode = extractErrorCode(error)
  if (!isAuthRevocationError(error)) return { purged: false, purgedCount: 0, purgedScopes: [], errorCode }
  const exact = cache.purgeScope(scope)
  let total = exact.purgedCount
  const scopes = new Set<string>(exact.purgedScopes)
  if (typeof scope !== "string" && scope.centerId) {
    const byProject = cache.purgeProject(scope.centerId, scope.tenantId, scope.projectId)
    total += byProject.purgedCount
    for (const s of byProject.purgedScopes) scopes.add(s)
  }
  return { purged: true, purgedCount: total, purgedScopes: Array.from(scopes), errorCode }
}

export function resolveWorkspaceBinding(
  workspacePath: string | null | undefined,
  bindings?: ReadonlyArray<ProjectBindingEntry>,
): ProjectBindingEntry | null {
  if (!workspacePath || !bindings?.length) return null
  const norm = normalizeWorkspacePath(workspacePath)
  return bindings.find((b) => normalizeWorkspacePath(b.workspacePath) === norm) ?? null
}

export function isRemoteBoundWorkspace(
  workspace: { workspace?: string | null; sourceType?: string | null },
  bindings?: ReadonlyArray<ProjectBindingEntry>,
): boolean {
  const binding = resolveWorkspaceBinding(workspace.workspace, bindings)
  if (binding) return binding.authority === "REMOTE_CENTER_REQUIRED"
  const src = (workspace.sourceType || "").trim().toLowerCase()
  return src === "center" || src === "remote"
}

function safeLocalStorage(): StorageLike | null {
  try { return window.localStorage } catch { return null }
}
