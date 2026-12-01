import type React from "react"
import { cn } from "@/lib/utils"

export interface KbdProps extends React.HTMLAttributes<HTMLElement> {
  size?: "xs" | "sm"
}

/**
 * Tactile keyboard shortcut keycap primitive (matches macOS / modern IDE chrome
 * across both Light and Dark themes).
 */
export function Kbd({ size = "sm", className, children, ...props }: KbdProps) {
  return (
    <kbd
      {...props}
      className={cn(
        "inline-flex shrink-0 items-center justify-center rounded-md border border-zinc-200/95 bg-zinc-50/95 font-mono font-medium text-zinc-600 shadow-[0_1px_0_rgba(0,0,0,0.06)] select-none dark:border-zinc-700/90 dark:bg-zinc-800/90 dark:text-zinc-300 dark:shadow-[0_1px_0_rgba(0,0,0,0.45)]",
        size === "xs"
          ? "min-w-[18px] px-1 py-[1px] text-[10px] leading-[1.35]"
          : "min-w-[22px] px-1.5 py-[2px] text-[11px] leading-[1.35]",
        className,
      )}
    >
      {children}
    </kbd>
  )
}

export function KbdGroup({
  keys,
  size = "sm",
  separator,
  className,
}: {
  keys: string[]
  size?: "xs" | "sm"
  separator?: string
  className?: string
}) {
  return (
    <span className={cn("inline-flex shrink-0 items-center gap-1", className)}>
      {keys.map((key, idx) => (
        <span key={`${key}-${idx}`} className="inline-flex items-center gap-1">
          {idx > 0 && separator && (
            <span className="text-[10px] text-zinc-400 dark:text-zinc-500">{separator}</span>
          )}
          <Kbd size={size}>{key}</Kbd>
        </span>
      ))}
    </span>
  )
}
