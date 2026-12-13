import { Lock, Paperclip, ShieldCheck, X } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  type A2aExpertGrantRecord,
  type A2aExpertServiceRecord,
  type FrozenSanitizedPayload,
  type SanitizedAttachmentInput,
  freezeSanitizedPayloadSync,
} from "@/api/a2aDirectoryClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"

export interface ExpertFrozenPayloadDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  service: A2aExpertServiceRecord
  grant?: A2aExpertGrantRecord | null
  initialQuery: string
  initialExecutionPlan: string[]
  initialAttachments: SanitizedAttachmentInput[]
  requestedTools?: string[]
  sending?: boolean
  onConfirmSend: (frozen: FrozenSanitizedPayload) => Promise<void> | void
}

export function ExpertFrozenPayloadBody({
  open,
  onOpenChange,
  service,
  grant = null,
  initialQuery,
  initialExecutionPlan,
  initialAttachments,
  requestedTools = [],
  sending = false,
  onConfirmSend,
}: ExpertFrozenPayloadDialogProps) {
  const { t } = useTranslation()
  const [query, setQuery] = useState(initialQuery)
  const [selectedPlan, setSelectedPlan] = useState<string[]>(initialExecutionPlan)
  const [attachments, setAttachments] = useState<SanitizedAttachmentInput[]>(initialAttachments)
  const [submitting, setSubmitting] = useState(false)
  const prevOpenStateRef = useRef<{ open: boolean; serviceId: string }>({
    open,
    serviceId: service.serviceId,
  })

  useEffect(() => {
    const prev = prevOpenStateRef.current
    // F6: Only reset draft state on closed->open transition or when switching to a different serviceId.
    // Never wipe user edits or re-attach removed attachments when parent re-renders with new array references.
    if (open && (!prev.open || prev.serviceId !== service.serviceId)) {
      setQuery(initialQuery)
      setSelectedPlan(initialExecutionPlan)
      setAttachments(initialAttachments)
    }
    prevOpenStateRef.current = { open, serviceId: service.serviceId }
  }, [open, service.serviceId, initialQuery, initialExecutionPlan, initialAttachments])

  // Synchronous deterministic freeze (F3): zero stale async window between edits/removal and confirm.
  const preview = useMemo<FrozenSanitizedPayload>(
    () =>
      freezeSanitizedPayloadSync({
        serviceId: service.serviceId,
        query,
        executionPlan: selectedPlan,
        attachments,
        requestedTools,
      }),
    [service.serviceId, query, selectedPlan, attachments, requestedTools],
  )

  const togglePlanStep = (step: string) => {
    setSelectedPlan((prev) => (prev.includes(step) ? prev.filter((s) => s !== step) : [...prev, step]))
  }

  const removeAttachment = (id: string) => {
    setAttachments((prev) => prev.filter((item) => item.id !== id))
  }

  const handleConfirm = async () => {
    if (submitting || sending) return
    setSubmitting(true)
    try {
      const frozen = freezeSanitizedPayloadSync({
        serviceId: service.serviceId,
        query,
        executionPlan: selectedPlan,
        attachments,
        requestedTools,
      })
      await onConfirmSend(frozen)
    } finally {
      setSubmitting(false)
    }
  }

  const busy = submitting || sending

  return (
    <>
      <div className="mt-3 flex flex-col gap-3 text-[12px]">
          <div className="grid grid-cols-1 gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 sm:grid-cols-2">
            <div className="flex flex-col gap-0.5">
              <span className="text-[var(--ai4j-text-dim)]">{t("a2aExperts.frozenHostLabel")}</span>
              <code data-testid="a2a-frozen-host" className="font-mono text-[var(--ai4j-text-primary)]">{service.executionHost}</code>
            </div>
            <div className="flex flex-col gap-0.5">
              <span className="text-[var(--ai4j-text-dim)]">{t("a2aExperts.frozenQuotaLabel")}</span>
              <span data-testid="a2a-frozen-quota" className="font-mono tabular-nums text-[var(--ai4j-text-primary)]">
                {grant
                  ? `${grant.quotaGroupLabel} · ${t("a2aExperts.grantRemainingCalls", { remaining: grant.remainingDailyCalls, limit: grant.dailyCallLimit })}`
                  : "—"}
              </span>
            </div>
            <div className="flex flex-col gap-1 sm:col-span-2">
              <span className="flex items-center gap-1 text-[var(--ai4j-text-dim)]">
                <ShieldCheck className="h-3.5 w-3.5" />
                <span>{t("a2aExperts.frozenBoundaryLabel")}</span>
              </span>
              <div className="flex flex-wrap gap-1.5">
                {service.allowedTools.map((tool) => (
                  <Badge key={tool} variant="outline" className="font-mono">{tool}</Badge>
                ))}
              </div>
            </div>
          </div>

          <div className="flex flex-col gap-1">
            <label htmlFor="a2a-frozen-query" className="font-medium text-[var(--ai4j-text-secondary)]">
              {t("a2aExperts.frozenQueryLabel")}
            </label>
            <textarea
              id="a2a-frozen-query"
              data-testid="a2a-frozen-query-input"
              rows={2}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              className="w-full rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 text-[14px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
            />
          </div>

          {initialExecutionPlan.length > 0 && (
            <div className="flex flex-col gap-1.5">
              <span className="font-medium text-[var(--ai4j-text-secondary)]">{t("a2aExperts.frozenPlanLabel")}</span>
              <div className="flex flex-col gap-1">
                {initialExecutionPlan.map((step, idx) => (
                  <label key={`${idx}-${step}`} className="flex items-center gap-2 text-[var(--ai4j-text-primary)]">
                    <input
                      type="checkbox"
                      checked={selectedPlan.includes(step)}
                      onChange={() => togglePlanStep(step)}
                    />
                    <span>{step}</span>
                  </label>
                ))}
              </div>
            </div>
          )}

          {attachments.length > 0 && (
            <div className="flex flex-col gap-1.5">
              <span className="font-medium text-[var(--ai4j-text-secondary)]">{t("a2aExperts.frozenAttachmentsLabel")}</span>
              <div className="flex flex-col gap-1.5">
                {attachments.map((att) => (
                  <div
                    key={att.id}
                    data-testid={`a2a-frozen-attachment-${att.id}`}
                    className="flex items-center justify-between gap-2 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5"
                  >
                    <span className="flex min-w-0 items-center gap-1.5 text-[var(--ai4j-text-primary)]">
                      <Paperclip className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                      <span className="truncate font-mono">{att.name}</span>
                    </span>
                    <Button
                      variant="ghost"
                      size="sm"
                      data-testid={`a2a-frozen-remove-attachment-${att.id}`}
                      onClick={() => removeAttachment(att.id)}
                    >
                      <X className="h-3.5 w-3.5" />
                      <span>{t("a2aExperts.frozenRemoveAttachment")}</span>
                    </Button>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div className="flex flex-col gap-1">
            <div className="flex items-center justify-between gap-2">
              <span className="font-medium text-[var(--ai4j-text-secondary)]">{t("a2aExperts.frozenPreviewLabel")}</span>
              <code data-testid="a2a-frozen-digest" className="truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                {preview.payloadDigest.slice(0, 24)}…
              </code>
            </div>
            <pre
              data-testid="a2a-frozen-preview"
              className="max-h-32 overflow-auto rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]"
            >
              {preview.frozenPayload}
            </pre>
          </div>

          <div
            data-testid="a2a-frozen-no-autocomplete"
            className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-[var(--ai4j-warning)]"
          >
            {t("a2aExperts.frozenNoAutoComplete")}
          </div>
        </div>

        <DialogFooter>
          <Button variant="outline" size="sm" onClick={() => onOpenChange(false)}>{t("common.cancel")}</Button>
          <Button
            variant="primary"
            size="sm"
            data-testid="a2a-frozen-confirm-btn"
            disabled={busy || !query.trim()}
            onClick={() => void handleConfirm()}
          >
            {busy ? t("a2aExperts.frozenSending") : t("a2aExperts.frozenConfirmOnce")}
          </Button>
        </DialogFooter>
    </>
  )
}

export function ExpertFrozenPayloadDialog(props: ExpertFrozenPayloadDialogProps) {
  const { t } = useTranslation()
  return (
    <Dialog open={props.open} onOpenChange={props.onOpenChange}>
      <DialogContent data-testid="a2a-frozen-payload-dialog" className="max-w-xl">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <Lock className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("a2aExperts.frozenDialogTitle")}</span>
          </DialogTitle>
          <DialogDescription>{props.service.name}</DialogDescription>
        </DialogHeader>
        <ExpertFrozenPayloadBody {...props} />
      </DialogContent>
    </Dialog>
  )
}
