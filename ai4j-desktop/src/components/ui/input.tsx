import * as React from "react"
import { cn } from "@/lib/utils"

export const Input = React.forwardRef<HTMLInputElement, React.InputHTMLAttributes<HTMLInputElement>>(
  ({ className, ...props }, ref) => (
    <input
      ref={ref}
      className={cn(
        "flex h-[var(--ai4j-control-h)] w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[14px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] transition-colors focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-elevated)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)] disabled:cursor-not-allowed disabled:opacity-50",
        className,
      )}
      {...props}
    />
  ),
)
Input.displayName = "Input"
