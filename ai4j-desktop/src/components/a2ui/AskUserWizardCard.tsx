import { ArrowLeft, ArrowRight, Check, CornerDownLeft, HelpCircle } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiComponent, A2uiSurfaceState } from "@/a2ui/types"
import { resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

interface NormalizedOption {
  label: string
  value: string
  recommended: boolean
}

export interface AskUserWizardField {
  id: string
  path: string
  component: "ChoicePicker" | "TextField" | "CheckBox"
  label: string
  multiple: boolean
  options: NormalizedOption[]
  recommendedValue?: string
}

function extractPath(raw: unknown): string | null {
  if (!raw || typeof raw !== "object") return null
  const obj = raw as { "@path"?: unknown; path?: unknown }
  const p = obj["@path"] ?? obj.path
  return typeof p === "string" && p.trim() ? p.trim() : null
}

function normalizeOptions(raw: unknown, defaultVal: unknown): NormalizedOption[] {
  if (!Array.isArray(raw)) return []
  const defaultStr = Array.isArray(defaultVal) ? String(defaultVal[0] ?? "") : defaultVal != null ? String(defaultVal) : ""
  const mapped = raw.map((item) => {
    if (typeof item === "string") {
      const hasRec = /\(recommended\)|（推荐）|\[推荐\]/i.test(item)
      return { label: item, value: item, recommended: hasRec || (Boolean(defaultStr) && item === defaultStr) }
    }
    if (item && typeof item === "object") {
      const obj = item as Record<string, unknown>
      const value = String(obj.value ?? obj.label ?? "")
      const label = String(obj.label ?? obj.value ?? "")
      const hasRec = Boolean(obj.recommended) || /\(recommended\)|（推荐）|\[推荐\]/i.test(label)
      return { label, value, recommended: hasRec || (Boolean(defaultStr) && value === defaultStr) }
    }
    return { label: String(item ?? ""), value: String(item ?? ""), recommended: false }
  }).filter((o) => o.label.trim().length > 0)
  // If no option explicitly declared recommended or defaultValue, mark the first option as recommended.
  if (mapped.length > 0 && !mapped.some((o) => o.recommended)) {
    mapped[0].recommended = true
  }
  return mapped
}

export function extractAskUserWizardFields(surface: A2uiSurfaceState): AskUserWizardField[] | null {
  if (!surface.blocking || surface.state !== "active") return null
  const root = surface.components[surface.rootId]
  if (!root || root.component !== "Card") return null
  const colId = root.child || (Array.isArray(root.children) ? root.children[0] : undefined)
  const col = colId ? surface.components[colId] : undefined
  if (!col || col.component !== "Column" || !Array.isArray(col.children)) return null
  const hasSubmit = col.children.some((cid) => cid === "submit_btn" && surface.components[cid]?.component === "Button")
  if (!hasSubmit) return null

  const fields: AskUserWizardField[] = []
  for (const cid of col.children) {
    const comp = surface.components[cid] as A2uiComponent | undefined
    if (!comp || !cid.startsWith("field_")) continue
    if (comp.component !== "ChoicePicker" && comp.component !== "TextField" && comp.component !== "CheckBox") {
      return null
    }
    const path = extractPath(comp.value)
    if (!path) return null
    const label = String(resolveDynamicValue(comp.label, surface.dataModel) ?? cid)
    const rawVal = resolveDynamicValue(comp.value, surface.dataModel)
    const multiple = String(comp.variant ?? "").toLowerCase() === "multiple" || Array.isArray(rawVal)
    const options = comp.component === "ChoicePicker" ? normalizeOptions(comp.options, rawVal) : []
    const rec = options.find((o) => o.recommended)?.value
    fields.push({ id: cid, path, component: comp.component, label, multiple, options, recommendedValue: rec })
  }
  return fields.length > 0 ? fields : null
}

export function AskUserWizardCard({
  surface,
  fields,
  busyAction,
  onUpdatePath,
  onAction,
}: {
  surface: A2uiSurfaceState
  fields: AskUserWizardField[]
  busyAction?: string | null
  onUpdatePath: (surfaceId: string, path: string, value: unknown) => void
  onAction: (surfaceId: string, name: string, sourceComponentId: string, context: Record<string, unknown>) => void
}) {
  const { i18n } = useTranslation()
  const isZh = (i18n.language || "").toLowerCase().startsWith("zh")
  const [stepIdx, setStepIdx] = useState(0)
  const [otherActiveByPath, setOtherActiveByPath] = useState<Record<string, boolean>>({})
  const [otherTextByPath, setOtherTextByPath] = useState<Record<string, string>>({})
  const otherInputRef = useRef<HTMLInputElement | null>(null)

  useEffect(() => { setStepIdx(0) }, [surface.surfaceId])

  const clampedIdx = Math.min(stepIdx, Math.max(0, fields.length - 1))
  const current = fields[clampedIdx]
  const isLast = clampedIdx >= fields.length - 1
  const currentValue = resolveDynamicValue({ "@path": current.path }, surface.dataModel)
  const otherActive = Boolean(otherActiveByPath[current.path])
  const otherText = otherTextByPath[current.path] ?? ""
  const submitting = busyAction === "submitForm"

  const isChoiceOtherLabel = (opt: NormalizedOption) => /^(其他|other)\b|（自由填写）|（自定义/i.test(opt.label.trim())
  const filteredOptions = useMemo(() => current.options.filter((o) => !isChoiceOtherLabel(o)), [current.options])

  const selectedValues = useMemo(() => {
    if (Array.isArray(currentValue)) return currentValue.map(String)
    return currentValue != null && String(currentValue) !== "" ? [String(currentValue)] : []
  }, [currentValue])

  const selectChoice = (value: string) => {
    setOtherActiveByPath((prev) => ({ ...prev, [current.path]: false }))
    if (current.multiple) {
      const next = selectedValues.includes(value)
        ? selectedValues.filter((v) => v !== value)
        : [...selectedValues, value]
      onUpdatePath(surface.surfaceId, current.path, next)
    } else {
      onUpdatePath(surface.surfaceId, current.path, value)
    }
  }

  const activateOther = () => {
    setOtherActiveByPath((prev) => ({ ...prev, [current.path]: true }))
    if (!current.multiple) {
      onUpdatePath(surface.surfaceId, current.path, otherText)
    }
    window.setTimeout(() => otherInputRef.current?.focus(), 0)
  }

  const updateOtherText = (text: string) => {
    setOtherTextByPath((prev) => ({ ...prev, [current.path]: text }))
    if (current.multiple) {
      const presetValues = new Set(filteredOptions.map((o) => o.value))
      const base = selectedValues.filter((v) => presetValues.has(v))
      onUpdatePath(surface.surfaceId, current.path, text.trim() ? [...base, text] : base)
    } else {
      onUpdatePath(surface.surfaceId, current.path, text)
    }
  }

  const handleAdvance = () => {
    if (submitting) return
    if (!isLast) {
      setStepIdx((i) => Math.min(fields.length - 1, i + 1))
      return
    }
    onAction(surface.surfaceId, "submitForm", "submit_btn", { surfaceId: surface.surfaceId })
  }

  const handleSkip = () => {
    if (submitting) return
    if (!isLast) {
      setStepIdx((i) => Math.min(fields.length - 1, i + 1))
    } else {
      onAction(surface.surfaceId, "submitForm", "submit_btn", { surfaceId: surface.surfaceId })
    }
  }

  const heading = fields.length === 1 && surface.title?.trim() ? surface.title.trim() : current.label

  return (
    <section
      data-a2ui-surface={surface.surfaceId}
      data-a2ui-state={surface.state}
      data-testid="ask-user-wizard"
      className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-4 py-3.5 shadow-[var(--ai4j-shadow-sm)]"
    >
      <div className="mb-3 flex items-center justify-between gap-3">
        <div className="flex min-w-0 items-center gap-2">
          <HelpCircle className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" aria-hidden="true" />
          <h3 className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]" data-testid="ask-user-step-title">
            {heading}
          </h3>
        </div>
        {fields.length > 1 && (
          <div className="flex shrink-0 items-center gap-1 text-xs text-[var(--ai4j-text-muted)]" data-testid="ask-user-stepper">
            <button
              type="button"
              disabled={clampedIdx === 0}
              onClick={() => setStepIdx((i) => Math.max(0, i - 1))}
              aria-label={isZh ? "上一题" : "Previous question"}
              data-testid="ask-user-prev"
              className="rounded-md p-1 transition-colors hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-35 cursor-pointer"
            >
              <ArrowLeft className="h-3.5 w-3.5" />
            </button>
            <span className="min-w-[2.2rem] text-center font-mono tabular-nums">
              {clampedIdx + 1}/{fields.length}
            </span>
            <button
              type="button"
              disabled={isLast}
              onClick={() => setStepIdx((i) => Math.min(fields.length - 1, i + 1))}
              aria-label={isZh ? "下一题" : "Next question"}
              data-testid="ask-user-next"
              className="rounded-md p-1 transition-colors hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-35 cursor-pointer"
            >
              <ArrowRight className="h-3.5 w-3.5" />
            </button>
          </div>
        )}
      </div>

      {current.component === "ChoicePicker" ? (
        <div className="space-y-1.5">
          {filteredOptions.map((opt, idx) => {
            const selected = !otherActive && selectedValues.includes(opt.value)
            return (
              <button
                key={opt.value}
                type="button"
                data-testid={`ask-user-option-${idx + 1}`}
                onClick={() => selectChoice(opt.value)}
                className={cn(
                  "flex w-full items-center gap-2.5 rounded-xl border px-3 py-2 text-left text-[13px] transition-colors cursor-pointer",
                  selected
                    ? "border-[var(--ai4j-accent)]/50 bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-primary)]"
                    : "border-transparent bg-transparent text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)]",
                )}
              >
                <span className={cn(
                  "flex h-5 w-5 shrink-0 items-center justify-center rounded-md border font-mono text-xs",
                  selected
                    ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-semibold text-[var(--ai4j-accent-text)]"
                    : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]",
                )}>
                  {idx + 1}
                </span>
                <span className="min-w-0 flex-1 break-words leading-snug">
                  {opt.recommended && !/\(recommended\)|（推荐）|\[推荐\]/i.test(opt.label) && (
                    <span className="mr-1.5 rounded bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-accent-text)]" data-testid="ask-user-recommended-badge">
                      {isZh ? "推荐" : "Recommended"}
                    </span>
                  )}
                  {opt.label}
                </span>
                {selected && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
              </button>
            )
          })}
          <div
            onClick={() => { if (!otherActive) activateOther() }}
            className={cn(
              "flex w-full items-center gap-2.5 rounded-xl border px-3 py-2 text-left text-[13px] transition-colors cursor-pointer",
              otherActive
                ? "border-[var(--ai4j-accent)]/50 bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-primary)]"
                : "border-transparent text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)]",
            )}
          >
            <span className={cn(
              "flex h-5 w-5 shrink-0 items-center justify-center rounded-md border font-mono text-xs",
              otherActive
                ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-semibold text-[var(--ai4j-accent-text)]"
                : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-muted)]",
            )}>
              {filteredOptions.length + 1}
            </span>
            {otherActive ? (
              <input
                ref={otherInputRef}
                type="text"
                data-testid="ask-user-other-input"
                value={otherText}
                onChange={(e) => updateOtherText(e.target.value)}
                onKeyDown={(e) => { if (e.key === "Enter" && !e.nativeEvent.isComposing) { e.preventDefault(); handleAdvance() } }}
                placeholder={isZh ? "输入你的自定义回答…" : "Write your answer…"}
                className="w-full bg-transparent text-[13px] text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]"
              />
            ) : (
              <span data-testid="ask-user-other-trigger">
                {isZh ? "其他（输入自定义回答）" : "Other (write your answer)"}
              </span>
            )}
          </div>
        </div>
      ) : current.component === "CheckBox" ? (
        <label className="flex items-center gap-2.5 rounded-xl bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[13px] text-[var(--ai4j-text-primary)] cursor-pointer">
          <input
            type="checkbox"
            checked={Boolean(currentValue)}
            onChange={(e) => onUpdatePath(surface.surfaceId, current.path, e.target.checked)}
            className="h-4 w-4 accent-[var(--ai4j-accent)]"
          />
          <span>{current.label}</span>
        </label>
      ) : (
        <input
          type="text"
          value={currentValue == null ? "" : String(currentValue)}
          onChange={(e) => onUpdatePath(surface.surfaceId, current.path, e.target.value)}
          onKeyDown={(e) => { if (e.key === "Enter" && !e.nativeEvent.isComposing) { e.preventDefault(); handleAdvance() } }}
          placeholder={isZh ? "输入你的回答…" : "Write your answer…"}
          className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[13px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
        />
      )}

      <div className="mt-3 flex items-center justify-end gap-2">
        <button
          type="button"
          data-testid="ask-user-skip"
          disabled={submitting}
          onClick={handleSkip}
          className="rounded-lg px-3 py-1.5 text-[13px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          {isZh ? "跳过" : "Skip"}
        </button>
        <button
          type="button"
          data-testid="ask-user-continue"
          disabled={submitting}
          onClick={handleAdvance}
          className="inline-flex items-center gap-1.5 rounded-full bg-[var(--ai4j-accent)] px-4 py-1.5 text-[13px] font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:opacity-50 cursor-pointer"
        >
          <span>{isLast ? (isZh ? "提交" : "Submit") : (isZh ? "继续" : "Continue")}</span>
          <CornerDownLeft className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>
    </section>
  )
}
