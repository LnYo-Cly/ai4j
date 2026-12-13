import { AlertTriangle, ShieldAlert } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { A2uiComponent } from "@/a2ui/types"
import { resolveDynamicValue } from "@/lib/a2uiStore"

const IGNORED_FIELD_KEYS = new Set([
  "id",
  "component",
  "child",
  "children",
  "action",
  "onClick",
  "onSubmit",
  "onChange",
  "@call",
  "@checks",
  "@catalogId",
  "@accessibility",
  "@metadata",
  "visibleWhen",
  "disabledWhen",
])

const SENSITIVE_FIELD_RE = /(?:token|secret|password|passwd|apikey|api_key|authorization|credential|private_?key|cookie)/i
const SENSITIVE_VALUE_RE = /(?:^javascript:|^data:image\/svg|\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{12,}\b|\bBearer\s+\S+)/i

export interface SanitizedUnknownField {
  key: string
  value: string
}

export function extractSanitizedUnknownFields(
  comp: A2uiComponent,
  dataModel: Record<string, unknown>,
  maxFields = 6,
): SanitizedUnknownField[] {
  const fields: SanitizedUnknownField[] = []
  for (const [key, rawValue] of Object.entries(comp)) {
    if (fields.length >= maxFields) break
    if (IGNORED_FIELD_KEYS.has(key) || SENSITIVE_FIELD_RE.test(key)) continue
    const resolved = resolveDynamicValue(rawValue, dataModel)
    if (resolved === null || resolved === undefined) continue
    if (typeof resolved === "object") {
      if ("@call" in (resolved as Record<string, unknown>)) continue
      continue
    }
    const text = String(resolved).trim()
    if (!text) continue
    if (SENSITIVE_VALUE_RE.test(text)) continue
    fields.push({
      key,
      value: text.length > 160 ? `${text.slice(0, 157)}...` : text,
    })
  }
  return fields
}

export interface A2uiUnknownFallbackCardProps {
  comp: A2uiComponent
  dataModel: Record<string, unknown>
}

/**
 * Clean, Graphite-token summary card for unknown A2UI component types.
 * Lists the component type and sanitized visible text/fields with ZERO auto-approve buttons or side effects.
 */
export function A2uiUnknownFallbackCard({ comp, dataModel }: A2uiUnknownFallbackCardProps) {
  const { t } = useTranslation()
  const fields = extractSanitizedUnknownFields(comp, dataModel)
  const titleText = t("w14Resilience.unknownComponentTitle", { defaultValue: "Unsupported A2UI component" })
  const readOnlyText = t("w14Resilience.unknownComponentReadOnly", {
    defaultValue: "Read-only summary — no automatic action or approval was executed.",
  })

  return (
    <div
      data-testid="w14-a2ui-unknown-fallback"
      data-a2ui-unknown-component={comp.component}
      data-auto-approve="false"
      role="note"
      aria-label="Unsupported A2UI component"
      className="rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)]"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-1.5 font-medium text-[var(--ai4j-text-primary)]">
          <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" aria-hidden="true" />
          <span>{titleText}</span>
        </div>
        <code className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">
          {comp.component}
        </code>
      </div>

      {fields.length > 0 && (
        <dl className="mt-2 space-y-1 border-t border-[var(--ai4j-border-subtle)] pt-2">
          {fields.map((field) => (
            <div key={field.key} className="flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
              <dt className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">{field.key}</dt>
              <dd className="min-w-0 break-words text-[12px] text-[var(--ai4j-text-secondary)]">{field.value}</dd>
            </div>
          ))}
        </dl>
      )}

      <div className="mt-2 flex items-center gap-1.5 text-[12px] text-[var(--ai4j-text-muted)]">
        <ShieldAlert className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
        <span>{readOnlyText}</span>
      </div>
    </div>
  )
}
