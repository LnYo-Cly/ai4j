import { createMemo, createSignal } from "solid-js"
import type { Ai4jBackendClient } from "../client/types.js"
import { BUILTIN_THEMES, type ResolvedTheme } from "./themes.js"

export interface SharedCustomThemeSpec {
  id: string
  label: string
  variant: "light" | "dark"
  surface: string
  ink: string
  accent: string
  contrast: number
  semanticColors?: {
    diffAdded?: string
    diffRemoved?: string
    skill?: string
  }
}

export interface SharedAppearanceState {
  gui: {
    mode: "light" | "dark" | "system"
    preset: string
  }
  tui: {
    preset: string
    followGui: boolean
  }
  customThemes: SharedCustomThemeSpec[]
}

export const DEFAULT_TUI_APPEARANCE_STATE: SharedAppearanceState = {
  gui: { mode: "light", preset: "ai4j-neutral" },
  tui: { preset: "opencode", followGui: false },
  customThemes: [],
}

const HEX_RE = /^#[0-9a-fA-F]{6}$/
const RESERVED_BUILTIN_THEME_IDS = new Set([
  "ai4j-neutral",
  "ai4j-neutral-light",
  "ai4j-light",
  "claude-warm",
  "opencode",
  "catppuccin",
  "tokyo-night",
  "midnight-rose",
])

function disambiguateCustomId(rawId: string): string {
  const clean = rawId.trim().toLowerCase()
  if (!clean) return ""
  if (!RESERVED_BUILTIN_THEME_IDS.has(clean)) return clean
  const suffix = "-custom"
  return `${clean.slice(0, 64 - suffix.length)}${suffix}`
}

function normalizeHex(raw: unknown): string | null {
  if (typeof raw !== "string") return null
  const s = raw.trim()
  return HEX_RE.test(s) ? s.toLowerCase() : null
}

function hexToRgb(hex: string): [number, number, number] {
  const clean = hex.replace("#", "")
  return [
    Number.parseInt(clean.slice(0, 2), 16),
    Number.parseInt(clean.slice(2, 4), 16),
    Number.parseInt(clean.slice(4, 6), 16),
  ]
}

function rgbToHex(r: number, g: number, b: number): string {
  const b2 = (v: number) => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, "0")
  return `#${b2(r)}${b2(g)}${b2(b)}`
}

function mixHex(a: string, b: string, ratio: number): string {
  const t = Math.max(0, Math.min(1, ratio))
  const [r1, g1, b1] = hexToRgb(a)
  const [r2, g2, b2] = hexToRgb(b)
  return rgbToHex(r1 + (r2 - r1) * t, g1 + (g2 - g1) * t, b1 + (b2 - b1) * t)
}

function clampContrast(v: unknown, fallback = 50): number {
  const n = typeof v === "number" ? v : typeof v === "string" ? Number(v) : Number.NaN
  return Number.isFinite(n) ? Math.max(0, Math.min(100, Math.round(n))) : fallback
}

