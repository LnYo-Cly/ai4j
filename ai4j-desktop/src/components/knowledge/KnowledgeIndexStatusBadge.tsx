import { AlertCircle, CheckCircle2, Clock, Loader2, ShieldOff } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { KnowledgeIndexStatus } from "@/api/knowledgeClient"
import { cn } from "@/lib/utils"

export interface KnowledgeIndexStatusBadgeProps {
  status: KnowledgeIndexStatus
  compact?: boolean
  errorMessage?: string | null
  className?: string
}

const STATUS_STYLES: Record<KnowledgeIndexStatus, string> = {
  pending:
    "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
  indexing:
    "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]",
  ready:
    "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]",
  failed:
    "border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]",
  access_denied:
    "border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] text-[var(--ai4j-warning)]",
}

const STATUS_I18N_KEYS: Record<KnowledgeIndexStatus, string> = {
  pending: "knowledgeV3.w11.indexStatus.pending",
  indexing: "knowledgeV3.w11.indexStatus.indexing",
  ready: "knowledgeV3.w11.indexStatus.ready",
  failed: "knowledgeV3.w11.indexStatus.failed",
  access_denied: "knowledgeV3.w11.indexStatus.access_denied",
}

export function KnowledgeIndexStatusBadge({
  status,
  compact = false,
  errorMessage,
  className,
}: KnowledgeIndexStatusBadgeProps) {
  const { t } = useTranslation()
  const label = t(STATUS_I18N_KEYS[status])
  const titleText = status === "failed" && errorMessage ? `${label}：${errorMessage}` : label

  return (
    <span
      data-testid={`w11-index-status-${status}`}
      data-index-status={status}
      title={titleText}
      className={cn(
        "inline-flex shrink-0 items-center gap-1 rounded-md border font-medium leading-none",
        compact ? "px-1.5 py-0.5 text-[12px]" : "px-2 py-1 text-[12px]",
        STATUS_STYLES[status],
        className,
      )}
    >
      {status === "pending" && <Clock className="h-3 w-3 shrink-0" />}
      {status === "indexing" && <Loader2 className="h-3 w-3 shrink-0 animate-spin" />}
      {status === "ready" && <CheckCircle2 className="h-3 w-3 shrink-0" />}
      {status === "failed" && <AlertCircle className="h-3 w-3 shrink-0" />}
      {status === "access_denied" && <ShieldOff className="h-3 w-3 shrink-0" />}
      <span>{label}</span>
    </span>
  )
}
