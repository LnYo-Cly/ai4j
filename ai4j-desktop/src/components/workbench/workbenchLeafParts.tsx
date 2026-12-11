import { Database, Globe, Loader2, Search } from "lucide-react"
import { type RefObject, useEffect, useRef } from "react"
import { cn } from "@/lib/utils"

export const POPOVER_PANEL_CLS = "overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
export const MENU_ROW_BASE = "flex w-full items-center gap-2 rounded-lg text-left transition-colors cursor-pointer"
export const ROW_TONE_ACTIVE = "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
export const ROW_TONE_IDLE = "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"

export function popoverTriggerCls(compact: boolean, bordered: boolean, open: boolean, borderedTextCls: string, extra?: string | false, dense = false) {
  return cn(
    "inline-flex min-w-0 items-center transition-colors active:scale-[0.98] cursor-pointer",
    dense ? "h-5 gap-1 rounded-md px-1 sm:h-6 sm:gap-1.5 sm:rounded-lg sm:px-1.5" : compact ? "h-6 gap-1.5 rounded-lg px-2" : "h-7 gap-1.5 rounded-lg px-2.5",
    bordered
      ? `border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] ${borderedTextCls}`
      : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
    open && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]",
    extra,
  )
}

export function usePopoverAutoFocus(open: boolean, ref: RefObject<HTMLInputElement | null>, onReset?: () => void, onOpen?: () => void) {
  const cbRef = useRef({ onReset, onOpen })
  cbRef.current = { onReset, onOpen }
  useEffect(() => {
    if (!open) return cbRef.current.onReset?.()
    cbRef.current.onOpen?.()
    const timer = window.setTimeout(() => ref.current?.focus(), 30)
    return () => window.clearTimeout(timer)
  }, [open, ref])
}

export function PopoverSearchHeader({ inputRef, value, onChange, placeholder, loading }: { inputRef: RefObject<HTMLInputElement | null>; value: string; onChange: (val: string) => void; placeholder: string; loading?: boolean }) {
  return (
    <div className="flex items-center gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
      <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
      <input ref={inputRef} type="text" value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} className="min-w-0 flex-1 bg-transparent text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none" />
      {loading && <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" />}
    </div>
  )
}

export function DatasetScopeIcon({ scope }: { scope?: string }) {
  return scope === "REMOTE" ? <Globe className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /> : <Database className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
}
