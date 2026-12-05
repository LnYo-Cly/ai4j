/**
 * Multi-Profile persistence and Zero-Credential sanitization for AI4J Harness Center.
 *
 * Pure domain module: MUST NOT import `@/components/*` or `@/App`.
 */

import {
  type BrowserLocationLike,
  DEFAULT_CENTER_BASE_PATH,
  normalizeBasePath,
  resolveCenterBaseUrl,
} from "@/api/centerClient"
import type { CenterAuthPrincipal, CenterProfile } from "@/api/centerTypes"

export const CENTER_PROFILES_STORAGE_KEY = "ai4j:center:profiles:v1"
export const CENTER_ACTIVE_PROFILE_STORAGE_KEY = "ai4j:center:activeProfileId:v1"

const FORBIDDEN_CREDENTIAL_KEYS = new Set([
  "apikey",
  "openaiapikey",
  "anthropicapikey",
  "modelapikey",
  "providerapikey",
  "gittoken",
  "githubtoken",
  "gitpassword",
  "gitcredentials",
  "sshprivatekey",
  "password",
])

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
}

/**
 * Strips any forbidden model API keys, Git credentials, or raw passwords so Center profiles
 * strictly uphold the Zero-Credential Center invariant.
 */
export function sanitizeCenterProfileForStorage(raw: CenterProfile): CenterProfile {
  const clean: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(raw as unknown as Record<string, unknown>)) {
    const normalized = k.toLowerCase().replace(/[_-\s]/g, "")
    if (FORBIDDEN_CREDENTIAL_KEYS.has(normalized)) continue
    clean[k] = v
  }
  const baseUrl = typeof clean.baseUrl === "string" ? clean.baseUrl.trim() : ""
  const basePath = normalizeBasePath(typeof clean.basePath === "string" ? clean.basePath : undefined)
  return {
    id: typeof clean.id === "string" && clean.id.trim() ? clean.id.trim() : `center-${Date.now()}`,
    name: typeof clean.name === "string" && clean.name.trim() ? clean.name.trim() : "Harness Center",
    baseUrl,
    basePath,
    tenantId: typeof clean.tenantId === "string" && clean.tenantId.trim() ? clean.tenantId.trim() : undefined,
    isSameOrigin: Boolean(clean.isSameOrigin || !baseUrl),
    providerId: typeof clean.providerId === "string" ? clean.providerId : undefined,
    accessToken: typeof clean.accessToken === "string" ? clean.accessToken : undefined,
    principal: (clean.principal as CenterAuthPrincipal | null | undefined) ?? null,
    lastConnectedAt: typeof clean.lastConnectedAt === "number" ? clean.lastConnectedAt : undefined,
  }
}

export function detectSameOriginCenterProfile(loc?: BrowserLocationLike | null): CenterProfile | null {
  const resolved = resolveCenterBaseUrl("", DEFAULT_CENTER_BASE_PATH, loc)
  if (!resolved.isSameOrigin || !resolved.origin) return null
  return {
    id: "same-origin",
    name: `Web Hosted (${resolved.origin.replace(/^https?:\/\//i, "")})`,
    baseUrl: "",
    basePath: resolved.basePath,
    isSameOrigin: true,
  }
}

export function loadCenterProfiles(
  storage?: StorageLike | null,
  loc?: BrowserLocationLike | null,
): { profiles: CenterProfile[]; activeProfileId: string } {
  const store = storage !== undefined ? storage : getDefaultStorage()
  let profiles: CenterProfile[] = []
  let activeProfileId = ""

  if (store) {
    try {
      const raw = store.getItem(CENTER_PROFILES_STORAGE_KEY)
      if (raw) {
        const parsed = JSON.parse(raw)
        if (Array.isArray(parsed)) {
          profiles = parsed
            .filter((p): p is CenterProfile => Boolean(p && typeof p === "object"))
            .map(sanitizeCenterProfileForStorage)
        }
      }
      activeProfileId = store.getItem(CENTER_ACTIVE_PROFILE_STORAGE_KEY) || ""
    } catch {
      // ignore corrupted storage
    }
  }

  const sameOrigin = detectSameOriginCenterProfile(loc)
  if (sameOrigin && !profiles.some((p) => p.id === "same-origin" || p.isSameOrigin)) {
    profiles = [sameOrigin, ...profiles]
  }
  if (profiles.length === 0) {
    profiles = [
      {
        id: "local-center",
        name: "Local Center (127.0.0.1:8080)",
        baseUrl: "http://127.0.0.1:8080",
        basePath: DEFAULT_CENTER_BASE_PATH,
        isSameOrigin: false,
      },
    ]
  }
  if (!activeProfileId || !profiles.some((p) => p.id === activeProfileId)) {
    activeProfileId = profiles[0].id
  }
  return { profiles, activeProfileId }
}

export function saveCenterProfiles(
  profiles: CenterProfile[],
  activeProfileId: string,
  storage?: StorageLike | null,
): void {
  const store = storage !== undefined ? storage : getDefaultStorage()
  if (!store) return
  try {
    const sanitized = profiles.map(sanitizeCenterProfileForStorage)
    store.setItem(CENTER_PROFILES_STORAGE_KEY, JSON.stringify(sanitized))
    store.setItem(CENTER_ACTIVE_PROFILE_STORAGE_KEY, activeProfileId)
  } catch {
    // ignore storage quota errors
  }
}

export function upsertCenterProfile(
  profiles: CenterProfile[],
  incoming: CenterProfile,
): CenterProfile[] {
  const clean = sanitizeCenterProfileForStorage(incoming)
  const idx = profiles.findIndex((p) => p.id === clean.id)
  if (idx < 0) return [...profiles, clean]
  const next = profiles.slice()
  next[idx] = clean
  return next
}

function getDefaultStorage(): StorageLike | null {
  if (typeof window === "undefined") return null
  try {
    return window.localStorage
  } catch {
    return null
  }
}
