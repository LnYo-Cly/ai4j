import { useCallback, useEffect, useMemo, useState } from "react"
import {
  APPEARANCE_BOOT_STORAGE_KEY,
  DEFAULT_APPEARANCE_SETTINGS,
  LEGACY_THEME_STORAGE_KEY,
  applyAppearanceToDocument,
  clampZoomPercent,
  normalizeAppearanceSettings,
  resolveGuiThemeSpec,
  type AppearanceSettings,
  type GuiColorMode,
  type ResolvedColorMode,
} from "@/lib/themeEngine"
import type { SettingsSnapshot } from "@/types"

function readInitialAppearance(): AppearanceSettings {
  if (typeof window === "undefined") return DEFAULT_APPEARANCE_SETTINGS
  try {
    const raw = window.localStorage.getItem(APPEARANCE_BOOT_STORAGE_KEY)
    if (raw) {
      const boot = JSON.parse(raw) as Record<string, unknown>
      const mode: GuiColorMode =
        boot.mode === "dark" || boot.mode === "light" || boot.mode === "system"
          ? boot.mode
          : DEFAULT_APPEARANCE_SETTINGS.gui.mode
      return {
        ...DEFAULT_APPEARANCE_SETTINGS,
        gui: {
          ...DEFAULT_APPEARANCE_SETTINGS.gui,
          mode,
          preset: typeof boot.preset === "string" && boot.preset ? boot.preset : DEFAULT_APPEARANCE_SETTINGS.gui.preset,
          density: boot.density === "comfortable" ? "comfortable" : "compact",
          zoom: clampZoomPercent(boot.zoom, DEFAULT_APPEARANCE_SETTINGS.gui.zoom),
          reduceMotion: Boolean(boot.reduceMotion),
        },
      }
    }
    const legacy = window.localStorage.getItem(LEGACY_THEME_STORAGE_KEY)
    if (legacy === "dark" || legacy === "light" || legacy === "system") {
      return {
        ...DEFAULT_APPEARANCE_SETTINGS,
        gui: { ...DEFAULT_APPEARANCE_SETTINGS.gui, mode: legacy },
      }
    }
  } catch {
    // ignore storage read errors
  }
  return DEFAULT_APPEARANCE_SETTINGS
}

function detectSystemPrefersDark(): boolean {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") return false
  return window.matchMedia("(prefers-color-scheme: dark)").matches
}

export interface UseAppearanceResult {
  appearance: AppearanceSettings
  resolvedMode: ResolvedColorMode
  systemPrefersDark: boolean
  setLocalGuiMode: (nextMode: GuiColorMode) => void
  setLocalGuiZoom: (nextZoom: number) => void
}

export function useAppearance(settings: SettingsSnapshot | null): UseAppearanceResult {
  const [fallbackAppearance, setFallbackAppearance] = useState<AppearanceSettings>(readInitialAppearance)
  const [systemPrefersDark, setSystemPrefersDark] = useState<boolean>(detectSystemPrefersDark)

  const appearance = useMemo<AppearanceSettings>(() => {
    if (!settings?.values) return fallbackAppearance
    return normalizeAppearanceSettings(settings.values)
  }, [settings, fallbackAppearance])

  // Track OS color-scheme changes for `mode === "system"`
  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return
    const mq = window.matchMedia("(prefers-color-scheme: dark)")
    const onChange = (ev: MediaQueryListEvent) => setSystemPrefersDark(ev.matches)
    setSystemPrefersDark(mq.matches)
    if (typeof mq.addEventListener === "function") {
      mq.addEventListener("change", onChange)
      return () => mq.removeEventListener("change", onChange)
    }
    mq.addListener(onChange)
    return () => mq.removeListener(onChange)
  }, [])

  // Track native window focus/blur for `[data-window-active="false"]` chrome desaturation
  useEffect(() => {
    if (typeof window === "undefined" || typeof document === "undefined") return
    const root = document.documentElement
    const setActive = (active: boolean) => {
      root.dataset.windowActive = active ? "true" : "false"
    }
    setActive(typeof document.hasFocus === "function" ? document.hasFocus() : true)
    const onFocus = () => setActive(true)
    const onBlur = () => setActive(false)
    const onVis = () => setActive(!document.hidden && (typeof document.hasFocus === "function" ? document.hasFocus() : true))
    window.addEventListener("focus", onFocus)
    window.addEventListener("blur", onBlur)
    document.addEventListener("visibilitychange", onVis)
    return () => {
      window.removeEventListener("focus", onFocus)
      window.removeEventListener("blur", onBlur)
      document.removeEventListener("visibilitychange", onVis)
    }
  }, [])

  // Apply six-layer tokens, `.dark` + `data-mode`, `data-density`, `data-reduce-motion`
  useEffect(() => {
    if (typeof document === "undefined") return
    applyAppearanceToDocument(document, appearance, systemPrefersDark)
  }, [appearance, systemPrefersDark])

  const resolvedMode = useMemo<ResolvedColorMode>(
    () => resolveGuiThemeSpec(appearance, systemPrefersDark).resolvedMode,
    [appearance, systemPrefersDark],
  )

  const setLocalGuiMode = useCallback((nextMode: GuiColorMode) => {
    setFallbackAppearance((prev) => ({
      ...prev,
      gui: { ...prev.gui, mode: nextMode },
    }))
  }, [])

  const setLocalGuiZoom = useCallback((nextZoom: number) => {
    const clamped = clampZoomPercent(nextZoom)
    setFallbackAppearance((prev) => ({
      ...prev,
      gui: { ...prev.gui, zoom: clamped },
    }))
  }, [])

  return { appearance, resolvedMode, systemPrefersDark, setLocalGuiMode, setLocalGuiZoom }
}
