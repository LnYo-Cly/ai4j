import { Copy, Download, Plus } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import {
  disambiguateCustomThemeId,
  exportThemeString,
  parseThemeString,
  type CustomThemeSpec,
  type ResolvedColorMode,
  type ThemeExportFormat,
} from "@/lib/themeEngine"

interface AppearanceSkinBuilderProps {
  activeSpec: CustomThemeSpec
  resolvedMode: ResolvedColorMode
  contrast: number
  target: "gui" | "tui"
  busy: boolean
  customThemes: CustomThemeSpec[]
  onSavePatch: (patch: Record<string, unknown>) => Promise<void>
  onToast?: (message: string) => void
}

export function AppearanceSkinBuilder({
  activeSpec,
  resolvedMode,
  contrast,
  target,
  busy,
  customThemes,
  onSavePatch,
  onToast,
}: AppearanceSkinBuilderProps) {
  const { t } = useTranslation()
  const [exportFormat, setExportFormat] = useState<ThemeExportFormat>("ai4j-theme-v1")
  const [importText, setImportText] = useState("")
  const [importError, setImportError] = useState<string | null>(null)
  const [draftLabel, setDraftLabel] = useState("My Studio Theme")
  const [draftVariant, setDraftVariant] = useState<ResolvedColorMode>(resolvedMode)
  const [draftSurface, setDraftSurface] = useState(activeSpec.surface)
  const [draftInk, setDraftInk] = useState(activeSpec.ink)
  const [draftAccent, setDraftAccent] = useState(activeSpec.accent)
  const [draftSkill, setDraftSkill] = useState(
    activeSpec.semanticColors?.skill ?? (resolvedMode === "dark" ? "#a78bfa" : "#7c3aed"),
  )
  const [draftDiffAdded, setDraftDiffAdded] = useState(
    activeSpec.semanticColors?.diffAdded ?? (resolvedMode === "dark" ? "#4ade80" : "#15803d"),
  )
  const [draftDiffRemoved, setDraftDiffRemoved] = useState(
    activeSpec.semanticColors?.diffRemoved ?? (resolvedMode === "dark" ? "#fb7185" : "#e11d48"),
  )

  const activeExportString = useMemo(
    () => exportThemeString(activeSpec, exportFormat),
    [activeSpec, exportFormat],
  )

  const handleCopyExport = async () => {
    try {
      await navigator.clipboard.writeText(activeExportString)
      onToast?.(t("appearance.copiedExport"))
    } catch {
      onToast?.(activeExportString)
    }
  }

  const handleSaveCustomTheme = async () => {
    const id = disambiguateCustomThemeId(draftLabel)
    const nextSpec: CustomThemeSpec = {
      id,
      label: draftLabel.trim() || id,
      variant: draftVariant,
      surface: draftSurface,
      ink: draftInk,
      accent: draftAccent,
      contrast,
      semanticColors: {
        diffAdded: draftDiffAdded,
        diffRemoved: draftDiffRemoved,
        skill: draftSkill,
      },
    }
    const nextCustom = [...customThemes.filter((c) => c.id !== id), nextSpec]
    await onSavePatch({
      customThemes: nextCustom,
      ...(target === "gui"
        ? { gui: { preset: id, mode: draftVariant } }
        : { tui: { preset: id, followGui: false } }),
    })
  }

  const handleImportTheme = async () => {
    const parsed = parseThemeString(importText)
    if (!parsed.ok) {
      setImportError(parsed.error)
      return
    }
    setImportError(null)
    const nextCustom = [...customThemes.filter((c) => c.id !== parsed.spec.id), parsed.spec]
    await onSavePatch({
      customThemes: nextCustom,
      ...(target === "gui"
        ? { gui: { preset: parsed.spec.id, mode: parsed.spec.variant, contrast: parsed.spec.contrast } }
        : { tui: { preset: parsed.spec.id, followGui: false } }),
    })
    setImportText("")
    onToast?.(t("appearance.importSuccess", { label: parsed.spec.label }))
  }

  return (
    <div className="space-y-[var(--ai4j-space-md)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
      <div>
        <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
          {t("appearance.builderTitle")}
        </div>
        <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">
          {t("appearance.builderDesc")}
        </div>
      </div>

      <div className="grid grid-cols-1 gap-[var(--ai4j-space-sm)] sm:grid-cols-2">
        <label className="space-y-1 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">
          <span>{t("appearance.skinName")}</span>
          <input
            type="text"
            value={draftLabel}
            onChange={(e) => setDraftLabel(e.target.value)}
            className="h-[var(--ai4j-control-h)] w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
          />
        </label>
        <div className="space-y-1 text-[11.5px] text-[var(--ai4j-text-muted)]">
          <div>{t("appearance.skinVariant")}</div>
          <SegmentedControl<ResolvedColorMode>
            size="sm"
            fullWidth
            value={draftVariant}
            onValueChange={setDraftVariant}
            options={[
              { value: "light", label: t("appearance.variantLight") },
              { value: "dark", label: t("appearance.variantDark") },
            ]}
          />
        </div>
      </div>

      <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3">
        {[
          { label: t("appearance.colorSurface"), val: draftSurface, set: setDraftSurface },
          { label: t("appearance.colorInk"), val: draftInk, set: setDraftInk },
          { label: t("appearance.colorAccent"), val: draftAccent, set: setDraftAccent },
          { label: t("appearance.colorSkill"), val: draftSkill, set: setDraftSkill },
          { label: t("appearance.colorDiffAdded"), val: draftDiffAdded, set: setDraftDiffAdded },
          { label: t("appearance.colorDiffRemoved"), val: draftDiffRemoved, set: setDraftDiffRemoved },
        ].map((c) => (
          <label
            key={c.label}
            className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[11.5px] text-[var(--ai4j-text-secondary)]"
          >
            <span className="truncate">{c.label}</span>
            <input
              type="color"
              value={c.val}
              onChange={(e) => c.set(e.target.value)}
              className="h-5 w-7 cursor-pointer rounded border-0 bg-transparent p-0"
            />
          </label>
        ))}
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2">
        <Button variant="primary" size="sm" disabled={busy} onClick={() => void handleSaveCustomTheme()}>
          <Plus className="h-3.5 w-3.5" />
          <span>{t("appearance.saveCustomSkin")}</span>
        </Button>
        <div className="flex items-center gap-2">
          <SegmentedControl<ThemeExportFormat>
            size="xs"
            value={exportFormat}
            onValueChange={setExportFormat}
            options={[
              { value: "ai4j-theme-v1", label: "ai4j-theme-v1" },
              { value: "codex-theme-v1", label: "codex-theme-v1" },
            ]}
          />
          <Button variant="outline" size="sm" onClick={() => void handleCopyExport()}>
            <Copy className="h-3.5 w-3.5" />
            <span>{t("appearance.copyExport")}</span>
          </Button>
        </div>
      </div>

      <div className="space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
        <textarea
          rows={2}
          value={importText}
          onChange={(e) => {
            setImportText(e.target.value)
            if (importError) setImportError(null)
          }}
          placeholder={t("appearance.importPlaceholder")}
          className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none focus:border-[var(--ai4j-accent)]"
        />
        {importError && <div className="text-[11.5px] text-[var(--ai4j-danger)]">{importError}</div>}
        <div className="flex justify-end">
          <Button
            variant="outline"
            size="sm"
            disabled={busy || !importText.trim()}
            onClick={() => void handleImportTheme()}
          >
            <Download className="h-3.5 w-3.5" />
            <span>{t("appearance.importApply")}</span>
          </Button>
        </div>
      </div>
    </div>
  )
}