export function deriveTuiThemeFromCustomSpec(spec: SharedCustomThemeSpec): ResolvedTheme {
  const isDark = spec.variant === "dark"
  const cf = clampContrast(spec.contrast, 50) / 100
  const scale = 0.75 + cf * 0.6
  const bg0 = normalizeHex(spec.surface) ?? (isDark ? "#0c0c0e" : "#ffffff")
  const fg = normalizeHex(spec.ink) ?? (isDark ? "#f4f4f5" : "#111113")
  const primary = normalizeHex(spec.accent) ?? (isDark ? "#60a5fa" : "#2563eb")
  const accent = normalizeHex(spec.semanticColors?.skill) ?? (isDark ? "#a78bfa" : "#7c3aed")
  const stepTarget = isDark ? mixHex("#ffffff", fg, 0.45) : mixHex("#000000", fg, 0.55)

  const bg1 = mixHex(bg0, stepTarget, (isDark ? 0.045 : 0.032) * scale)
  const bg2 = mixHex(bg0, stepTarget, (isDark ? 0.088 : 0.068) * scale)
  const bgOverlay = mixHex(bg0, stepTarget, (isDark ? 0.065 : 0.048) * scale)
  const borderSubtle = mixHex(bg0, stepTarget, (isDark ? 0.14 : 0.12) * scale)
  const border = mixHex(bg0, stepTarget, (isDark ? 0.24 : 0.22) * scale)

  const textMuted = mixHex(fg, bg0, 0.36 - cf * 0.1)
  const textDim = mixHex(fg, bg0, 0.54 - cf * 0.1)
  const success = normalizeHex(spec.semanticColors?.diffAdded) ?? (isDark ? "#4ade80" : "#15803d")
  const error = normalizeHex(spec.semanticColors?.diffRemoved) ?? (isDark ? "#fb7185" : "#e11d48")
  const info = isDark ? "#38bdf8" : "#0284c7"
  const warning = isDark ? "#fbbf24" : "#b45309"

  return {
    name: spec.id,
    label: spec.label || spec.id,
    variant: spec.variant,
    background: bg0,
    backgroundPanel: bg1,
    backgroundElement: bg2,
    backgroundOverlay: bgOverlay,
    border,
    borderSubtle,
    primary,
    accent,
    text: fg,
    textMuted,
    textDim,
    success,
    info,
    warning,
    error,
    toolSuccessBg: mixHex(bg0, success, isDark ? 0.12 : 0.09),
    toolErrorBg: mixHex(bg0, error, isDark ? 0.14 : 0.09),
    diffAddedBg: mixHex(bg0, success, isDark ? 0.18 : 0.14),
    diffRemovedBg: mixHex(bg0, error, isDark ? 0.18 : 0.14),
    diffContextBg: bg1,
    diffAddedSign: success,
    diffRemovedSign: error,
    syntaxKeyword: accent,
    syntaxString: success,
    syntaxComment: textDim,
    syntaxNumber: primary,
    syntaxType: warning,
    syntaxFunction: info,
  }
}

function parseCustomTheme(raw: unknown): SharedCustomThemeSpec | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null
  const rec = raw as Record<string, unknown>
  const id = typeof rec.id === "string" ? disambiguateCustomId(rec.id) : ""
  const surface = normalizeHex(rec.surface)
  const ink = normalizeHex(rec.ink)
  const accent = normalizeHex(rec.accent)
  if (!id || !surface || !ink || !accent) return null
  const label = typeof rec.label === "string" && rec.label.trim() ? rec.label.trim() : id
  const variant: "light" | "dark" = rec.variant === "light" ? "light" : "dark"
  const contrast = clampContrast(rec.contrast, 50)
  const sem = rec.semanticColors && typeof rec.semanticColors === "object"
    ? (rec.semanticColors as Record<string, unknown>)
    : null
  const diffAdded = sem ? normalizeHex(sem.diffAdded) ?? undefined : undefined
  const diffRemoved = sem ? normalizeHex(sem.diffRemoved) ?? undefined : undefined
  const skill = sem ? normalizeHex(sem.skill) ?? undefined : undefined
  return {
    id,
    label,
    variant,
    surface,
    ink,
    accent,
    contrast,
    ...(diffAdded || diffRemoved || skill ? { semanticColors: { diffAdded, diffRemoved, skill } } : {}),
  }
}

export function extractAppearanceState(payload: unknown): SharedAppearanceState {
  if (!payload || typeof payload !== "object") return DEFAULT_TUI_APPEARANCE_STATE
  const root = payload as Record<string, unknown>
  const values = (root.values && typeof root.values === "object" ? root.values : root) as Record<string, unknown>
  const general = (values.general && typeof values.general === "object" ? values.general : {}) as Record<string, unknown>
  const rawApp = (values.appearance && typeof values.appearance === "object" ? values.appearance : {}) as Record<string, unknown>
  const rawGui = (rawApp.gui && typeof rawApp.gui === "object" ? rawApp.gui : {}) as Record<string, unknown>
  const rawTui = (rawApp.tui && typeof rawApp.tui === "object" ? rawApp.tui : {}) as Record<string, unknown>

  const pickMode = (v: unknown): "light" | "dark" | "system" | null =>
    v === "light" || v === "dark" || v === "system" ? v : null
  const guiMode = pickMode(rawGui.mode) ?? pickMode(general.theme) ?? DEFAULT_TUI_APPEARANCE_STATE.gui.mode
  const guiPreset =
    typeof rawGui.preset === "string" && rawGui.preset.trim()
      ? rawGui.preset.trim()
      : DEFAULT_TUI_APPEARANCE_STATE.gui.preset

  const tuiPreset =
    typeof rawTui.preset === "string" && rawTui.preset.trim()
      ? rawTui.preset.trim()
      : DEFAULT_TUI_APPEARANCE_STATE.tui.preset
  const followGui = Boolean(rawTui.followGui)

  const customThemes: SharedCustomThemeSpec[] = []
  const seen = new Set<string>()
  if (Array.isArray(rawApp.customThemes)) {
    for (const item of rawApp.customThemes) {
      const clean = parseCustomTheme(item)
      if (clean && !seen.has(clean.id)) {
        seen.add(clean.id)
        customThemes.push(clean)
      }
    }
  }

  return {
    gui: { mode: guiMode, preset: guiPreset },
    tui: { preset: tuiPreset, followGui },
    customThemes,
  }
}

