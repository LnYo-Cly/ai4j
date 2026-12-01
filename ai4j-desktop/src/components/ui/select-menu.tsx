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
            "inline-flex items-center justify-between gap-2 rounded-lg border border-zinc-200/90 bg-white text-left text-zinc-800 shadow-2xs transition-colors hover:border-zinc-300 hover:bg-zinc-50 focus:outline-none focus:ring-2 focus:ring-blue-500/20 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:hover:border-white/[0.16] dark:hover:bg-[#16161A] cursor-pointer",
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
