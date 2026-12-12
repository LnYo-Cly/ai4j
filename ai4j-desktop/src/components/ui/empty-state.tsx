import type { ReactNode } from "react"
import { cn } from "@/lib/utils"

export type EmptyStateKind = "missing" | "no-permission" | "disconnected"

export interface StructuredEmptyStateProps {
  kind: EmptyStateKind
  icon: ReactNode
  title: ReactNode
  description: ReactNode
  primaryAction?: ReactNode
  secondaryLinks?: ReactNode
  meta?: ReactNode
  dashed?: boolean
  testId?: string
  className?: string
}

export function StructuredEmptyState({
  kind,
  icon,
  title,
  description,
  primaryAction,
  secondaryLinks,
  meta,
  dashed = false,
  testId,
  className,
}: StructuredEmptyStateProps) {
  return (
    <div
      data-testid={testId}
      data-empty-state-kind={kind}
      className={cn(
        "flex flex-col items-center justify-center rounded-2xl border bg-[var(--ai4j-surface-elevated)] px-6 py-10 text-center",
        dashed
          ? "border-dashed border-[var(--ai4j-border-default)]"
          : "border-[var(--ai4j-border-default)]",
        className,
      )}
    >
      <div className="flex size-10 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]">
        {icon}
      </div>
      <h3 className="mt-4 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{title}</h3>
      <p className="mt-1.5 max-w-sm text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
        {description}
      </p>
      {meta && <div className="mt-3">{meta}</div>}
      {primaryAction && <div className="mt-4 flex items-center justify-center">{primaryAction}</div>}
      {secondaryLinks && (
        <div className="mt-3 flex flex-wrap items-center justify-center gap-4 text-[12px] text-[var(--ai4j-text-muted)]">
          {secondaryLinks}
        </div>
      )}
    </div>
  )
}
