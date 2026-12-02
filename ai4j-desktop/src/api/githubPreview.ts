import type { DesktopDaemonClient } from "@/api/client"
import {
  buildGitHubWebUrl,
  gitHubRefCacheKey,
  type GitHubRefDescriptor,
  type GitHubRefPreview,
  type GitHubWorkspaceRepo,
} from "@/lib/githubRefs"

interface WorkspaceContextResponse {
  found?: boolean
  owner?: string | null
  repo?: string | null
  fullName?: string | null
}

interface CacheRecord<T> {
  value: T
  expiresAt: number
}

const PREVIEW_SUCCESS_TTL_MS = 5 * 60 * 1000
const PREVIEW_FAILURE_TTL_MS = 60 * 1000
const CONTEXT_TTL_MS = 2 * 60 * 1000
const MAX_EAGER_PREFETCHES = 16
const MAX_CONCURRENT_EAGER = 3

const previewCache = new Map<string, CacheRecord<GitHubRefPreview>>()
const previewInFlight = new Map<string, Promise<GitHubRefPreview>>()
const contextCache = new Map<string, CacheRecord<GitHubWorkspaceRepo | null>>()
const contextInFlight = new Map<string, Promise<GitHubWorkspaceRepo | null>>()
const eagerBudgetKeys = new Set<string>()

let activeEagerCount = 0
const eagerQueue: Array<() => void> = []

function pumpEagerQueue() {
  while (activeEagerCount < MAX_CONCURRENT_EAGER && eagerQueue.length > 0) {
    const next = eagerQueue.shift()
    if (next) next()
  }
}

function makeCacheScope(client: DesktopDaemonClient): string {
  return client.getTarget().baseUrl
}

function makePreviewKey(client: DesktopDaemonClient, ref: GitHubRefDescriptor): string {
  return `${makeCacheScope(client)}|${gitHubRefCacheKey(ref)}`
}

export function getCachedGitHubRefPreview(
  client: DesktopDaemonClient | null,
  ref: GitHubRefDescriptor,
): GitHubRefPreview | null {
  if (!client) return null
  const hit = previewCache.get(makePreviewKey(client, ref))
  if (!hit || hit.expiresAt <= Date.now()) return null
  return hit.value
}

export async function fetchGitHubWorkspaceContext(
  client: DesktopDaemonClient,
  workspaceOverride?: string | null,
): Promise<GitHubWorkspaceRepo | null> {
  const ws = workspaceOverride ?? client.getWorkspace() ?? ""
  const key = `${makeCacheScope(client)}|${ws.toLowerCase()}`
  const hit = contextCache.get(key)
  if (hit && hit.expiresAt > Date.now()) {
    return hit.value
  }
  const existing = contextInFlight.get(key)
  if (existing) return existing

  const promise = (async () => {
    try {
      const qs = ws ? `?workspace=${encodeURIComponent(ws)}` : ""
      const res = await client.request<WorkspaceContextResponse>("GET", `/github/context${qs}`)
      const repo: GitHubWorkspaceRepo | null =
        res && res.found && res.owner && res.repo
          ? {
              owner: res.owner,
              repo: res.repo,
              fullName: res.fullName || `${res.owner}/${res.repo}`,
            }
          : null
      contextCache.set(key, { value: repo, expiresAt: Date.now() + CONTEXT_TTL_MS })
      return repo
    } catch {
      contextCache.set(key, { value: null, expiresAt: Date.now() + PREVIEW_FAILURE_TTL_MS })
      return null
    } finally {
      contextInFlight.delete(key)
    }
  })()

  contextInFlight.set(key, promise)
  return promise
}

function buildFallbackPreview(ref: GitHubRefDescriptor, error = "unavailable"): GitHubRefPreview {
  const effectiveKind = ref.kind === "issue" ? "issue" : "pull"
  return {
    found: false,
    kind: effectiveKind,
    owner: ref.owner,
    repo: ref.repo,
    fullName: ref.fullName,
    number: ref.number,
    url: ref.url || buildGitHubWebUrl(ref.owner, ref.repo, effectiveKind, ref.number),
    error,
  }
}

export async function fetchGitHubRefPreview(
  client: DesktopDaemonClient,
  ref: GitHubRefDescriptor,
  opts?: { eager?: boolean },
): Promise<GitHubRefPreview | null> {
  const key = makePreviewKey(client, ref)
  const hit = previewCache.get(key)
  if (hit && hit.expiresAt > Date.now()) {
    return hit.value
  }
  const existing = previewInFlight.get(key)
  if (existing) return existing

  if (opts?.eager) {
    if (!eagerBudgetKeys.has(key) && eagerBudgetKeys.size >= MAX_EAGER_PREFETCHES) {
      return null
    }
    eagerBudgetKeys.add(key)
  }

  const runFetch = async (): Promise<GitHubRefPreview> => {
    try {
      const qs = new URLSearchParams({
        owner: ref.owner,
        repo: ref.repo,
        number: String(ref.number),
        kind: ref.kind,
      }).toString()
      const res = await client.request<GitHubRefPreview>("GET", `/github/preview?${qs}`)
      const normalized: GitHubRefPreview =
        res && typeof res === "object"
          ? {
              ...buildFallbackPreview(ref),
              ...res,
              url: res.url || ref.url,
            }
          : buildFallbackPreview(ref)
      const ttl = normalized.found ? PREVIEW_SUCCESS_TTL_MS : PREVIEW_FAILURE_TTL_MS
      previewCache.set(key, { value: normalized, expiresAt: Date.now() + ttl })
      return normalized
    } catch {
      const fallback = buildFallbackPreview(ref)
      previewCache.set(key, { value: fallback, expiresAt: Date.now() + PREVIEW_FAILURE_TTL_MS })
      return fallback
    } finally {
      previewInFlight.delete(key)
    }
  }

  const promise = opts?.eager
    ? new Promise<GitHubRefPreview>((resolve) => {
        const start = () => {
          activeEagerCount++
          void runFetch()
            .then(resolve)
            .finally(() => {
              activeEagerCount = Math.max(0, activeEagerCount - 1)
              pumpEagerQueue()
            })
        }
        if (activeEagerCount < MAX_CONCURRENT_EAGER) {
          start()
        } else {
          eagerQueue.push(start)
        }
      })
    : runFetch()

  previewInFlight.set(key, promise)
  return promise
}

export function clearGitHubPreviewCache() {
  previewCache.clear()
  previewInFlight.clear()
  contextCache.clear()
  contextInFlight.clear()
  eagerBudgetKeys.clear()
}
