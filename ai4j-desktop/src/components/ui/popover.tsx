import * as PopoverPrimitive from "@radix-ui/react-popover"
import type * as React from "react"
import { cn } from "@/lib/utils"

export const Popover = PopoverPrimitive.Root
export const PopoverTrigger = PopoverPrimitive.Trigger
export const PopoverAnchor = PopoverPrimitive.Anchor

export function PopoverContent({
  className,
  align = "center",
  sideOffset = 6,
  ...props
}: React.ComponentProps<typeof PopoverPrimitive.Content>) {
  return (
    <PopoverPrimitive.Portal>
      <PopoverPrimitive.Content
        align={align}
        sideOffset={sideOffset}
        className={cn(
          "z-[110] w-72 rounded-xl border border-zinc-200/90 bg-white/98 p-3 text-zinc-900 shadow-[0_12px_36px_rgba(15,23,42,0.12)] outline-none backdrop-blur-md dark:border-white/[0.09] dark:bg-[#1B1B1F]/98 dark:text-zinc-100 dark:shadow-[0_16px_40px_rgba(0,0,0,0.58)]",
          "ai4j-popover-anim",
          className,
        )}
        {...props}
      />
    </PopoverPrimitive.Portal>
  )
}
