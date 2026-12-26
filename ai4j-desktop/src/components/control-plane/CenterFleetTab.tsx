import { AlertTriangle, ArrowUpRight, CheckCircle2, Cpu, KeyRound, PauseCircle, PlusCircle, RefreshCw, ShieldAlert, ShieldOff } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterFleetNodeRecord, CenterNodeApproveResponse, CenterNodeEnrollPayload, CenterNodeInviteResponse } from "@/api/centerTypes"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { LocalEdgeConnectCard, type LocalEdgeTargetCenter } from "@/components/control-plane/LocalEdgeConnectCard"
import { CollaborationTopologyView, type CollaborationTopologyInput } from "@/components/center/CollaborationTopologyView"
import { AlertBanner, badgeFromMap, CopyActionButton, DashedEmpty, useClipboardCopy } from "@/components/control-plane/centerPrimitives"
import { CompactModal, CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { MeshHttpTransport } from "@/services/meshClient"

export interface CenterFleetTabProps {
  nodes: CenterFleetNodeRecord[], busyAction: string | null, meshTransport?: MeshHttpTransport, activeCenter?: LocalEdgeTargetCenter, hideLocalMesh?: boolean, hideInnerRefresh?: boolean
  onRefreshNodes: () => Promise<void> | void
  onIssueInvite: (opts: { preboundNodeId?: string, ttlMillis?: number }) => Promise<CenterNodeInviteResponse | null>
  onEnrollNode?: (payload: CenterNodeEnrollPayload) => Promise<CenterFleetNodeRecord | null>
  onApproveNode: (nodeId: string) => Promise<CenterNodeApproveResponse | null>
  onDrainNode: (nodeId: string, reason?: string) => Promise<void>, onRevokeNode: (nodeId: string, reason?: string) => Promise<void>
  onOpenNodeWorkbench?: (node: CenterFleetNodeRecord) => void
  topologyData?: CollaborationTopologyInput
  onSteerTask?: (nodeId: string, taskId: string) => void
  onCancelTask?: (nodeId: string, taskId: string) => void
  onTakeoverTask?: (nodeId: string, taskId: string) => void
  onToast: (msg: string) => void
}

type FleetViewMode = "list" | "topology"

function deriveTopologyFromNodes(nodes: CenterFleetNodeRecord[]): CollaborationTopologyInput {
  return {
    nodes: nodes.map((node) => {
      const status = (node.status || "").toUpperCase()
      const active = node.activeExecutions ?? 0
      const heartbeatAgeMs = node.lastHeartbeatEpochMs ? Math.max(0, Date.now() - node.lastHeartbeatEpochMs) : null
      return {
        nodeId: node.nodeId,
        displayName: node.displayName || node.nodeId,
        status: status !== "ACTIVE" ? "offline" : active > 0 ? "busy" : "online",
        latencyMs: heartbeatAgeMs,
        runningForMs: active > 0 ? heartbeatAgeMs : 0,
        idleForMs: active === 0 ? heartbeatAgeMs : 0,
        activeWorkers: active,
      }
    }),
  }
}

type NodeStatusFilter = "ALL" | "PENDING_APPROVAL" | "ACTIVE" | "DRAINING" | "REVOKED"
const NODE_BADGE = { ACTIVE: "emerald", PENDING_APPROVAL: "amber", INVITED: "amber", DRAINING: "blue", REVOKED: "rose", UNREGISTERED: "rose" } as const
const FILTERS: ReadonlyArray<[NodeStatusFilter, string]> = [
  ["ALL", "center.fleet.allStatus"], ["PENDING_APPROVAL", "center.fleet.pendingStatus"],
  ["ACTIVE", "center.fleet.activeStatus"], ["DRAINING", "center.fleet.drainingStatus"], ["REVOKED", "center.fleet.revokedStatus"],
]

export function CenterFleetTab({
  nodes, busyAction, meshTransport, activeCenter, hideLocalMesh = false, hideInnerRefresh = false,
  onRefreshNodes, onIssueInvite, onEnrollNode, onApproveNode, onDrainNode, onRevokeNode, onOpenNodeWorkbench,
  topologyData, onSteerTask, onCancelTask, onTakeoverTask, onToast,
}: CenterFleetTabProps) {
  const { t } = useTranslation()
  const [viewMode, setViewMode] = useState<FleetViewMode>("list")
  const [statusFilter, setStatusFilter] = useState<NodeStatusFilter>("ALL")
  const [inviteForm, setInviteForm] = useState({ nodeId: "", ttl: "30" })
  const [enrollForm, setEnrollForm] = useState({ inviteCode: "", nodeId: "", displayName: "", tags: "" })
  const [latestInvite, setLatestInvite] = useState<CenterNodeInviteResponse | null>(null)
  const [latestApproval, setLatestApproval] = useState<CenterNodeApproveResponse | null>(null)
  const [confirm, setConfirm] = useState<{ kind: "drain" | "revoke", nodeId: string, reason: string } | null>(null)
  const { copiedKey, copy } = useClipboardCopy(onToast, t("common.copied"))

  const filteredNodes = useMemo(
    () => (statusFilter === "ALL" ? nodes : nodes.filter((n) => (n.status || "").toUpperCase() === statusFilter)),
    [nodes, statusFilter],
  )

  const handleIssueInvite = async () => {
    const mins = Number(inviteForm.ttl)
    const res = await onIssueInvite({ preboundNodeId: inviteForm.nodeId.trim() || undefined, ttlMillis: Number.isFinite(mins) && mins > 0 ? Math.round(mins * 60_000) : undefined })
    if (res) {
      setLatestInvite(res)
      setInviteForm((f) => ({ ...f, nodeId: "" }))
    }
  }
  const handleEnrollNode = async () => {
    if (!onEnrollNode || !enrollForm.inviteCode.trim()) return
    const tags = enrollForm.tags.split(/[,，\s]+/).map((s) => s.trim()).filter(Boolean)
    const res = await onEnrollNode({
      inviteCode: enrollForm.inviteCode.trim(),
      nodeId: enrollForm.nodeId.trim() || undefined,
      displayName: enrollForm.displayName.trim() || undefined,
      tags: tags.length > 0 ? tags : undefined,
    })
    if (res) {
      setEnrollForm({ inviteCode: "", nodeId: "", displayName: "", tags: "" })
    }
  }
  const handleApprove = async (nodeId: string) => {
    const res = await onApproveNode(nodeId)
    if (res) setLatestApproval(res)
  }
  const handleConfirm = async () => {
    if (!confirm) return
    const reason = confirm.reason.trim() || undefined
    if (confirm.kind === "drain") await onDrainNode(confirm.nodeId, reason)
    else await onRevokeNode(confirm.nodeId, reason)
    setConfirm(null)
  }

  const secrets = [
    latestInvite?.inviteCode && { key: "invite", title: latestInvite.nodeId, value: latestInvite.inviteCode, tone: "amber" as const },
    latestApproval?.credentialToken && { key: "approval", title: `${t("center.fleet.approvedTokenTitle")} ${latestApproval.node.nodeId}`, value: latestApproval.credentialToken, tone: "emerald" as const },
  ].filter(Boolean) as Array<{ key: string, title: string, value: string, tone: "amber" | "emerald" }>

  return (
    <div data-testid="center-fleet-tab" className="min-h-0 flex-1 overflow-y-auto p-5">
      <div className="mx-auto w-full max-w-5xl space-y-5">
      <div
        data-testid="center-fleet-separation-notice"
        className="flex items-center gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5 text-xs text-[var(--ai4j-text-secondary)]"
      >
        <Cpu className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
        <span>{t("centerW08.fleet.separationNotice")}</span>
      </div>
      {!hideLocalMesh && meshTransport && activeCenter && (
        <LocalEdgeConnectCard
          transport={meshTransport} center={activeCenter} existingNodes={nodes}
          onIssueInvite={onIssueInvite} onEnrollNode={onEnrollNode} onApproveNode={onApproveNode}
          onRefreshNodes={onRefreshNodes} onToast={onToast}
        />
      )}
      {!hideLocalMesh && <CenterMeshCard transport={meshTransport} onToast={onToast} />}

      <div className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/85 p-5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("center.fleet.issueInviteTitle")}</h3>
          {!hideInnerRefresh && (
            <Button size="sm" variant="ghost" onClick={() => void onRefreshNodes()}><RefreshCw className="h-3.5 w-3.5" /><span>{t("common.refresh")}</span></Button>
          )}
        </div>
        <div className="mt-3 flex flex-wrap items-end gap-3">
          <div className="min-w-[200px] flex-1 space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("center.fleet.preboundNodeLabel")}</label>
            <Input value={inviteForm.nodeId} onChange={(e) => setInviteForm((f) => ({ ...f, nodeId: e.target.value }))} placeholder={t("center.fleet.preboundNodePlaceholder")} className="h-8 bg-[var(--ai4j-surface-elevated)] font-mono text-xs" />
          </div>
          <div className="w-28 space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("center.fleet.ttlMinutesLabel")}</label>
            <Input type="number" min={1} max={1440} value={inviteForm.ttl} onChange={(e) => setInviteForm((f) => ({ ...f, ttl: e.target.value }))} className="h-8 w-full bg-[var(--ai4j-surface-elevated)] font-mono tabular-nums text-xs" />
          </div>
          <Button size="sm" variant="primary" disabled={busyAction === "issue-invite"} onClick={() => void handleIssueInvite()}><KeyRound className="h-3.5 w-3.5" /><span>{busyAction === "issue-invite" ? t("center.fleet.issuingInvite") : t("center.fleet.issueInviteBtn")}</span></Button>
        </div>
        {secrets.map((sec) => (
          <AlertBanner key={sec.key} tone={sec.tone} className="mt-3 p-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 font-semibold">{sec.tone === "amber" ? <AlertTriangle className="h-4 w-4" /> : <CheckCircle2 className="h-4 w-4" />}<span>{sec.title}</span></div>
              <CopyActionButton copied={copiedKey === sec.key} label={t("common.copy")} copiedLabel={t("common.copied")} onClick={() => void copy(sec.key, sec.value)} />
            </div>
            <div className="mt-1.5 select-all break-all rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 font-mono text-[12px] text-[var(--ai4j-text-primary)]">{sec.value}</div>
            <p className="mt-1.5 text-[12px] opacity-85">{t("center.fleet.oneTimeSecretWarning")}</p>
          </AlertBanner>
        ))}
      </div>

      {onEnrollNode && (
        <div data-testid="center-fleet-enroll-card" className={`${CP_CARD_CLASS} space-y-4 p-5`}>
          <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("centerW08.fleet.enrollTitle")}</h3>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div className="space-y-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.fleet.inviteCodePlaceholder")}</label>
              <Input data-testid="center-fleet-enroll-code" value={enrollForm.inviteCode} onChange={(e) => setEnrollForm((f) => ({ ...f, inviteCode: e.target.value }))} placeholder="inv_..." className="h-8 font-mono text-xs" />
            </div>
            <div className="space-y-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.fleet.enrollNodeIdPlaceholder")}</label>
              <Input data-testid="center-fleet-enroll-node-id" value={enrollForm.nodeId} onChange={(e) => setEnrollForm((f) => ({ ...f, nodeId: e.target.value }))} placeholder="edge-mac-01" className="h-8 font-mono text-xs" />
            </div>
            <div className="space-y-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.fleet.enrollDisplayNamePlaceholder")}</label>
              <Input data-testid="center-fleet-enroll-display-name" value={enrollForm.displayName} onChange={(e) => setEnrollForm((f) => ({ ...f, displayName: e.target.value }))} placeholder="MacBook Pro" className="h-8 text-xs" />
            </div>
            <div className="space-y-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.fleet.enrollTagsPlaceholder")}</label>
              <Input data-testid="center-fleet-enroll-tags" value={enrollForm.tags} onChange={(e) => setEnrollForm((f) => ({ ...f, tags: e.target.value }))} placeholder="java, gpu, macos" className="h-8 font-mono text-xs" />
            </div>
          </div>
          <div className="flex justify-end">
            <Button size="sm" variant="outline" data-testid="center-fleet-enroll-submit" disabled={!enrollForm.inviteCode.trim() || busyAction === "enroll-node"} onClick={() => void handleEnrollNode()}>
              <PlusCircle className="h-3.5 w-3.5" aria-hidden="true" />
              <span>{busyAction === "enroll-node" ? t("centerW08.fleet.enrolling") : t("centerW08.fleet.enrollBtn")}</span>
            </Button>
          </div>
        </div>
      )}

      <div className="space-y-3">
        <div className="max-w-full overflow-x-auto [scrollbar-width:none]">
          <SegmentedControl<FleetViewMode>
            value={viewMode}
            onValueChange={setViewMode}
            options={[
              { value: "list", label: t("collabTopology.viewList"), testId: "fleet-view-list-btn" },
              { value: "topology", label: t("collabTopology.viewTopology"), testId: "fleet-view-topology-btn" },
            ]}
          />
        </div>
        {viewMode === "topology" && (
          <CollaborationTopologyView
            data={topologyData ?? deriveTopologyFromNodes(nodes)}
            busy={busyAction === "refresh-nodes"}
            onRefresh={() => void onRefreshNodes()}
            onSteerTask={onSteerTask}
            onCancelTask={onCancelTask}
            onTakeoverTask={onTakeoverTask}
          />
        )}
        {viewMode === "list" && (
        <div className="max-w-full overflow-x-auto [scrollbar-width:none]">
          <SegmentedControl<NodeStatusFilter> value={statusFilter} onValueChange={setStatusFilter} options={FILTERS.map(([value, key]) => ({ value, label: t(key), count: value === "ALL" ? nodes.length : nodes.filter((n) => n.status === value).length }))} />
        </div>
        )}
        {viewMode === "list" && (filteredNodes.length === 0 ? <DashedEmpty className="rounded-[var(--ai4j-radius-lg)] p-8 text-[12px]">{t("center.fleet.noNodes")}</DashedEmpty> : (
          <div className="grid grid-cols-1 gap-3 lg:grid-cols-2">
            {filteredNodes.map((node) => {
              const status = (node.status || "").toUpperCase()
              return (
                <div key={node.nodeId} data-testid={`center-fleet-node-${node.nodeId}`} className="rounded-2xl bg-[var(--ai4j-surface-elevated)] p-3.5 shadow-[var(--ai4j-shadow-sm)] ring-1 ring-black/[0.05] sm:p-4 dark:ring-white/[0.06]">
                  <div className="flex flex-col gap-2.5 sm:flex-row sm:items-center sm:justify-between">
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <Cpu className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" /><span className="truncate font-mono text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{node.displayName || node.nodeId}</span>
                        <Badge variant={badgeFromMap(NODE_BADGE, status)}>{status}</Badge>
                      </div>
                      <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">
                        <span>{node.nodeId}</span>
                        {node.protocolVersion && <span>{t("center.fleet.protocolVer", { ver: node.protocolVersion })}</span>}
                        <span>{t("center.fleet.activeSlots", { active: node.activeExecutions ?? 0, max: node.maxConcurrentExecutions ?? 4 })}</span>
                        {typeof node.writerEpochAtJoin === "number" && node.writerEpochAtJoin > 0 && <span>epoch #{node.writerEpochAtJoin}</span>}
                      </div>
                    </div>
                    <div className="flex shrink-0 flex-wrap items-center gap-1.5">
                      {status === "ACTIVE" && onOpenNodeWorkbench && (
                        <Button size="sm" variant="secondary" data-testid={`center-fleet-open-workbench-${node.nodeId}`} title={t("center.fleet.openWorkbenchTip")} onClick={() => onOpenNodeWorkbench(node)}>
                          <ArrowUpRight className="h-3.5 w-3.5" />
                          <span>{t("center.fleet.openWorkbenchBtn")}</span>
                        </Button>
                      )}
                      {status === "PENDING_APPROVAL" && <Button size="sm" variant="primary" data-testid={`center-fleet-approve-${node.nodeId}`} disabled={busyAction === `approve:${node.nodeId}`} onClick={() => void handleApprove(node.nodeId)}><CheckCircle2 className="h-3.5 w-3.5" /><span>{t("center.fleet.approveBtn")}</span></Button>}
                      {status === "ACTIVE" && <Button size="sm" variant="ghost" disabled={busyAction === `drain:${node.nodeId}`} onClick={() => setConfirm({ kind: "drain", nodeId: node.nodeId, reason: "" })}><PauseCircle className="h-3.5 w-3.5" /><span>{t("center.fleet.drainBtn")}</span></Button>}
                      {status !== "REVOKED" && <Button size="sm" variant="destructive" disabled={busyAction === `revoke:${node.nodeId}`} onClick={() => setConfirm({ kind: "revoke", nodeId: node.nodeId, reason: "" })}><ShieldOff className="h-3.5 w-3.5" /><span>{t("center.fleet.revokeBtn")}</span></Button>}
                    </div>
                  </div>
                  {(node.tags?.length || node.allowedScopeKeys?.length) ? (
                    <div className="mt-2.5 flex flex-wrap gap-1">
                      {(node.tags ?? []).map((tag) => <Badge key={tag} variant="outline">#{tag}</Badge>)}
                      {(node.allowedScopeKeys ?? []).map((scope) => <Badge key={scope} variant="sky">{scope}</Badge>)}
                    </div>
                  ) : null}
                </div>
              )
            })}
          </div>
        ))}
      </div>

      <CompactModal
        open={confirm !== null} onOpenChange={(open) => !open && setConfirm(null)}
        title={<span className="flex items-center gap-2"><ShieldAlert className="h-4 w-4 text-rose-500" /><span>{confirm?.kind === "drain" ? t("center.fleet.drainDialogTitle") : t("center.fleet.revokeDialogTitle")}</span></span>}
        description={confirm?.kind === "drain" ? t("center.fleet.drainDialogDesc", { nodeId: confirm?.nodeId || "" }) : t("center.fleet.revokeDialogDesc", { nodeId: confirm?.nodeId || "" })}
        footer={(
          <>
            <Button size="sm" variant="ghost" onClick={() => setConfirm(null)}>{t("common.cancel")}</Button>
            <Button size="sm" variant={confirm?.kind === "revoke" ? "destructive" : "primary"} onClick={() => void handleConfirm()}>{confirm?.kind === "drain" ? t("center.fleet.confirmDrain") : t("center.fleet.confirmRevoke")}</Button>
          </>
        )}
      >
        <Input value={confirm?.reason ?? ""} onChange={(e) => setConfirm((c) => (c ? { ...c, reason: e.target.value } : c))} placeholder={t("center.fleet.reasonPlaceholder")} className="h-9 text-xs" />
      </CompactModal>
      </div>
    </div>
  )
}

