import { AlertCircle, CheckCircle2, Loader2, MoreHorizontal, Search, X } from "lucide-react"
import type { ReactNode } from "react"
import { Button } from "@/components/ui/button"
import { DropdownMenu, DropdownMenuContent, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"

export const LIST_CARD_CLS = "divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
export const FLAT_LIST_CLS = "divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]"
export const ROW_ICON_CLS = "flex size-8 shrink-0 items-center justify-center rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]"
export const MODAL_SECTION_CLS = "space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4"
export const COMPACT_INPUT_CLS = "h-8 flex-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)]"

export const chipCls = (active: boolean, extra?: string) => cn(
  "rounded-lg border px-2.5 py-1 text-[12px] font-medium transition-colors cursor-pointer",
  active ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]",
  extra,
)

export function ModalField({ label, required, hint, mutedLabel, className, children }: { label: ReactNode; required?: boolean; hint?: ReactNode; mutedLabel?: boolean; className?: string; children: ReactNode }) {
  return (
    <div className={cn("space-y-1", className)}>
      <label className={cn("flex items-center gap-1.5 text-[12px]", mutedLabel ? "text-[var(--ai4j-text-secondary)]" : "font-medium text-[var(--ai4j-text-primary)]")}>
        {label}{required && <span className="text-[var(--ai4j-danger)]">*</span>}
      </label>
      {children}
      {hint && <p className="text-[12px] leading-relaxed text-[var(--ai4j-text-dim)]">{hint}</p>}
    </div>
  )
}

