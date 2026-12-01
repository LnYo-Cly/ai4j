import type { LucideIcon } from "lucide-react"
import { cn } from "@/lib/utils"

export interface SegmentedOption<T extends string = string> {
  value: T
  label: string
  icon?: LucideIcon
  count?: number
  disabled?: boolean
}

export interface SegmentedControlProps<T extends string = string> {
  value: T
  options: readonly SegmentedOption<T>[]
  onValueChange: (value: T) => void
  size?: "xs" | "sm" | "md"
  fullWidth?: boolean
  disabled?: boolean
  className?: string
}

export function SegmentedControl<T extends string = string>({
  value,
  options,
  onValueChange,
  size = "sm",
  fullWidth = false,
  disabled = false,
  className,
}: SegmentedControlProps<T>) {
  return (
    <div
      role="tablist"
      className={cn(
        fullWidth ? "grid w-full gap-1" : "inline-flex items-center",
        "rounded-xl bg-zinc-100/90 p-0.5 dark:bg-[#101013] dark:ring-1 dark:ring-white/[0.06]",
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
            disabled={isDisabled}
            onClick={() => !isDisabled && onValueChange(opt.value)}
            className={cn(
              "inline-flex items-center justify-center gap-1.5 rounded-lg transition-colors disabled:cursor-not-allowed disabled:opacity-50 cursor-pointer",
              size === "xs" && "px-2 py-0.5 text-[11px]",
              size === "sm" && "px-2.5 py-1 text-[11.5px]",
              size === "md" && "px-3 py-1.5 text-[12px]",
              active
                ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-[#242429] dark:text-zinc-100 dark:ring-1 dark:ring-white/[0.08]"
                : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
            )}
          >
            {Icon && <Icon className="h-3.5 w-3.5 shrink-0" />}
            <span className="truncate">{opt.label}</span>
            {typeof opt.count === "number" && opt.count > 0 && (
              <span className="font-mono text-[10.5px] opacity-65">{opt.count}</span>
            )}
          </button>
        )
      })}
    </div>
  )
}
