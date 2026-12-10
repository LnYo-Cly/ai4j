import { Check, Minus, Monitor, Moon, Palette, Plus, RotateCcw, Sun, Terminal, Trash2 } from "lucide-react"
import type React from "react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { AppearanceSkinBuilder } from "@/components/settings/AppearanceSkinBuilder"
import { EmptyDashedBox, SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS, SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { BUILTIN_GUI_PRESETS, BUILTIN_TUI_PREVIEWS, DEFAULT_GUI_ZOOM, MAX_GUI_ZOOM, MIN_GUI_ZOOM, buildGuiModeChangePatch, normalizeAppearanceSettings, resolveColorMode, resolveGuiThemeSpec, resolveTuiEffectivePreset, stepZoomPercent, type DensityMode, type GuiColorMode } from "@/lib/themeEngine"
import { cn } from "@/lib/utils"
import type { SettingsSnapshot } from "@/types"

interface AppearanceSettingsPanelProps {
  settings: SettingsSnapshot | null; activeLocale: "zh-CN" | "en"
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>; onToast?: (message: string) => void
}

const SWATCH_BORDER = { borderColor: "rgba(128,128,128,0.22)" }
const tileCls = (selected: boolean, locked = false) => cn(
  "flex flex-col rounded-xl border text-left transition-colors",
  locked ? "cursor-not-allowed opacity-65" : "cursor-pointer",
  selected ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] hover:border-[var(--ai4j-border-strong)]",
)
const SectionCard = ({ title, desc, children }: { title: string; desc?: string; children: React.ReactNode }) => (
  <div className={`${SETTINGS_CARD_CLS} space-y-[var(--ai4j-space-sm)] px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]`}>
    <div><div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{title}</div>{desc && <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{desc}</div>}</div>
    {children}
  </div>
)

