import { ArrowRight, Check, Copy, Search, X } from "lucide-react"
import { type ReactNode, useState } from "react"
import { Badge, type BadgeProps } from "@/components/ui/badge"
import { Button, type ButtonProps } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"

export const CP_CARD_CLASS = "overflow-hidden rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)]"
export const CP_DIVIDER_CLASS = "divide-y divide-[var(--ai4j-border-subtle)]"

export interface SectionHeaderProps {
  title?: ReactNode
  subtitle?: ReactNode
  icon?: ReactNode
  count?: number | string
  badge?: ReactNode
  actions?: ReactNode
  className?: string
}

export function SectionHeader({ title, subtitle, icon, count, badge, actions, className }: SectionHeaderProps) {
  return (
    <div className={cn("flex flex-wrap items-center justify-between gap-2", className)}>
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
          {icon}
          <span className="truncate">{title}</span>
          {count !== undefined && <span className="font-mono text-[12px] font-normal tabular-nums text-[var(--ai4j-text-muted)]">{count}</span>}
          {badge}
        </div>
        {subtitle && <div className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{subtitle}</div>}
      </div>
      {actions && <div className="flex shrink-0 flex-wrap items-center gap-2">{actions}</div>}
    </div>
  )
}

export interface SectionCardProps extends SectionHeaderProps {
  children: ReactNode
  divide?: boolean
  padded?: boolean
  headerLink?: { label: string; onClick: () => void }
  bodyClassName?: string
  testId?: string
}

export function SectionCard({ children, divide, padded, headerLink, bodyClassName, testId, className, actions, ...hdr }: SectionCardProps) {
  const right = actions ?? (headerLink && (
    <button type="button" onClick={headerLink.onClick} className="inline-flex cursor-pointer items-center gap-1 text-[12px] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]">
      <span>{headerLink.label}</span>
      <ArrowRight className="h-3.5 w-3.5" />
    </button>
  ))
  return (
    <section data-testid={testId} className={cn(CP_CARD_CLASS, className)}>
      {hdr.title && <SectionHeader {...hdr} actions={right} className="border-b border-[var(--ai4j-border-subtle)] px-4 py-3" />}
      <div className={cn(divide && CP_DIVIDER_CLASS, padded && "px-4 py-3.5", bodyClassName)}>{children}</div>
    </section>
  )
}

