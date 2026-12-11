import type { LucideIcon } from "lucide-react"
import { cn } from "@/lib/utils"

export interface SegmentedOption<T extends string = string> {
  value: T
  label: string
  icon?: LucideIcon
  count?: number
  disabled?: boolean
  testId?: string
}

export interface SegmentedControlProps<T extends string = string> {
  value: T
  options: readonly SegmentedOption<T>[]
  onValueChange: (value: T) => void
  size?: "xs" | "sm" | "md"
  fullWidth?: boolean
  disabled?: boolean
  className?: string
  testIdPrefix?: string
}

export function SegmentedControl<T extends string = string>({
  value,
  options,
  onValueChange,
  size = "sm",
  fullWidth = false,
  disabled = false,
  className,
  testIdPrefix,
}: SegmentedControlProps<T>) {
  return (
    <div
      role="tablist"
      className={cn(
        fullWidth ? "grid w-full gap-0.5" : "inline-flex items-center gap-0.5",
        "rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] p-0.5",
        className,
      )}
      style={fullWidth ? { gridTemplateColumns: `repeat(${options.length}, minmax(0, 1fr))` } : undefined}
    >
      {options.map((opt) => {
        const active = opt.value === value
        const Icon = opt.icon
        const isDisabled = disabled || opt.disabled
        return (
          <button
            key={opt.value}
            type="button"
            role="tab"
            aria-selected={active}
            data-testid={opt.testId ?? (testIdPrefix ? `${testIdPrefix}-${opt.value}` : undefined)}
            disabled={isDisabled}
            onClick={() => !isDisabled && onValueChange(opt.value)}
            className={cn(
              "ai4j-interactive inline-flex items-center justify-center gap-1.5 rounded-[var(--ai4j-radius-sm)] text-[12px] disabled:cursor-not-allowed disabled:opacity-50 cursor-pointer",
              size === "xs" && "px-2 py-0.5",
              size === "sm" && "px-2.5 py-1",
              size === "md" && "px-3 py-1.5",
              active
                ? "border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]"
                : "border border-transparent text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            {Icon && <Icon className="h-3.5 w-3.5 shrink-0" />}
            <span className="truncate">{opt.label}</span>
            {typeof opt.count === "number" && opt.count > 0 && (
              <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">{opt.count}</span>
            )}
          </button>
        )
      })}
    </div>
  )
}
