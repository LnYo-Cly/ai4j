import { AlertTriangle, CheckCircle2, Eye, Loader2, ShieldCheck, SlidersHorizontal, UserRound, XCircle } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SurfaceOverlapAdvisoryStrip } from "@/components/control-plane/SurfaceOverlapAdvisoryStrip"
import { humanizeMachineId } from "@/lib/identityCard"
import type { ResidentCeoPolicyMode, ResidentCeoProposal } from "@/lib/residentCeoTypes"
import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export interface ProposalApprovalCardProps {
  proposal: ResidentCeoProposal
  policy?: ResidentCeoPolicyMode
  busy?: boolean
  error?: string | null
  overlaps?: SurfaceOverlapAdvisory[]
  overlapsTruncated?: boolean
  onApprove: (input: { targetNodeId?: string; agentId?: string }) => Promise<void> | void
  onReject: (reason: string) => Promise<void> | void
  onAutoTrustSender?: () => Promise<void> | void
}

export function proposalSenderLabel(proposal: Pick<ResidentCeoProposal, "senderId" | "senderDisplayName">): string {
  const explicit = (proposal.senderDisplayName || "").trim()
  if (explicit) return explicit
  const raw = (proposal.senderId || "").trim()
  return humanizeMachineId(raw) || raw || "—"
}

export function ProposalApprovalCard({
  proposal,
  policy = "approval-gated",
  busy = false,
  error = null,
  overlaps,
  overlapsTruncated = false,
  onApprove,
  onReject,
  onAutoTrustSender,
}: ProposalApprovalCardProps) {
  const { t } = useTranslation()
  const [overrideOpen, setOverrideOpen] = useState(false)
  const [targetNodeId, setTargetNodeId] = useState(proposal.targetNodeId || "")
  const [agentId, setAgentId] = useState(proposal.agentId || "")
  const [rejectReason, setRejectReason] = useState("")
  const isAdvisoryOnly = policy === "advisory-only"
  const resolvedOverlaps = overlaps ?? proposal.overlaps ?? []
  const riskTier = proposal.riskTier || t("residentCeo.proposalRiskDefault")
  const senderLabel = proposalSenderLabel(proposal)
  const title = proposal.title || proposal.intent || proposal.proposalId
  const intent = proposal.intent || proposal.title || ""
  const canReject = rejectReason.trim().length > 0 && !busy

  const handleApprove = () => {
    if (busy) return
    const override: { targetNodeId?: string; agentId?: string } = {}
    if (targetNodeId.trim()) override.targetNodeId = targetNodeId.trim()
    if (agentId.trim()) override.agentId = agentId.trim()
    void onApprove(override)
  }

  return (
    <article
      data-testid={`proposal-approval-card-${proposal.proposalId}`}
      data-policy={policy}
      className="min-w-0 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3"
    >
      <div className="flex flex-wrap items-center justify-between gap-1.5">
        <div className="flex flex-wrap items-center gap-1.5">
          <Badge variant="blue" data-testid={`proposal-risk-tier-${proposal.proposalId}`}>
            <ShieldCheck className="size-3" />
            {t("residentCeo.proposalRiskTier", { tier: riskTier })}
          </Badge>
          <Badge variant="outline" data-testid={`proposal-sender-${proposal.proposalId}`}>
            <UserRound className="size-3" />
            {t("residentCeo.proposalSender", { sender: senderLabel })}
          </Badge>
          {isAdvisoryOnly && (
            <Badge variant="amber" data-testid={`proposal-advisory-badge-${proposal.proposalId}`}>
              <Eye className="size-3" />
              {t("residentCeo.proposalAdvisoryBadge")}
            </Badge>
          )}
        </div>
      </div>

      <h3 className="mt-2 text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)]">{title}</h3>
      {intent && intent !== title && <p className="mt-1 text-[13px] leading-relaxed text-[var(--ai4j-text-secondary)]">{intent}</p>}
      {isAdvisoryOnly && (
        <p className="mt-1.5 text-[13px] text-[var(--ai4j-warning)]">{t("residentCeo.proposalAdvisoryNotice")}</p>
      )}

      {resolvedOverlaps.length > 0 && (
        <SurfaceOverlapAdvisoryStrip
          overlaps={resolvedOverlaps}
          truncated={overlapsTruncated || proposal.overlapsTruncated}
          compact
          testId={`proposal-overlap-strip-${proposal.proposalId}`}
          className="mt-2"
        />
      )}

      <div className="mt-2.5 flex flex-col gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
        <div className="flex flex-wrap items-center gap-1.5">
          <Button
            size="sm"
            variant="primary"
            data-testid={`proposal-approve-${proposal.proposalId}`}
            disabled={busy}
            onClick={handleApprove}
          >
            {busy ? <Loader2 className="size-3 animate-spin" /> : <CheckCircle2 className="size-3" />}
            <span>{t("residentCeo.proposalApprove")}</span>
          </Button>
          <Button
            size="sm"
            variant="ghost"
            data-testid={`proposal-override-toggle-${proposal.proposalId}`}
            aria-expanded={overrideOpen}
            disabled={busy}
            onClick={() => setOverrideOpen((v) => !v)}
          >
            <SlidersHorizontal className="size-3" />
            <span>{t("residentCeo.proposalOverrideToggle")}</span>
          </Button>
          {onAutoTrustSender && (
            <Button
              size="sm"
              variant="outline"
              data-testid={`proposal-auto-trust-${proposal.proposalId}`}
              disabled={busy}
              onClick={() => void onAutoTrustSender()}
            >
              <ShieldCheck className="size-3" />
              <span>{t("residentCeo.proposalAutoTrust")}</span>
            </Button>
          )}
        </div>

        {overrideOpen && (
          <div className="flex flex-wrap items-center gap-1.5">
            <Input
              data-testid={`proposal-target-node-${proposal.proposalId}`}
              value={targetNodeId}
              disabled={busy}
              onChange={(e) => setTargetNodeId(e.target.value)}
              placeholder={t("residentCeo.proposalTargetNode")}
              className="h-7 min-w-[120px] flex-1 text-[13px]"
            />
            <Input
              data-testid={`proposal-agent-id-${proposal.proposalId}`}
              value={agentId}
              disabled={busy}
              onChange={(e) => setAgentId(e.target.value)}
              placeholder={t("residentCeo.proposalAgentId")}
              className="h-7 min-w-[120px] flex-1 text-[13px]"
            />
          </div>
        )}

        <div className="flex flex-wrap items-center gap-1.5">
          <Input
            data-testid={`proposal-reject-reason-${proposal.proposalId}`}
            value={rejectReason}
            disabled={busy}
            onChange={(e) => setRejectReason(e.target.value)}
            placeholder={t("residentCeo.proposalRejectPlaceholder")}
            className="h-7 min-w-[140px] flex-1 text-[13px]"
          />
          <Button
            size="sm"
            variant="outline"
            data-testid={`proposal-reject-${proposal.proposalId}`}
            disabled={!canReject}
            onClick={() => { if (canReject) void onReject(rejectReason.trim()) }}
          >
            <XCircle className="size-3" />
            <span>{t("residentCeo.proposalReject")}</span>
          </Button>
        </div>

        {error && (
          <div role="alert" data-testid={`proposal-error-${proposal.proposalId}`} className="flex items-start gap-2 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[13px] text-[var(--ai4j-danger)]">
            <AlertTriangle className="mt-0.5 size-3.5 shrink-0" />
            <span className="min-w-0 break-words">{error}</span>
          </div>
        )}
      </div>
    </article>
  )
}
