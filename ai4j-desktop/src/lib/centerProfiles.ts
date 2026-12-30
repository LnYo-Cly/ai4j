import {
  DEFAULT_CENTER_BASE_PATH, normalizeBasePath, profileEndpoint, resolveCenterBaseUrl, type BrowserLocationLike,
} from "@/api/centerClient"
import type { CenterAuthPrincipal, CenterProfile } from "@/api/centerTypes"
import { httpGrant, retainHttpTrust, updateHttpSession } from "@/api/centerHttpTrust"
import { isDiscoveryOnlyHub } from "@/api/centerTransport"
import { centerSession } from "@/api/centerSessions"
import { isTauriRuntime } from "@/lib/tauriBridge"

export const CENTER_PROFILES_STORAGE_KEY = "ai4j:center:profiles:v1"
export const CENTER_ACTIVE_PROFILE_STORAGE_KEY = "ai4j:center:activeProfileId:v1"

const FORBIDDEN_CREDENTIAL_KEYS = new Set([
  "apikey", "openaiapikey", "anthropicapikey", "modelapikey", "providerapikey",
  "gittoken", "githubtoken", "gitpassword", "gitcredentials", "sshprivatekey", "password",
])

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
}

const trimStr = (value: unknown): string | undefined =>
  typeof value === "string" && value.trim() ? value.trim() : undefined

function resolveStore(storage?: StorageLike | null): StorageLike | null {
  if (storage !== undefined) return storage
  if (typeof window === "undefined") return null
  try {
    return window.localStorage
  } catch {
    return null
  }
}

export function sanitizeCenterProfileForStorage(raw: CenterProfile): CenterProfile {
  const clean: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(raw as unknown as Record<string, unknown>)) {
    if (!FORBIDDEN_CREDENTIAL_KEYS.has(k.toLowerCase().replace(/[_-\s]/g, ""))) clean[k] = v
  }
  const baseUrl = typeof clean.baseUrl === "string" ? clean.baseUrl.trim() : ""
  const httpTrusted = isDiscoveryOnlyHub(baseUrl) ? Boolean(clean.httpTrusted) : false
  if (isDiscoveryOnlyHub(baseUrl) && !httpTrusted) {
    delete clean.accessToken
    delete clean.principal
  }
  return {
    id: trimStr(clean.id) ?? `center-${Date.now()}`,
    name: trimStr(clean.name) ?? "Harness Center",
    baseUrl,
    basePath: normalizeBasePath(typeof clean.basePath === "string" ? clean.basePath : undefined),
    tenantId: trimStr(clean.tenantId),
    isSameOrigin: Boolean(clean.isSameOrigin || !baseUrl),
    providerId: typeof clean.providerId === "string" ? clean.providerId : undefined,
    httpTrusted: httpTrusted || undefined,
    principal: (clean.principal as CenterAuthPrincipal | null | undefined) ?? null,
    lastConnectedAt: typeof clean.lastConnectedAt === "number" ? clean.lastConnectedAt : undefined,
  }
}

function isDesktopShellLocation(loc?: BrowserLocationLike | null): boolean {
  const effectiveLoc = loc !== undefined ? loc : typeof window !== "undefined" ? window.location : null
  const proto = (effectiveLoc?.protocol || "").toLowerCase()
  const host = (effectiveLoc?.hostname || "").toLowerCase()
  const origin = (effectiveLoc?.origin || "").toLowerCase()
  if (
    proto === "tauri:" ||
    proto === "file:" ||
    proto === "asset:" ||
    host === "tauri.localhost" ||
    host.endsWith(".tauri.localhost") ||
    origin.includes("tauri.localhost")
  ) {
    return true
  }
  if (loc === undefined && isTauriRuntime()) {
    return true
  }
  return false
}

export function isStaleDesktopFakeProfile(profile: CenterProfile): boolean {
  if (!profile.isSameOrigin && profile.id !== "same-origin") return false
  const name = (profile.name || "").toLowerCase()
  const baseUrl = (profile.baseUrl || "").toLowerCase()
  return name.includes("tauri.localhost") || baseUrl.includes("tauri.localhost")
}

export function detectSameOriginCenterProfile(loc?: BrowserLocationLike | null): CenterProfile | null {
  if (isDesktopShellLocation(loc)) return null
  const resolved = resolveCenterBaseUrl("", DEFAULT_CENTER_BASE_PATH, loc)
  if (!resolved.isSameOrigin || !resolved.origin) return null
  return {
    id: "same-origin", name: `Web Hosted (${resolved.origin.replace(/^https?:\/\//i, "")})`,
    baseUrl: "", basePath: resolved.basePath, isSameOrigin: true,
  }
}

