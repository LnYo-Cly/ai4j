import type { HttpTransport } from "./http"
import type { CenterProfile } from "./centerTypes"
import type { ResolvedCenterEndpoint } from "./centerClient"
import { httpGrant } from "./centerHttpTrust"

type Status = {
  centerId: string; baseUrl: string; basePath: string; tenantId: string
  authenticated: boolean; principalId?: string; updatedAtEpochMs: number; expiresAtEpochMs?: number
}
type Session = Status & { daemon: HttpTransport }
const path = "/harness/center/session"
const sessions = new Map<string, Session>()
const deleting = new Set<string>()
const expiryTimers = new Map<string, ReturnType<typeof setTimeout>>()
let revision = 0
const listeners = new Set<() => void>()
export const sessionRevision = () => revision
export function subscribeSessions(listener: () => void) {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}
function changed() {
  revision++
  for (const fn of listeners) fn()
}

function install(daemon: HttpTransport, status: Status) {
  const current = sessions.get(status.centerId)
  if (current?.daemon === daemon && current.updatedAtEpochMs === status.updatedAtEpochMs) return
  const id = status.centerId
  const session = { ...status, daemon }
  sessions.set(id, session)
  clearTimeout(expiryTimers.get(id))
  const expires = status.expiresAtEpochMs
  if (expires) {
    const expire = () => {
      if (sessions.get(id) !== session) return
      const remaining = expires - Date.now()
      if (remaining > 0) {
        expiryTimers.set(id, setTimeout(expire, Math.min(remaining, 2_147_483_647)))
        return
      }
      forget(id)
      // GET lets the daemon purge expired records without deleting a newer login.
      void daemon.request("GET", path).catch(() => undefined)
    }
    expire()
    if (!sessions.has(id)) return
  }
  changed()
}

function forget(id: string) {
  clearTimeout(expiryTimers.get(id))
  expiryTimers.delete(id)
  if (sessions.delete(id)) changed()
}

export async function restoreCenterSessions(daemon: HttpTransport) {
  const before = revision
  const { sessions: saved } = await daemon.request<{ sessions: Record<string, Status> }>("GET", path)
  if (!saved || before !== revision) return
  for (const id of sessions.keys()) if (!saved[id]?.authenticated) forget(id)
  for (const status of Object.values(saved)) if (status.authenticated && !deleting.has(status.centerId)) install(daemon, status)
}

export function centerSession(endpoint: ResolvedCenterEndpoint, tenantId?: string) {
  const s = endpoint.profileId && sessions.get(endpoint.profileId)
  if (!s || !tenantId || s.tenantId !== tenantId || s.baseUrl !== endpoint.origin || s.basePath !== endpoint.basePath
    || (s.expiresAtEpochMs && s.expiresAtEpochMs <= Date.now())) return
  return s
}

export async function clearCenterSession(daemon: HttpTransport | null | undefined, id: string) {
  if (!id) return
  const target = daemon ?? sessions.get(id)?.daemon
  deleting.add(id)
  revision++
  forget(id)
  try {
    if (target) await target.request("DELETE", path, { centerId: id })
  } finally {
    deleting.delete(id)
    revision++
  }
}

export async function persistCenterSession(daemon: HttpTransport | null | undefined, profile: CenterProfile,
  endpoint: ResolvedCenterEndpoint, expiresAtEpochMs?: number): Promise<CenterProfile> {
  if (!daemon || !profile.accessToken || !profile.baseUrl || profile.isSameOrigin) return profile
  const { session } = await daemon.request<{ session: Status }>("POST", path, {
    centerId: profile.id, baseUrl: endpoint.origin, basePath: endpoint.basePath,
    tenantId: profile.tenantId || profile.principal?.tenantId || "default",
    accessToken: profile.accessToken, principalId: profile.principal?.principalId,
    expiresAtEpochMs: expiresAtEpochMs ?? profile.principal?.expiresAtEpochMs,
  })
  if (!session?.authenticated) throw new Error("HUB_AUTH_REQUIRED")
  install(daemon, session)
  return { ...profile, accessToken: undefined }
}

type Reply = { status: number; body: string; binary: boolean; headers: Record<string, string> }

export async function requestThroughCenterSession(s: Session, endpoint: ResolvedCenterEndpoint,
  route: string, method: string, headers: Headers, init: RequestInit): Promise<Response> {
  const { centerId, baseUrl, basePath, tenantId } = s
  init.signal?.throwIfAborted()
  const reply = await s.daemon.request<Reply>("POST", path + "/request", {
    centerId, baseUrl, basePath, tenantId, path: route, method, body: init.body,
    idempotencyKey: headers.get("idempotency-key"), protocolVersion: headers.get("x-ai4j-protocol-version"),
  }, { signal: init.signal ?? undefined }).catch((err) => {
    if (err?.status === 401 && sessions.get(centerId) === s) forget(centerId)
    throw err
  })
  if (sessions.get(centerId) !== s || (endpoint.httpGeneration !== undefined &&
    endpoint.httpGeneration !== httpGrant(endpoint)?.generation)) throw new Error("HUB_AUTH_REQUIRED")
  if (reply.status === 401) forget(centerId)
  const body = reply.binary ? Uint8Array.from(atob(reply.body), c => c.charCodeAt(0)) : reply.body
  return new Response([204, 205, 304].includes(reply.status) ? null : body, { status: reply.status, headers: reply.headers })
}
