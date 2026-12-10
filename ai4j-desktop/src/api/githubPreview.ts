import type { DesktopDaemonClient } from "@/api/client"
import {
  buildGitHubWebUrl,
  gitHubRefCacheKey,
  type GitHubRefDescriptor,
  type GitHubRefPreview,
  type GitHubWorkspaceRepo,
} from "@/lib/githubRefs"
import { buildQuery } from "./http"

interface WorkspaceContextResponse { found?: boolean; owner?: string | null; repo?: string | null; fullName?: string | null }
interface CacheRecord<T> { value: T; expiresAt: number }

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
const eagerQueue: Array<() => void> = []
let activeEagerCount = 0

function pumpEagerQueue() {
  while (activeEagerCount < MAX_CONCURRENT_EAGER && eagerQueue.length > 0) eagerQueue.shift()?.()
}

const makePreviewKey = (client: DesktopDaemonClient, ref: GitHubRefDescriptor) =>
  `${client.getTarget().baseUrl}|${gitHubRefCacheKey(ref)}`

function cachedRequest<T>(
  cache: Map<string, CacheRecord<T>>,
  inFlight: Map<string, Promise<T>>,
  key: string,
  loader: () => Promise<{ value: T; ttlMs: number }>,
  schedule?: (run: () => Promise<T>) => Promise<T>,
): Promise<T> {
  const hit = cache.get(key)
  if (hit && hit.expiresAt > Date.now()) return Promise.resolve(hit.value)
  const existing = inFlight.get(key)
  if (existing) return existing
  const run = async (): Promise<T> => {
    try {
      const { value, ttlMs } = await loader()
      cache.set(key, { value, expiresAt: Date.now() + ttlMs })
      return value
    } finally {
      inFlight.delete(key)
    }
  }
  const promise = schedule ? schedule(run) : run()
  inFlight.set(key, promise)
  return promise
}

export function getCachedGitHubRefPreview(client: DesktopDaemonClient | null, ref: GitHubRefDescriptor): GitHubRefPreview | null {
  if (!client) return null
  const hit = previewCache.get(makePreviewKey(client, ref))
  return hit && hit.expiresAt > Date.now() ? hit.value : null
}

export function fetchGitHubWorkspaceContext(
  client: DesktopDaemonClient,
  workspaceOverride?: string | null,
): Promise<GitHubWorkspaceRepo | null> {
  const ws = workspaceOverride ?? client.getWorkspace() ?? ""
  const key = `${client.getTarget().baseUrl}|${ws.toLowerCase()}`
  return cachedRequest(contextCache, contextInFlight, key, async () => {
    try {
      const res = await client.request<WorkspaceContextResponse>("GET", `/github/context${buildQuery({ workspace: ws || undefined })}`)
      const value = res?.found && res.owner && res.repo ? { owner: res.owner, repo: res.repo, fullName: res.fullName || `${res.owner}/${res.repo}` } : null
      return { value, ttlMs: CONTEXT_TTL_MS }
    } catch {
      return { value: null, ttlMs: PREVIEW_FAILURE_TTL_MS }
    }
  })
}

function buildFallbackPreview(ref: GitHubRefDescriptor, error = "unavailable"): GitHubRefPreview {
  const kind = ref.kind === "issue" ? "issue" : "pull"
  return { found: false, kind, owner: ref.owner, repo: ref.repo, fullName: ref.fullName, number: ref.number, url: ref.url || buildGitHubWebUrl(ref.owner, ref.repo, kind, ref.number), error }
}

export async function fetchGitHubRefPreview(
  client: DesktopDaemonClient,
  ref: GitHubRefDescriptor,
  opts?: { eager?: boolean },
): Promise<GitHubRefPreview | null> {
  const key = makePreviewKey(client, ref)
  const hit = previewCache.get(key)
  if (hit && hit.expiresAt > Date.now()) return hit.value
  if (previewInFlight.has(key)) return previewInFlight.get(key)!
  if (opts?.eager) {
    if (!eagerBudgetKeys.has(key) && eagerBudgetKeys.size >= MAX_EAGER_PREFETCHES) return null
    eagerBudgetKeys.add(key)
  }

  const scheduleEager = (run: () => Promise<GitHubRefPreview>) =>
    new Promise<GitHubRefPreview>((resolve) => {
      const start = () => {
        activeEagerCount++
        void run().then(resolve).finally(() => {
          activeEagerCount = Math.max(0, activeEagerCount - 1)
          pumpEagerQueue()
        })
      }
      if (activeEagerCount < MAX_CONCURRENT_EAGER) start()
      else eagerQueue.push(start)
    })

  return cachedRequest(
    previewCache,
    previewInFlight,
    key,
    async () => {
      try {
        const qs = buildQuery({ owner: ref.owner, repo: ref.repo, number: ref.number, kind: ref.kind })
        const res = await client.request<GitHubRefPreview>("GET", `/github/preview${qs}`)
        const value: GitHubRefPreview = res && typeof res === "object" ? { ...buildFallbackPreview(ref), ...res, url: res.url || ref.url } : buildFallbackPreview(ref)
        return { value, ttlMs: value.found ? PREVIEW_SUCCESS_TTL_MS : PREVIEW_FAILURE_TTL_MS }
      } catch {
        return { value: buildFallbackPreview(ref), ttlMs: PREVIEW_FAILURE_TTL_MS }
      }
    },
    opts?.eager ? scheduleEager : undefined,
  )
}

export function clearGitHubPreviewCache() {
  previewCache.clear()
  previewInFlight.clear()
  contextCache.clear()
  contextInFlight.clear()
  eagerBudgetKeys.clear()
}
