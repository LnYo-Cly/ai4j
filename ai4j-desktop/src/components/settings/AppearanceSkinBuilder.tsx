import { Copy, Download, Plus } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { SETTINGS_CARD_CLS, SETTINGS_INPUT_CLS } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { disambiguateCustomThemeId, exportThemeString, parseThemeString, type CustomThemeSpec, type ResolvedColorMode, type ThemeExportFormat } from "@/lib/themeEngine"
import { cn } from "@/lib/utils"

interface AppearanceSkinBuilderProps {
  activeSpec: CustomThemeSpec; resolvedMode: ResolvedColorMode; contrast: number; target: "gui" | "tui"
  busy: boolean; customThemes: CustomThemeSpec[]; onSavePatch: (patch: Record<string, unknown>) => Promise<void>; onToast?: (message: string) => void
}

const COLOR_FIELDS = [
  ["surface", "appearance.colorSurface"], ["ink", "appearance.colorInk"], ["accent", "appearance.colorAccent"],
  ["skill", "appearance.colorSkill"], ["diffAdded", "appearance.colorDiffAdded"], ["diffRemoved", "appearance.colorDiffRemoved"],
] as const

export function AppearanceSkinBuilder({ activeSpec, resolvedMode, contrast, target, busy, customThemes, onSavePatch, onToast }: AppearanceSkinBuilderProps) {
  const { t } = useTranslation()
  const [exportFormat, setExportFormat] = useState<ThemeExportFormat>("ai4j-theme-v1")
  const [importText, setImportText] = useState("")
  const [importError, setImportError] = useState<string | null>(null)
  const [draft, setDraft] = useState(() => ({
    label: "My Studio Theme", variant: resolvedMode as ResolvedColorMode,
    surface: activeSpec.surface, ink: activeSpec.ink, accent: activeSpec.accent,
    skill: activeSpec.semanticColors?.skill ?? (resolvedMode === "dark" ? "#a78bfa" : "#7c3aed"),
    diffAdded: activeSpec.semanticColors?.diffAdded ?? (resolvedMode === "dark" ? "#4ade80" : "#15803d"),
    diffRemoved: activeSpec.semanticColors?.diffRemoved ?? (resolvedMode === "dark" ? "#fb7185" : "#e11d48"),
  }))

  const patchDraft = (p: Partial<typeof draft>) => setDraft((prev) => ({ ...prev, ...p }))
  const activeExportString = useMemo(() => exportThemeString(activeSpec, exportFormat), [activeSpec, exportFormat])
  const applyTheme = (spec: CustomThemeSpec, withContrast = false) => onSavePatch({
    customThemes: [...customThemes.filter((c) => c.id !== spec.id), spec],
    ...(target === "gui" ? { gui: { preset: spec.id, mode: spec.variant, ...(withContrast ? { contrast: spec.contrast } : {}) } } : { tui: { preset: spec.id, followGui: false } }),
  })

  const handleCopyExport = async () => {
    try {
      await navigator.clipboard.writeText(activeExportString)
      onToast?.(t("appearance.copiedExport"))
    } catch { onToast?.(activeExportString) }
  }

  const handleSave = () => {
    const id = disambiguateCustomThemeId(draft.label)
    return applyTheme({ id, label: draft.label.trim() || id, variant: draft.variant, surface: draft.surface, ink: draft.ink, accent: draft.accent, contrast, semanticColors: { diffAdded: draft.diffAdded, diffRemoved: draft.diffRemoved, skill: draft.skill } })
  }

  const handleImport = async () => {
    const parsed = parseThemeString(importText)
    if (!parsed.ok) return setImportError(parsed.error)
    setImportError(null)
    await applyTheme(parsed.spec, true)
    setImportText("")
    onToast?.(t("appearance.importSuccess", { label: parsed.spec.label }))
  }

  return (
    <div className={cn(SETTINGS_CARD_CLS, "space-y-[var(--ai4j-space-md)] px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]")}>
      <div>
        <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{t("appearance.builderTitle")}</div>
        <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{t("appearance.builderDesc")}</div>
      </div>
      <div className="grid grid-cols-1 gap-[var(--ai4j-space-sm)] sm:grid-cols-2">
        <label className="space-y-1 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">
          <span>{t("appearance.skinName")}</span>
          <input type="text" value={draft.label} onChange={(e) => patchDraft({ label: e.target.value })} className={cn(SETTINGS_INPUT_CLS, "h-[var(--ai4j-control-h)] w-full")} />
        </label>
        <div className="space-y-1 text-[11.5px] text-[var(--ai4j-text-muted)]">
          <div>{t("appearance.skinVariant")}</div>
          <SegmentedControl<ResolvedColorMode> size="sm" fullWidth value={draft.variant} onValueChange={(variant) => patchDraft({ variant })} options={[{ value: "light", label: t("appearance.variantLight") }, { value: "dark", label: t("appearance.variantDark") }]} />
        </div>
      </div>
      <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3">
        {COLOR_FIELDS.map(([key, labelKey]) => (
          <label key={key} className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[11.5px] text-[var(--ai4j-text-secondary)]">
            <span className="truncate">{t(labelKey)}</span>
            <input type="color" value={draft[key]} onChange={(e) => patchDraft({ [key]: e.target.value })} className="h-5 w-7 cursor-pointer rounded border-0 bg-transparent p-0" />
          </label>
        ))}
      </div>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <Button variant="primary" size="sm" disabled={busy} onClick={() => void handleSave()}><Plus className="h-3.5 w-3.5" /><span>{t("appearance.saveCustomSkin")}</span></Button>
        <div className="flex items-center gap-2">
          <SegmentedControl<ThemeExportFormat> size="xs" value={exportFormat} onValueChange={setExportFormat} options={[{ value: "ai4j-theme-v1", label: "ai4j-theme-v1" }, { value: "codex-theme-v1", label: "codex-theme-v1" }]} />
          <Button variant="outline" size="sm" onClick={() => void handleCopyExport()}><Copy className="h-3.5 w-3.5" /><span>{t("appearance.copyExport")}</span></Button>
        </div>
      </div>
      <div className="space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
        <textarea rows={2} value={importText} placeholder={t("appearance.importPlaceholder")} onChange={(e) => {
          setImportText(e.target.value)
          if (importError) setImportError(null)
        }} className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)]" />
        {importError && <div className="text-[11.5px] text-[var(--ai4j-danger)]">{importError}</div>}
        <div className="flex justify-end"><Button variant="outline" size="sm" disabled={busy || !importText.trim()} onClick={() => void handleImport()}><Download className="h-3.5 w-3.5" /><span>{t("appearance.importApply")}</span></Button></div>
      </div>
    </div>
  )
}
