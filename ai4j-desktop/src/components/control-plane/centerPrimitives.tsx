import { AlertTriangle, Check, Copy, Power, RefreshCw, SlidersHorizontal } from "lucide-react"
import { type ReactNode, useEffect, useMemo, useRef, useState } from "react"
import type { CenterSseEventFrame, CenterSupervisoryAgenda } from "@/api/centerTypes"
import { Badge, type BadgeProps } from "@/components/ui/badge"
import { Button, type ButtonProps } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import type { AcpPresetItem, DetectedCliInstallation } from "@/types"
import { CP_CARD_CLASS } from "./controlPlanePrimitives"
import { formatShortVersion } from "./harnessShared"

const ALERT_TONES = {
  amber: "border-amber-300/80 bg-amber-50/75 text-amber-900 dark:border-amber-500/35 dark:bg-amber-500/10 dark:text-amber-200",
  rose: "border-rose-300/80 bg-rose-50/80 text-rose-800 dark:border-rose-500/35 dark:bg-rose-500/10 dark:text-rose-200",
  emerald: "border-emerald-300/80 bg-emerald-50/70 text-emerald-900 dark:border-emerald-500/35 dark:bg-emerald-500/10 dark:text-emerald-200",
  blue: "border-blue-200/80 bg-blue-50/60 text-blue-900 dark:border-blue-500/35 dark:bg-blue-500/10 dark:text-blue-200",
} as const

export const AlertBanner = ({
  tone, icon, title, children, testId, role, className,
}: { tone: keyof typeof ALERT_TONES, icon?: ReactNode, title?: ReactNode, children?: ReactNode, testId?: string, role?: string, className?: string }) => (
  <div data-testid={testId} role={role} className={cn("rounded-xl border px-3 py-2 text-[12px]", ALERT_TONES[tone], className)}>
    {title ? (<><div className="flex items-center gap-1.5 font-semibold">{icon}<span>{title}</span></div>{children}</>)
      : icon ? (<div className="flex items-center gap-2">{icon}<div className="min-w-0 flex-1">{children}</div></div>)
      : children}
  </div>
)

export const DashedEmpty = ({ children, className }: { children: ReactNode, className?: string }) => (
  <div className={cn("rounded-xl border border-dashed border-zinc-300/80 p-4 text-center text-[12px] text-zinc-500 dark:border-zinc-700", className)}>{children}</div>
)

export const SelectBox = ({
  value, onChange, options, testId, ariaLabel, className,
}: { value: string, onChange: (value: string) => void, options: ReadonlyArray<{ value: string, label: string }>, testId?: string, ariaLabel?: string, className?: string }) => (
  <select data-testid={testId} aria-label={ariaLabel} value={value} onChange={(e) => onChange(e.target.value)} className={cn("h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] dark:border-zinc-700 dark:bg-zinc-950", className)}>
    {options.map((opt) => <option key={opt.value} value={opt.value}>{opt.label}</option>)}
  </select>
)

export const CopyActionButton = ({
  copied, label, copiedLabel, onClick, variant = "outline", testId,
}: { copied: boolean, label: string, copiedLabel: string, onClick: () => void, variant?: ButtonProps["variant"], testId?: string }) => (
  <Button size="sm" variant={variant} data-testid={testId} onClick={onClick}>
    {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}<span>{copied ? copiedLabel : label}</span>
  </Button>
)

interface ServiceCardShellProps {
  prefix: string, icon: ReactNode, title: string, subtitle: string, stateLabel: string, stateVariant: BadgeProps["variant"]
  extraBadge?: ReactNode, busy: boolean, loading: boolean, active: boolean, configOpen: boolean
  refreshLabel: string, configLabel: string, toggleLabel: string, toggleAsSwitch?: boolean
  onRefresh: () => void, onToggleConfig: () => void, onToggleActive: () => void
  metrics: ReadonlyArray<{ id?: string, label: ReactNode, value: ReactNode, title?: string }>
  unavailable: boolean, unavailableTitle: string, unavailableBody: ReactNode, error: string | null, children?: ReactNode
}

