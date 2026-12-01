import type React from "react"
import { cn } from "@/lib/utils"

export type MarkerVariant = "amber" | "blue" | "emerald" | "violet" | "rose" | "neutral"

const VARIANT_CLASSES: Record<MarkerVariant, string> = {
  amber:
    "bg-amber-200/55 text-amber-950 decoration-amber-400/70 dark:bg-amber-400/20 dark:text-amber-200",
  blue:
    "bg-blue-200/50 text-blue-950 decoration-blue-400/70 dark:bg-blue-500/20 dark:text-blue-200",
  emerald:
    "bg-emerald-200/50 text-emerald-950 decoration-emerald-400/70 dark:bg-emerald-500/20 dark:text-emerald-200",
  violet:
    "bg-violet-200/50 text-violet-950 decoration-violet-400/70 dark:bg-violet-500/20 dark:text-violet-200",
  rose:
    "bg-rose-200/50 text-rose-950 decoration-rose-400/70 dark:bg-rose-500/20 dark:text-rose-200",
  neutral:
    "bg-zinc-200/70 text-zinc-900 dark:bg-zinc-700/60 dark:text-zinc-100",
}

export interface MarkerProps extends React.HTMLAttributes<HTMLElement> {
  variant?: MarkerVariant
  underline?: boolean
}

/**
 * Semantic inline highlighter marker primitive (for `==highlight==` Markdown spans,
 * search match emphasis, and key-finding callouts in Light & Dark themes).
 */
export function Marker({
  variant = "amber",
  underline = false,
  className,
  children,
  ...props
}: MarkerProps) {
  return (
    <mark
      {...props}
      className={cn(
        "rounded-[4px] px-1 py-[0.5px] font-medium [box-decoration-break:clone]",
        VARIANT_CLASSES[variant],
        underline && "underline underline-offset-2",
        className,
      )}
    >
      {children}
    </mark>
  )
}

/**
 * Highlights case-insensitive occurrences of `query` inside `text` using `<Marker>`.
 */
export function HighlightText({
  text,
  query,
  variant = "amber",
  className,
}: {
  text: string
  query: string
  variant?: MarkerVariant
  className?: string
}) {
  const q = query.trim()
  if (!q) return <>{text}</>
  const escaped = q.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
  const parts = text.split(new RegExp(`(${escaped})`, "gi"))
  if (parts.length <= 1) return <>{text}</>
  return (
    <>
      {parts.map((part, idx) =>
        part.toLowerCase() === q.toLowerCase() ? (
          <Marker key={idx} variant={variant} className={cn("px-0.5 py-0", className)}>
            {part}
          </Marker>
        ) : (
          <span key={idx}>{part}</span>
        ),
      )}
    </>
  )
}
