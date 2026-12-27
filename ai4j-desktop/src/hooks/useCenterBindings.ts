import { useCallback, useEffect, useState } from "react"
import type { HttpTransport } from "@/api/http"
import { isDiscoveryOnlyHub } from "@/api/centerTransport"
import { rehydrateSavedHttpTrusts } from "@/hooks/useCenterHttpTrust"
import {
  createProjectBindingEntry,
  type CenterConnectivityStatus,
  type ProjectBindingEntry,
} from "@/lib/centerIsolation"
import { loadCenterProfiles } from "@/lib/centerProfiles"
import { ensureLocalEdgeConnected } from "@/lib/autoConnectLocalEdge"
import { syncHubSessionToDaemon } from "@/lib/transparentHubLedger"

export const CENTER_BINDINGS_UPDATED_EVENT = "ai4j:center-bindings-updated"

export function emitCenterBindingsUpdated(): void {
  if (typeof window === "undefined") return
  try {
    window.dispatchEvent(new CustomEvent(CENTER_BINDINGS_UPDATED_EVENT))
  } catch {
    // ignore non-browser env
  }
}

interface DaemonBindingPayload {
  bindings?: Array<{
    scopeKey?: string
    centerId?: string
    centerName?: string
    centerUrl?: string
    tenantId?: string
    projectId?: string
    workspacePath?: string
    authority?: string
    localLedgerResolution?: string
    migrationStatus?: string
    allowedRepoRemotes?: string[]
    repoFingerprint?: string
    centerReachable?: boolean
  }>
  connectivity?: Record<string, { reachable?: boolean; centerId?: string }>
}

export function parseDaemonBindingsResponse(raw: DaemonBindingPayload | null | undefined): {
  bindings: ProjectBindingEntry[]
  connectivity: Record<string, CenterConnectivityStatus>
} {
  const connectivity: Record<string, CenterConnectivityStatus> = {}
  if (raw?.connectivity && typeof raw.connectivity === "object") {
    for (const [cid, st] of Object.entries(raw.connectivity)) {
      if (st && typeof st.reachable === "boolean") {
        connectivity[cid] = st.reachable ? "connected" : "disconnected"
      }
    }
  }
  const bindings: ProjectBindingEntry[] = []
  for (const item of Array.isArray(raw?.bindings) ? raw.bindings : []) {
    if (!item?.workspacePath) continue
    const entry = createProjectBindingEntry({
      centerId: item.centerId,
      centerName: item.centerName || item.centerId,
      centerUrl: item.centerUrl,
      tenantId: item.tenantId,
      projectId: item.projectId,
      workspacePath: item.workspacePath,
      migrationStatus: item.migrationStatus,
    })
    if (item.scopeKey) entry.scopeKey = item.scopeKey
    if (item.authority === "LOCAL_PERSONAL" || item.authority === "REMOTE_CENTER_REQUIRED") {
      entry.authority = item.authority
    }
    bindings.push(entry)
    if (item.centerId && typeof item.centerReachable === "boolean" && !connectivity[item.centerId]) {
      connectivity[item.centerId] = item.centerReachable ? "connected" : "disconnected"
    }
  }
  return { bindings, connectivity }
}

export function useCenterBindings(options: {
  daemonClient?: HttpTransport | null
  workspacesCount?: number
  overrideBindings?: ProjectBindingEntry[]
  overrideConnectivity?: Record<string, CenterConnectivityStatus>
}): {
  projectBindings: ProjectBindingEntry[]
  centerConnectivity: Record<string, CenterConnectivityStatus>
} {
  const { daemonClient, workspacesCount = 0, overrideBindings, overrideConnectivity } = options
  const shouldFetch = Boolean(daemonClient) && (overrideBindings === undefined || overrideConnectivity === undefined)
  const [fetched, setFetched] = useState<{
    bindings: ProjectBindingEntry[]
    connectivity: Record<string, CenterConnectivityStatus>
  }>({ bindings: [], connectivity: {} })

  const refresh = useCallback(async () => {
    if (!daemonClient || !shouldFetch) return
    let boundCenterIds = new Set<string>()
    try {
      const resp = await daemonClient.request<DaemonBindingPayload>("GET", "/harness/center/bindings")
      const parsed = parseDaemonBindingsResponse(resp)
      setFetched(parsed)
      boundCenterIds = new Set(parsed.bindings.map((b) => b.centerId).filter((id): id is string => Boolean(id)))
    } catch {
      // daemon may be offline or mock without binding endpoint
    }
    void rehydrateSavedHttpTrusts().finally(() => {
      try {
        for (const profile of loadCenterProfiles().profiles) {
          if (!profile.accessToken?.trim()) continue
          if (isDiscoveryOnlyHub(profile.baseUrl) && !profile.httpTrusted) continue
          syncHubSessionToDaemon(daemonClient, profile)
          if (boundCenterIds.has(profile.id)) {
            void ensureLocalEdgeConnected({ daemonClient, profile })
          }
        }
      } catch {
        // ignore storage errors in non-browser tests
      }
    })
  }, [daemonClient, shouldFetch])

  useEffect(() => {
    if (!shouldFetch) return
    void refresh()
  }, [shouldFetch, workspacesCount, refresh])

  useEffect(() => {
    if (!shouldFetch || typeof window === "undefined") return
    const onUpdated = () => { void refresh() }
    window.addEventListener(CENTER_BINDINGS_UPDATED_EVENT, onUpdated)
    return () => window.removeEventListener(CENTER_BINDINGS_UPDATED_EVENT, onUpdated)
  }, [shouldFetch, refresh])

  return {
    projectBindings: overrideBindings ?? fetched.bindings,
    centerConnectivity: overrideConnectivity ?? fetched.connectivity,
  }
}
