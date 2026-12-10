import { useCallback, useEffect, useMemo, useState } from "react"
import { readStorage, readStorageJson, useMediaQuery, useWindowListener } from "@/hooks/hookUtils"
import {
  APPEARANCE_BOOT_STORAGE_KEY, DEFAULT_APPEARANCE_SETTINGS, LEGACY_THEME_STORAGE_KEY,
  applyAppearanceToDocument, clampZoomPercent, normalizeAppearanceSettings, resolveGuiThemeSpec,
  type AppearanceSettings, type GuiColorMode, type ResolvedColorMode,
} from "@/lib/themeEngine"
import type { SettingsSnapshot } from "@/types"

const isGuiMode = (v: unknown): v is GuiColorMode => v === "dark" || v === "light" || v === "system"

function readInitialAppearance(): AppearanceSettings {
  const boot = readStorageJson<Record<string, unknown> | null>(APPEARANCE_BOOT_STORAGE_KEY, null)
  const def = DEFAULT_APPEARANCE_SETTINGS.gui
  if (boot) return {
    ...DEFAULT_APPEARANCE_SETTINGS,
    gui: { ...def, mode: isGuiMode(boot.mode) ? boot.mode : def.mode, preset: typeof boot.preset === "string" && boot.preset ? boot.preset : def.preset, density: boot.density === "comfortable" ? "comfortable" : "compact", zoom: clampZoomPercent(boot.zoom, def.zoom), reduceMotion: Boolean(boot.reduceMotion) },
  }
  const legacy = readStorage(LEGACY_THEME_STORAGE_KEY)
  return isGuiMode(legacy) ? { ...DEFAULT_APPEARANCE_SETTINGS, gui: { ...def, mode: legacy } } : DEFAULT_APPEARANCE_SETTINGS
}

export interface UseAppearanceResult {
  appearance: AppearanceSettings, resolvedMode: ResolvedColorMode, systemPrefersDark: boolean
  setLocalGuiMode: (nextMode: GuiColorMode) => void, setLocalGuiZoom: (nextZoom: number) => void
}

export function useAppearance(settings: SettingsSnapshot | null): UseAppearanceResult {
  const [fallbackAppearance, setFallbackAppearance] = useState<AppearanceSettings>(readInitialAppearance)
  const systemPrefersDark = useMediaQuery("(prefers-color-scheme: dark)")
  const appearance = useMemo<AppearanceSettings>(() => (settings?.values ? normalizeAppearanceSettings(settings.values) : fallbackAppearance), [settings, fallbackAppearance])
  const syncWindowActive = useCallback((active: boolean) => { if (typeof document !== "undefined") document.documentElement.dataset.windowActive = active ? "true" : "false" }, [])
  useWindowListener("focus", () => syncWindowActive(true))
  useWindowListener("blur", () => syncWindowActive(false))
  useEffect(() => {
    if (typeof document === "undefined") return
    const hasFocus = () => (typeof document.hasFocus === "function" ? document.hasFocus() : true)
    syncWindowActive(hasFocus())
    const onVis = () => syncWindowActive(!document.hidden && hasFocus())
    document.addEventListener("visibilitychange", onVis)
    return () => document.removeEventListener("visibilitychange", onVis)
  }, [syncWindowActive])
  useEffect(() => { if (typeof document !== "undefined") applyAppearanceToDocument(document, appearance, systemPrefersDark) }, [appearance, systemPrefersDark])
  const resolvedMode = useMemo<ResolvedColorMode>(() => resolveGuiThemeSpec(appearance, systemPrefersDark).resolvedMode, [appearance, systemPrefersDark])
  const setLocalGuiMode = useCallback((mode: GuiColorMode) => setFallbackAppearance((prev) => ({ ...prev, gui: { ...prev.gui, mode } })), [])
  const setLocalGuiZoom = useCallback((z: number) => setFallbackAppearance((prev) => ({ ...prev, gui: { ...prev.gui, zoom: clampZoomPercent(z) } })), [])
  return { appearance, resolvedMode, systemPrefersDark, setLocalGuiMode, setLocalGuiZoom }
}
