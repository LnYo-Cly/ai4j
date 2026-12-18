import { Plus, Trash2 } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import {
  DEFAULT_RESIDENT_CEO_POLICY,
  normalizeTrustedSender,
  normalizeTrustLevel,
  type ResidentCeoPolicyMode,
  type ResidentCeoProfile,
  type TrustedSender,
  type TrustedSenderLevel,
} from "@/lib/residentCeoTypes"

export interface ResidentCeoPolicyDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  profile: ResidentCeoProfile
  busy?: boolean
  error?: string | null
  onSave: (input: { policy: ResidentCeoPolicyMode; trustedSenders: TrustedSender[] }) => Promise<void> | void
}

const POLICY_OPTIONS: ReadonlyArray<readonly [ResidentCeoPolicyMode, string, string]> = [
  ["advisory-only", "residentCeo.policyAdvisoryOnly", "residentCeo.policyAdvisoryOnlyDesc"],
  ["approval-gated", "residentCeo.policyApprovalGated", "residentCeo.policyApprovalGatedDesc"],
]
const LEVEL_OPTIONS: ReadonlyArray<readonly [TrustedSenderLevel, string]> = [
  ["manual", "residentCeo.trustLevelManual"],
  ["auto-delegate", "residentCeo.trustLevelAuto"],
]

