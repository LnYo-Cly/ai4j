import { resolveCenterBaseUrl } from "@/api/centerClient"
import { centerFetch } from "@/api/centerTransport"

export interface AuthorizedProjectInfo {
  projectId: string
  gitRemotes?: string[]
  defaultBranch?: string
  localRemoteUrl?: string
  localPath?: string
}

export interface InviteErrorPayload {
  ok?: boolean
  errorCode: string
  message?: string
  nextStep?: string
}

export interface InviteProbeResponse {
  ok: boolean
  inviteId?: string
  centerUrl?: string
  loopbackWarning?: boolean
  fingerprint?: string
  inviteKind?: string
  authorizedProjects?: AuthorizedProjectInfo[]
  expiresAtEpochMs?: number
  errorCode?: string
  message?: string
  nextStep?: string
}

export interface InviteConsumeRequest {
  inviteToken: string
  tenantId?: string
  deviceLabel?: string
}

export interface InviteConsumeResponse {
  ok: boolean
  consumed?: boolean
  inviteId?: string
  centerUrl?: string
  inviteKind?: string
  authorizedProjects?: AuthorizedProjectInfo[]
  errorCode?: string
  message?: string
  nextStep?: string
}

export interface ParsedInviteInput {
  baseUrl: string
  token: string
}

const stripTrailingSlash = (value: string): string => value.trim().replace(/\/+$/, "")

/**
 * Accepts either a full invite link (`<hub>/?invite=<token>&hub=<url>`, `<hub>/join?invite=<token>`,
 * or `#invite=<token>`) or a bare invite token. Returns the hub base URL plus the raw token.
 */
export function parseInviteInput(raw: string, fallbackBaseUrl?: string): ParsedInviteInput {
  const input = (raw || "").trim()
  const fallback = fallbackBaseUrl ? stripTrailingSlash(fallbackBaseUrl) : ""
  if (!input) return { baseUrl: fallback, token: "" }

  const parseQuery = (query: string): { token: string; hub: string } => {
    const params = new URLSearchParams(query)
    return {
      token: (params.get("invite") || params.get("inviteToken") || params.get("token") || "").trim(),
      hub: (params.get("hub") || params.get("center") || "").trim(),
    }
  }

  if (/^https?:\/\//i.test(input)) {
    try {
      const url = new URL(input)
      const fromSearch = parseQuery(url.search.replace(/^\?/, ""))
      const fromHash = url.hash.includes("=") ? parseQuery(url.hash.replace(/^#/, "")) : { token: "", hub: "" }
      const token = fromSearch.token || fromHash.token
      const hub = fromSearch.hub || fromHash.hub
      const baseCandidate = hub || `${url.protocol}//${url.host}`
      return { baseUrl: stripTrailingSlash(baseCandidate), token }
    } catch {
      return { baseUrl: fallback, token: input }
    }
  }

  if (input.includes("invite=") || input.includes("?")) {
    const query = input.includes("?") ? input.slice(input.indexOf("?") + 1) : input
    const parsed = parseQuery(query.split("#")[0])
    if (parsed.token) return { baseUrl: parsed.hub ? stripTrailingSlash(parsed.hub) : fallback, token: parsed.token }
  }

  return { baseUrl: fallback, token: input }
}

async function postJson<T>(baseUrl: string, action: "probe" | "consume", body: unknown, fetchImpl?: typeof fetch): Promise<T> {
  const endpoint = resolveCenterBaseUrl(baseUrl)
  const url = `${endpoint.apiBaseUrl}/invites/${action}`
  const doFetch = fetchImpl ?? centerFetch(() => endpoint)
  let res: Response
  try {
    res = await doFetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify(body),
    })
  } catch (err) {
    return {
      ok: false,
      errorCode: "CENTER_UNREACHABLE",
      message: err instanceof Error ? err.message : String(err),
      nextStep: "Verify the Hub URL is reachable from this device, or use a LAN/Mesh address.",
    } as unknown as T
  }
  let parsed: unknown = null
  try {
    const text = await res.text()
    parsed = text ? JSON.parse(text) : {}
  } catch {
    parsed = {}
  }
  return (parsed && typeof parsed === "object" ? parsed : {}) as T
}

export function probeCenterInvite(
  baseUrl: string,
  token: string,
  fetchImpl?: typeof fetch,
): Promise<InviteProbeResponse> {
  return postJson<InviteProbeResponse>(baseUrl, "probe", { inviteToken: token }, fetchImpl)
}

export function consumeCenterInvite(
  baseUrl: string,
  req: InviteConsumeRequest,
  fetchImpl?: typeof fetch,
): Promise<InviteConsumeResponse> {
  const body: Record<string, unknown> = { inviteToken: req.inviteToken }
  if (req.tenantId) body.tenantId = req.tenantId
  if (req.deviceLabel) body.deviceLabel = req.deviceLabel
  return postJson<InviteConsumeResponse>(baseUrl, "consume", body, fetchImpl)
}

/**
 * Normalizes HTTPS/SSH git remote URLs to a canonical `host/org/repo` identity so that
 * `https://github.com/org/repo.git`, `git@github.com:org/repo.git` and
 * `ssh://git@github.com/org/repo.git` all compare equal.
 */
export function normalizeGitRemoteIdentity(url: string): string | null {
  const raw = (url || "").trim()
  if (!raw) return null
  let host = ""
  let path = ""
  const scpLike = /^(?:[^@/\s]+@)?([^:/\s]+):(.+)$/.exec(raw)
  if (!/^[a-z][a-z0-9+.-]*:\/\//i.test(raw) && scpLike) {
    host = scpLike[1]
    path = scpLike[2]
  } else {
    try {
      const parsed = new URL(raw)
      host = parsed.hostname
      path = parsed.pathname
    } catch {
      return null
    }
  }
  host = host.toLowerCase().replace(/^ssh\./, "").replace(/^www\./, "")
  path = path.replace(/\\/g, "/").replace(/^\/+/, "").replace(/\/+$/, "").replace(/\.git$/i, "")
  if (!host || !path) return null
  return `${host}/${path.toLowerCase()}`
}

export function remotesMatchRepository(localUrl: string, expectedUrl: string): boolean {
  const local = normalizeGitRemoteIdentity(localUrl)
  const expected = normalizeGitRemoteIdentity(expectedUrl)
  if (!local || !expected) return false
  return local === expected
}
