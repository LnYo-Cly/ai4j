import * as TooltipPrimitive from "@radix-ui/react-tooltip"
import * as React from "react"
import { cn } from "@/lib/utils"

const TooltipProviderPresence = React.createContext(false)

export function TooltipProvider({ children, ...props }: React.ComponentProps<typeof TooltipPrimitive.Provider>) {
  return (
    <TooltipProviderPresence.Provider value={true}>
      <TooltipPrimitive.Provider {...props}>{children}</TooltipPrimitive.Provider>
    </TooltipProviderPresence.Provider>
  )
}
export const Tooltip = TooltipPrimitive.Root
export const TooltipTrigger = TooltipPrimitive.Trigger

export function TooltipContent({
  className,
  sideOffset = 6,
  ...props
}: React.ComponentProps<typeof TooltipPrimitive.Content>) {
  return (
    <TooltipPrimitive.Portal>
      <TooltipPrimitive.Content
        sideOffset={sideOffset}
        className={cn(
          "z-[var(--ai4j-z-tooltip,120)] max-w-[260px] rounded-lg border border-[var(--ai4j-border-default)] bg-zinc-900 px-2.5 py-1.5 text-[12px] font-medium leading-snug text-zinc-50 shadow-lg select-none dark:bg-[var(--ai4j-surface-3)] dark:text-[var(--ai4j-text-primary)]",
          "ai4j-popover-anim",
          className,
        )}
        {...props}
      />
    </TooltipPrimitive.Portal>
  )
}

/** Ergonomic one-liner tooltip wrapper powered by Radix Tooltip */
export function Tip({
  content,
  shortcut,
  side = "top",
  align = "center",
  disabled = false,
  children,
}: {
  content?: React.ReactNode
  shortcut?: string
  side?: "top" | "right" | "bottom" | "left"
  align?: "start" | "center" | "end"
  disabled?: boolean
  children: React.ReactElement
}) {
  const hasProvider = React.useContext(TooltipProviderPresence)
  if (disabled || !content) return children
  const node = (
    <Tooltip>
      <TooltipTrigger asChild>{children}</TooltipTrigger>
      <TooltipContent side={side} align={align}>
        <span className="inline-flex items-center gap-1.5">
          <span>{content}</span>
          {shortcut && (
            <kbd className="rounded bg-white/15 px-1 py-0.5 font-mono text-[12px] opacity-85 dark:bg-white/10">
              {shortcut}
            </kbd>
          )}
        </span>
      </TooltipContent>
    </Tooltip>
  )
  return hasProvider ? node : <TooltipPrimitive.Provider delayDuration={300}>{node}</TooltipPrimitive.Provider>
}
