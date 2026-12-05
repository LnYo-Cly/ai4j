import type React from "react"
import { cn } from "@/lib/utils"

export interface ShimmerProps {
  children: React.ReactNode
  as?: "span" | "div" | "p"
  variant?: "neutral" | "blue"
  duration?: number
  className?: string
}

/**
 * Smooth CSS text-gradient shimmer sweep (AI Elements style) for live thinking,
 * running tools, compaction, and streaming status labels.
 */
export function Shimmer({
  children,
  as: Component = "span",
  variant = "neutral",
  duration = 2,
  className,
}: ShimmerProps) {
  return (
    <Component
      style={{ "--shimmer-duration": `${duration}s` } as React.CSSProperties}
      className={cn(
        "inline-block",
        variant === "blue" ? "ai4j-shimmer-blue" : "ai4j-shimmer",
        className,
      )}
    >
      {children}
    </Component>
  )
}
