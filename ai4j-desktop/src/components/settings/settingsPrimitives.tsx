import { AlertCircle } from "lucide-react"
import type React from "react"
import { useCallback, useState } from "react"
import { cn } from "@/lib/utils"

export const SETTINGS_CARD_CLS = "rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
export const SETTINGS_DIVIDE_CARD_CLS = `divide-y divide-[var(--ai4j-border-subtle)] ${SETTINGS_CARD_CLS}`
export const SETTINGS_INPUT_CLS = "h-8 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)]"
export const SETTINGS_BTN_CLS = "inline-flex h-8 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 text-[12px] font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-50 cursor-pointer"
export const toErrMsg = (err: unknown): string => (err instanceof Error ? err.message : String(err))

export function useBusyAction(onDone?: () => void) {
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const runAction = useCallback(async (key: string, fn: () => Promise<void>) => {
    setBusyKey(key)
    setErrorMsg(null)
    try {
      await fn()
      onDone?.()
    } catch (err) {
      setErrorMsg(toErrMsg(err))
    } finally {
      setBusyKey(null)
    }
  }, [onDone])
  return { busyKey, errorMsg, setErrorMsg, runAction }
}

export const SettingsSectionHeader = ({ icon, title, subtitle, actions, className }: {
  icon?: React.ReactNode; title: React.ReactNode; subtitle?: React.ReactNode; actions?: React.ReactNode; className?: string
}) => (
  <div className={cn("flex flex-wrap items-start justify-between gap-3 px-1", className)}>
    <div className="min-w-0 flex-1">
      <h2 className="flex items-center gap-2 text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{icon}<span>{title}</span></h2>
      {subtitle && <p className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{subtitle}</p>}
    </div>
    {actions && <div className="flex shrink-0 items-center gap-2">{actions}</div>}
  </div>
)

export const SettingsRow = ({ title, icon, badge, description, control, children, testId, className }: {
  title: React.ReactNode; icon?: React.ReactNode; badge?: React.ReactNode; description?: React.ReactNode
  control?: React.ReactNode; children?: React.ReactNode; testId?: string; className?: string
}) => (
  <div data-testid={testId} className={cn("px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]", className)}>
    <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5">
      <div className="min-w-[180px] flex-1">
        <div className="flex flex-wrap items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{icon}<span>{title}</span>{badge}</div>
        {description && <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{description}</div>}
      </div>
      {control && <div className="flex shrink-0 items-center gap-2">{control}</div>}
    </div>
    {children}
  </div>
)

const ALERT_TONES = {
  danger: "border-rose-500/30 bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]",
  warning: "border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-300",
  success: "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-200",
  info: "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]",
} as const

export const SettingsAlert = ({ tone = "danger", children, icon, action, role, testId, className }: {
  tone?: keyof typeof ALERT_TONES; children: React.ReactNode; icon?: React.ReactNode; action?: React.ReactNode; role?: string; testId?: string; className?: string
}) => (
  <div role={role} data-testid={testId} className={cn("flex items-center justify-between gap-2.5 rounded-xl border px-3.5 py-2.5 text-[12px]", ALERT_TONES[tone], className)}>
    <div className="flex min-w-0 flex-1 items-center gap-2">
      {icon !== undefined ? icon : tone === "danger" || tone === "warning" ? <AlertCircle className="h-3.5 w-3.5 shrink-0" /> : null}
      <div className="min-w-0 flex-1 break-words">{children}</div>
    </div>
    {action}
  </div>
)

export const LabeledField = ({ label, right, children, className }: {
  label: React.ReactNode; right?: React.ReactNode; children: React.ReactNode; className?: string
}) => (
  <div className={cn("space-y-1", className)}>
    <div className="flex items-center justify-between gap-2"><label className="text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">{label}</label>{right}</div>
    {children}
  </div>
)

export const EmptyDashedBox = ({ children, className }: { children: React.ReactNode; className?: string }) => (
  <div className={cn("rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-6 text-center text-[12px] text-[var(--ai4j-text-muted)]", className)}>{children}</div>
)
