import { useRef, useState } from "react"
import { useTranslation } from "react-i18next"

export function TranscriptWidthControl({ value, label, onSave }: {
  value: number
  label: string
  onSave: (next: number) => Promise<void>
}) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState<number | null>(null)
  const [saving, setSaving] = useState<number | null>(null)
  const pending = useRef<number | null>(null)
  const width = draft ?? saving ?? value

  // A pointer release can still be saving when the next keyboard change arrives.
  const commit = async (next = draft) => {
    if (next === null) return
    setDraft(null)
    if (pending.current !== null) {
      pending.current = next
      setSaving(next)
      return
    }
    if (next === value) return
    pending.current = next
    setSaving(next)
    try {
      while (true) {
        const target: number = pending.current
        await onSave(target)
        if (pending.current === target) break
      }
    } finally {
      pending.current = null
      setSaving(null)
    }
  }

  return (
    <div className="flex items-center gap-2">
      <input type="range" aria-label={label} data-testid="transcript-width" min={50} max={90} value={width}
        aria-valuetext={`${width}%`} aria-busy={saving !== null}
        onChange={e => setDraft(e.currentTarget.valueAsNumber)}
        onPointerUp={() => void commit()}
        onKeyUp={() => void commit()}
        onBlur={() => void commit()}
        onPointerCancel={() => setDraft(null)}
        className="w-28 cursor-pointer accent-[var(--ai4j-accent)] sm:w-40" />
      <span className="text-xs tabular-nums">{width}%</span>
      <button type="button" data-testid="transcript-width-reset" disabled={width === 64}
        className="min-h-8 cursor-pointer text-xs text-[var(--ai4j-accent-text)] disabled:cursor-default disabled:text-[var(--ai4j-text-dim)]"
        onClick={() => void commit(64)}>{t("settingsView.widthReset")}</button>
    </div>
  )
}
