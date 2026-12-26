import { Cpu, Plug, Unplug } from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type {
  CenterNodeApproveResponse, CenterNodeEnrollPayload, CenterNodeInviteResponse, CenterFleetNodeRecord,
} from "@/api/centerTypes"
import type { MeshHttpTransport } from "@/services/meshClient"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface LocalEdgeTargetCenter {
  id: string
  baseUrl: string
  basePath?: string
  tenantId?: string
}

interface EdgeCenterStatus {
  nodeId?: string
  running?: boolean
  halted?: boolean
  lastError?: string | null
  lastExecutionError?: string | null
  claimedCount?: number
  completedCount?: number
}

interface EdgeStatusResponse {
  ok?: boolean
  fleetEdge?: {
    centers?: Record<string, EdgeCenterStatus>
  }
}

export function nextAvailableDesktopNodeId(existingNodes?: ReadonlyArray<{ nodeId?: string }>): string {
  const taken = new Set((existingNodes ?? []).map((n) => (n?.nodeId || "").trim().toLowerCase()).filter(Boolean))
  for (let i = 1; i <= 99; i += 1) {
    const candidate = `edge-desktop-${String(i).padStart(2, "0")}`
    if (!taken.has(candidate)) return candidate
  }
  return `edge-desktop-${Date.now().toString(36).slice(-4)}`
}

export function LocalEdgeConnectCard({
  transport, center, existingNodes, onIssueInvite, onEnrollNode, onApproveNode, onRefreshNodes, onToast,
}: {
  transport: MeshHttpTransport
  center: LocalEdgeTargetCenter
  existingNodes?: ReadonlyArray<Pick<CenterFleetNodeRecord, "nodeId">>
  onIssueInvite: (opts: { preboundNodeId?: string; ttlMillis?: number }) => Promise<CenterNodeInviteResponse | null>
  onEnrollNode?: (payload: CenterNodeEnrollPayload) => Promise<CenterFleetNodeRecord | null>
  onApproveNode: (nodeId: string) => Promise<CenterNodeApproveResponse | null>
  onRefreshNodes: () => Promise<void> | void
  onToast: (msg: string) => void
}) {
  const { t } = useTranslation()
  const [nodeId, setNodeId] = useState(() => nextAvailableDesktopNodeId(existingNodes))
  const userEditedNodeIdRef = useRef(false)
  const [tagsText, setTagsText] = useState("acp, coding, review")
  const [busy, setBusy] = useState(false)
  const [status, setStatus] = useState<EdgeCenterStatus | null>(null)
  const [error, setError] = useState("")

  useEffect(() => {
    if (!userEditedNodeIdRef.current) {
      setNodeId(nextAvailableDesktopNodeId(existingNodes))
    }
  }, [existingNodes])

  const loadStatus = useCallback(async () => {
    try {
      const res = await transport.request<EdgeStatusResponse>("GET", "/harness/center/edge")
      const centers = res?.fleetEdge?.centers ?? {}
      const matched = centers[center.id] ?? Object.values(centers).find((c) => Boolean(c?.running)) ?? null
      setStatus(matched)
    } catch {
      setStatus(null)
    }
  }, [transport, center.id])

  useEffect(() => { void loadStatus() }, [loadStatus])

  const handleAttach = async () => {
    if (!onEnrollNode || !center.baseUrl.trim()) return
    const targetNodeId = nodeId.trim() || `edge-desktop-${Date.now().toString(36).slice(-4)}`
    const tags = tagsText.split(/[,，\s]+/).map((s) => s.trim()).filter(Boolean)
    setBusy(true)
    setError("")
    try {
      const invite = await onIssueInvite({ preboundNodeId: targetNodeId, ttlMillis: 30 * 60_000 })
      if (!invite?.inviteCode) throw new Error("INVITE_FAILED")
      const resolvedNodeId = invite.nodeId || targetNodeId
      const enrolled = await onEnrollNode({
        inviteCode: invite.inviteCode,
        nodeId: resolvedNodeId,
        displayName: resolvedNodeId,
        tags,
      })
      if (!enrolled) throw new Error("ENROLL_FAILED")
      const approved = await onApproveNode(resolvedNodeId)
      if (!approved?.credentialToken) throw new Error("APPROVE_FAILED")
      await transport.request("POST", "/harness/center/edge/attach", {
        centerId: center.id,
        centerUrl: center.baseUrl,
        basePath: center.basePath || "/api/harness",
        tenantId: center.tenantId || "default",
        nodeId: approved.node.nodeId || resolvedNodeId,
        displayName: resolvedNodeId,
        credentialToken: approved.credentialToken,
        tags,
        useWorktree: true,
        autoAccept: true,
      })
      await loadStatus()
      await onRefreshNodes()
      onToast(t("center.fleet.localEdgeAttachedToast", { nodeId: approved.node.nodeId || resolvedNodeId }))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(false)
    }
  }

  const handleDetach = async () => {
    setBusy(true)
    setError("")
    try {
      await transport.request("POST", "/harness/center/edge/detach", { centerId: center.id })
      await loadStatus()
      onToast(t("center.fleet.localEdgeDetachedToast"))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(false)
    }
  }

  const running = Boolean(status?.running && !status?.halted)

  return (
    <div data-testid="center-fleet-local-edge-card" className={`${CP_CARD_CLASS} space-y-3 p-5`}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Cpu className="h-4 w-4 text-[var(--ai4j-accent)]" />
          <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("center.fleet.localEdgeTitle")}</h3>
          {running && (
            <Badge variant="emerald" data-testid="center-fleet-local-edge-status">
              {status?.nodeId || nodeId}
            </Badge>
          )}
        </div>
        {running ? (
          <Button size="sm" variant="outline" data-testid="center-fleet-detach-local-btn" disabled={busy} onClick={() => void handleDetach()}>
            <Unplug className="h-3.5 w-3.5" />
            <span>{t("center.fleet.localEdgeDetachBtn")}</span>
          </Button>
        ) : (
          <Button size="sm" variant="primary" data-testid="center-fleet-attach-local-btn" disabled={busy || !onEnrollNode || !center.baseUrl.trim()} onClick={() => void handleAttach()}>
            <Plug className="h-3.5 w-3.5" />
            <span>{busy ? t("center.fleet.localEdgeAttaching") : t("center.fleet.localEdgeAttachBtn")}</span>
          </Button>
        )}
      </div>
      {!running && (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <Input
            data-testid="center-fleet-local-node-id"
            value={nodeId}
            onChange={(e) => {
              userEditedNodeIdRef.current = true
              setNodeId(e.target.value)
            }}
            placeholder="edge-desktop-01"
            className="h-8 font-mono text-xs"
          />
          <Input data-testid="center-fleet-local-node-tags" value={tagsText} onChange={(e) => setTagsText(e.target.value)} placeholder="acp, coding, review" className="h-8 font-mono text-xs" />
        </div>
      )}
      {(status?.lastExecutionError || status?.lastError) && (
        <p className="truncate font-mono text-[11px] text-amber-600 dark:text-amber-400" title={status?.lastExecutionError || status?.lastError || undefined}>
          {status?.lastExecutionError || status?.lastError}
        </p>
      )}
      {error && <p role="alert" className="text-xs text-[var(--ai4j-danger)]">{error}</p>}
    </div>
  )
}
