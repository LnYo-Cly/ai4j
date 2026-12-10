import { X } from "lucide-react"
import React, { useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { cn } from "@/lib/utils"

export function extractNodeText(node: React.ReactNode): string {
  if (typeof node === "string" || typeof node === "number") return String(node)
  if (Array.isArray(node)) return node.map(extractNodeText).join("")
  return React.isValidElement<{ children?: React.ReactNode }>(node) ? extractNodeText(node.props.children) : ""
}

export function useCopyAction(resetMs = 1600): [boolean, (text: string) => void] {
  const [copied, setCopied] = useState(false)
  return [
    copied,
    (text: string) => {
      void navigator.clipboard?.writeText(text)
      setCopied(true)
      window.setTimeout(() => setCopied(false), resetMs)
    },
  ]
}

export function useEscapeKey(active: boolean, onEscape: () => void) {
  const ref = useRef(onEscape)
  ref.current = onEscape
  useEffect(() => {
    if (!active) return
    const onKeyDown = (e: KeyboardEvent) => { if (e.key === "Escape") ref.current() }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [active])
}

export function useHoverPopover(closeMs = 150, openMs = 0) {
  const [open, setOpen] = useState(false)
  const timer = useRef<number | null>(null)
  const cancelTimers = () => {
    if (timer.current !== null) window.clearTimeout(timer.current)
    timer.current = null
  }
  useEffect(() => cancelTimers, [])
  const scheduleOpen = (beforeOpen?: () => void) => {
    cancelTimers()
    beforeOpen?.()
    if (openMs <= 0) setOpen(true)
    else timer.current = window.setTimeout(() => setOpen(true), openMs)
  }
  const scheduleClose = () => {
    cancelTimers()
    timer.current = window.setTimeout(() => setOpen(false), closeMs)
  }
  return { open, setOpen, cancelTimers, scheduleOpen, scheduleClose }
}

export function triggerDownloadUrl(url: string, filename: string, revoke = false) {
  const link = document.createElement("a")
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  if (revoke) URL.revokeObjectURL(url)
}

export function triggerBlobDownload(part: BlobPart, mime: string, filename: string) {
  triggerDownloadUrl(URL.createObjectURL(new Blob([part], { type: mime })), filename, true)
}

export type LightboxFrameProps = {
  onClose: () => void; title: React.ReactNode; actions?: React.ReactNode; children: React.ReactNode
  ariaLabel?: string; dataLightbox?: string; closeTitle?: string; closeAriaLabel?: string
  overlayClassName?: string; panelClassName?: string
}

export function LightboxFrame(p: LightboxFrameProps) {
  return (
    <div role="dialog" aria-modal="true" aria-label={p.ariaLabel} data-lightbox={p.dataLightbox} onClick={p.onClose} className={cn("fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/50 p-6 backdrop-blur-[2px]", p.overlayClassName)}>
      <div onClick={(e) => e.stopPropagation()} className={cn("flex w-full max-w-[92vw] flex-col overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xl", p.panelClassName)}>
        <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5 text-[12.5px]">
          <div className="flex items-center gap-2 font-medium text-[var(--ai4j-text-primary)]">{p.title}</div>
          <div className="flex items-center gap-1.5">
            {p.actions}
            <button type="button" onClick={p.onClose} title={p.closeTitle} aria-label={p.closeAriaLabel} className="ml-1 rounded-lg p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><X className="h-4 w-4" /></button>
          </div>
        </div>
        {p.children}
      </div>
    </div>
  )
}

export function LightboxPortal(props: LightboxFrameProps) {
  return typeof document === "undefined" ? null : createPortal(<LightboxFrame {...props} />, document.body)
}