export const ServiceCardShell = ({
  prefix, icon, title, subtitle, stateLabel, stateVariant, extraBadge, busy, loading, active,
  refreshLabel, configLabel, toggleLabel, toggleAsSwitch, onRefresh, onToggleConfig, onToggleActive,
  metrics, unavailable, unavailableTitle, unavailableBody, error, children,
}: ServiceCardShellProps) => (
  <div data-testid={`${prefix}-card`} className={`${CP_CARD_CLASS} p-4`}>
    <div className="flex flex-wrap items-start justify-between gap-3">
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2">
          {icon}<h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">{title}</h3>
          <Badge data-testid={`${prefix}-state`} variant={stateVariant}>{stateLabel}</Badge>{extraBadge}
        </div>
        <p className="mt-0.5 text-[12px] text-zinc-500 dark:text-zinc-400">{subtitle}</p>
      </div>
      <div className="flex flex-wrap items-center gap-1.5">
        <Button size="sm" variant="ghost" data-testid={`${prefix}-refresh`} disabled={busy} onClick={onRefresh}><RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} /><span>{refreshLabel}</span></Button>
        <Button size="sm" variant="outline" data-testid={`${prefix}-config-btn`} onClick={onToggleConfig}><SlidersHorizontal className="h-3.5 w-3.5" /><span>{configLabel}</span></Button>
        <Button size="sm" variant={active ? "outline" : "primary"} role={toggleAsSwitch ? "switch" : undefined} aria-checked={toggleAsSwitch ? active : undefined} data-testid={`${prefix}-toggle`} disabled={busy} onClick={onToggleActive}><Power className="h-3.5 w-3.5" /><span>{toggleLabel}</span></Button>
      </div>
    </div>
    <div className="mt-3 grid grid-cols-2 gap-2 text-[11.5px] sm:grid-cols-4">
      {metrics.map((m, idx) => (
        <div key={m.id || idx} className="rounded-xl border border-zinc-200/75 bg-zinc-50/75 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-950/60">
          <div className="text-zinc-500">{m.label}</div>
          <div data-testid={m.id} title={m.title} className="mt-0.5 truncate font-mono font-medium text-zinc-900 dark:text-zinc-100">{m.value}</div>
        </div>
      ))}
    </div>
    {unavailable && <AlertBanner tone="amber" testId={`${prefix}-unavailable-hint`} className="mt-3 p-3" icon={<AlertTriangle className="h-4 w-4 shrink-0" />} title={unavailableTitle}>{unavailableBody}</AlertBanner>}
    {error && <AlertBanner tone="rose" testId={`${prefix}-error`} className="mt-3">{error}</AlertBanner>}
    {children}
  </div>
)

export function useClipboardCopy(onToast?: (msg: string) => void, copiedText = "Copied") {
  const [copiedKey, setCopiedKey] = useState<string | null>(null)
  const copy = async (key: string, value: string) => {
    try {
      await navigator.clipboard.writeText(value)
      setCopiedKey(key)
      onToast?.(copiedText)
      setTimeout(() => setCopiedKey((prev) => (prev === key ? null : prev)), 1800)
    } catch {
      onToast?.(value)
    }
  }
  return { copiedKey, copy }
}

export function useSseEventRefresh(recentEvents: CenterSseEventFrame[], eventType: string, onTrigger: () => void) {
  const latestKey = useMemo(() => {
    const ev = recentEvents.find((item) => item.eventType === eventType)
    return ev ? `${ev.eventId}:${ev.seq}` : ""
  }, [recentEvents, eventType])
  const lastSeenRef = useRef<string>(latestKey)
  const triggerRef = useRef(onTrigger)
  triggerRef.current = onTrigger
  useEffect(() => {
    if (latestKey && latestKey !== lastSeenRef.current) {
      lastSeenRef.current = latestKey
      triggerRef.current()
    }
  }, [latestKey])
}

export const scopeMatches = (effectiveScope: string, scopeKey?: string | null): boolean =>
  !effectiveScope || !scopeKey || scopeKey === effectiveScope || scopeKey.startsWith(`${effectiveScope}/`)

export const filterAgendaByScope = (agenda: CenterSupervisoryAgenda | null, scope: string): CenterSupervisoryAgenda | null =>
  !agenda || !scope ? agenda : {
    ...agenda,
    awaitingRuling: (agenda.awaitingRuling ?? []).filter((i) => scopeMatches(scope, i.scopeKey)),
    answeredPendingFollowUp: (agenda.answeredPendingFollowUp ?? []).filter((i) => scopeMatches(scope, i.scopeKey)),
  }

export const badgeFromMap = (map: Partial<Record<string, BadgeProps["variant"]>>, status?: string | null): BadgeProps["variant"] =>
  map[(status || "").toUpperCase()] ?? "default"

export function enrichAcpPresets(presets: AcpPresetItem[], detectedInstallations: DetectedCliInstallation[]) {
  const byKind = new Map(detectedInstallations.filter((i) => i.kindId).map((i) => [i.kindId!.toLowerCase(), i]))
  return presets.map((preset) => {
    const d = preset.clientKind ? byKind.get(preset.clientKind.toLowerCase()) : undefined
    const isInstalled = Boolean(preset.installed || d)
    return {
      preset, label: preset.name || preset.label || preset.id, isInstalled,
      isCliOnly: isInstalled && !preset.builtin && preset.detectionStatus === "cli-only",
      version: formatShortVersion(preset.version || d?.version),
      rawVersion: preset.rawVersion || d?.rawVersion || d?.version || null,
      executablePath: preset.executablePath || d?.executablePath || null,
    }
  })
}