export function ModalAlert({ tone = "error", action, className, children }: { tone?: "error" | "success"; action?: ReactNode; className?: string; children: ReactNode }) {
  const Icon = tone === "success" ? CheckCircle2 : AlertCircle
  return (
    <div className={cn("flex items-start justify-between gap-2 rounded-xl border px-3 py-2 text-[12px]", tone === "success" ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300" : "border-rose-500/30 bg-rose-500/10 text-[var(--ai4j-danger)]", className)}>
      <div className="flex min-w-0 flex-1 items-start gap-2"><Icon className="mt-0.5 h-4 w-4 shrink-0" /><div className="min-w-0 flex-1 leading-relaxed">{children}</div></div>
      {action}
    </div>
  )
}

export function ModalSwitchRow({ checked, onCheckedChange, label, className }: { checked: boolean; onCheckedChange: (v: boolean) => void; label: ReactNode; className?: string }) {
  return <div className={cn("flex items-center gap-2 text-[12px] text-[var(--ai4j-text-secondary)]", className)}><Switch size="sm" checked={checked} onCheckedChange={onCheckedChange} /><span>{label}</span></div>
}

export function ModalCloseButton({ onClick, disabled, ariaLabel = "Close", className }: { onClick: () => void; disabled?: boolean; ariaLabel?: string; className?: string }) {
  return <button type="button" disabled={disabled} onClick={onClick} aria-label={ariaLabel} className={cn("rounded-lg p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer", className)}><X className="h-4 w-4" /></button>
}

export function ModalFooterButtons({ cancelLabel, submitLabel, onCancel, onSubmit, cancelDisabled, submitDisabled, submitting, submitIcon, cancelVariant = "ghost" }: {
  cancelLabel: string; submitLabel: string; onCancel: () => void; onSubmit: () => void
  cancelDisabled?: boolean; submitDisabled?: boolean; submitting?: boolean; submitIcon?: ReactNode; cancelVariant?: "ghost" | "outline"
}) {
  return (
    <>
      <Button variant={cancelVariant} size="sm" disabled={cancelDisabled} onClick={onCancel}>{cancelLabel}</Button>
      <Button variant="primary" size="sm" disabled={submitDisabled} onClick={onSubmit}>{submitting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : submitIcon}<span>{submitLabel}</span></Button>
    </>
  )
}

export function SearchBox({ value, onChange, placeholder, clearAriaLabel, variant = "default", className, inputClassName }: { value: string; onChange: (v: string) => void; placeholder: string; clearAriaLabel: string; variant?: "default" | "compact"; className?: string; inputClassName?: string }) {
  const compact = variant === "compact"
  return (
    <div className={cn("relative flex items-center", className)}>
      <Search className={cn("pointer-events-none absolute h-3.5 w-3.5 text-[var(--ai4j-text-dim)]", compact ? "left-2.5" : "left-3")} />
      <input
        type="text"
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={placeholder}
        className={cn(
          compact
            ? "h-8 w-full rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] pr-7 pl-8 text-xs text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] transition-colors focus:border-[var(--ai4j-accent)] focus:outline-none"
            : "h-9 w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] pr-8 pl-9 text-xs text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none",
          inputClassName,
        )}
      />
      {value && <button type="button" onClick={() => onChange("")} aria-label={clearAriaLabel} className={cn("absolute rounded-md p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer", compact ? "right-2" : "right-2.5")}><X className="h-3.5 w-3.5" /></button>}
    </div>
  )
}

export function EmptyStateCard({ icon, title, description, action, clearLabel, onClear, stateKind = "missing", variant = "card", testId, className }: { icon?: ReactNode; title: ReactNode; description?: ReactNode; action?: ReactNode; clearLabel?: string; onClear?: () => void; stateKind?: "missing" | "no-permission" | "disconnected"; variant?: "card" | "flat"; testId?: string; className?: string }) {
  const flat = variant === "flat"
  return (
    <div
      data-testid={testId}
      data-empty-state-kind={stateKind}
      className={cn(
        flat
          ? "flex flex-col items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-alpha-subtle)] px-6 py-10 text-center"
          : "flex flex-col items-center justify-center rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-10 text-center",
        className,
      )}
    >
      {icon && (
        <div className={cn(flat ? "flex size-9 items-center justify-center rounded-lg bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]" : "flex size-10 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]")}>
          {icon}
        </div>
      )}
      <p className={cn("text-[14px] font-medium text-[var(--ai4j-text-primary)]", icon && (flat ? "mt-3" : "mt-4"))}>{title}</p>
      {description && <p className="mt-1.5 max-w-sm text-xs leading-relaxed text-[var(--ai4j-text-muted)]">{description}</p>}
      {action && <div className="mt-4">{action}</div>}
      {!action && clearLabel && onClear && <button type="button" onClick={onClear} className="mt-3 text-xs font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer">{clearLabel}</button>}
    </div>
  )
}

export function PillTabBar<T extends string>({ items, value, onChange, role, testIdPrefix, variant = "pill", className, activeCls, btnCls = "px-2.5 py-1 text-xs" }: {
  items: ReadonlyArray<{ id: T; label: ReactNode; count?: number; icon?: ReactNode }>
  value: T; onChange: (v: T) => void; role?: "tablist"; testIdPrefix?: string; variant?: "pill" | "flat"; className?: string; activeCls?: string; btnCls?: string
}) {
  const flat = variant === "flat"
  const resolvedActiveCls = activeCls ?? (flat ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs")
  return (
    <div role={role} className={cn(flat ? "flex max-w-full items-center gap-1 overflow-x-auto" : "flex max-w-full items-center gap-1 overflow-x-auto rounded-xl bg-[var(--ai4j-surface-2)] p-1", className)}>
      {items.map((item) => (
        <button key={item.id} type="button" role={role ? "tab" : undefined} aria-selected={role ? value === item.id : undefined} data-testid={testIdPrefix ? `${testIdPrefix}${item.id}` : undefined} onClick={() => onChange(item.id)}
          className={cn("inline-flex shrink-0 items-center gap-1.5 rounded-lg transition-colors cursor-pointer", btnCls, value === item.id ? resolvedActiveCls : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
          {item.icon}<span>{item.label}</span>
          {typeof item.count === "number" && <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">{item.count}</span>}
        </button>
      ))}
    </div>
  )
}

export function SectionList({ title, count, emptyText, emptyDescription, emptyIcon, emptyAction, emptyStateKind, emptyTestId, variant = "card", children }: { title?: string; count: number; emptyText: string; emptyDescription?: ReactNode; emptyIcon?: ReactNode; emptyAction?: ReactNode; emptyStateKind?: "missing" | "no-permission" | "disconnected"; emptyTestId?: string; variant?: "card" | "flat"; children: ReactNode }) {
  const flat = variant === "flat"
  return (
    <div className="space-y-2">
      {title && <div className={cn("flex items-center justify-between text-xs font-medium text-[var(--ai4j-text-muted)]", !flat && "px-1")}><span>{title}</span><span className="font-mono text-xs tabular-nums">{count}</span></div>}
      {count === 0 ? <EmptyStateCard variant={variant} icon={emptyIcon} title={emptyText} description={emptyDescription} action={emptyAction} stateKind={emptyStateKind} testId={emptyTestId} className="py-10" /> : <div className={flat ? FLAT_LIST_CLS : LIST_CARD_CLS}>{children}</div>}
    </div>
  )
}

export function ListRow({ leading, title, sub, right, className }: { leading?: ReactNode; title: ReactNode; sub?: ReactNode; right?: ReactNode; className?: string }) {
  return (
    <div className={cn("group flex flex-wrap items-center justify-between gap-3 px-4 py-3", className)}>
      {leading ? (
        <div className="flex min-w-0 flex-1 items-center gap-3">
          {leading}
          <div className="min-w-0 flex-1"><div className="flex flex-wrap items-center gap-2">{title}</div>{sub}</div>
        </div>
      ) : (
        <div className="min-w-0 flex-1"><div className="flex flex-wrap items-center gap-2">{title}</div>{sub}</div>
      )}
      {right && <div className="flex shrink-0 items-center gap-2">{right}</div>}
    </div>
  )
}

export function RowActionMenu({ title, children }: { title: string; children: ReactNode }) {
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button type="button" title={title} aria-label={title} className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] opacity-60 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 focus-visible:opacity-100 data-[state=open]:opacity-100 cursor-pointer"><MoreHorizontal className="h-4 w-4" /></button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-36">{children}</DropdownMenuContent>
    </DropdownMenu>
  )
}