export function StatusPill({ label, variant = "default", dotClass, mono, className, children }: { label?: ReactNode; variant?: BadgeProps["variant"]; dotClass?: string; mono?: boolean; className?: string; children?: ReactNode }) {
  return (
    <Badge variant={variant} className={cn(mono && "font-mono text-[12px]", className)}>
      {dotClass && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", dotClass)} />}
      {label ?? children}
    </Badge>
  )
}

export interface KvItem {
  key?: string
  label: ReactNode
  value: ReactNode
  hint?: ReactNode
  icon?: ReactNode
  tone?: string
  mono?: boolean
  onClick?: () => void
  testId?: string
}

const KV_COLS = {
  2: "grid-cols-[repeat(auto-fit,minmax(220px,1fr))]",
  3: "grid-cols-[repeat(auto-fit,minmax(180px,1fr))]",
  4: "grid-cols-[repeat(auto-fit,minmax(150px,1fr))]",
}

export function KvGrid({ items, columns = 4, compact, className }: { items: KvItem[]; columns?: 2 | 3 | 4; compact?: boolean; className?: string }) {
  return (
    <div className={cn("grid gap-3", KV_COLS[columns], className)}>
      {items.map((item, idx) => {
        const body = (
          <>
            <div className="flex items-center justify-between gap-2 text-xs text-[var(--ai4j-text-muted)]">
              <span className="truncate">{item.label}</span>
              {item.icon ?? (item.onClick && <ArrowRight className="h-3.5 w-3.5 opacity-0 transition-opacity duration-250 ease-out group-hover:opacity-100" />)}
            </div>
            <div className={cn("mt-1 font-semibold tracking-tight", compact ? "text-[14px]" : "text-[20px]", item.mono !== false && "font-mono", item.tone || "text-[var(--ai4j-text-primary)]")}>
              {item.value}
            </div>
            {item.hint && <div className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{item.hint}</div>}
          </>
        )
        const cls = cn("min-w-0 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] text-left", compact ? "px-3.5 py-2.5" : "px-4 py-3.5")
        return item.onClick ? (
          <button key={item.key ?? idx} type="button" data-testid={item.testId} onClick={item.onClick} className={cn(cls, "ai4j-interactive group cursor-pointer hover:border-[var(--ai4j-border-strong)]")}>
            {body}
          </button>
        ) : (
          <div key={item.key ?? idx} data-testid={item.testId} className={cls}>{body}</div>
        )
      })}
    </div>
  )
}

export function FieldRow({ label, hint, description, horizontal, className, children }: { label: ReactNode; hint?: ReactNode; description?: ReactNode; horizontal?: boolean; className?: string; children: ReactNode }) {
  if (horizontal) {
    return (
      <div className={cn("flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12px]", className)}>
        <div className="min-w-0 flex-1">
          <div className="font-medium text-[var(--ai4j-text-primary)]">{label}</div>
          {description && <div className="mt-0.5 text-[12px] text-[var(--ai4j-text-dim)]">{description}</div>}
        </div>
        <div className="flex shrink-0 flex-wrap items-center gap-2.5">{children}</div>
      </div>
    )
  }
  return (
    <div className={cn("space-y-1", className)}>
      <label className="block text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{label}</label>
      {children}
      {hint && <div className="text-[12px] text-[var(--ai4j-text-dim)]">{hint}</div>}
    </div>
  )
}

export function SearchField({ value, onChange, placeholder, clearLabel = "Clear", className, inputClassName, testId }: { value: string; onChange: (value: string) => void; placeholder?: string; clearLabel?: string; className?: string; inputClassName?: string; testId?: string }) {
  return (
    <div className={cn("relative", className)}>
      <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
      <Input type="text" data-testid={testId} value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} className={cn("rounded-xl pr-7 pl-8 text-[12px]", inputClassName)} />
      {value && (
        <button type="button" onClick={() => onChange("")} aria-label={clearLabel} className="absolute top-1/2 right-2 -translate-y-1/2 cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]">
          <X className="h-3 w-3" />
        </button>
      )}
    </div>
  )
}

export function EmptyState({ icon, title, description, action, compact, className, testId }: { icon?: ReactNode; title: ReactNode; description?: ReactNode; action?: ReactNode; compact?: boolean; className?: string; testId?: string }) {
  return (
    <div data-testid={testId} className={cn("flex flex-col items-center justify-center text-center", compact ? "px-5 py-7" : "px-6 py-10", className)}>
      {icon && <div className="mb-2 text-[var(--ai4j-text-dim)]">{icon}</div>}
      <div className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{title}</div>
      {description && <div className="mt-1 max-w-md text-[12px] text-[var(--ai4j-text-dim)]">{description}</div>}
      {action && <div className="mt-3">{action}</div>}
    </div>
  )
}

export interface ActionBarItem {
  key?: string
  label: ReactNode
  icon?: ReactNode
  onClick: () => void
  variant?: ButtonProps["variant"]
  size?: ButtonProps["size"]
  disabled?: boolean
  testId?: string
}

export function ActionBar({ items, children, align = "end", className }: { items?: ActionBarItem[]; children?: ReactNode; align?: "start" | "end" | "between"; className?: string }) {
  const alignCls = align === "between" ? "justify-between" : align === "start" ? "justify-start" : "justify-end"
  return (
    <div className={cn("flex flex-wrap items-center gap-2", alignCls, className)}>
      {items?.map((item, idx) => (
        <Button key={item.key ?? idx} size={item.size ?? "sm"} variant={item.variant ?? "outline"} disabled={item.disabled} data-testid={item.testId} onClick={item.onClick}>
          {item.icon}
          <span>{item.label}</span>
        </Button>
      ))}
      {children}
    </div>
  )
}

