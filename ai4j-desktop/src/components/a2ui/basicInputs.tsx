import { Check, Play } from "lucide-react"
import type { ReactNode } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import {
  isPathDirective,
  normalizePointer,
  resolveCallDirective,
  resolveDynamicValue,
} from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, ctx: A2uiRenderContext): unknown {
  return resolveDynamicValue(comp[key], ctx.surface.dataModel)
}

/**
 * Renders the 6 interactive input primitives of the A2UI v1.0 Basic Catalog
 * (`Button`, `TextField`, `CheckBox`, `ChoicePicker`, `Slider`, `DateTimeInput`).
 */
export function renderBasicInputComponent(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
  depth: number,
): ReactNode | undefined {
  const isDisabled = ctx.readOnly || Boolean(ctx.disabled)

  const triggerValidateCall = () => {
    if (isDisabled || !comp.validateCall) return
    const call =
      resolveCallDirective(comp.validateCall, ctx.surface.dataModel) ||
      (typeof comp.validateCall === "string" ? { name: comp.validateCall } : null)
    if (call) {
      ctx.onTriggerCall(comp.id, call, { forceRpc: true })
    }
  }

  switch (comp.component) {
    case "Button": {
      const label = asString(resolveProp(comp, "label", ctx), "Action")
      const variantRaw = asString(resolveProp(comp, "variant", ctx), "secondary").toLowerCase()
      const call =
        resolveCallDirective(comp.action, ctx.surface.dataModel) ||
        (typeof comp.action === "string" ? { name: comp.action } : null)
      const isBusy = Boolean(call && ctx.busyAction === `${comp.id}:${call.name}`)
      const btnVariant =
        variantRaw === "primary"
          ? "primary"
          : variantRaw === "destructive" || variantRaw === "danger"
            ? "destructive"
            : variantRaw === "ghost"
              ? "ghost"
              : "secondary"

      return (
        <Button
          type="button"
          size="sm"
          variant={btnVariant}
          data-a2ui-field={comp.id}
          disabled={isDisabled || isBusy || !call}
          onClick={() => call && ctx.onTriggerCall(comp.id, call)}
          className="h-8 rounded-lg px-3.5 text-[12.5px]"
        >
          {isBusy ? <Play className="mr-1 h-3 w-3 animate-pulse" /> : null}
          {comp.child ? ctx.renderChild(comp.child, depth + 1) : label}
        </Button>
      )
    }

    case "TextField": {
      const label = asString(resolveProp(comp, "label", ctx))
      const placeholder = asString(resolveProp(comp, "placeholder", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const currentVal = asString(resolveProp(comp, "value", ctx))
      const errorMsg = boundPath ? ctx.surface.validationErrors[boundPath] : undefined
      return (
        <label data-a2ui-field={comp.id} className="block space-y-1.5">
          {label && (
            <span className="block text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
              {label}
            </span>
          )}
          <Input
            value={currentVal}
            placeholder={placeholder}
            disabled={isDisabled}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, e.target.value)}
            onBlur={triggerValidateCall}
            className={cn(
              "h-8.5 text-[12.5px]",
              errorMsg &&
                "border-[var(--ai4j-danger)] focus:border-[var(--ai4j-danger)] focus:ring-[var(--ai4j-danger-soft)]",
            )}
          />
          {errorMsg && <span className="block text-[11px] text-[var(--ai4j-danger)]">{errorMsg}</span>}
        </label>
      )
    }

    case "CheckBox": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const checked = Boolean(resolveProp(comp, "value", ctx))
      return (
        <label
          data-a2ui-field={comp.id}
          className={cn(
            "inline-flex items-center gap-2.5 py-0.5 text-[13px] text-[var(--ai4j-text-primary)] select-none",
            isDisabled ? "opacity-65" : "cursor-pointer",
          )}
        >
          <input
            type="checkbox"
            checked={checked}
            disabled={isDisabled}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, e.target.checked)}
            className="h-4 w-4 rounded border-[var(--ai4j-border-strong)] accent-[var(--ai4j-accent)]"
          />
          <span>{label}</span>
        </label>
      )
    }

    case "ChoicePicker": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const multiple = Boolean(resolveProp(comp, "multiple", ctx))
      const currentVal = resolveProp(comp, "value", ctx)
      const selectedList = Array.isArray(currentVal)
        ? currentVal.map((v) => String(v))
        : currentVal !== undefined && currentVal !== null && String(currentVal) !== ""
          ? [String(currentVal)]
          : []
      const rawOptions = Array.isArray(comp.options) ? comp.options : []
      const options = rawOptions.map((item) => {
        if (typeof item === "string") return { value: item, label: item }
        const rec = (item || {}) as Record<string, unknown>
        const value = asString(resolveDynamicValue(rec.value, ctx.surface.dataModel))
        const optLabel = asString(resolveDynamicValue(rec.label, ctx.surface.dataModel), value)
        return { value, label: optLabel }
      })
      const errorMsg = boundPath ? ctx.surface.validationErrors[boundPath] : undefined
      const useSegmented =
        !multiple &&
        options.length >= 2 &&
        options.length <= 4 &&
        options.every((opt) => opt.label.length <= 18)

      const toggleOption = (val: string) => {
        if (isDisabled || !boundPath) return
        if (multiple) {
          const next = selectedList.includes(val)
            ? selectedList.filter((x) => x !== val)
            : [...selectedList, val]
          ctx.onUpdatePath(boundPath, next)
        } else {
          ctx.onUpdatePath(boundPath, val)
        }
      }

      return (
        <div data-a2ui-field={comp.id} className="space-y-1.5">
          {label && (
            <div className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{label}</div>
          )}
          {useSegmented ? (
            <div className="inline-flex flex-wrap gap-0.5 rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
              {options.map((opt) => {
                const active = selectedList.includes(opt.value)
                return (
                  <button
                    key={opt.value}
                    type="button"
                    data-a2ui-choice-option={opt.value}
                    disabled={isDisabled}
                    onClick={() => toggleOption(opt.value)}
                    className={cn(
                      "rounded-md px-3 py-1 text-[12px] font-medium transition-colors",
                      active
                        ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-2xs"
                        : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                      isDisabled ? "opacity-65 cursor-not-allowed" : "cursor-pointer",
                    )}
                  >
                    {opt.label}
                  </button>
                )
              })}
            </div>
          ) : (
            <div className="flex flex-wrap gap-1.5">
              {options.map((opt) => {
                const active = selectedList.includes(opt.value)
                return (
                  <button
                    key={opt.value}
                    type="button"
                    data-a2ui-choice-option={opt.value}
                    disabled={isDisabled}
                    onClick={() => toggleOption(opt.value)}
                    className={cn(
                      "inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-[12px] font-medium transition-colors",
                      active
                        ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)] ring-1 ring-inset ring-[var(--ai4j-accent)]/30"
                        : "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)]",
                      isDisabled ? "opacity-65 cursor-not-allowed" : "cursor-pointer",
                    )}
                  >
                    {active && <Check className="h-3 w-3 shrink-0" />}
                    <span>{opt.label}</span>
                  </button>
                )
              })}
            </div>
          )}
          {errorMsg && <span className="block text-[11px] text-[var(--ai4j-danger)]">{errorMsg}</span>}
        </div>
      )
    }

    case "Slider": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const min = Number(resolveProp(comp, "min", ctx) ?? 0)
      const max = Number(resolveProp(comp, "max", ctx) ?? 100)
      const step = Number(resolveProp(comp, "step", ctx) ?? 1)
      const current = Number(resolveProp(comp, "value", ctx) ?? min)
      const safeCurrent = Number.isNaN(current) ? min : current
      return (
        <div data-a2ui-field={comp.id} className="space-y-1.5">
          <div className="flex items-center justify-between text-[12px]">
            <span className="font-medium text-[var(--ai4j-text-secondary)]">{label}</span>
            <span className="font-mono text-[12px] font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
              {safeCurrent}
            </span>
          </div>
          <input
            type="range"
            min={min}
            max={max}
            step={step}
            disabled={isDisabled}
            value={safeCurrent}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, Number(e.target.value))}
            className="h-1.5 w-full cursor-pointer accent-[var(--ai4j-accent)] disabled:cursor-not-allowed"
          />
          <div className="flex items-center justify-between font-mono text-[10.5px] tabular-nums text-[var(--ai4j-text-dim)]">
            <span>{min}</span>
            <span>{max}</span>
          </div>
        </div>
      )
    }

    case "DateTimeInput": {
      const label = asString(resolveProp(comp, "label", ctx))
      const boundPath = isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : null
      const rawMode = asString(resolveProp(comp, "mode", ctx)).toLowerCase()
      const enableDate = resolveProp(comp, "enableDate", ctx)
      const enableTime = resolveProp(comp, "enableTime", ctx)
      const mode =
        rawMode ||
        (enableDate === false && enableTime === true
          ? "time"
          : enableDate !== false && enableTime === true
            ? "datetime"
            : "date")
      const inputType = mode === "time" ? "time" : mode === "datetime" ? "datetime-local" : "date"
      const current = asString(resolveProp(comp, "value", ctx))
      return (
        <label data-a2ui-field={comp.id} className="block space-y-1.5">
          {label && (
            <span className="block text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
              {label}
            </span>
          )}
          <Input
            type={inputType}
            value={current}
            disabled={isDisabled}
            onChange={(e) => boundPath && ctx.onUpdatePath(boundPath, e.target.value)}
            onBlur={triggerValidateCall}
            className="h-8.5 text-[12.5px]"
          />
        </label>
      )
    }

    default:
      return undefined
  }
}
