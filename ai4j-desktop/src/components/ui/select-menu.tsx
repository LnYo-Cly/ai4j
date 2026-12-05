import { Check, ChevronDown } from "lucide-react"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { cn } from "@/lib/utils"

export interface SelectMenuOption {
  value: string
  label: string
  hint?: string
}

export interface SelectMenuProps {
  value: string
  options: Array<string | SelectMenuOption>
  onValueChange: (value: string) => void
  disabled?: boolean
  placeholder?: string
  align?: "start" | "center" | "end"
  className?: string
  contentClassName?: string
  size?: "sm" | "md"
}

export function SelectMenu({
  value,
  options,
  onValueChange,
  disabled,
  placeholder,
  align = "end",
  className,
  contentClassName,
  size = "md",
}: SelectMenuProps) {
  const normalized: SelectMenuOption[] = options.map((opt) =>
    typeof opt === "string" ? { value: opt, label: opt } : opt,
  )
  const current = normalized.find((opt) => opt.value === value)

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          disabled={disabled}
          className={cn(
            "inline-flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-left text-[var(--ai4j-text-primary)] shadow-2xs transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)] disabled:cursor-not-allowed disabled:opacity-50 cursor-pointer",
            size === "sm" ? "h-7 px-2 text-[11.5px]" : "h-8 px-2.5 text-[12px]",
            className,
          )}
        >
          <span className="truncate">{current?.label ?? (value || placeholder || "-")}</span>
          <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent
        align={align}
        className={cn("max-h-64 min-w-[140px] overflow-y-auto", contentClassName)}
      >
        {normalized.map((opt) => {
          const active = opt.value === value
          return (
            <DropdownMenuItem
              key={opt.value}
              onSelect={() => onValueChange(opt.value)}
              className={cn(
                active &&
                  "bg-blue-50/75 font-medium text-blue-700 dark:bg-white/[0.08] dark:text-zinc-50",
              )}
            >
              <span className="flex-1 truncate">{opt.label}</span>
              {opt.hint && <span className="font-mono text-[10.5px] text-zinc-400">{opt.hint}</span>}
              {active && <Check className="h-3.5 w-3.5 shrink-0 text-blue-600 dark:text-blue-400" />}
            </DropdownMenuItem>
          )
        })}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
