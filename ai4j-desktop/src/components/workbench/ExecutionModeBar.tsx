import { Check, Loader2, ShieldCheck, Terminal, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"

export type ComposerExecutionMode = "direct" | "governed"

export interface PendingFrozenContract {
  title: string
  goal: string
  scopeLabel: string
}

export type GovernedSubmitDecision =
  | { action: "direct" }
  | { action: "stage"; contract: PendingFrozenContract }
  | { action: "confirm"; contract: PendingFrozenContract }

export function resolveGovernedSubmitAction(
  mode: ComposerExecutionMode,
  pendingContract: PendingFrozenContract | null,
  rawDraft: string,
  scopeLabel: string,
): GovernedSubmitDecision {
  if (mode !== "governed") return { action: "direct" }
  const draft = rawDraft.trim()
  if (!draft) {
    return pendingContract ? { action: "confirm", contract: pendingContract } : { action: "direct" }
  }
  if (!pendingContract || pendingContract.goal !== draft) {
    return {
      action: "stage",
      contract: {
        title: draft.split(/\r?\n/)[0].slice(0, 72),
        goal: draft,
        scopeLabel,
      },
    }
  }
  return { action: "confirm", contract: pendingContract }
}

export interface ExecutionModeToggleProps {
  mode: ComposerExecutionMode
  onChangeMode: (next: ComposerExecutionMode) => void
  disabled?: boolean
}

export function ExecutionModeToggle({ mode, onChangeMode, disabled = false }: ExecutionModeToggleProps) {
  const { t } = useTranslation()
  return (
    <div
      data-testid="composer-execution-mode-toggle"
      role="group"
      aria-label={t("ade.modeDirect")}
      className="inline-flex h-6 shrink-0 items-center rounded-lg bg-[var(--ai4j-surface-2)] p-0.5 text-xs"
    >
      <button
        type="button"
        disabled={disabled}
        data-testid="composer-exec-mode-direct"
        aria-pressed={mode === "direct"}
        onClick={() => onChangeMode("direct")}
        className={cn(
          "inline-flex h-5 cursor-pointer items-center gap-1 rounded-md px-2 transition-colors disabled:opacity-50",
          mode === "direct"
            ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs"
            : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
        )}
      >
        <Terminal className="h-3 w-3 shrink-0" />
        <span>{t("ade.modeDirect")}</span>
      </button>
      <button
        type="button"
        disabled={disabled}
        data-testid="composer-exec-mode-governed"
        aria-pressed={mode === "governed"}
        onClick={() => onChangeMode("governed")}
        className={cn(
          "inline-flex h-5 cursor-pointer items-center gap-1 rounded-md px-2 transition-colors disabled:opacity-50",
          mode === "governed"
            ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent-text)] shadow-2xs"
            : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
        )}
      >
        <ShieldCheck className="h-3 w-3 shrink-0" />
        <span>{t("ade.modeGoverned")}</span>
      </button>
    </div>
  )
}

export interface GovernedContractConfirmBarProps {
  contract: PendingFrozenContract
  busy?: boolean
  onConfirm: () => void
  onCancel: () => void
}

/**
 * Compact 1-step frozen contract confirmation bar (strictly max 1 confirmation before start).
 */
export function GovernedContractConfirmBar({
  contract,
  busy = false,
  onConfirm,
  onCancel,
}: GovernedContractConfirmBarProps) {
  const { t } = useTranslation()
  return (
    <div
      data-testid="governed-contract-bar"
      className="mb-2 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]/50 px-3 py-2 text-xs"
    >
      <div className="min-w-0 flex-1 space-y-0.5">
        <div className="flex items-center gap-1.5 font-semibold text-[var(--ai4j-text-primary)]">
          <ShieldCheck className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate">{t("ade.contractTitle")}</span>
          <span className="shrink-0 rounded bg-[var(--ai4j-surface-0)]/80 px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
            {contract.scopeLabel}
          </span>
        </div>
        <div className="truncate text-[var(--ai4j-text-secondary)]">{contract.goal}</div>
      </div>
      <div className="flex shrink-0 items-center gap-1.5">
        <Button size="sm" variant="ghost" data-testid="governed-contract-cancel" disabled={busy} onClick={onCancel}>
          <X className="h-3.5 w-3.5" />
          <span>{t("ade.contractCancel")}</span>
        </Button>
        <Button size="sm" variant="primary" data-testid="governed-contract-confirm" disabled={busy} onClick={onConfirm}>
          {busy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />}
          <span>{t("ade.contractConfirm")}</span>
        </Button>
      </div>
    </div>
  )
}
