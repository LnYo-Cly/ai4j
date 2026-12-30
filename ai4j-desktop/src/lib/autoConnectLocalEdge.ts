import { hasCenterAuth } from "./centerProfiles"
import { DEFAULT_CENTER_BASE_PATH, HarnessCenterClient } from "@/api/centerClient"
import type { HttpTransport } from "@/api/http"
import { isDiscoveryOnlyHub } from "@/api/centerTransport"
import type { CenterProfile } from "@/api/centerTypes"

const EDGE_AUTO_DISABLED_PREFIX = "ai4j:center:edgeAutoDisabled:"
const DEFAULT_LOCAL_EDGE_TAGS = ["acp", "coding", "review"]
const inFlightByCenter = new Map<string, Promise<AutoEdgeConnectResult>>()

export function nextAvailableDesktopNodeId(existingNodes?: ReadonlyArray<{ nodeId?: string }>): string {
  const taken = new Set((existingNodes ?? []).map((n) => (n?.nodeId || "").trim().toLowerCase()).filter(Boolean))
  for (let i = 1; i <= 99; i += 1) {
    const candidate = `edge-desktop-${String(i).padStart(2, "0")}`
    if (!taken.has(candidate)) return candidate
  }
  return `edge-desktop-${Date.now().toString(36).slice(-4)}`
}

export interface AutoEdgeConnectResult {
  status: "already_connected" | "connected" | "skipped"
  nodeId?: string
}

interface EdgeStatusResponse {
  ok?: boolean
  fleetEdge?: {
    centers?: Record<string, { nodeId?: string; running?: boolean; halted?: boolean }>
  }
}

export function isLocalEdgeAutoConnectDisabled(centerId?: string | null): boolean {
  const id = (centerId || "").trim()
  if (!id || typeof window === "undefined") return false
  try {
    return window.localStorage.getItem(`${EDGE_AUTO_DISABLED_PREFIX}${id}`) === "1"
  } catch {
    return false
  }
}

export function setLocalEdgeAutoConnectDisabled(centerId: string, disabled: boolean): void {
  const id = (centerId || "").trim()
  if (!id || typeof window === "undefined") return
  try {
    if (disabled) window.localStorage.setItem(`${EDGE_AUTO_DISABLED_PREFIX}${id}`, "1")
    else window.localStorage.removeItem(`${EDGE_AUTO_DISABLED_PREFIX}${id}`)
  } catch {
    // ignore storage errors
  }
}

/**
 * Automatically enrolls, approves, and attaches the local Studio machine as a Fleet Edge node
 * right after signing into a remote Hub (or on startup when already signed in), unless the user
 * explicitly disconnected it or the local daemon already has a healthy runner for this center.
 */
export function ensureLocalEdgeConnected(input: {
  daemonClient?: Pick<HttpTransport, "request"> | null
  profile?: CenterProfile | null
  centerClient?: HarnessCenterClient | null
}): Promise<AutoEdgeConnectResult> {
  const { daemonClient, profile } = input
  if (!daemonClient || typeof daemonClient.request !== "function" || !profile?.id) {
    return Promise.resolve({ status: "skipped" })
  }
  const baseUrl = (profile.baseUrl || "").trim()
  const token = (profile.accessToken || "").trim()
  if (!hasCenterAuth(profile) || !/^https?:\/\//i.test(baseUrl) || (isDiscoveryOnlyHub(baseUrl) && !profile.httpTrusted)) {
    return Promise.resolve({ status: "skipped" })
  }
  if (isLocalEdgeAutoConnectDisabled(profile.id)) {
    return Promise.resolve({ status: "skipped" })
  }
  const existing = inFlightByCenter.get(profile.id)
  if (existing) return existing

  const run = (async (): Promise<AutoEdgeConnectResult> => {
    try {
      const edgeResp = await daemonClient.request<EdgeStatusResponse>("GET", "/harness/center/edge")
      if (!edgeResp || !edgeResp.fleetEdge) return { status: "skipped" }
      const current = edgeResp.fleetEdge.centers?.[profile.id]
      if (current?.running && !current?.halted) {
        return { status: "already_connected", nodeId: current.nodeId }
      }
      const client = input.centerClient ?? new HarnessCenterClient({
        profileId: profile.id,
        baseUrl,
        basePath: profile.basePath || DEFAULT_CENTER_BASE_PATH,
        accessToken: token,
        tenantId: profile.tenantId || profile.principal?.tenantId || "default",
      })
      const nodes = await client.listNodes().catch(() => [])
      const targetNodeId = nextAvailableDesktopNodeId(nodes)
      const invite = await client.issueNodeInvite({ preboundNodeId: targetNodeId, ttlMillis: 30 * 60_000 })
      if (!invite?.inviteCode) return { status: "skipped" }
      const resolvedNodeId = invite.nodeId || targetNodeId
      const enrolled = await client.enrollNode({
        inviteCode: invite.inviteCode,
        nodeId: resolvedNodeId,
        displayName: resolvedNodeId,
        tags: DEFAULT_LOCAL_EDGE_TAGS,
      })
      if (!enrolled) return { status: "skipped" }
      const approved = await client.approveNode(resolvedNodeId)
      if (!approved?.credentialToken) return { status: "skipped" }
      const finalNodeId = approved.node?.nodeId || resolvedNodeId
      await daemonClient.request("POST", "/harness/center/edge/attach", {
        centerId: profile.id,
        centerUrl: baseUrl,
        basePath: profile.basePath || DEFAULT_CENTER_BASE_PATH,
        tenantId: profile.tenantId || profile.principal?.tenantId || "default",
        nodeId: finalNodeId,
        displayName: finalNodeId,
        credentialToken: approved.credentialToken,
        tags: DEFAULT_LOCAL_EDGE_TAGS,
        useWorktree: true,
        autoAccept: true,
      })
      return { status: "connected", nodeId: finalNodeId }
    } catch {
      return { status: "skipped" }
    } finally {
      inFlightByCenter.delete(profile.id)
    }
  })()

  inFlightByCenter.set(profile.id, run)
  return run
}
