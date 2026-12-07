/**
 * Pure domain persistence and step-by-step authentication helpers for
 * Next-Gen Preview Multi-Center management and per-project ledger bindings.
 *
 * Pure domain module: MUST NOT import `@/components/*` or `@/App`.
 */

import { DEFAULT_CENTER_BASE_PATH } from "@/api/centerClient"
import type {
  AuthCapabilityManifest,
  AuthMethodsDiscoveryResponse,
  CenterLoginPayload,
  CenterProfile,
} from "@/api/centerTypes"
import {
  type StorageLike,
  sanitizeCenterProfileForStorage,
} from "@/lib/centerProfiles"
import type { HarnessOverview } from "@/types"
import type { PreviewProjectRecord, ProjectLedgerMode } from "@/types/nextGenPreview"

export const NEXTGEN_REMOTE_CENTERS_KEY = "ai4j:nextgen:remote-centers:v1"
export const NEXTGEN_PROJECT_BINDINGS_KEY = "ai4j:nextgen:project-bindings:v1"

export interface ProjectLedgerBinding {
  mode: ProjectLedgerMode
  centerId?: string | null
  projectKey?: string
}

function defaultStorage(): StorageLike | null {
  if (typeof window === "undefined") return null
  try {
    return window.localStorage
  } catch {
    return null
  }
}