export function resolveTuiAppearance(state: SharedAppearanceState): {
  themes: ResolvedTheme[]
  activeTheme: ResolvedTheme
  activeIndex: number
} {
  const builtinNames = new Set(BUILTIN_THEMES.map((t) => t.name))
  const customResolved = state.customThemes
    .filter((c) => !builtinNames.has(c.id))
    .map(deriveTuiThemeFromCustomSpec)
  const themes = [...BUILTIN_THEMES, ...customResolved]

  let targetName: string
  if (!state.tui.followGui) {
    // Independent by default: GUI preset/mode changes NEVER override TUI
    targetName = state.tui.preset || "opencode"
  } else {
    const guiPreset = state.gui.preset || "ai4j-neutral"
    const matchedCustom = customResolved.find((t) => t.name === guiPreset)
    if (matchedCustom && (state.gui.mode === "system" || matchedCustom.variant === state.gui.mode)) {
      targetName = guiPreset
    } else if (state.gui.mode === "light") {
      targetName = guiPreset === "ai4j-neutral" ? "ai4j-neutral-light" : "ai4j-light"
    } else {
      targetName = themes.some((t) => t.name === guiPreset) ? guiPreset : "ai4j-neutral"
    }
  }

  const foundIdx = themes.findIndex((t) => t.name === targetName)
  const activeIndex = foundIdx >= 0 ? foundIdx : 0
  return { themes, activeTheme: themes[activeIndex], activeIndex }
}

export function createTuiAppearanceController(options: {
  client?: Ai4jBackendClient
  showToast: (text: string, tone?: "info" | "success" | "warning" | "error") => void
}) {
  const [state, setState] = createSignal<SharedAppearanceState>(DEFAULT_TUI_APPEARANCE_STATE)
  const resolved = createMemo(() => resolveTuiAppearance(state()))
  const theme = createMemo(() => resolved().activeTheme)
  const themes = createMemo(() => resolved().themes)

  const applySettingsPayload = (payload: unknown) => {
    setState(extractAppearanceState(payload))
  }

  const hydrateFromSettings = () => {
    if (!options.client?.getSettings) return
    void options.client
      .getSettings()
      .then((snap) => applySettingsPayload(snap))
      .catch(() => {})
  }

  const persistTuiPreset = (nextTheme: ResolvedTheme) => {
    setState((prev) => ({
      ...prev,
      tui: { preset: nextTheme.name, followGui: false },
    }))
    options.showToast(`Theme: ${nextTheme.label}`, "info")
    if (options.client?.updateSettings) {
      void options.client
        .updateSettings("appearance", { tui: { preset: nextTheme.name, followGui: false } })
        .catch(() => {})
    }
  }

  const cycleTheme = () => {
    const cur = resolved()
    const next = cur.themes[(cur.activeIndex + 1) % cur.themes.length]
    persistTuiPreset(next)
  }

  const handleThemeCommand = (raw: string) => {
    const arg = raw.trim().slice("/theme".length).trim().toLowerCase()
    if (!arg) {
      cycleTheme()
      return
    }
    const list = themes()
    const match =
      list.find((t) => t.name.toLowerCase() === arg) ??
      list.find((t) => t.label.toLowerCase() === arg) ??
      list.find((t) => t.name.toLowerCase().includes(arg) || t.label.toLowerCase().includes(arg))
    if (match) {
      persistTuiPreset(match)
    } else {
      options.showToast(`Unknown theme "${arg}". Available: ${list.map((t) => t.name).join(", ")}`, "warning")
    }
  }

  return {
    state,
    theme,
    themes,
    cycleTheme,
    handleThemeCommand,
    hydrateFromSettings,
    handleSettingsUpdated: applySettingsPayload,
  }
}
