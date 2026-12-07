import {
  AlertTriangle,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Code2,
  FileCheck2,
  FolderLock,
  RotateCcw,
  Send,
  ShieldCheck,
  TestTube2,
  XCircle,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"
import type {
  DecisionEnvelope,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
} from "@/types/nextGenPreview"

interface NextGenDecisionCardProps {
  decision: DecisionEnvelope
  compact?: boolean
  surface?: "inline" | "feed"
  onOpenEvidence: (artifact: PreviewEvidenceArtifact, allArtifacts: PreviewEvidenceArtifact[]) => void
  onOpenCodeDiff: (files: PreviewDiffFile[]) => void
  onApprove: (
    decision: DecisionEnvelope,
    opts?: { autoAllowPeerReadOnly?: boolean; replyText?: string },
  ) => void
  onReject: (decision: DecisionEnvelope) => void
  onFlywheelRework: (decision: DecisionEnvelope) => void
}

export function NextGenDecisionCard({
  decision,
  compact = false,
  surface = "inline",
  onOpenEvidence,
  onOpenCodeDiff,
  onApprove,
  onReject,
  onFlywheelRework,
}: NextGenDecisionCardProps) {
  const { t } = useTranslation()
  const [diffExpanded, setDiffExpanded] = useState(false)
  const [trustExpanded, setTrustExpanded] = useState(false)
  const [replyDraft, setReplyDraft] = useState("")

  const artifacts = decision.evidenceArtifacts ?? []
  const explainerArtifact = artifacts.find((a) => a.kind === "explainer_html")
  const daArtifact = artifacts.find((a) => a.kind === "da_report")
  const diffFiles = decision.diffFiles ?? []
  const isResolved = decision.status !== "pending"

  const accentBorder =
    decision.status === "approved"
      ? "border-emerald-500/50"
      : decision.kind === "peer_trust"
        ? "border-violet-500/50"
        : decision.kind === "premise_challenge"
          ? "border-amber-500/55"
          : "border-[var(--ai4j-accent)]/60"

  const statusBadge = () => {
    if (decision.status === "approved") {
      return <Badge variant="emerald">{t("nextGenPreview.evidenceCard.approvedBadge")}</Badge>
    }
    if (decision.status === "rework_requested") {
      return <Badge variant="amber">{t("nextGenPreview.evidenceCard.reworkBadge")}</Badge>
    }
    if (decision.status === "rejected") {
      return <Badge variant="rose">{t("nextGenPreview.evidenceCard.rejectedBadge")}</Badge>
    }
    if (decision.kind === "peer_trust") {
      return <Badge variant="violet">{t("nextGenPreview.evidenceCard.peerBadge")}</Badge>
    }
    if (decision.kind === "premise_challenge") {
      return <Badge variant="amber">{t("nextGenPreview.evidenceCard.challengeBadge")}</Badge>
    }
    if (decision.kind === "escalation") {
      return <Badge variant="amber">{t("nextGenPreview.inboxV3.escalationBadge")}</Badge>
    }
    return <Badge variant="blue">{t("nextGenPreview.evidenceCard.acceptanceBadge")}</Badge>
  }

  return (
    <div
      data-testid={`nextgen-decision-card-${decision.id}`}
      className={cn(
        "transition-opacity",
        surface === "inline"
          ? cn("border-l-2 pl-4 py-1", accentBorder)
          : cn(compact ? "py-3.5" : "py-5"),
        isResolved && "opacity-70",
      )}
    >
      {/* Header metadata + title */}
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0 flex-1 space-y-1">
          <div className="flex flex-wrap items-center gap-2 text-[11.5px]">
            {statusBadge()}
            <span className="font-medium text-[var(--ai4j-text-muted)]">
              {decision.projectName}
            </span>
            {decision.submissionDigest && (
              <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                {decision.submissionDigest.slice(0, 17)}
              </span>
            )}
          </div>
          <h4 className="text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)]">
            {decision.title}
          </h4>
          <p className="text-[13px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {decision.summary}
          </p>
        </div>
        <span className="shrink-0 text-[11px] text-[var(--ai4j-text-dim)]">
          {decision.createdAt}
        </span>
      </div>

      {/* De-cardified 1-line Process Trust metadata (borderless, expandable on click) */}
      {decision.trustChain && decision.trustChain.length > 0 && (
        <div className="mt-2.5">
          <button
            type="button"
            onClick={() => setTrustExpanded((v) => !v)}
            className="group flex w-full flex-wrap items-center justify-between gap-2 py-0.5 text-left cursor-pointer"
          >
            <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-[12px]">
              <span className="inline-flex items-center gap-1 text-[var(--ai4j-text-dim)]">
                <ShieldCheck className="h-3.5 w-3.5 text-emerald-500" />
                {t("nextGenPreview.evidenceCard.processTrustTitle")}
              </span>
              {decision.trustChain.map((item) => (
                <span
                  key={item.label}
                  className="inline-flex items-center gap-1 text-[var(--ai4j-text-secondary)]"
                >
                  <CheckCircle2 className="h-3 w-3 text-emerald-500" />
                  <span>{item.label}</span>
                </span>
              ))}
            </div>
            {trustExpanded ? (
              <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
            ) : (
              <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
            )}
          </button>
          {trustExpanded && (
            <div className="mt-2 grid grid-cols-1 gap-2 border-l border-[var(--ai4j-border-subtle)] pl-3 sm:grid-cols-3">
              {decision.trustChain.map((item) => (
                <div key={item.label} className="space-y-0.5">
                  <div className="text-[11.5px] font-medium text-[var(--ai4j-text-primary)]">
                    {item.label}
                  </div>
                  <div className="text-[11px] leading-snug text-[var(--ai4j-text-muted)]">
                    {item.detail}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* De-cardified Peer Trust-Gate Details */}
      {decision.peerRequest && (
        <div className="mt-2.5 space-y-1.5 border-l border-[var(--ai4j-border-subtle)] pl-3 text-[12.5px]">
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center gap-1.5 font-medium text-[var(--ai4j-text-primary)]">
              <FolderLock className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span>
                {decision.peerRequest.requesterName} ({decision.peerRequest.requesterBot})
              </span>
            </span>
            <Badge variant="emerald">
              {t("nextGenPreview.evidenceCard.peerScopeReadOnly")}
            </Badge>
          </div>
          <div className="text-[var(--ai4j-text-muted)]">{decision.peerRequest.querySummary}</div>
          <div className="truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">
            {t("nextGenPreview.evidenceCard.peerLocalPath")}: {decision.peerRequest.localPathPreview}
          </div>
        </div>
      )}

      {/* Unified Evidence Links + Actions Row (no separate heavy footer box) */}
      <div className="mt-3 flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap items-center gap-1.5">
          {explainerArtifact && (
            <button
              type="button"
              data-testid={`open-explainer-${decision.id}`}
              onClick={() => onOpenEvidence(explainerArtifact, artifacts)}
              className="inline-flex h-7 items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-surface-2)] cursor-pointer"
            >
              <FileCheck2 className="h-3.5 w-3.5 text-emerald-500" />
              <span>{t("nextGenPreview.evidenceCard.viewExplainer")}</span>
            </button>
          )}
          {daArtifact && (
            <button
              type="button"
              data-testid={`open-da-report-${decision.id}`}
              onClick={() => onOpenEvidence(daArtifact, artifacts)}
              className="inline-flex h-7 items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-surface-2)] cursor-pointer"
            >
              <TestTube2 className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.evidenceCard.viewDaReport")}</span>
            </button>
          )}
          {diffFiles.length > 0 && (
            <button
              type="button"
              data-testid={`toggle-diff-${decision.id}`}
              onClick={() => setDiffExpanded((v) => !v)}
              className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {diffExpanded ? (
                <ChevronDown className="h-3.5 w-3.5" />
              ) : (
                <ChevronRight className="h-3.5 w-3.5" />
              )}
              <Code2 className="h-3.5 w-3.5" />
              <span>
                {diffExpanded
                  ? t("nextGenPreview.evidenceCard.hideDiff")
                  : t("nextGenPreview.evidenceCard.toggleDiff", { count: diffFiles.length })}
              </span>
            </button>
          )}
        </div>

        {!isResolved && (
          <div className="flex flex-wrap items-center gap-2">
            {decision.kind === "peer_trust" ? (
              <>
                <Button
                  size="sm"
                  variant="ghost"
                  data-testid={`peer-deny-${decision.id}`}
                  onClick={() => onReject(decision)}
                >
                  <XCircle className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.evidenceCard.peerDeny")}</span>
                </Button>
                <Button
                  size="sm"
                  variant="outline"
                  data-testid={`peer-allow-once-${decision.id}`}
                  onClick={() => onApprove(decision, { autoAllowPeerReadOnly: false })}
                >
                  <span>{t("nextGenPreview.evidenceCard.peerApproveOnce")}</span>
                </Button>
                {decision.peerRequest?.autoAllowReadOnlyEligible && (
                  <Button
                    size="sm"
                    variant="primary"
                    data-testid={`peer-allow-auto-${decision.id}`}
                    onClick={() => onApprove(decision, { autoAllowPeerReadOnly: true })}
                  >
                    <ShieldCheck className="h-3.5 w-3.5" />
                    <span>{t("nextGenPreview.evidenceCard.peerApproveAndTrust")}</span>
                  </Button>
                )}
              </>
            ) : decision.kind === "premise_challenge" ? (
              <>
                <Button size="sm" variant="ghost" onClick={() => onReject(decision)}>
                  <AlertTriangle className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.evidenceCard.challengeStop")}</span>
                </Button>
                <Button size="sm" variant="primary" onClick={() => onApprove(decision)}>
                  <CheckCircle2 className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.evidenceCard.challengeContinue")}</span>
                </Button>
              </>
            ) : decision.kind === "escalation" ? (
              <div className="flex w-full flex-wrap items-center gap-2 sm:w-auto">
                <Input
                  data-testid={`escalation-reply-input-${decision.id}`}
                  value={replyDraft}
                  onChange={(e) => setReplyDraft(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && replyDraft.trim()) {
                      onApprove(decision, { replyText: replyDraft.trim() })
                      setReplyDraft("")
                    }
                  }}
                  placeholder={t("nextGenPreview.inboxV3.escalationPlaceholder")}
                  className="h-8 min-w-[220px] flex-1 text-[12px]"
                />
                <Button
                  size="sm"
                  variant="ghost"
                  onClick={() => onReject(decision)}
                >
                  <XCircle className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.evidenceCard.peerDeny")}</span>
                </Button>
                <Button
                  size="sm"
                  variant="primary"
                  data-testid={`escalation-reply-send-${decision.id}`}
                  onClick={() => {
                    onApprove(decision, { replyText: replyDraft.trim() || undefined })
                    setReplyDraft("")
                  }}
                >
                  <Send className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.inboxV3.escalationSend")}</span>
                </Button>
              </div>
            ) : (
              <>
                <Button
                  size="sm"
                  variant="ghost"
                  data-testid={`flywheel-rework-${decision.id}`}
                  onClick={() => onFlywheelRework(decision)}
                >
                  <RotateCcw className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.evidenceCard.flywheelBtn")}</span>
                </Button>
                <Button
                  size="sm"
                  variant="primary"
                  data-testid={`approve-decision-${decision.id}`}
                  onClick={() => onApprove(decision)}
                >
                  <CheckCircle2 className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.evidenceCard.approveBtn")}</span>
                </Button>
              </>
            )}
          </div>
        )}
      </div>

      {/* Collapsed-by-default Code Diff Preview */}
      {diffExpanded && diffFiles.length > 0 && (
        <div className="mt-3 space-y-2 border-l border-[var(--ai4j-border-subtle)] pl-3">
          {diffFiles.map((file) => (
            <div key={file.path} className="space-y-1">
              <div className="flex items-center justify-between gap-2 text-[11.5px]">
                <button
                  type="button"
                  onClick={() => onOpenCodeDiff(diffFiles)}
                  className="truncate font-mono text-[var(--ai4j-text-primary)] hover:underline cursor-pointer"
                >
                  {file.path}
                </button>
                <span className="shrink-0 font-mono text-[11px]">
                  <span className="text-emerald-500">+{file.added}</span>{" "}
                  <span className="text-rose-500">-{file.removed}</span>
                </span>
              </div>
              <pre className="overflow-x-auto rounded-lg bg-[var(--ai4j-surface-1)] p-2.5 font-mono text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
                {file.patch}
              </pre>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