export function normalizeCenterUrl(raw: string): string {
  const trimmed = raw.trim().replace(/\/+$/, "")
  if (!trimmed) return ""
  if (/^https?:\/\//i.test(trimmed)) return trimmed
  return `https://${trimmed}`
}

export function inferCenterDisplayName(baseUrl: string): string {
  const clean = baseUrl.trim().replace(/^https?:\/\//i, "").replace(/\/.*$/, "")
  if (!clean) return "Harness Center"
  return clean
}

/**
 * Loads manually added remote centers. Defaults to an empty array because
 * the built-in Local Ledger is always available independently.
 */
export function loadRemoteCenters(storage?: StorageLike | null): CenterProfile[] {
  const store = storage !== undefined ? storage : defaultStorage()
  if (!store) return []
  try {
    const raw = store.getItem(NEXTGEN_REMOTE_CENTERS_KEY)
    if (!raw) return []
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed
      .filter((item): item is CenterProfile => Boolean(item && typeof item === "object"))
      .map(sanitizeCenterProfileForStorage)
  } catch {
    return []
  }
}

export function saveRemoteCenters(
  centers: CenterProfile[],
  storage?: StorageLike | null,
): void {
  const store = storage !== undefined ? storage : defaultStorage()
  if (!store) return
  try {
    const sanitized = centers.map(sanitizeCenterProfileForStorage)
    store.setItem(NEXTGEN_REMOTE_CENTERS_KEY, JSON.stringify(sanitized))
  } catch {
    // ignore storage quota errors
  }
}

export function upsertRemoteCenter(
  centers: CenterProfile[],
  incoming: CenterProfile,
): CenterProfile[] {
  const clean = sanitizeCenterProfileForStorage({
    ...incoming,
    basePath: incoming.basePath || DEFAULT_CENTER_BASE_PATH,
    isSameOrigin: false,
  })
  const idx = centers.findIndex(
    (c) =>
      c.id === clean.id ||
      (c.baseUrl && clean.baseUrl && c.baseUrl.toLowerCase() === clean.baseUrl.toLowerCase()),
  )
  if (idx < 0) return [...centers, clean]
  const next = centers.slice()
  next[idx] = { ...next[idx], ...clean }
  return next
}

export function removeRemoteCenter(
  centers: CenterProfile[],
  centerId: string,
): CenterProfile[] {
  return centers.filter((c) => c.id !== centerId)
}

export function loadProjectLedgerBindings(
  storage?: StorageLike | null,
): Record<string, ProjectLedgerBinding> {
  const store = storage !== undefined ? storage : defaultStorage()
  if (!store) return {}
  try {
    const raw = store.getItem(NEXTGEN_PROJECT_BINDINGS_KEY)
    if (!raw) return {}
    const parsed = JSON.parse(raw)
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {}
    const out: Record<string, ProjectLedgerBinding> = {}
    for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
      if (!v || typeof v !== "object") continue
      const rec = v as Record<string, unknown>
      const mode = rec.mode
      if (mode === "none" || mode === "local" || mode === "remote") {
        out[k] = {
          mode,
          centerId: typeof rec.centerId === "string" ? rec.centerId : null,
          projectKey: typeof rec.projectKey === "string" ? rec.projectKey : undefined,
        }
      }
    }
    return out
  } catch {
    return {}
  }
}

export function saveProjectLedgerBindings(
  bindings: Record<string, ProjectLedgerBinding>,
  storage?: StorageLike | null,
): void {
  const store = storage !== undefined ? storage : defaultStorage()
  if (!store) return
  try {
    store.setItem(NEXTGEN_PROJECT_BINDINGS_KEY, JSON.stringify(bindings))
  } catch {
    // ignore storage quota errors
  }
}

export function hasLiveLedgerRecords(overview: HarnessOverview | null | undefined): boolean {
  if (!overview) return false
  if (overview.ledgerBackend === "ha-cli") return true
  return (
    (overview.tasks?.length ?? 0) > 0 ||
    (overview.works?.length ?? 0) > 0 ||
    (overview.decisions?.length ?? 0) > 0 ||
    (overview.facts?.length ?? 0) > 0
  )
}

export function resolveProjectLedgerMode(
  project: PreviewProjectRecord | null | undefined,
  binding: ProjectLedgerBinding | null | undefined,
  overview: HarnessOverview | null | undefined,
): ProjectLedgerMode {
  if (!project) return "local"
  if (binding) return binding.mode
  if (project.sync.ledgerMode) return project.sync.ledgerMode
  if (project.sync.mode === "company_hub") return "remote"
  if (project.live) {
    return hasLiveLedgerRecords(overview) ? "local" : "none"
  }
  return "local"
}

export type WizardAuthField = "tenantId" | "username" | "password" | "token"

/**
 * Returns ONLY the exact input fields required by the detected server auth method,
 * enforcing action-driven progressive disclosure (never dumping all auth permutations).
 */
export function resolveWizardAuthFields(
  manifest: AuthCapabilityManifest | null | undefined,
  opts?: { manualToken?: boolean },
): WizardAuthField[] {
  if (!manifest) return []
  if (manifest.authMode === "LOCAL_SINGLE_OWNER") return []
  if (manifest.authMode === "OIDC_SSO") {
    return opts?.manualToken ? ["token"] : []
  }
  if (manifest.authMode === "NODE_TOKEN") {
    return ["token"]
  }
  if (manifest.authMode === "PASSWORD_TOKEN") {
    const fields: WizardAuthField[] = []
    if (manifest.multiTenantSupported) fields.push("tenantId")
    const declared = manifest.loginFields ?? []
    if (declared.length > 0) {
      for (const f of declared) {
        if (f === "tenantId" && !fields.includes("tenantId")) fields.push("tenantId")
        else if (f === "username" && !fields.includes("username")) fields.push("username")
        else if (f === "password" && !fields.includes("password")) fields.push("password")
        else if (f === "token" && !fields.includes("token")) fields.push("token")
      }
      return fields
    }
    fields.push("username", "password")
    return fields
  }
  return ["token"]
}

export function pickPrimaryAuthManifest(
  discovery: AuthMethodsDiscoveryResponse | null | undefined,
  preferredProviderId?: string | null,
): AuthCapabilityManifest | null {
  const methods = discovery?.methods ?? []
  if (methods.length === 0) return null
  if (preferredProviderId) {
    const exact = methods.find((m) => m.providerId === preferredProviderId)
    if (exact) return exact
  }
  return (
    methods.find((m) => m.authMode === "OIDC_SSO") ??
    methods.find((m) => m.authMode === "PASSWORD_TOKEN") ??
    methods.find((m) => m.authMode === "LOCAL_SINGLE_OWNER") ??
    methods[0]
  )
}

export function buildWizardLoginPayload(
  manifest: AuthCapabilityManifest,
  values: Partial<Record<WizardAuthField, string>>,
): CenterLoginPayload {
  const payload: CenterLoginPayload = {
    providerId: manifest.providerId,
  }
  if (manifest.authMode === "LOCAL_SINGLE_OWNER") {
    payload.type = "LOCAL"
  } else if (manifest.authMode === "OIDC_SSO") {
    payload.type = values.token?.trim() ? "OIDC_JWT" : "CUSTOM"
  } else if (manifest.authMode === "NODE_TOKEN") {
    payload.type = "NODE_TOKEN"
  } else {
    payload.type = values.username?.trim() ? "PASSWORD" : "BEARER_TOKEN"
  }
  if (values.tenantId?.trim()) payload.tenantId = values.tenantId.trim()
  if (values.username?.trim()) payload.username = values.username.trim()
  if (values.password?.trim()) payload.password = values.password.trim()
  if (values.token?.trim()) payload.token = values.token.trim()
  return payload
}
