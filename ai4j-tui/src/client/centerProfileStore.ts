/**
 * Persistent multi-Center profile store (`~/.ai4j/center-profiles.json`) and
 * OpenTUI CLI argument parser (`--attach`, `--profile`, `--tenant`, `--token`, `--base-path`).
 *
 * Strictly enforces Zero-Credential Center rules: never writes model API keys,
 * Git tokens, or plaintext login passwords to disk.
 */

import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs"
import { homedir } from "node:os"
import { dirname, join, resolve } from "node:path"

export const DEFAULT_CENTER_BASE_PATH = "/api/harness"

const FORBIDDEN_KEYS = new Set([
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

export interface TuiCenterProfile {
  name: string
  url: string
  basePath: string
  tenantId?: string
  providerId?: string
  accessToken?: string
  principalId?: string
  displayName?: string
  roles?: string[]
  updatedAtEpochMs?: number
}

export interface TuiCenterProfilesFile {
  version: number
  activeProfile?: string
  profiles: TuiCenterProfile[]
}

export interface TuiLaunchFlags {
  demo: boolean
  stdio: boolean
  attachUrl?: string
  attachToken?: string
  profileName?: string
  tenantId?: string
  basePath?: string
  workspace: string
  jarPath?: string
  help: boolean
}

export function defaultCenterProfilesPath(): string {
  return join(homedir(), ".ai4j", "center-profiles.json")
}

export function normalizeCenterBasePath(raw?: string | null): string {
  const cleaned = (raw || DEFAULT_CENTER_BASE_PATH).trim().replace(/\/+$/, "")
  if (!cleaned) return DEFAULT_CENTER_BASE_PATH
  return cleaned.startsWith("/") ? cleaned : `/${cleaned}`
}

export function sanitizeTuiCenterProfile(raw: TuiCenterProfile): TuiCenterProfile {
  const clean: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(raw as unknown as Record<string, unknown>)) {
    const norm = k.toLowerCase().replace(/[_-\s]/g, "")
    if (FORBIDDEN_KEYS.has(norm)) continue
    clean[k] = v
  }
  const url = typeof clean.url === "string" ? clean.url.trim().replace(/\/+$/, "") : ""
  const name =
    typeof clean.name === "string" && clean.name.trim()
      ? clean.name.trim()
      : url.replace(/^https?:\/\//i, "") || "default"
  return {
    name,
    url,
    basePath: normalizeCenterBasePath(typeof clean.basePath === "string" ? clean.basePath : undefined),
    tenantId: typeof clean.tenantId === "string" && clean.tenantId.trim() ? clean.tenantId.trim() : undefined,
    providerId:
      typeof clean.providerId === "string" && clean.providerId.trim() ? clean.providerId.trim() : undefined,
    accessToken:
      typeof clean.accessToken === "string" && clean.accessToken.trim()
        ? clean.accessToken.trim()
        : undefined,
    principalId:
      typeof clean.principalId === "string" && clean.principalId.trim()
        ? clean.principalId.trim()
        : undefined,
    displayName:
      typeof clean.displayName === "string" && clean.displayName.trim()
        ? clean.displayName.trim()
        : undefined,
    roles: Array.isArray(clean.roles)
      ? clean.roles.filter((r): r is string => typeof r === "string")
      : undefined,
    updatedAtEpochMs:
      typeof clean.updatedAtEpochMs === "number" ? clean.updatedAtEpochMs : Date.now(),
  }
}

export function loadCenterProfilesFile(
  filePath: string = defaultCenterProfilesPath(),
): TuiCenterProfilesFile {
  if (!existsSync(filePath)) {
    return { version: 1, profiles: [] }
  }
  try {
    const raw = readFileSync(filePath, "utf8")
    const parsed = JSON.parse(raw) as Partial<TuiCenterProfilesFile>
    const profiles = Array.isArray(parsed.profiles)
      ? parsed.profiles
          .filter((p): p is TuiCenterProfile => Boolean(p && typeof p === "object"))
          .map(sanitizeTuiCenterProfile)
      : []
    return {
      version: 1,
      activeProfile: typeof parsed.activeProfile === "string" ? parsed.activeProfile : profiles[0]?.name,
      profiles,
    }
  } catch {
    return { version: 1, profiles: [] }
  }
}

export function saveCenterProfilesFile(
  data: TuiCenterProfilesFile,
  filePath: string = defaultCenterProfilesPath(),
): void {
  const dir = dirname(filePath)
  if (!existsSync(dir)) {
    mkdirSync(dir, { recursive: true })
  }
  const cleanPayload: TuiCenterProfilesFile = {
    version: 1,
    activeProfile: data.activeProfile,
    profiles: data.profiles.map(sanitizeTuiCenterProfile),
  }
  writeFileSync(filePath, JSON.stringify(cleanPayload, null, 2) + "\n", {
    encoding: "utf8",
    mode: 0o600,
  })
}

export function upsertCenterProfileInFile(
  profile: TuiCenterProfile,
  opts: { setActive?: boolean; filePath?: string } = {},
): TuiCenterProfilesFile {
  const filePath = opts.filePath ?? defaultCenterProfilesPath()
  const existing = loadCenterProfilesFile(filePath)
  const clean = sanitizeTuiCenterProfile(profile)
  const idx = existing.profiles.findIndex((p) => p.name.toLowerCase() === clean.name.toLowerCase())
  const nextProfiles = existing.profiles.slice()
  if (idx >= 0) {
    nextProfiles[idx] = { ...nextProfiles[idx], ...clean }
  } else {
    nextProfiles.push(clean)
  }
  const nextData: TuiCenterProfilesFile = {
    version: 1,
    activeProfile: opts.setActive !== false ? clean.name : existing.activeProfile || clean.name,
    profiles: nextProfiles,
  }
  saveCenterProfilesFile(nextData, filePath)
  return nextData
}

export function deleteCenterProfileInFile(
  name: string,
  filePath: string = defaultCenterProfilesPath(),
): TuiCenterProfilesFile {
  const existing = loadCenterProfilesFile(filePath)
  const remaining = existing.profiles.filter((p) => p.name.toLowerCase() !== name.toLowerCase())
  const activeProfile =
    existing.activeProfile && remaining.some((p) => p.name === existing.activeProfile)
      ? existing.activeProfile
      : remaining[0]?.name
  const next: TuiCenterProfilesFile = { version: 1, activeProfile, profiles: remaining }
  saveCenterProfilesFile(next, filePath)
  return next
}

/**
 * Parses OpenTUI CLI flags including `--attach`, `--profile`, `--tenant`, `--token`, `--base-path`.
 */
export function parseTuiLaunchArgs(
  argv: string[],
  env: Record<string, string | undefined> = process.env,
): TuiLaunchFlags {
  const flags: TuiLaunchFlags = {
    demo: false,
    stdio: false,
    workspace: process.cwd(),
    help: false,
  }
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === "--demo") flags.demo = true
    else if (arg === "--stdio") flags.stdio = true
    else if (arg === "-h" || arg === "--help") flags.help = true
    else if (arg === "--attach" && i + 1 < argv.length) flags.attachUrl = argv[++i]
    else if (arg.startsWith("--attach=")) flags.attachUrl = arg.slice("--attach=".length)
    else if (arg === "--token" && i + 1 < argv.length) flags.attachToken = argv[++i]
    else if (arg.startsWith("--token=")) flags.attachToken = arg.slice("--token=".length)
    else if ((arg === "--profile" || arg === "-p") && i + 1 < argv.length) flags.profileName = argv[++i]
    else if (arg.startsWith("--profile=")) flags.profileName = arg.slice("--profile=".length)
    else if ((arg === "--tenant" || arg === "-t") && i + 1 < argv.length) flags.tenantId = argv[++i]
    else if (arg.startsWith("--tenant=")) flags.tenantId = arg.slice("--tenant=".length)
    else if (arg === "--base-path" && i + 1 < argv.length) flags.basePath = argv[++i]
    else if (arg.startsWith("--base-path=")) flags.basePath = arg.slice("--base-path=".length)
    else if ((arg === "--workspace" || arg === "-w") && i + 1 < argv.length) flags.workspace = resolve(argv[++i])
    else if (arg.startsWith("--workspace=")) flags.workspace = resolve(arg.slice("--workspace=".length))
    else if (arg === "--jar" && i + 1 < argv.length) flags.jarPath = resolve(argv[++i])
  }

  if (!flags.attachUrl) flags.attachUrl = env.AI4J_CENTER_URL || env.AI4J_SERVER_URL
  if (!flags.attachToken) flags.attachToken = env.AI4J_CENTER_TOKEN || env.AI4J_SERVER_TOKEN
  if (!flags.profileName && env.AI4J_CENTER_PROFILE) flags.profileName = env.AI4J_CENTER_PROFILE
  if (!flags.tenantId && env.AI4J_CENTER_TENANT) flags.tenantId = env.AI4J_CENTER_TENANT
  return flags
}

