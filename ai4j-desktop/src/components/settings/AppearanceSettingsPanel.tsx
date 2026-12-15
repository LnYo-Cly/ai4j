import { Check, Minus, Monitor, Moon, Palette, Plus, RotateCcw, Sun, Terminal, Trash2 } from "lucide-react"
import type React from "react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { AppearanceSkinBuilder } from "@/components/settings/AppearanceSkinBuilder"
import { SETTINGS_DIVIDE_CARD_CLS, SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { BUILTIN_GUI_PRESETS, BUILTIN_TUI_PREVIEWS, DEFAULT_GUI_ZOOM, MAX_GUI_ZOOM, MIN_GUI_ZOOM, buildGuiModeChangePatch, normalizeAppearanceSettings, resolveColorMode, resolveGuiThemeSpec, resolveTuiEffectivePreset, stepZoomPercent, type DensityMode, type GuiColorMode } from "@/lib/themeEngine"
import { cn } from "@/lib/utils"
import type { SettingsSnapshot } from "@/types"

interface AppearanceSettingsPanelProps {
  settings: SettingsSnapshot | null; activeLocale: "zh-CN" | "en"
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>; onToast?: (message: string) => void
}

const SWATCH_BORDER = { borderColor: "rgba(128,128,128,0.22)" }
const FLAT_ROW_CLS = "flex w-full items-center justify-between gap-4 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)] text-left transition-colors"
const SwatchPill = ({ surface, dots }: { surface: string; dots: readonly string[] }) => (
  <span className="flex h-7 w-11 shrink-0 items-center justify-center gap-1 rounded-md border" style={{ backgroundColor: surface, ...SWATCH_BORDER }}>
    {dots.map((bg, i) => <span key={i} className="h-2 w-2 rounded-full" style={{ backgroundColor: bg }} />)}
  </span>
)
const SectionBlock = ({ title, children }: { title: string; children: React.ReactNode }) => (
  <section className="space-y-[var(--ai4j-space-sm)] pt-2">
    <h3 className="text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{title}</h3>
    {children}
  </section>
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
    <div className="mx-auto max-w-3xl space-y-[var(--ai4j-space-md)]">
      <SettingsSectionHeader icon={<Palette className="h-4 w-4 text-[var(--ai4j-accent)]" />} title={t("appearance.title")} actions={<SegmentedControl<"gui" | "tui"> size="sm" value={target} onValueChange={setTarget} options={[{ value: "gui", label: t("appearance.targetGui"), icon: Monitor }, { value: "tui", label: t("appearance.targetTui"), icon: Terminal }]} />} />
      {errorMsg && <SettingsAlert tone="danger" icon={null}>{errorMsg}</SettingsAlert>}

      {target === "gui" ? (
        <>
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            <SettingsRow title={t("appearance.colorMode")} control={<SegmentedControl<GuiColorMode> size="sm" disabled={busy} value={appearance.gui.mode} onValueChange={(mode) => updateGui(buildGuiModeChangePatch(appearance, mode, systemDark))} options={[{ value: "light", label: t("appearance.modeLight"), icon: Sun }, { value: "dark", label: t("appearance.modeDark"), icon: Moon }, { value: "system", label: t("appearance.modeSystem"), icon: Monitor }]} />} />
            <SettingsRow title={t("appearance.density")} control={<SegmentedControl<DensityMode> size="sm" disabled={busy} value={appearance.gui.density} onValueChange={(density) => updateGui({ density })} options={[{ value: "compact", label: t("appearance.densityCompact") }, { value: "comfortable", label: t("appearance.densityComfortable") }]} />} />
            <SettingsRow title={t("appearance.zoom")} control={
              <>
                <Tip content={t("appearance.zoomOut")}><Button variant="outline" size="sm" disabled={busy || appearance.gui.zoom <= MIN_GUI_ZOOM} onClick={() => updateGui({ zoom: stepZoomPercent(appearance.gui.zoom, -1) })} aria-label={t("appearance.zoomOut")}><Minus className="h-3.5 w-3.5" /></Button></Tip>
                <span className="w-12 text-center font-mono text-xs font-medium text-[var(--ai4j-text-primary)]">{appearance.gui.zoom}%</span>
                <Tip content={t("appearance.zoomIn")}><Button variant="outline" size="sm" disabled={busy || appearance.gui.zoom >= MAX_GUI_ZOOM} onClick={() => updateGui({ zoom: stepZoomPercent(appearance.gui.zoom, 1) })} aria-label={t("appearance.zoomIn")}><Plus className="h-3.5 w-3.5" /></Button></Tip>
                <Button variant="ghost" size="sm" disabled={busy || appearance.gui.zoom === DEFAULT_GUI_ZOOM} onClick={() => updateGui({ zoom: DEFAULT_GUI_ZOOM })}><RotateCcw className="h-3 w-3" /><span>{t("appearance.zoomReset")}</span></Button>
              </>
            } />
            <SettingsRow title={t("appearance.contrast")} control={
              <>
                <span className="w-8 text-right font-mono text-xs font-medium text-[var(--ai4j-text-primary)]">{draftContrast}</span>
                <Button variant="ghost" size="sm" disabled={busy || draftContrast === 50} onClick={() => {
                  setDraftContrast(50)
                  updateGui({ contrast: 50 })
                }}><RotateCcw className="h-3 w-3" /><span>{t("appearance.contrastReset")}</span></Button>
              </>
            }>
              <input type="range" min={0} max={100} step={2} value={draftContrast} onChange={(e) => setDraftContrast(Number(e.target.value))} onPointerUp={(e) => commitContrast(Number(e.currentTarget.value))} onKeyUp={(e) => commitContrast(Number(e.currentTarget.value))} onBlur={(e) => commitContrast(Number(e.currentTarget.value))} className="mt-2.5 h-1.5 w-full cursor-pointer accent-[var(--ai4j-accent)]" />
            </SettingsRow>
            <SettingsRow title={t("appearance.reduceMotion")} control={<Switch checked={appearance.gui.reduceMotion} disabled={busy} onCheckedChange={(reduceMotion) => updateGui({ reduceMotion })} />} />
          </div>

          <SectionBlock title={t("appearance.skinPresets")}>
            <div data-testid="appearance-preset-list" className={SETTINGS_DIVIDE_CARD_CLS}>
              {BUILTIN_GUI_PRESETS.map((preset) => {
                const pal = previewMode === "dark" ? preset.dark : preset.light
                const selected = !resolvedGui.isCustom && resolvedGui.spec.id === preset.id
                return (
                  <button
                    key={preset.id}
                    type="button"
                    disabled={busy}
                    aria-pressed={selected}
                    onClick={() => updateGui({ preset: preset.id })}
                    className={cn(FLAT_ROW_CLS, "cursor-pointer hover:bg-[var(--ai4j-alpha-subtle)] disabled:cursor-not-allowed disabled:opacity-65")}
                  >
                    <div className="flex min-w-0 items-center gap-3">
                      <SwatchPill surface={pal.surface} dots={[pal.accent, pal.semanticColors.skill, pal.semanticColors.diffAdded]} />
                      <div className="min-w-0">
                        <div className="truncate text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{preset.label}</div>
                        <div className="truncate text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{activeLocale === "en" ? preset.descriptionEn : preset.descriptionZh}</div>
                      </div>
                    </div>
                    {selected ? <Check className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" /> : <span className="h-4 w-4 shrink-0" />}
                  </button>
                )
              })}
            </div>
          </SectionBlock>

          <SectionBlock title={t("appearance.customSkins")}>
            {appearance.customThemes.length === 0 ? (
              <div className="border-t border-[var(--ai4j-border-subtle)] py-3 text-xs text-[var(--ai4j-text-muted)]">{t("appearance.customSkinsEmpty")}</div>
            ) : (
              <div className={SETTINGS_DIVIDE_CARD_CLS}>
                {appearance.customThemes.map((skin) => {
                  const selected = resolvedGui.isCustom && resolvedGui.spec.id === skin.id
                  const dots = [skin.accent, skin.semanticColors?.skill ?? skin.ink, skin.semanticColors?.diffAdded ?? skin.accent]
                  return (
                    <div key={skin.id} className={cn(FLAT_ROW_CLS, "hover:bg-[var(--ai4j-alpha-subtle)]")}>
                      <button type="button" disabled={busy} aria-pressed={selected} onClick={() => updateGui({ preset: skin.id, mode: skin.variant })} className="flex min-w-0 flex-1 items-center gap-3 text-left cursor-pointer">
                        <SwatchPill surface={skin.surface} dots={dots} />
                        <div className="min-w-0">
                          <div className="truncate text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{skin.label}</div>
                          <div className="truncate text-xs text-[var(--ai4j-text-muted)]">{t(skin.variant === "light" ? "appearance.variantLight" : "appearance.variantDark")} · {skin.accent}</div>
                        </div>
                      </button>
                      <div className="flex shrink-0 items-center gap-2">
                        {selected && <Check className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />}
                        <Button variant="destructive" size="icon-sm" title={t("appearance.deleteCustomSkin")} aria-label={t("appearance.deleteCustomSkin")} onClick={() => void handleDeleteCustomTheme(skin.id)}><Trash2 className="h-3.5 w-3.5" /></Button>
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
          </SectionBlock>
        </>
      ) : (
        <div className="space-y-[var(--ai4j-space-md)]">
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            <SettingsRow title={t("appearance.tuiFollowGui")} description={t("appearance.tuiFollowGuiDesc")} control={<Switch checked={appearance.tui.followGui} disabled={busy} onCheckedChange={(followGui) => updateTui({ followGui })} />} />
            <SettingsRow title={t("appearance.tuiEffectiveLabel")} control={<span className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[length:var(--ai4j-font-size-meta)] font-medium text-[var(--ai4j-text-primary)]">{effectiveTuiId}</span>} />
          </div>
          {appearance.tui.followGui && <SettingsAlert tone="info" icon={null}>{t("appearance.tuiLockedHint")}</SettingsAlert>}
          <SectionBlock title={t("appearance.tuiBuiltinThemes")}>
            <div className={SETTINGS_DIVIDE_CARD_CLS}>
              {BUILTIN_TUI_PREVIEWS.map((item) => {
                const selected = effectiveTuiId === item.id
                const locked = appearance.tui.followGui
                return (
                  <button
                    key={item.id}
                    type="button"
                    disabled={busy || locked}
                    aria-pressed={selected}
                    onClick={() => updateTui({ preset: item.id, followGui: false })}
                    className={cn(FLAT_ROW_CLS, locked ? "cursor-not-allowed opacity-60" : "cursor-pointer hover:bg-[var(--ai4j-alpha-subtle)]")}
                  >
                    <div className="flex min-w-0 items-center gap-3">
                      <SwatchPill surface={item.surface} dots={[item.accent, item.secondary, item.ink]} />
                      <div className="min-w-0">
                        <div className="truncate text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{item.label}</div>
                        <div className="truncate text-xs text-[var(--ai4j-text-muted)]">{t(item.variant === "light" ? "appearance.variantLight" : "appearance.variantDark")}</div>
                      </div>
                    </div>
                    {selected ? <Check className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" /> : <span className="h-4 w-4 shrink-0" />}
                  </button>
                )
              })}
            </div>
          </SectionBlock>
          {appearance.customThemes.length > 0 && (
            <SectionBlock title={t("appearance.tuiCustomThemes")}>
              <div className={SETTINGS_DIVIDE_CARD_CLS}>
                {appearance.customThemes.map((skin) => {
                  const selected = effectiveTuiId === skin.id
                  const locked = appearance.tui.followGui
                  const dots = [skin.accent, skin.semanticColors?.skill ?? skin.ink, skin.semanticColors?.diffAdded ?? skin.accent]
                  return (
                    <button
                      key={skin.id}
                      type="button"
                      disabled={busy || locked}
                      aria-pressed={selected}
                      onClick={() => updateTui({ preset: skin.id, followGui: false })}
                      className={cn(FLAT_ROW_CLS, locked ? "cursor-not-allowed opacity-60" : "cursor-pointer hover:bg-[var(--ai4j-alpha-subtle)]")}
                    >
                      <div className="flex min-w-0 items-center gap-3">
                        <SwatchPill surface={skin.surface} dots={dots} />
                        <div className="min-w-0">
                          <div className="truncate text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{skin.label}</div>
                          <div className="truncate text-xs text-[var(--ai4j-text-muted)]">{t(skin.variant === "light" ? "appearance.variantLight" : "appearance.variantDark")}</div>
                        </div>
                      </div>
                      {selected ? <Check className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" /> : <span className="h-4 w-4 shrink-0" />}
                    </button>
                  )
                })}
              </div>
            </SectionBlock>
          )}
        </div>
      )}

      <AppearanceSkinBuilder activeSpec={resolvedGui.spec} resolvedMode={resolvedGui.resolvedMode} contrast={appearance.gui.contrast} target={target} busy={busy} customThemes={appearance.customThemes} onSavePatch={patchAppearance} onToast={onToast} />
    </div>
  )
}
