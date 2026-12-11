import * as React from "react"
import { cva, type VariantProps } from "class-variance-authority"
import { cn } from "@/lib/utils"

const badgeVariants = cva(
  "inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-[var(--ai4j-radius-sm)] px-1.5 py-0.5 text-[12px] font-medium leading-tight select-none",
  {
    variants: {
      variant: {
        default: "bg-[var(--radix-gray-3)] text-[var(--radix-gray-11)]",
        outline:
          "border border-[var(--radix-gray-6)] bg-[var(--radix-gray-1)] text-[var(--radix-gray-11)]",
        blue: "bg-[var(--radix-blue-3)] text-[var(--radix-blue-11)]",
        sky: "bg-[var(--radix-cyan-3)] text-[var(--radix-cyan-11)]",
        teal: "bg-[var(--radix-teal-3)] text-[var(--radix-teal-11)]",
        emerald: "bg-[var(--radix-green-3)] text-[var(--radix-green-11)]",
        violet: "bg-[var(--radix-violet-3)] text-[var(--radix-violet-11)]",
        skill: "bg-[var(--radix-violet-3)] text-[var(--radix-violet-11)]",
        amber: "bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]",
        rose: "bg-[var(--radix-red-3)] text-[var(--radix-red-11)]",
        dark: "bg-[var(--radix-gray-12)] text-[var(--radix-gray-1)]",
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