/**
 * Resolves the effective Center Profile from CLI flags + `~/.ai4j/center-profiles.json`.
 */
export function resolveCenterProfileFromFlags(
  flags: TuiLaunchFlags,
  filePath: string = defaultCenterProfilesPath(),
): TuiCenterProfile | null {
  const store = loadCenterProfilesFile(filePath)
  const requestedName = flags.profileName?.trim()
  let base: TuiCenterProfile | undefined

  if (requestedName) {
    base = store.profiles.find((p) => p.name.toLowerCase() === requestedName.toLowerCase())
  } else if (store.activeProfile) {
    base = store.profiles.find((p) => p.name === store.activeProfile)
  }

  if (!base && !flags.attachUrl) {
    return null
  }

  const merged: TuiCenterProfile = sanitizeTuiCenterProfile({
    name: requestedName || base?.name || (flags.attachUrl ? "attached" : "default"),
    url: (flags.attachUrl || base?.url || "").trim().replace(/\/+$/, ""),
    basePath: normalizeCenterBasePath(flags.basePath || base?.basePath),
    tenantId: flags.tenantId || base?.tenantId,
    providerId: base?.providerId,
    accessToken: flags.attachToken || base?.accessToken,
    principalId: base?.principalId,
    displayName: base?.displayName,
    roles: base?.roles,
  })
  return merged.url ? merged : null
}
