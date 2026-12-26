import { useState } from "react"
import { useTranslation } from "react-i18next"

export function TranscriptWidthControl({ value, label, busy, onSave }: {
  value: number
  label: string
  busy: boolean
  onSave: (next: number) => Promise<void>
}) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState<number | null>(null)
  const width = draft ?? value
  const commit = async (next: number) => {
    if (busy) return
    if (next === value) { setDraft(null); return }
    setDraft(next)
    try { await onSave(next) } finally { setDraft(null) }
  }

  return (
    <div className="flex items-center gap-2">
      <input type="range" aria-label={label} data-testid="transcript-width" min={50} max={90} value={width}
        aria-valuetext={`${width}%`} aria-disabled={busy}
        onChange={e => { if (!busy) setDraft(e.currentTarget.valueAsNumber) }}
        onPointerUp={e => void commit(e.currentTarget.valueAsNumber)}
        onKeyUp={e => void commit(e.currentTarget.valueAsNumber)}
        onBlur={e => void commit(e.currentTarget.valueAsNumber)}
        onPointerCancel={() => setDraft(null)}
        className="w-28 cursor-pointer accent-[var(--ai4j-accent)] sm:w-40" />
      <span className="text-xs tabular-nums">{width}%</span>
      <button type="button" data-testid="transcript-width-reset" disabled={busy || width === 64}
        className="min-h-8 cursor-pointer text-xs text-[var(--ai4j-accent-text)] disabled:cursor-default disabled:text-[var(--ai4j-text-dim)]"
        onClick={() => void commit(64)}>{t("settingsView.widthReset")}</button>
    </div>
  )
}
