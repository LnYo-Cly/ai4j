import * as React from "react"
import { cva, type VariantProps } from "class-variance-authority"
import { cn } from "@/lib/utils"

const buttonVariants = cva(
  "inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-lg text-[13px] font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--ai4j-accent)]/35 disabled:pointer-events-none disabled:opacity-45 cursor-pointer select-none",
  {
    variants: {
      variant: {
        default:
          "bg-[var(--ai4j-text-primary)] text-[var(--ai4j-surface-0)] hover:opacity-90",
        primary:
          "bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] hover:bg-[var(--ai4j-accent-hover)] shadow-xs",
        outline:
          "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]",
        secondary:
          "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)]",
        ghost:
          "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
        destructive:
          "text-rose-600 hover:bg-rose-50 hover:text-rose-700 dark:text-rose-400 dark:hover:bg-rose-500/12 dark:hover:text-rose-300",
      },
      size: {
        default: "h-[var(--ai4j-control-h)] px-3",
        sm: "h-[var(--ai4j-control-h-sm)] px-2.5 text-xs",
        lg: "h-9 px-4",
        icon: "h-[var(--ai4j-control-h)] w-[var(--ai4j-control-h)] p-0",
        "icon-sm": "h-[var(--ai4j-control-h-sm)] w-[var(--ai4j-control-h-sm)] p-0",
      },
    },
    defaultVariants: {
      variant: "outline",
      size: "default",
    },
  },
)

export interface ButtonProps
  extends React.ButtonHTMLAttributes<HTMLButtonElement>,
    VariantProps<typeof buttonVariants> {}

export const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  ({ className, variant, size, type = "button", ...props }, ref) => (
    <button
      ref={ref}
      type={type}
      className={cn(buttonVariants({ variant, size }), className)}
      {...props}
    />
  ),
)
Button.displayName = "Button"
