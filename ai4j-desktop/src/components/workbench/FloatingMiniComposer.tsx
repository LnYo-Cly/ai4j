import { ArrowUp, Loader2, Minimize2 } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"

export interface FloatingMiniComposerProps {
  /** Background tasks / subagents currently running. */
  runningCount: number
  busy?: boolean
  onSend: (text: string) => void
  onRestore: () => void
}

/**
 * Focus-mode capsule: keeps "keep watching the big diff while still steering the agent" possible.
 * Single row: background running state + restore + one-line `Ask anything` input + send.
 */
export function FloatingMiniComposer({ runningCount, busy = false, onSend, onRestore }: FloatingMiniComposerProps) {
  const { t } = useTranslation()
  const [value, setValue] = useState("")
  const inputRef = useRef<HTMLInputElement | null>(null)
  const composingRef = useRef(false)
  const canSend = value.trim().length > 0

  useEffect(() => {
    const id = window.requestAnimationFrame(() => inputRef.current?.focus())
    return () => window.cancelAnimationFrame(id)
  }, [])

  const submit = () => {
    const text = value.trim()
    if (!text) return
    setValue("")
    onSend(text)
  }

  return (
    <div
      data-testid="floating-mini-composer"
      className="pointer-events-none fixed inset-x-0 bottom-5 z-[var(--ai4j-z-floating-toolbar,95)] flex justify-center px-4"
    >
      <div className="ai4j-focus-capsule pointer-events-auto flex w-full max-w-[680px] items-center gap-2 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1.5 shadow-[var(--ai4j-shadow-lg)] backdrop-blur-md">
        <button
          type="button"
          data-testid="floating-mini-composer-restore"
          onClick={onRestore}
          title={t("overviewPanel.wideRestore")}
          aria-label={t("overviewPanel.wideRestore")}
          className="inline-flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-full text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
        >
          <Minimize2 className="h-3.5 w-3.5" />
        </button>
        {runningCount > 0 && (
          <span data-testid="floating-mini-composer-running" className="inline-flex shrink-0 items-center gap-1.5 rounded-full bg-[var(--ai4j-alpha-subtle)] px-2 py-0.5 text-[12px] text-[var(--ai4j-text-secondary)]">
            <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-text-dim)]" aria-hidden="true" />
            <span className="tabular-nums">{t("overviewPanel.miniComposerRunning", { count: runningCount })}</span>
          </span>
        )}
        <input
          ref={inputRef}
          data-testid="floating-mini-composer-input"
          value={value}
          onChange={(e) => setValue(e.target.value)}
          onCompositionStart={() => { composingRef.current = true }}
          onCompositionEnd={() => { composingRef.current = false }}
          onKeyDown={(e) => {
            if (composingRef.current || e.nativeEvent.isComposing || e.keyCode === 229) return
            if (e.key === "Enter" && !e.shiftKey) {
              e.preventDefault()
              submit()
            }
          }}
          placeholder={t("overviewPanel.miniComposerPlaceholder")}
          aria-label={t("overviewPanel.miniComposerPlaceholder")}
          className="min-w-0 flex-1 bg-transparent text-[13px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
        />
        <button
          type="button"
          data-testid="floating-mini-composer-send"
          disabled={!canSend}
          onClick={submit}
          aria-label={t("overviewPanel.miniComposerSend")}
          title={t("overviewPanel.miniComposerSend")}
          className="inline-flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-40"
        >
          {busy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ArrowUp className="h-3.5 w-3.5" />}
        </button>
      </div>
    </div>
  )
}