const MODAL_W = { sm: "max-w-sm", md: "max-w-md", lg: "max-w-lg", xl: "max-w-xl" }

export function CompactModal({ open, onOpenChange, title, description, maxWidth = "md", footer, children, contentClassName, testId }: { open: boolean; onOpenChange: (open: boolean) => void; title: ReactNode; description?: ReactNode; maxWidth?: keyof typeof MODAL_W; footer?: ReactNode; children: ReactNode; contentClassName?: string; testId?: string }) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent data-testid={testId} className={cn(MODAL_W[maxWidth], contentClassName)}>
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          {description && <DialogDescription>{description}</DialogDescription>}
        </DialogHeader>
        <div className="space-y-3 py-2">{children}</div>
        {footer && <DialogFooter>{footer}</DialogFooter>}
      </DialogContent>
    </Dialog>
  )
}

export interface DataTableColumn<T> {
  id: string
  header: ReactNode
  align?: "left" | "right"
  className?: string
  render: (row: T) => ReactNode
}

export function DataTable<T>({ columns, rows, getRowKey, onRowClick, isRowActive, emptyText, className, testId }: { columns: DataTableColumn<T>[]; rows: T[]; getRowKey: (row: T, index: number) => string; onRowClick?: (row: T) => void; isRowActive?: (row: T) => boolean; emptyText?: ReactNode; className?: string; testId?: string }) {
  if (rows.length === 0) return <EmptyState compact title={emptyText || "-"} testId={testId} />
  return (
    <div data-testid={testId} className={cn("overflow-x-auto", className)}>
      <table className="w-full border-collapse text-left text-[12px]">
        <thead>
          <tr className="border-b border-[var(--ai4j-border-subtle)] text-[12px] font-medium text-[var(--ai4j-text-dim)]">
            {columns.map((c) => <th key={c.id} className={cn("px-4 py-2 font-medium", c.align === "right" && "text-right", c.className)}>{c.header}</th>)}
          </tr>
        </thead>
        <tbody className={CP_DIVIDER_CLASS}>
          {rows.map((row, idx) => (
            <tr key={getRowKey(row, idx)} onClick={onRowClick ? () => onRowClick(row) : undefined} className={cn(onRowClick && "cursor-pointer hover:bg-[var(--ai4j-alpha-subtle)]", isRowActive?.(row) && "bg-[var(--ai4j-accent-soft)]")}>
              {columns.map((c) => <td key={c.id} className={cn("px-4 py-2.5", c.align === "right" && "text-right", c.className)}>{c.render(row)}</td>)}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

export function CopyButton({ text, label, copiedLabel, title, className }: { text: string; label?: ReactNode; copiedLabel?: ReactNode; title?: string; className?: string }) {
  const [copied, setCopied] = useState(false)
  const copy = () => {
    void navigator.clipboard?.writeText(text)
    setCopied(true)
    window.setTimeout(() => setCopied(false), 1400)
  }
  return (
    <button type="button" title={title} onClick={copy} className={cn("inline-flex cursor-pointer items-center gap-1 rounded px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]", className)}>
      {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3 opacity-80" />}
      {(copied ? copiedLabel : label) && <span>{copied ? (copiedLabel ?? label) : label}</span>}
    </button>
  )
}

const PAGE_W = { "3xl": "max-w-3xl", "4xl": "max-w-4xl", "5xl": "max-w-5xl", "6xl": "max-w-6xl" }

export function PageShell({ maxWidth = "4xl", className, innerClassName, testId, children }: { maxWidth?: keyof typeof PAGE_W; className?: string; innerClassName?: string; testId?: string; children: ReactNode }) {
  return (
    <div data-testid={testId} className={cn("min-h-0 flex-1 overflow-y-auto px-7 py-6", className)}>
      <div className={cn("mx-auto space-y-5", PAGE_W[maxWidth], innerClassName)}>{children}</div>
    </div>
  )
}
