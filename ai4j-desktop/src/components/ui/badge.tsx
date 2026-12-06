import * as React from "react"
import { cva, type VariantProps } from "class-variance-authority"
import { cn } from "@/lib/utils"

const badgeVariants = cva(
  "inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[11px] font-medium leading-none tracking-tight select-none",
  {
    variants: {
      variant: {
        default: "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]",
        outline:
          "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)]",
        blue: "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]",
        sky: "bg-sky-50 text-sky-700 dark:bg-sky-500/15 dark:text-sky-300",
        teal: "bg-teal-50 text-teal-700 dark:bg-teal-500/15 dark:text-teal-300",
        emerald: "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300",
        violet: "bg-violet-50 text-violet-700 dark:bg-violet-500/15 dark:text-violet-300",
        skill: "bg-[var(--ai4j-skill-soft)] text-[var(--ai4j-skill)]",
        amber: "bg-amber-50 text-amber-700 dark:bg-amber-500/15 dark:text-amber-300",
        rose: "bg-rose-50 text-rose-700 dark:bg-rose-500/15 dark:text-rose-300",
        dark: "bg-[var(--ai4j-text-primary)] text-[var(--ai4j-surface-0)]",
      },
    },
    defaultVariants: {
      variant: "default",
    },
  },
)

export interface BadgeProps
  extends React.HTMLAttributes<HTMLSpanElement>,
    VariantProps<typeof badgeVariants> {}

export function Badge({ className, variant, ...props }: BadgeProps) {
  return <span className={cn(badgeVariants({ variant }), className)} {...props} />
}