export function ResidentCeoPolicyDialog({ open, onOpenChange, profile, busy = false, error = null, onSave }: ResidentCeoPolicyDialogProps) {
  const { t } = useTranslation()
  const [policy, setPolicy] = useState<ResidentCeoPolicyMode>(profile.policy ?? DEFAULT_RESIDENT_CEO_POLICY)
  const [senders, setSenders] = useState<TrustedSender[]>(profile.trustedSenders ?? [])
  const [newSenderId, setNewSenderId] = useState("")
  const [newSenderName, setNewSenderName] = useState("")
  const [newTrustLevel, setNewTrustLevel] = useState<TrustedSenderLevel>("manual")

  useEffect(() => {
    if (!open) return
    setPolicy(profile.policy ?? DEFAULT_RESIDENT_CEO_POLICY)
    setSenders(profile.trustedSenders ?? [])
    setNewSenderId("")
    setNewSenderName("")
    setNewTrustLevel("manual")
  }, [open, profile])

  const addSender = () => {
    const id = newSenderId.trim()
    if (!id) return
    const next = { senderId: id, displayName: newSenderName.trim() || null, trustLevel: normalizeTrustLevel(newTrustLevel) }
    setSenders((prev) => [...prev.filter((item) => item.senderId !== id), next])
    setNewSenderId("")
    setNewSenderName("")
    setNewTrustLevel("manual")
  }

  const updateSenderLevel = (senderId: string, level: TrustedSenderLevel) => {
    setSenders((prev) => prev.map((item) => (item.senderId === senderId ? { ...item, trustLevel: level } : item)))
  }

  const removeSender = (senderId: string) => {
    setSenders((prev) => prev.filter((item) => item.senderId !== senderId))
  }

  const handleSave = () => {
    if (busy) return
    const cleaned = senders.map(normalizeTrustedSender).filter(Boolean) as TrustedSender[]
    void onSave({ policy, trustedSenders: cleaned })
  }

  return (
    <Dialog open={open} onOpenChange={(next) => { if (!busy) onOpenChange(next) }}>
      <DialogContent data-testid="resident-ceo-policy-dialog" className="max-w-lg">
        <DialogHeader>
          <DialogTitle>{t("residentCeo.policyDialogTitle")}</DialogTitle>
          <DialogDescription>{t("residentCeo.policyDialogDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 space-y-3">
          <div className="space-y-1.5">
            <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("residentCeo.policyLabel")}</div>
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              {POLICY_OPTIONS.map(([mode, labelKey, descKey]) => {
                const active = policy === mode
                return (
                  <button
                    key={mode}
                    type="button"
                    aria-pressed={active}
                    data-testid={`resident-ceo-policy-${mode}`}
                    disabled={busy}
                    onClick={() => setPolicy(mode)}
                    className={
                      active
                        ? "cursor-pointer rounded-lg border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] p-2.5 text-left text-[13px] text-[var(--ai4j-accent-text)]"
                        : "cursor-pointer rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5 text-left text-[13px] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]"
                    }
                  >
                    <span className="block font-medium">{t(labelKey)}</span>
                    <span className="mt-0.5 block text-xs text-[var(--ai4j-text-muted)]">{t(descKey)}</span>
                  </button>
                )
              })}
            </div>
          </div>

          <div className="space-y-2">
            <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("residentCeo.trustedSenders")}</div>
            {senders.length === 0 ? (
              <div data-testid="resident-ceo-trusted-empty" className="rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 text-[13px] text-[var(--ai4j-text-dim)]">{t("residentCeo.trustedSendersEmpty")}</div>
            ) : (
              <div className="space-y-1.5">
                {senders.map((sender) => (
                  <div key={sender.senderId} data-testid={`trusted-sender-row-${sender.senderId}`} className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5">
                    <div className="min-w-0 flex-1">
                      <span className="block truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{sender.displayName || sender.senderId}</span>
                      {sender.displayName && <span className="block truncate font-mono text-xs text-[var(--ai4j-text-dim)]">{sender.senderId}</span>}
                    </div>
                    <div className="inline-flex items-center gap-0.5 rounded-md bg-[var(--ai4j-surface-2)] p-0.5">
                      {LEVEL_OPTIONS.map(([level, key]) => (
                        <button
                          key={level}
                          type="button"
                          aria-pressed={sender.trustLevel === level}
                          data-testid={`trusted-sender-level-${sender.senderId}-${level}`}
                          disabled={busy}
                          onClick={() => updateSenderLevel(sender.senderId, level)}
                          className={
                            sender.trustLevel === level
                              ? "cursor-pointer rounded px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-text-primary)]"
                              : "cursor-pointer rounded px-1.5 py-0.5 text-xs text-[var(--ai4j-text-muted)]"
                          }
                        >
                          {t(key)}
                        </button>
                      ))}
                    </div>
                    <Button size="icon-sm" variant="ghost" data-testid={`trusted-sender-remove-${sender.senderId}`} aria-label={t("residentCeo.removeSender")} disabled={busy} onClick={() => removeSender(sender.senderId)}>
                      <Trash2 className="h-3.5 w-3.5" />
                    </Button>
                  </div>
                ))}
              </div>
            )}
            <div className="flex flex-wrap items-center gap-1.5">
              <Input data-testid="trusted-sender-id-input" value={newSenderId} disabled={busy} onChange={(e) => setNewSenderId(e.target.value)} placeholder={t("residentCeo.addSenderPlaceholder")} className="h-7 min-w-[120px] flex-1 text-[13px]" />
              <Input data-testid="trusted-sender-name-input" value={newSenderName} disabled={busy} onChange={(e) => setNewSenderName(e.target.value)} placeholder={t("residentCeo.addSenderNamePlaceholder")} className="h-7 min-w-[120px] flex-1 text-[13px]" />
              <div className="inline-flex items-center gap-0.5 rounded-md bg-[var(--ai4j-surface-2)] p-0.5">
                {LEVEL_OPTIONS.map(([level, key]) => (
                  <button
                    key={level}
                    type="button"
                    aria-pressed={newTrustLevel === level}
                    data-testid={`trusted-sender-new-level-${level}`}
                    disabled={busy}
                    onClick={() => setNewTrustLevel(level)}
                    className={
                      newTrustLevel === level
                        ? "cursor-pointer rounded px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-text-primary)]"
                        : "cursor-pointer rounded px-1.5 py-0.5 text-xs text-[var(--ai4j-text-muted)]"
                    }
                  >
                    {t(key)}
                  </button>
                ))}
              </div>
              <Button size="sm" variant="outline" data-testid="trusted-sender-add" disabled={busy || !newSenderId.trim()} onClick={addSender}>
                <Plus className="h-3 w-3" />
                <span>{t("residentCeo.addSender")}</span>
              </Button>
            </div>
          </div>

          {error && <div role="alert" data-testid="resident-ceo-policy-error" className="rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[13px] text-[var(--ai4j-danger)]">{error}</div>}
          {policy === "advisory-only" && <Badge variant="amber" data-testid="resident-ceo-policy-advisory-note">{t("residentCeo.policyAdvisoryOnlyDesc")}</Badge>}
        </div>

        <DialogFooter>
          <Button size="sm" variant="outline" disabled={busy} onClick={() => onOpenChange(false)}>{t("common.cancel")}</Button>
          <Button size="sm" variant="primary" data-testid="resident-ceo-policy-save" disabled={busy} onClick={handleSave}>
            {t(busy ? "residentCeo.saving" : "residentCeo.save")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
