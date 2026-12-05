import {
  AlertTriangle,
  Check,
  CheckCircle2,
  Copy,
  Cpu,
  KeyRound,
  PauseCircle,
  RefreshCw,
  ShieldAlert,
  ShieldOff,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type {
  CenterFleetNodeRecord,
  CenterNodeApproveResponse,
  CenterNodeInviteResponse,
} from "@/api/centerTypes"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { Badge } from "@/components/ui/badge"
import type { MeshHttpTransport } from "@/services/meshClient"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"

export interface CenterFleetTabProps {
  nodes: CenterFleetNodeRecord[]
  busyAction: string | null
  meshTransport?: MeshHttpTransport
  hideLocalMesh?: boolean
  onRefreshNodes: () => Promise<void> | void
  onIssueInvite: (opts: { preboundNodeId?: string; ttlMillis?: number }) => Promise<CenterNodeInviteResponse | null>
  onApproveNode: (nodeId: string) => Promise<CenterNodeApproveResponse | null>
  onDrainNode: (nodeId: string, reason?: string) => Promise<void>
  onRevokeNode: (nodeId: string, reason?: string) => Promise<void>
  onToast: (msg: string) => void
}

type NodeStatusFilter = "ALL" | "PENDING_APPROVAL" | "ACTIVE" | "DRAINING" | "REVOKED"

function nodeStatusVariant(status: string): "emerald" | "amber" | "rose" | "blue" | "default" {
  switch ((status || "").toUpperCase()) {
    case "ACTIVE":
      return "emerald"
    case "PENDING_APPROVAL":
    case "INVITED":
      return "amber"
    case "DRAINING":
      return "blue"
    case "REVOKED":
    case "UNREGISTERED":
      return "rose"
    default:
      return "default"
  }
}

export function CenterFleetTab({
  nodes,
  busyAction,
  meshTransport,
  hideLocalMesh = false,
  onRefreshNodes,
  onIssueInvite,
  onApproveNode,
  onDrainNode,
  onRevokeNode,
  onToast,
}: CenterFleetTabProps) {
  const { t } = useTranslation()

  const [statusFilter, setStatusFilter] = useState<NodeStatusFilter>("ALL")
  const [preboundNodeId, setPreboundNodeId] = useState("")
  const [ttlMinutes, setTtlMinutes] = useState("30")
  const [latestInvite, setLatestInvite] = useState<CenterNodeInviteResponse | null>(null)
  const [latestApproval, setLatestApproval] = useState<CenterNodeApproveResponse | null>(null)
  const [copiedKey, setCopiedKey] = useState<string | null>(null)

  // Radix Dialog destructive confirmation state (drain / revoke — never window.confirm)
  const [confirmAction, setConfirmAction] = useState<{
    kind: "drain" | "revoke"
    nodeId: string
  } | null>(null)
  const [actionReason, setActionReason] = useState("")

  const filteredNodes = useMemo(() => {
    if (statusFilter === "ALL") return nodes
    return nodes.filter((n) => (n.status || "").toUpperCase() === statusFilter)
  }, [nodes, statusFilter])

  const copyOneTimeSecret = async (key: string, value: string) => {
    try {
      await navigator.clipboard.writeText(value)
      setCopiedKey(key)
      onToast(t("common.copied"))
      setTimeout(() => setCopiedKey((prev) => (prev === key ? null : prev)), 1800)
    } catch {
      onToast(value)
    }
  }

  const handleIssueInvite = async () => {
    const mins = Number(ttlMinutes)
    const ttlMillis = Number.isFinite(mins) && mins > 0 ? Math.round(mins * 60_000) : undefined
    const res = await onIssueInvite({
      preboundNodeId: preboundNodeId.trim() || undefined,
      ttlMillis,
    })
    if (res) {
      setLatestInvite(res)
      setPreboundNodeId("")
    }
  }

  const handleApprove = async (nodeId: string) => {
    const res = await onApproveNode(nodeId)
    if (res) {
      setLatestApproval(res)
    }
  }

  const handleConfirmDestructive = async () => {
    if (!confirmAction) return
    const { kind, nodeId } = confirmAction
    const reason = actionReason.trim() || undefined
    if (kind === "drain") {
      await onDrainNode(nodeId, reason)
    } else {
      await onRevokeNode(nodeId, reason)
    }
    setConfirmAction(null)
    setActionReason("")
  }

  return (
    <div data-testid="center-fleet-tab" className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
      {/* Optional EasyTier P2P Mesh Control Card (desktop / local daemon mode only) */}
      {!hideLocalMesh && <CenterMeshCard transport={meshTransport} onToast={onToast} />}

      {/* One-Time Invite Issuance Card */}
      <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("center.fleet.issueInviteTitle")}
            </h3>
            <p className="text-[12px] text-zinc-500 dark:text-zinc-400">
              {t("center.fleet.subtitle")}
            </p>
          </div>
          <Button size="sm" variant="ghost" onClick={() => void onRefreshNodes()}>
            <RefreshCw className="h-3.5 w-3.5" />
            <span>{t("common.refresh")}</span>
          </Button>
        </div>

        <div className="mt-3 flex flex-wrap items-center gap-2">
          <Input
            value={preboundNodeId}
            onChange={(e) => setPreboundNodeId(e.target.value)}
            placeholder={t("center.fleet.preboundNodePlaceholder")}
            className="h-8 max-w-xs font-mono text-[12px]"
          />
          <label className="inline-flex items-center gap-1.5 text-[12px] text-zinc-500">
            <span>{t("center.fleet.ttlMinutesLabel")}</span>
            <Input
              type="number"
              min={1}
              max={1440}
              value={ttlMinutes}
              onChange={(e) => setTtlMinutes(e.target.value)}
              className="h-8 w-20 font-mono text-[12px]"
            />
          </label>
          <Button
            size="sm"
            variant="primary"
            disabled={busyAction === "issue-invite"}
            onClick={() => void handleIssueInvite()}
          >
            <KeyRound className="h-3.5 w-3.5" />
            <span>
              {busyAction === "issue-invite"
                ? t("center.fleet.issuingInvite")
                : t("center.fleet.issueInviteBtn")}
            </span>
          </Button>
        </div>

        {latestInvite?.inviteCode && (
          <div className="mt-3 rounded-xl border border-amber-300/80 bg-amber-50/75 p-3 dark:border-amber-500/35 dark:bg-amber-500/10">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 text-[12px] font-semibold text-amber-800 dark:text-amber-200">
                <AlertTriangle className="h-4 w-4" />
                <span>{latestInvite.nodeId}</span>
              </div>
              <Button
                size="sm"
                variant="outline"
                onClick={() => void copyOneTimeSecret("invite", latestInvite.inviteCode!)}
              >
                {copiedKey === "invite" ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                <span>{copiedKey === "invite" ? t("common.copied") : t("common.copy")}</span>
              </Button>
            </div>
            <div className="mt-1.5 select-all break-all rounded-lg bg-white/90 px-2.5 py-1.5 font-mono text-[12px] text-zinc-900 dark:bg-zinc-950 dark:text-zinc-100">
              {latestInvite.inviteCode}
            </div>
            <p className="mt-1.5 text-[11.5px] text-amber-700 dark:text-amber-300">
              {t("center.fleet.oneTimeSecretWarning")}
            </p>
          </div>
        )}

        {latestApproval?.credentialToken && (
          <div className="mt-3 rounded-xl border border-emerald-300/80 bg-emerald-50/75 p-3 dark:border-emerald-500/35 dark:bg-emerald-500/10">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-1.5 text-[12px] font-semibold text-emerald-800 dark:text-emerald-200">
                <CheckCircle2 className="h-4 w-4" />
                <span>
                  {t("center.fleet.approvedTokenTitle")} · {latestApproval.node.nodeId}
                </span>
              </div>
              <Button
                size="sm"
                variant="outline"
                onClick={() => void copyOneTimeSecret("approval", latestApproval.credentialToken!)}
              >
                {copiedKey === "approval" ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                <span>{copiedKey === "approval" ? t("common.copied") : t("common.copy")}</span>
              </Button>
            </div>
            <div className="mt-1.5 select-all break-all rounded-lg bg-white/90 px-2.5 py-1.5 font-mono text-[12px] text-zinc-900 dark:bg-zinc-950 dark:text-zinc-100">
              {latestApproval.credentialToken}
            </div>
            <p className="mt-1.5 text-[11.5px] text-emerald-700 dark:text-emerald-300">
              {t("center.fleet.oneTimeSecretWarning")}
            </p>
          </div>
        )}
      </div>

      {/* Node Status Filter + Fleet Lease Cards */}
      <div className="space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <SegmentedControl<NodeStatusFilter>
            value={statusFilter}
            onValueChange={setStatusFilter}
            options={[
              { value: "ALL", label: t("center.fleet.allStatus"), count: nodes.length },
              {
                value: "PENDING_APPROVAL",
                label: t("center.fleet.pendingStatus"),
                count: nodes.filter((n) => n.status === "PENDING_APPROVAL").length,
              },
              {
                value: "ACTIVE",
                label: t("center.fleet.activeStatus"),
                count: nodes.filter((n) => n.status === "ACTIVE").length,
              },
              {
                value: "DRAINING",
                label: t("center.fleet.drainingStatus"),
                count: nodes.filter((n) => n.status === "DRAINING").length,
              },
              {
                value: "REVOKED",
                label: t("center.fleet.revokedStatus"),
                count: nodes.filter((n) => n.status === "REVOKED").length,
              },
            ]}
          />
        </div>

        {filteredNodes.length === 0 ? (
          <div className="rounded-2xl border border-dashed border-zinc-300/80 p-8 text-center text-[12.5px] text-zinc-500 dark:border-zinc-700">
            {t("center.fleet.noNodes")}
          </div>
        ) : (
          <div className="grid grid-cols-1 gap-3 lg:grid-cols-2">
            {filteredNodes.map((node) => {
              const status = (node.status || "").toUpperCase()
              const activeExecs = node.activeExecutions ?? 0
              const maxExecs = node.maxConcurrentExecutions ?? 4
              return (
                <div
                  key={node.nodeId}
                  data-testid={`center-fleet-node-${node.nodeId}`}
                  className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
                >
                  <div className="flex items-start justify-between gap-2">
                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <Cpu className="h-4 w-4 text-blue-500" />
                        <span className="truncate font-mono text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                          {node.displayName || node.nodeId}
                        </span>
                        <Badge variant={nodeStatusVariant(status)}>{status}</Badge>
                      </div>
                      <div className="mt-1 flex flex-wrap items-center gap-2 font-mono text-[11px] text-zinc-500">
                        <span>{node.nodeId}</span>
                        {node.protocolVersion && (
                          <span>{t("center.fleet.protocolVer", { ver: node.protocolVersion })}</span>
                        )}
                        <span>{t("center.fleet.activeSlots", { active: activeExecs, max: maxExecs })}</span>
                        {typeof node.writerEpochAtJoin === "number" && node.writerEpochAtJoin > 0 && (
                          <span>epoch #{node.writerEpochAtJoin}</span>
                        )}
                      </div>
                    </div>

                    <div className="flex shrink-0 items-center gap-1.5">
                      {status === "PENDING_APPROVAL" && (
                        <Button
                          size="sm"
                          variant="primary"
                          data-testid={`center-fleet-approve-${node.nodeId}`}
                          disabled={busyAction === `approve:${node.nodeId}`}
                          onClick={() => void handleApprove(node.nodeId)}
                        >
                          <CheckCircle2 className="h-3.5 w-3.5" />
                          <span>{t("center.fleet.approveBtn")}</span>
                        </Button>
                      )}
                      {status === "ACTIVE" && (
                        <Button
                          size="sm"
                          variant="outline"
                          disabled={busyAction === `drain:${node.nodeId}`}
                          onClick={() => {
                            setActionReason("")
                            setConfirmAction({ kind: "drain", nodeId: node.nodeId })
                          }}
                        >
                          <PauseCircle className="h-3.5 w-3.5" />
                          <span>{t("center.fleet.drainBtn")}</span>
                        </Button>
                      )}
                      {status !== "REVOKED" && (
                        <Button
                          size="sm"
                          variant="destructive"
                          disabled={busyAction === `revoke:${node.nodeId}`}
                          onClick={() => {
                            setActionReason("")
                            setConfirmAction({ kind: "revoke", nodeId: node.nodeId })
                          }}
                        >
                          <ShieldOff className="h-3.5 w-3.5" />
                          <span>{t("center.fleet.revokeBtn")}</span>
                        </Button>
                      )}
                    </div>
                  </div>

                  {(node.tags?.length || node.allowedScopeKeys?.length) ? (
                    <div className="mt-2.5 flex flex-wrap gap-1">
                      {(node.tags ?? []).map((tag) => (
                        <Badge key={tag} variant="outline">
                          #{tag}
                        </Badge>
                      ))}
                      {(node.allowedScopeKeys ?? []).map((scope) => (
                        <Badge key={scope} variant="sky">
                          {scope}
                        </Badge>
                      ))}
                    </div>
                  ) : null}
                </div>
              )
            })}
          </div>
        )}
      </div>

      {/* Radix Dialog Two-Step Confirmation for Destructive Drain / Revoke */}
      <Dialog open={confirmAction !== null} onOpenChange={(open) => !open && setConfirmAction(null)}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <ShieldAlert className="h-4 w-4 text-rose-500" />
              <span>
                {confirmAction?.kind === "drain"
                  ? t("center.fleet.drainDialogTitle")
                  : t("center.fleet.revokeDialogTitle")}
              </span>
            </DialogTitle>
            <DialogDescription>
              {confirmAction?.kind === "drain"
                ? t("center.fleet.drainDialogDesc", { nodeId: confirmAction?.nodeId || "" })
                : t("center.fleet.revokeDialogDesc", { nodeId: confirmAction?.nodeId || "" })}
            </DialogDescription>
          </DialogHeader>

          <div className="mt-3">
            <Input
              value={actionReason}
              onChange={(e) => setActionReason(e.target.value)}
              placeholder={t("center.fleet.reasonPlaceholder")}
              className="h-9 text-[12.5px]"
            />
          </div>

          <DialogFooter>
            <Button size="sm" variant="ghost" onClick={() => setConfirmAction(null)}>
              {t("common.cancel")}
            </Button>
            <Button
              size="sm"
              variant={confirmAction?.kind === "revoke" ? "destructive" : "primary"}
              onClick={() => void handleConfirmDestructive()}
            >
              {confirmAction?.kind === "drain"
                ? t("center.fleet.confirmDrain")
                : t("center.fleet.confirmRevoke")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
