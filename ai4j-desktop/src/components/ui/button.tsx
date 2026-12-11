import * as React from "react"
import { cva, type VariantProps } from "class-variance-authority"
import { cn } from "@/lib/utils"

const buttonVariants = cva(
  "inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-[var(--ai4j-radius-md)] text-[14px] font-medium transition-colors duration-250 ease-out focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--radix-blue-7)] disabled:pointer-events-none disabled:opacity-45 cursor-pointer select-none",
  {
    variants: {
      variant: {
        default:
          "bg-[var(--radix-gray-12)] text-[var(--radix-gray-1)] hover:opacity-90",
        primary:
          "bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] hover:bg-[var(--ai4j-accent-hover)]",
        outline:
          "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)]",
        secondary:
          "bg-[var(--radix-gray-3)] text-[var(--radix-gray-12)] hover:bg-[var(--radix-gray-4)]",
        ghost:
          "text-[var(--ai4j-text-muted)] hover:bg-[var(--radix-gray-3)] hover:text-[var(--ai4j-text-primary)]",
        destructive:
          "text-[var(--radix-red-11)] hover:bg-[var(--radix-red-3)]",
      },
      size: {
        default: "h-[var(--ai4j-control-h)] px-3",
        sm: "h-[var(--ai4j-control-h-sm)] px-2.5 text-[12px]",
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
