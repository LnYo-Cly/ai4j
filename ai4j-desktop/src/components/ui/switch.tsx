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
        "relative inline-flex shrink-0 items-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--ai4j-accent)] focus-visible:ring-offset-2 disabled:cursor-not-allowed disabled:opacity-50 cursor-pointer",
        isSm ? "h-[18px] w-[32px]" : "h-[20px] w-[36px]",
        checked ? "bg-[var(--ai4j-accent)]" : "bg-[var(--ai4j-border-strong)]",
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
          "inline-block rounded-full shadow-xs transition-transform",
          checked ? "bg-[var(--ai4j-accent-fg)]" : "bg-[var(--ai4j-surface-0)]",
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