export function hasCenterAuth(profile: CenterProfile): boolean {
  const endpoint = profileEndpoint(profile)
  if (isDiscoveryOnlyHub(profile.baseUrl) && !httpGrant(endpoint)) return false
  if (profile.accessToken?.trim()) return true
  const status = centerSession(endpoint, profile.tenantId)
  return !!status && (!profile.principal || status.principalId === profile.principal.principalId)
}

export function withHttpSession(profile: CenterProfile): CenterProfile {
  if (!isDiscoveryOnlyHub(profile.baseUrl)) return profile
  const grant = httpGrant(profileEndpoint(profile))
  if (grant) {
    return {
      ...profile,
      httpTrusted: true,
      accessToken: grant.session?.accessToken ?? (profile.httpTrusted ? profile.accessToken : undefined),
      principal: grant.session?.principal ?? (profile.httpTrusted ? profile.principal : null),
      tenantId: grant.session?.tenantId ?? profile.tenantId,
    }
  }
  if (profile.httpTrusted) return profile
  return { ...profile, accessToken: undefined, principal: null }
}

export function loadCenterProfiles(
  storage?: StorageLike | null,
  loc?: BrowserLocationLike | null,
): { profiles: CenterProfile[]; activeProfileId: string } {
  const store = resolveStore(storage)
  let profiles: CenterProfile[] = []
  let activeProfileId = ""

  if (store) {
    try {
      const raw = store.getItem(CENTER_PROFILES_STORAGE_KEY)
      const parsed = raw ? JSON.parse(raw) : null
      if (Array.isArray(parsed)) {
        profiles = parsed
          .filter((p): p is CenterProfile => Boolean(p && typeof p === "object"))
          .map(sanitizeCenterProfileForStorage).map(withHttpSession)
          .filter((p) => !isStaleDesktopFakeProfile(p))
      }
      if (Array.isArray(parsed) && parsed.some(p => p?.accessToken)) {
        store.setItem(CENTER_PROFILES_STORAGE_KEY, JSON.stringify(profiles.map(sanitizeCenterProfileForStorage)))
      }
      activeProfileId = store.getItem(CENTER_ACTIVE_PROFILE_STORAGE_KEY) || ""
    } catch {
      // ignore corrupted storage
    }
  }

  const sameOrigin = detectSameOriginCenterProfile(loc)
  if (sameOrigin && !profiles.some((p) => p.id === "same-origin" || p.isSameOrigin)) profiles = [sameOrigin, ...profiles]
  if (profiles.length === 0) {
    profiles = [{
      id: "local-center", name: "Local Center (127.0.0.1:8080)",
      baseUrl: "http://127.0.0.1:8080", basePath: DEFAULT_CENTER_BASE_PATH, isSameOrigin: false,
    }]
  }
  if (!activeProfileId || !profiles.some((p) => p.id === activeProfileId)) activeProfileId = profiles[0].id
  return { profiles, activeProfileId }
}

export function saveCenterProfiles(profiles: CenterProfile[], activeProfileId: string, storage?: StorageLike | null): void {
  retainHttpTrust(profiles.map(profileEndpoint))
  const store = resolveStore(storage)
  if (!store) return
  try {
    store.setItem(CENTER_PROFILES_STORAGE_KEY, JSON.stringify(profiles.map(sanitizeCenterProfileForStorage)))
    store.setItem(CENTER_ACTIVE_PROFILE_STORAGE_KEY, activeProfileId)
  } catch {
    // ignore storage quota errors
  }
}

export function upsertCenterProfile(profiles: CenterProfile[], incoming: CenterProfile): CenterProfile[] {
  const existing = profiles.find((p) => p.id === incoming.id)
  const sameEndpoint = !existing || (existing.baseUrl === incoming.baseUrl && existing.basePath === incoming.basePath)
  const trustedGrant = sameEndpoint && isDiscoveryOnlyHub(incoming.baseUrl) && Boolean(httpGrant(profileEndpoint(incoming)))
  const clean = sanitizeCenterProfileForStorage(trustedGrant ? { ...incoming, httpTrusted: true } : incoming)
  if (!isDiscoveryOnlyHub(clean.baseUrl) || trustedGrant) clean.accessToken = incoming.accessToken
  const idx = profiles.findIndex((p) => p.id === clean.id)
  const previous = profiles[idx]
  if (previous && (previous.baseUrl !== clean.baseUrl || previous.basePath !== clean.basePath)) {
    clean.httpTrusted = undefined
    clean.accessToken = undefined
    clean.principal = null
  } else if (isDiscoveryOnlyHub(clean.baseUrl)) {
    updateHttpSession(profileEndpoint(clean), clean)
  }
  return idx < 0 ? [...profiles, clean] : profiles.map((p, i) => (i === idx ? clean : p))
}
