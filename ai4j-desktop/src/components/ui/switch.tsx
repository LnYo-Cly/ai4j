import type * as React from "react"
import { cn } from "@/lib/utils"

export interface SwitchProps extends Omit<React.ButtonHTMLAttributes<HTMLButtonElement>, "onChange"> {
  checked: boolean
  onCheckedChange: (checked: boolean) => void
  size?: "sm" | "md"
}

export function Switch({
  checked,
  onCheckedChange,
  disabled,
  size = "md",
  className,
  onClick,
  ...props
}: SwitchProps) {
  const isSm = size === "sm"
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      disabled={disabled}
      className={cn(
        "relative inline-flex shrink-0 items-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500/30 disabled:cursor-not-allowed disabled:opacity-50 cursor-pointer",
        isSm ? "h-[18px] w-[32px]" : "h-[20px] w-[36px]",
        checked ? "bg-zinc-900 dark:bg-blue-500" : "bg-zinc-200 dark:bg-zinc-700/90",
        className,
      )}
      {...props}
      onClick={(e) => {
        onClick?.(e)
        if (!disabled && !e?.defaultPrevented) onCheckedChange(!checked)
      }}
    >
      <span
        className={cn(
          "inline-block rounded-full bg-white shadow-xs transition-transform",
          !checked && "dark:bg-zinc-200",
          isSm ? "h-[14px] w-[14px]" : "h-[16px] w-[16px]",
          checked
            ? isSm
              ? "translate-x-[16px]"
              : "translate-x-[18px]"
            : "translate-x-[2px]",
        )}
      />
    </button>
  )
}
