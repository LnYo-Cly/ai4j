import * as DialogPrimitive from "@radix-ui/react-dialog"
import { X } from "lucide-react"
import type * as React from "react"
import { cn } from "@/lib/utils"

export const Dialog = DialogPrimitive.Root
export const DialogTrigger = DialogPrimitive.Trigger
export const DialogPortal = DialogPrimitive.Portal
export const DialogClose = DialogPrimitive.Close

export function DialogOverlay({
  className,
  ...props
}: React.ComponentProps<typeof DialogPrimitive.Overlay>) {
  return (
    <DialogPrimitive.Overlay
      className={cn(
        "fixed inset-0 z-[var(--ai4j-z-dialog-overlay,100)] bg-black/40 backdrop-blur-[2px] ai4j-fade-anim",
        className,
      )}
      {...props}
    />
  )
}

export function DialogContent({
  className,
  children,
  hideClose = false,
  placement = "center",
  ...props
}: React.ComponentProps<typeof DialogPrimitive.Content> & {
  hideClose?: boolean
  placement?: "center" | "top"
}) {
  return (
    <DialogPortal>
      <DialogOverlay />
      <DialogPrimitive.Content
        className={cn(
          "fixed left-1/2 z-[var(--ai4j-z-dialog,105)] w-[calc(100vw-32px)] max-w-lg -translate-x-1/2 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-5 text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-lg)] outline-none",
          placement === "top"
            ? "top-[12vh] translate-y-0 ai4j-dialog-top-anim"
            : "top-1/2 -translate-y-1/2 ai4j-dialog-anim",
          className,
        )}
        {...props}
      >
        {children}
        {!hideClose && (
          <DialogPrimitive.Close
            aria-label="Close"
            className="absolute top-3.5 right-3.5 rounded-[var(--ai4j-radius-sm)] p-1.5 text-[var(--ai4j-text-muted)] transition-colors duration-250 ease-out hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <X className="h-4 w-4" />
          </DialogPrimitive.Close>
        )}
      </DialogPrimitive.Content>
    </DialogPortal>
  )
}

export function DialogHeader({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return <div className={cn("flex flex-col gap-1 text-left", className)} {...props} />
}

export function DialogFooter({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return <div className={cn("mt-4 flex items-center justify-end gap-2", className)} {...props} />
}

export function DialogTitle({
  className,
  ...props
}: React.ComponentProps<typeof DialogPrimitive.Title>) {
  return (
    <DialogPrimitive.Title
      className={cn("text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]", className)}
      {...props}
    />
  )
}

export function DialogDescription({
  className,
  ...props
}: React.ComponentProps<typeof DialogPrimitive.Description>) {
  return (
    <DialogPrimitive.Description
      className={cn("text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]", className)}
      {...props}
    />
  )
}
