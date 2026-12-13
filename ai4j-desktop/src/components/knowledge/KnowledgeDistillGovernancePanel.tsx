import { Info, ShieldCheck } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { DistillRedactedItem, DistillTargetScope } from "@/api/knowledgeV2Client"

export interface KnowledgeDistillGovernancePanelProps {
  redactedItems: DistillRedactedItem[]
  targetScope: DistillTargetScope
  confirmed: boolean
  disabled?: boolean
  onChangeTargetScope: (scope: DistillTargetScope) => void
  onChangeConfirmed: (confirmed: boolean) => void
}

export function KnowledgeDistillGovernancePanel({
  redactedItems,
  targetScope,
  confirmed,
  disabled = false,
  onChangeTargetScope,
  onChangeConfirmed,
}: KnowledgeDistillGovernancePanelProps) {
  const { t } = useTranslation()

  return (
    <div className="flex flex-col gap-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3.5">
      {/* 1. Desensitized Preview */}
      <div
        data-testid="w11-distill-desensitized-preview"
        className="flex flex-col gap-1.5 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5"
      >
        <div className="flex items-center justify-between gap-2 text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
          <span className="inline-flex items-center gap-1.5">
            <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-success)]" />
            <span>{t("knowledgeV3.w11.distill.desensitizedHeading")}</span>
          </span>
          <span className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.w11.distill.redactedCount", { count: redactedItems.length })}
          </span>
        </div>
        {redactedItems.length === 0 ? (
          <div className="text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.w11.distill.desensitizedClean")}
          </div>
        ) : (
          <ul className="flex flex-col gap-1 text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">
            {redactedItems.map((item, idx) => (
              <li
                key={`${item.category}-${item.field}-${idx}`}
                className="flex flex-wrap items-center gap-2 rounded border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-1 font-mono"
              >
                <span className="font-semibold text-[var(--ai4j-warning)]">{item.category}</span>
                <span className="text-[var(--ai4j-text-muted)]">{item.field}</span>
                <span className="text-[var(--ai4j-text-dim)]">{item.originalMasked}</span>
                <span className="text-[var(--ai4j-success)]">{item.replacement}</span>
              </li>
            ))}
          </ul>
        )}
      </div>

      {/* 2. Target Scope Selector */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <label
          htmlFor="w11-distill-scope-select"
          className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]"
        >
          {t("knowledgeV3.w11.distill.targetScopeLabel")}
        </label>
        <select
          id="w11-distill-scope-select"
          data-testid="w11-distill-scope-select"
          disabled={disabled}
          value={targetScope}
          onChange={(e) => onChangeTargetScope(e.target.value as DistillTargetScope)}
          className="h-8 min-w-[160px] rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)]"
        >
          <option value="PERSONAL">{t("knowledgeV3.w11.distill.scopePersonal")}</option>
          <option value="PROJECT">{t("knowledgeV3.w11.distill.scopeProject")}</option>
          <option value="TEAM">{t("knowledgeV3.w11.distill.scopeTeam")}</option>
        </select>
      </div>

      {/* 3. Non-Decision Invariant Notice */}
      <div
        data-testid="w11-distill-non-decision-notice"
        className="flex items-start gap-2 rounded-lg border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] px-3 py-2 text-[12px] leading-relaxed text-[var(--ai4j-accent)]"
      >
        <Info className="mt-0.5 h-3.5 w-3.5 shrink-0" />
        <span>{t("knowledgeV3.w11.distill.nonDecisionNotice")}</span>
      </div>

      {/* 4. Explicit Confirmation Checkbox */}
      <label className="flex cursor-pointer items-start gap-2 text-[12px] leading-relaxed text-[var(--ai4j-text-primary)]">
        <input
          type="checkbox"
          data-testid="w11-distill-confirm-checkbox"
          checked={confirmed}
          disabled={disabled}
          onChange={(e) => onChangeConfirmed(e.target.checked)}
          className="mt-0.5 h-4 w-4 rounded accent-[var(--ai4j-accent)]"
        />
        <span>{t("knowledgeV3.w11.distill.confirmCheckboxLabel")}</span>
      </label>
    </div>
  )
}
