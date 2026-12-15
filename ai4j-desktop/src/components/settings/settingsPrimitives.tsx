import { AlertCircle } from "lucide-react"
import type React from "react"
import { createContext, useCallback, useContext, useState } from "react"
import type { SettingsSectionId } from "@/components/settings/settingsIds"
import { cn } from "@/lib/utils"

export const SettingsNavContext = createContext<((section: SettingsSectionId) => void) | null>(null)
export const useSettingsNavigate = () => useContext(SettingsNavContext)

export const SETTINGS_CARD_CLS = "border-t border-[var(--ai4j-border-subtle)]"
export const SETTINGS_DIVIDE_CARD_CLS = "divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]"
export const SETTINGS_INPUT_CLS = "h-8 rounded-lg bg-[var(--ai4j-surface-elevated)] px-2.5 text-xs text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none ring-1 ring-[var(--ai4j-border-subtle)] focus:ring-[var(--ai4j-accent)]"
export const SETTINGS_BTN_CLS = "inline-flex h-8 items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-elevated)] px-3 text-xs font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)] transition-colors duration-200 hover:bg-[var(--ai4j-surface-2)] disabled:opacity-50 cursor-pointer"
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

export const SettingsSectionHeader = ({ icon, title, actions, className }: {
  icon?: React.ReactNode; title: React.ReactNode; subtitle?: React.ReactNode; actions?: React.ReactNode; className?: string
}) => (
  <div className={cn("flex flex-wrap items-center justify-between gap-x-3 gap-y-2 px-0", className)}>
    <div className="min-w-0 max-w-full">
      <h2 className="flex shrink-0 items-center gap-2 whitespace-nowrap text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{icon}<span>{title}</span></h2>
    </div>
    {actions && <div className="flex max-w-full shrink-0 flex-wrap items-center gap-2">{actions}</div>}
  </div>
)

export const SettingsRow = ({ title, icon, badge, description, control, children, testId, className }: {
  title: React.ReactNode; icon?: React.ReactNode; badge?: React.ReactNode; description?: React.ReactNode
  control?: React.ReactNode; children?: React.ReactNode; testId?: string; className?: string
}) => (
  <div data-testid={testId} className={cn("px-0 py-3.5", className)}>
    <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2">
      <div className="min-w-[180px] flex-1">
        <div className="flex flex-wrap items-center gap-2 text-[14px] font-medium text-[var(--ai4j-text-primary)]">{icon}<span>{title}</span>{badge}</div>
        {description && <div className="mt-0.5 text-xs text-[var(--ai4j-text-muted)]">{description}</div>}
      </div>
      {control && <div className="flex shrink-0 items-center gap-2">{control}</div>}
    </div>
    {children}
  </div>
)

const ALERT_TONES = {
  danger: "border-[var(--radix-red-6)] bg-[var(--radix-red-3)] text-[var(--radix-red-11)]",
  warning: "border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]",
  success: "border-[var(--radix-green-6)] bg-[var(--radix-green-3)] text-[var(--radix-green-11)]",
  info: "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]",
} as const

export const SettingsAlert = ({ tone = "danger", children, icon, action, role, testId, className }: {
  tone?: keyof typeof ALERT_TONES; children: React.ReactNode; icon?: React.ReactNode; action?: React.ReactNode; role?: string; testId?: string; className?: string
}) => (
  <div role={role} data-testid={testId} className={cn("flex items-center justify-between gap-2.5 rounded-[var(--ai4j-radius-md)] border px-3.5 py-2.5 text-[12px]", ALERT_TONES[tone], className)}>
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
    <div className="flex items-center justify-between gap-2"><label className="text-[12px] font-medium text-[var(--ai4j-text-muted)]">{label}</label>{right}</div>
    {children}
  </div>
)

export const EmptyDashedBox = ({ children, className }: { children: React.ReactNode; className?: string }) => (
  <div className={cn("rounded-[var(--ai4j-radius-lg)] border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-6 text-center text-[12px] text-[var(--ai4j-text-muted)]", className)}>{children}</div>
)