export function AppearanceSettingsPanel({ settings, activeLocale, onUpdateSection, onToast }: AppearanceSettingsPanelProps) {
  const { t } = useTranslation()
  const appearance = useMemo(() => normalizeAppearanceSettings(settings?.values), [settings?.values])
  const systemDark = typeof window !== "undefined" && typeof window.matchMedia === "function" && window.matchMedia("(prefers-color-scheme: dark)").matches
  const resolvedGui = useMemo(() => resolveGuiThemeSpec(appearance, systemDark), [appearance, systemDark])
  const previewMode = useMemo(() => resolveColorMode(appearance.gui.mode, systemDark), [appearance.gui.mode, systemDark])
  const effectiveTuiId = useMemo(() => resolveTuiEffectivePreset(appearance, systemDark), [appearance, systemDark])
  const [target, setTarget] = useState<"gui" | "tui">("gui")
  const [busy, setBusy] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [draftContrast, setDraftContrast] = useState<number>(appearance.gui.contrast)

  useEffect(() => { setDraftContrast(appearance.gui.contrast) }, [appearance.gui.contrast])

  const patchAppearance = async (patch: Record<string, unknown>) => {
    setBusy(true)
    setErrorMsg(null)
    try { await onUpdateSection("appearance", patch) } catch (err) { setErrorMsg(t("appearance.saveFailed", { message: toErrMsg(err) })) } finally { setBusy(false) }
  }
  const updateGui = (gui: Record<string, unknown>) => void patchAppearance({ gui })
  const updateTui = (tui: Record<string, unknown>) => void patchAppearance({ tui })
  const commitContrast = (v: number) => { if (v !== appearance.gui.contrast) updateGui({ contrast: v }) }
  const handleDeleteCustomTheme = (id: string) => patchAppearance({ customThemes: appearance.customThemes.filter((c) => c.id !== id), ...(appearance.gui.preset === id ? { gui: { preset: "ai4j-neutral" } } : {}), ...(appearance.tui.preset === id ? { tui: { preset: "opencode" } } : {}) })

  return (
    <div className="mx-auto max-w-2xl space-y-[var(--ai4j-space-md)]">
      <SettingsSectionHeader icon={<Palette className="h-4 w-4 text-[var(--ai4j-accent)]" />} title={t("appearance.title")} subtitle={t("appearance.subtitle")} actions={<SegmentedControl<"gui" | "tui"> size="sm" value={target} onValueChange={setTarget} options={[{ value: "gui", label: t("appearance.targetGui"), icon: Monitor }, { value: "tui", label: t("appearance.targetTui"), icon: Terminal }]} />} />
      <SettingsAlert tone="info" icon={null}>{t("appearance.isolationHint")}</SettingsAlert>
      {errorMsg && <SettingsAlert tone="danger" icon={null}>{errorMsg}</SettingsAlert>}

      {target === "gui" ? (
        <>
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            <SettingsRow title={t("appearance.colorMode")} description={t("appearance.colorModeDesc")} control={<SegmentedControl<GuiColorMode> size="sm" disabled={busy} value={appearance.gui.mode} onValueChange={(mode) => updateGui(buildGuiModeChangePatch(appearance, mode, systemDark))} options={[{ value: "light", label: t("appearance.modeLight"), icon: Sun }, { value: "dark", label: t("appearance.modeDark"), icon: Moon }, { value: "system", label: t("appearance.modeSystem"), icon: Monitor }]} />} />
            <SettingsRow title={t("appearance.density")} description={t("appearance.densityDesc")} control={<SegmentedControl<DensityMode> size="sm" disabled={busy} value={appearance.gui.density} onValueChange={(density) => updateGui({ density })} options={[{ value: "compact", label: t("appearance.densityCompact") }, { value: "comfortable", label: t("appearance.densityComfortable") }]} />} />
            <SettingsRow title={t("appearance.zoom")} description={t("appearance.zoomDesc")} control={
              <>
                <Button variant="outline" size="sm" disabled={busy || appearance.gui.zoom <= MIN_GUI_ZOOM} onClick={() => updateGui({ zoom: stepZoomPercent(appearance.gui.zoom, -1) })} title={t("appearance.zoomOut")}><Minus className="h-3.5 w-3.5" /></Button>
                <span className="w-12 text-center font-mono text-[12px] font-medium text-[var(--ai4j-text-primary)]">{appearance.gui.zoom}%</span>
                <Button variant="outline" size="sm" disabled={busy || appearance.gui.zoom >= MAX_GUI_ZOOM} onClick={() => updateGui({ zoom: stepZoomPercent(appearance.gui.zoom, 1) })} title={t("appearance.zoomIn")}><Plus className="h-3.5 w-3.5" /></Button>
                <Button variant="ghost" size="sm" disabled={busy || appearance.gui.zoom === DEFAULT_GUI_ZOOM} onClick={() => updateGui({ zoom: DEFAULT_GUI_ZOOM })}><RotateCcw className="h-3 w-3" /><span>{t("appearance.zoomReset")}</span></Button>
              </>
            } />
            <SettingsRow title={t("appearance.contrast")} description={t("appearance.contrastDesc")} control={
              <>
                <span className="w-8 text-right font-mono text-[12px] font-medium text-[var(--ai4j-text-primary)]">{draftContrast}</span>
                <Button variant="ghost" size="sm" disabled={busy || draftContrast === 50} onClick={() => {
                  setDraftContrast(50)
                  updateGui({ contrast: 50 })
                }}><RotateCcw className="h-3 w-3" /><span>{t("appearance.contrastReset")}</span></Button>
              </>
            }>
              <input type="range" min={0} max={100} step={2} value={draftContrast} onChange={(e) => setDraftContrast(Number(e.target.value))} onPointerUp={(e) => commitContrast(Number(e.currentTarget.value))} onKeyUp={(e) => commitContrast(Number(e.currentTarget.value))} onBlur={(e) => commitContrast(Number(e.currentTarget.value))} className="mt-2.5 h-1.5 w-full cursor-pointer accent-[var(--ai4j-accent)]" />
            </SettingsRow>
            <SettingsRow title={t("appearance.reduceMotion")} description={t("appearance.reduceMotionDesc")} control={<Switch checked={appearance.gui.reduceMotion} disabled={busy} onCheckedChange={(reduceMotion) => updateGui({ reduceMotion })} />} />
          </div>

          <SectionCard title={t("appearance.skinPresets")} desc={t("appearance.skinPresetsDesc")}>
            <div className="grid grid-cols-1 gap-[var(--ai4j-space-sm)] sm:grid-cols-2">
              {BUILTIN_GUI_PRESETS.map((preset) => {
                const pal = previewMode === "dark" ? preset.dark : preset.light
                const selected = !resolvedGui.isCustom && resolvedGui.spec.id === preset.id
                return (
                  <button key={preset.id} type="button" disabled={busy} onClick={() => updateGui({ preset: preset.id })} className={cn(tileCls(selected), "gap-[var(--ai4j-space-xs)] p-[var(--ai4j-space-md)]")}>
                    <div className="flex items-center justify-between gap-2"><span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">{preset.label}</span>{selected && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}</div>
                    <div className="flex items-center justify-between rounded-lg border px-2.5 py-2" style={{ backgroundColor: pal.surface, color: pal.ink, ...SWATCH_BORDER }}><span className="font-mono text-[11px]">Aa · 01</span><div className="flex items-center gap-1.5">{[pal.accent, pal.semanticColors.skill, pal.semanticColors.diffAdded, pal.semanticColors.diffRemoved].map((bg, i) => <span key={i} className="h-3 w-3 rounded-full" style={{ backgroundColor: bg }} />)}</div></div>
                    <div className="text-[11px] leading-snug text-[var(--ai4j-text-muted)]">{activeLocale === "en" ? preset.descriptionEn : preset.descriptionZh}</div>
                  </button>
                )
              })}
            </div>
          </SectionCard>

          <SectionCard title={t("appearance.customSkins")}>
            {appearance.customThemes.length === 0 ? <EmptyDashedBox className="py-5">{t("appearance.customSkinsEmpty")}</EmptyDashedBox> : (
              <div className="grid grid-cols-1 gap-[var(--ai4j-space-sm)] sm:grid-cols-2">
                {appearance.customThemes.map((skin) => (
                  <div key={skin.id} className={cn("flex items-center justify-between gap-2 rounded-xl border p-2.5", resolvedGui.isCustom && resolvedGui.spec.id === skin.id ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]")}>
                    <button type="button" onClick={() => updateGui({ preset: skin.id, mode: skin.variant })} className="flex min-w-0 flex-1 items-center gap-2.5 text-left cursor-pointer">
                      <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg border text-[10px] font-bold" style={{ backgroundColor: skin.surface, color: skin.ink, borderColor: skin.accent }}>Aa</span>
                      <div className="min-w-0"><div className="truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">{skin.label}</div><div className="text-[10.5px] text-[var(--ai4j-text-muted)]">{t(skin.variant === "light" ? "appearance.variantLight" : "appearance.variantDark")} · {skin.accent}</div></div>
                    </button>
                    <Button variant="destructive" size="icon-sm" title={t("appearance.deleteCustomSkin")} onClick={() => void handleDeleteCustomTheme(skin.id)}><Trash2 className="h-3.5 w-3.5" /></Button>
                  </div>
                ))}
              </div>
            )}
          </SectionCard>
        </>
      ) : (
        <div className="space-y-[var(--ai4j-space-md)]">
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            <SettingsRow title={t("appearance.tuiFollowGui")} description={t("appearance.tuiFollowGuiDesc")} control={<Switch checked={appearance.tui.followGui} disabled={busy} onCheckedChange={(followGui) => updateTui({ followGui })} />} />
            <SettingsRow title={t("appearance.tuiEffectiveLabel")} control={<span className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[length:var(--ai4j-font-size-meta)] font-medium text-[var(--ai4j-text-primary)]">{effectiveTuiId}</span>} />
          </div>
          {appearance.tui.followGui && <SettingsAlert tone="info" icon={null}>{t("appearance.tuiLockedHint")}</SettingsAlert>}
          <SectionCard title={t("appearance.tuiBuiltinThemes")}>
            <div className="grid grid-cols-1 gap-[var(--ai4j-space-sm)] sm:grid-cols-2">
              {BUILTIN_TUI_PREVIEWS.map((item) => (
                <button key={item.id} type="button" disabled={busy || appearance.tui.followGui} onClick={() => updateTui({ preset: item.id, followGui: false })} className={cn(tileCls(effectiveTuiId === item.id, appearance.tui.followGui), "gap-2 p-3")}>
                  <div className="flex items-center justify-between gap-2"><span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">{item.label}</span><span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10px] text-[var(--ai4j-text-muted)]">{t(item.variant === "light" ? "appearance.variantLight" : "appearance.variantDark")}</span></div>
                  <div className="flex items-center justify-between rounded-lg border px-2.5 py-1.5 font-mono text-[11px]" style={{ backgroundColor: item.surface, color: item.ink, ...SWATCH_BORDER }}><span>$ /theme {item.id}</span><span className="flex items-center gap-1"><span className="h-2.5 w-2.5 rounded-full" style={{ backgroundColor: item.accent }} /><span className="h-2.5 w-2.5 rounded-full" style={{ backgroundColor: item.secondary }} /></span></div>
                </button>
              ))}
            </div>
            {appearance.customThemes.length > 0 && (
              <div className="space-y-2 pt-2">
                <div className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{t("appearance.tuiCustomThemes")}</div>
                <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                  {appearance.customThemes.map((skin) => (
                    <button key={skin.id} type="button" disabled={busy || appearance.tui.followGui} onClick={() => updateTui({ preset: skin.id, followGui: false })} className={cn(tileCls(effectiveTuiId === skin.id, appearance.tui.followGui), "flex-row items-center justify-between px-3 py-2")}>
                      <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-primary)]">{skin.label}</span>
                      <span className="h-3.5 w-3.5 shrink-0 rounded-full border" style={{ backgroundColor: skin.surface, borderColor: skin.accent }} />
                    </button>
                  ))}
                </div>
              </div>
            )}
          </SectionCard>
        </div>
      )}

      <AppearanceSkinBuilder activeSpec={resolvedGui.spec} resolvedMode={resolvedGui.resolvedMode} contrast={appearance.gui.contrast} target={target} busy={busy} customThemes={appearance.customThemes} onSavePatch={patchAppearance} onToast={onToast} />
    </div>
  )
}
