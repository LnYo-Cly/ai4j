import { Activity, Check, ShieldAlert, X } from "lucide-react"
import { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

export type MobileNodeStatus = "online" | "busy" | "offline"

export interface MobileNodeStatusItem {
  nodeId: string
  label?: string
  status: MobileNodeStatus
  latencyMs?: number | null
}

export interface MobileApprovalItem {
  id: string
  title: string
  subtitle?: string
  kind?: "approval" | "consent"
}

export interface MobileActivityItem {
  id: string
  text: string
  time?: string
}

export interface MobileLightApprovalViewProps {
  approvals: MobileApprovalItem[]
  nodes: MobileNodeStatusItem[]
  activity: MobileActivityItem[]
  onApprove?: (id: string) => void
  onConsent?: (id: string) => void
  onReject?: (id: string) => void
}

const NODE_PILL_CLS: Record<MobileNodeStatus, string> = {
  online: "bg-[var(--radix-green-3)] text-[var(--radix-green-11)] border-[var(--radix-green-6)]",
  busy: "bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)] border-[var(--radix-amber-6)]",
  offline: "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)] border-[var(--ai4j-border-subtle)]",
}

export function MobileLightApprovalView({
  approvals,
  nodes,
  activity,
  onApprove,
  onConsent,
  onReject,
}: MobileLightApprovalViewProps) {
  const { t } = useTranslation()
  const statusLabel: Record<MobileNodeStatus, string> = useMemo(
    () => ({
      online: t("mobileApproval.statusOnline"),
      busy: t("mobileApproval.statusBusy"),
      offline: t("mobileApproval.statusOffline"),
    }),
    [t],
  )

  return (
    <div
      data-testid="mobile-light-approval"
      className="mx-auto w-full max-w-[430px] overflow-x-hidden bg-[var(--ai4j-surface-1)] px-3 py-3 text-[var(--ai4j-text-primary)]"
    >
      <div className="space-y-3">
        <section
          data-testid="mobile-needs-you-panel"
          className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3"
        >
          <div className="flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">
            <ShieldAlert className="h-3.5 w-3.5" />
            <span>{t("mobileApproval.needsYou")}</span>
          </div>
          {approvals.length === 0 && (
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("mobileApproval.needsYouEmpty")}</p>
          )}
          {approvals.map((item) => {
            const isConsent = item.kind === "consent"
            return (
              <div
                key={item.id}
                data-testid={`mobile-approval-item-${item.id}`}
                className="space-y-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5"
              >
                <div className="min-w-0">
                  <div className="break-words text-sm font-medium">{item.title}</div>
                  {item.subtitle && (
                    <div className="break-words text-xs text-[var(--ai4j-text-muted)]">{item.subtitle}</div>
                  )}
                </div>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    data-testid={`mobile-approve-${item.id}`}
                    onClick={() => (isConsent ? onConsent?.(item.id) : onApprove?.(item.id))}
                    className="inline-flex min-h-[44px] flex-1 items-center justify-center gap-1 rounded-lg bg-[var(--ai4j-accent)] px-3 text-sm font-medium text-[var(--ai4j-accent-fg)]"
                  >
                    <Check className="h-4 w-4" />
                    <span>{isConsent ? t("mobileApproval.consent") : t("mobileApproval.approve")}</span>
                  </button>
                  <button
                    type="button"
                    data-testid={`mobile-reject-${item.id}`}
                    onClick={() => onReject?.(item.id)}
                    className="inline-flex min-h-[44px] flex-1 items-center justify-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3 text-sm font-medium text-[var(--radix-red-11)]"
                  >
                    <X className="h-4 w-4" />
                    <span>{t("mobileApproval.reject")}</span>
                  </button>
                </div>
              </div>
            )
          })}
        </section>

        <section
          data-testid="mobile-nodes-panel"
          className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3"
        >
          <div className="text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("mobileApproval.nodes")}</div>
          {nodes.length === 0 && (
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("mobileApproval.nodesEmpty")}</p>
          )}
          <div className="flex flex-wrap gap-1.5">
            {nodes.map((node) => (
              <span
                key={node.nodeId}
                data-testid={`mobile-node-pill-${node.nodeId}`}
                className={cn(
                  "inline-flex max-w-full items-center gap-1.5 truncate rounded-full border px-2.5 py-1 text-xs",
                  NODE_PILL_CLS[node.status],
                )}
              >
                <span className="truncate font-medium">{node.label || node.nodeId}</span>
                <span className="shrink-0 opacity-80">{statusLabel[node.status]}</span>
                {typeof node.latencyMs === "number" && (
                  <span className="shrink-0 opacity-80">
                    {t("mobileApproval.latency", { ms: node.latencyMs })}
                  </span>
                )}
              </span>
            ))}
          </div>
        </section>

        <section
          data-testid="mobile-activity-panel"
          className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3"
        >
          <div className="flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">
            <Activity className="h-3.5 w-3.5" />
            <span>{t("mobileApproval.activity")}</span>
          </div>
          {activity.length === 0 && (
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("mobileApproval.activityEmpty")}</p>
          )}
          <ul className="space-y-1.5">
            {activity.map((entry) => (
              <li key={entry.id} className="flex items-start justify-between gap-2 text-xs">
                <span className="min-w-0 flex-1 break-words text-[var(--ai4j-text-primary)]">{entry.text}</span>
                {entry.time && (
                  <span className="shrink-0 text-[var(--ai4j-text-muted)]">{entry.time}</span>
                )}
              </li>
            ))}
          </ul>
        </section>
      </div>
    </div>
  )
}
