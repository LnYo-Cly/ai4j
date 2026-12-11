import {
  APPEARANCE_BOOT_STORAGE_KEY, BUILTIN_GUI_PRESETS, BUILTIN_TUI_PREVIEWS,
  DEFAULT_GUI_APPEARANCE, DEFAULT_TUI_APPEARANCE, LEGACY_THEME_STORAGE_KEY, RESERVED_BUILTIN_THEME_IDS,
  type AppearanceSettings, type BuiltinThemePreset, type CustomThemeSpec, type DensityMode,
  type DerivedThemeTokens, type GuiColorMode, type ResolvedColorMode, type ThemeExportFormat,
  type ThemeFontOverrides, type ThemeParseResult, type ThemeSemanticColors,
} from "./themePresets"
import { clampZoomPercent, stepZoomPercent } from "./zoomScale"

export * from "./themePresets"
export { clampZoomPercent, stepZoomPercent }

const HEX_COLOR_RE = /^#[0-9a-fA-F]{6}$/
const MAX_IMPORT_BYTES = 16384
const SEMANTIC_KEYS = ["diffAdded", "diffRemoved", "skill"] as const
const isRecord = (v: unknown): v is Record<string, unknown> => Boolean(v && typeof v === "object" && !Array.isArray(v))
const trimCap = (v: unknown, max: number): string | undefined =>
  typeof v === "string" && v.trim() ? v.trim().slice(0, max) : undefined
const inferVariant = (raw: unknown, surface: string): ResolvedColorMode =>
  raw === "light" || raw === "dark" ? raw : relativeLuminance(surface) >= 0.45 ? "light" : "dark"
const defaultSemantic = (isDark: boolean) =>
  isDark
    ? { diffAdded: "#3dd68c", diffRemoved: "#ff9592", skill: "#baa7ff" }
    : { diffAdded: "#218358", diffRemoved: "#ce2c31", skill: "#654dc4" }

export const isValidHexColor = (raw: unknown): raw is string => typeof raw === "string" && HEX_COLOR_RE.test(raw.trim())
export const normalizeHexColor = (raw: unknown): string | null =>
  typeof raw === "string" && HEX_COLOR_RE.test(raw.trim()) ? raw.trim().toLowerCase() : null

export function clampContrast(value: unknown, fallback = 50): number {
  const n = typeof value === "number" ? value : typeof value === "string" ? Number(value) : Number.NaN
  return Number.isFinite(n) ? Math.max(0, Math.min(100, Math.round(n))) : fallback
}

export function hexToRgb(hex: string): [number, number, number] {
  const c = hex.replace("#", "")
  return [Number.parseInt(c.slice(0, 2), 16), Number.parseInt(c.slice(2, 4), 16), Number.parseInt(c.slice(4, 6), 16)]
}

export function rgbToHex(r: number, g: number, b: number): string {
  const byte = (v: number) => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, "0")
  return `#${byte(r)}${byte(g)}${byte(b)}`
}

export function mixHex(baseHex: string, targetHex: string, ratio: number): string {
  const t = Math.max(0, Math.min(1, ratio))
  const [r1, g1, b1] = hexToRgb(baseHex)
  const [r2, g2, b2] = hexToRgb(targetHex)
  return rgbToHex(r1 + (r2 - r1) * t, g1 + (g2 - g1) * t, b1 + (b2 - b1) * t)
}

export function relativeLuminance(hex: string): number {
  const [r, g, b] = hexToRgb(hex).map((v) => {
    const s = v / 255
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4)
  })
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

export function contrastRatio(hex1: string, hex2: string): number {
  const l1 = relativeLuminance(hex1)
  const l2 = relativeLuminance(hex2)
  return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05)
}

export const contrastForeground = (bgHex: string): string =>
  contrastRatio(bgHex, "#09090b") >= contrastRatio(bgHex, "#ffffff") ? "#09090b" : "#ffffff"

function ensureMinContrast(fgHex: string, bgHex: string, inkHex: string, minRatio: number): string {
  if (contrastRatio(fgHex, bgHex) >= minRatio) return fgHex
  if (contrastRatio(inkHex, bgHex) < minRatio) return inkHex
  let lo = 0
  let hi = 1
  for (let i = 0; i < 10; i++) {
    const mid = (lo + hi) / 2
    if (contrastRatio(mixHex(fgHex, inkHex, mid), bgHex) >= minRatio) hi = mid
    else lo = mid
  }
  return mixHex(fgHex, inkHex, hi)
}

function rgba(hex: string, alpha: number): string {
  const [r, g, b] = hexToRgb(hex)
  return `rgba(${r}, ${g}, ${b}, ${Math.max(0, Math.min(1, alpha)).toFixed(3)})`
}

export const sanitizeThemeId = (raw: unknown): string | null =>
  typeof raw === "string"
    ? raw.trim().toLowerCase().replace(/[\s.]+/g, "-").replace(/[^a-z0-9_-]/g, "").slice(0, 64) || null
    : null

export function disambiguateCustomThemeId(rawId: unknown): string {
  const base = sanitizeThemeId(rawId) ?? `custom-${Date.now().toString(36)}`
  return RESERVED_BUILTIN_THEME_IDS.has(base) ? `${base.slice(0, 57)}-custom` : base
}

function parseFonts(raw: unknown): ThemeFontOverrides | undefined {
  if (!isRecord(raw)) return undefined
  const ui = trimCap(raw.ui, 120)
  const code = trimCap(raw.code, 120)
  return ui || code ? { ...(ui ? { ui } : {}), ...(code ? { code } : {}) } : undefined
}

function sanitizeCustomTheme(raw: unknown): CustomThemeSpec | null {
  if (!isRecord(raw)) return null
  const rawId = sanitizeThemeId(raw.id)
  const id = rawId ? disambiguateCustomThemeId(rawId) : null
  const surface = normalizeHexColor(raw.surface)
  const ink = normalizeHexColor(raw.ink)
  const accent = normalizeHexColor(raw.accent)
  if (!id || !surface || !ink || !accent) return null
  const out: CustomThemeSpec = {
    id, label: trimCap(raw.label, 64) ?? id, variant: inferVariant(raw.variant, surface),
    surface, ink, accent, contrast: clampContrast(raw.contrast, 50),
  }
  if (isRecord(raw.semanticColors)) {
    const sem: ThemeSemanticColors = {}
    for (const k of SEMANTIC_KEYS) {
      const hex = normalizeHexColor(raw.semanticColors[k])
      if (hex) sem[k] = hex
    }
    if (Object.keys(sem).length > 0) out.semanticColors = sem
  }
  const fonts = parseFonts(raw.fonts)
  if (fonts) out.fonts = fonts
  return out
}

export function normalizeAppearanceSettings(values?: Record<string, Record<string, unknown>> | null): AppearanceSettings {
  const general = (values?.general ?? {}) as Record<string, unknown>
  const rawApp = (values?.appearance ?? {}) as Record<string, unknown>
  const rawGui = (rawApp.gui && typeof rawApp.gui === "object" ? rawApp.gui : {}) as Record<string, unknown>
  const rawTui = (rawApp.tui && typeof rawApp.tui === "object" ? rawApp.tui : {}) as Record<string, unknown>
  const pickMode = (v: unknown): GuiColorMode | null => (v === "light" || v === "dark" || v === "system" ? v : null)
  const density: DensityMode = rawGui.density === "comfortable" ? "comfortable" : DEFAULT_GUI_APPEARANCE.density
  const customThemes: CustomThemeSpec[] = []
  const seen = new Set<string>()
  for (const item of Array.isArray(rawApp.customThemes) ? rawApp.customThemes : []) {
    const clean = sanitizeCustomTheme(item)
    if (clean && !seen.has(clean.id)) {
      seen.add(clean.id)
      customThemes.push(clean)
    }
  }
  return {
    gui: {
      mode: pickMode(rawGui.mode) ?? pickMode(general.theme) ?? DEFAULT_GUI_APPEARANCE.mode,
      preset: trimCap(rawGui.preset, 256) ?? DEFAULT_GUI_APPEARANCE.preset,
      density,
      contrast: clampContrast(rawGui.contrast, DEFAULT_GUI_APPEARANCE.contrast),
      zoom: clampZoomPercent(rawGui.zoom, DEFAULT_GUI_APPEARANCE.zoom),
      reduceMotion: Boolean(rawGui.reduceMotion),
    },
    tui: { preset: trimCap(rawTui.preset, 256) ?? DEFAULT_TUI_APPEARANCE.preset, followGui: Boolean(rawTui.followGui) },
    customThemes,
  }
}

export const resolveColorMode = (mode: GuiColorMode, systemPrefersDark: boolean): ResolvedColorMode =>
  mode === "system" ? (systemPrefersDark ? "dark" : "light") : mode

export const findBuiltinPreset = (presetId: string): BuiltinThemePreset | undefined =>
  BUILTIN_GUI_PRESETS.find((p) => p.id === presetId)

export function resolveGuiThemeSpec(
  appearance: AppearanceSettings, systemPrefersDark: boolean,
): { spec: CustomThemeSpec; resolvedMode: ResolvedColorMode; isCustom: boolean } {
  const resolvedMode = resolveColorMode(appearance.gui.mode, systemPrefersDark)
  const custom = appearance.customThemes.find((t) => t.id === appearance.gui.preset)
  if (custom && custom.variant === resolvedMode) {
    return { spec: { ...custom, contrast: appearance.gui.contrast }, resolvedMode, isCustom: true }
  }
  const builtin = findBuiltinPreset(appearance.gui.preset) ?? BUILTIN_GUI_PRESETS[0]
  const pal = resolvedMode === "dark" ? builtin.dark : builtin.light
  return {
    spec: {
      id: builtin.id, label: builtin.label, variant: resolvedMode,
      surface: pal.surface, ink: pal.ink, accent: pal.accent,
      contrast: appearance.gui.contrast, semanticColors: pal.semanticColors,
    },
    resolvedMode,
    isCustom: false,
  }
}

export function buildGuiModeChangePatch(
  appearance: AppearanceSettings, nextMode: GuiColorMode, systemPrefersDark: boolean,
): { mode: GuiColorMode; preset?: string } {
  const activeCustom = appearance.customThemes.find((t) => t.id === appearance.gui.preset)
  return activeCustom && activeCustom.variant !== resolveColorMode(nextMode, systemPrefersDark)
    ? { mode: nextMode, preset: DEFAULT_GUI_APPEARANCE.preset }
    : { mode: nextMode }
}

export function resolveTuiEffectivePreset(appearance: AppearanceSettings, systemPrefersDark = true): string {
  if (!appearance.tui.followGui) return appearance.tui.preset || DEFAULT_TUI_APPEARANCE.preset
  const resolvedMode = resolveColorMode(appearance.gui.mode, systemPrefersDark)
  const guiPreset = appearance.gui.preset || DEFAULT_GUI_APPEARANCE.preset
  const custom = appearance.customThemes.find((t) => t.id === guiPreset)
  if (custom && custom.variant === resolvedMode) return custom.id
  if (resolvedMode === "light") return guiPreset === "ai4j-neutral" ? "ai4j-neutral-light" : "ai4j-light"
  return BUILTIN_TUI_PREVIEWS.some((t) => t.id === guiPreset) ? guiPreset : "ai4j-neutral"
}

export function deriveThemeTokens(spec: {
  variant: ResolvedColorMode; surface: string; ink: string; accent: string; contrast: number
  semanticColors?: ThemeSemanticColors; fonts?: ThemeFontOverrides
}): DerivedThemeTokens {
  const contrast = clampContrast(spec.contrast, 50)
  const cf = contrast / 100
  const isDark = spec.variant === "dark"
  const pick = <T,>(d: T, l: T) => (isDark ? d : l)
  const surface0 = normalizeHexColor(spec.surface) ?? pick("#111111", "#fcfcfc")
  const ink = normalizeHexColor(spec.ink) ?? pick("#eeeeee", "#202020")
  const accent = normalizeHexColor(spec.accent) ?? pick("#3b9eff", "#0d74ce")
  const isDefaultRadix =
    contrast === 50 &&
    ((isDark && surface0 === "#111111" && ink === "#eeeeee" && accent === "#3b9eff") ||
      (!isDark && surface0 === "#fcfcfc" && ink === "#202020" && accent === "#0d74ce"))
  const stepTarget = isDark ? mixHex("#ffffff", ink, 0.45) : mixHex("#000000", ink, 0.55)
  const scale = 0.7 + cf * 0.65
  const alphaBase = pick("#ffffff", ink)
  const step = (d: number, l: number) => mixHex(surface0, stepTarget, pick(d, l) * scale)
  const tone = (d: number, l: number) => rgba(alphaBase, pick(d, l) * scale)
  const surface3 = isDefaultRadix ? pick("#2a2a2a", "#e8e8e8") : step(0.115, 0.095)
  const defSem = defaultSemantic(isDark)
  const diffAdded = normalizeHexColor(spec.semanticColors?.diffAdded) ?? defSem.diffAdded
  const diffRemoved = normalizeHexColor(spec.semanticColors?.diffRemoved) ?? defSem.diffRemoved
  const skill = normalizeHexColor(spec.semanticColors?.skill) ?? defSem.skill

  const t = {
    variant: spec.variant,
    contrast,
    surface0,
    surface1: isDefaultRadix ? pick("#191919", "#f5f5f6") : step(0.038, 0.028),
    surface2: isDefaultRadix ? pick("#222222", "#ededef") : step(0.072, 0.056),
    surface3,
    surfaceElevated: isDefaultRadix ? pick("#191919", "#ffffff") : isDark ? surface3 : mixHex(surface0, "#ffffff", 0.6),
    surfaceOverlay: isDefaultRadix ? pick("rgba(25, 25, 25, 0.96)", "rgba(252, 252, 252, 0.97)") : rgba(isDark ? surface3 : "#ffffff", pick(0.96, 0.98)),
    textPrimary: ink,
    textSecondary: isDefaultRadix ? pick("#d4d4d4", "#3a3a3a") : ensureMinContrast(mixHex(ink, surface0, 0.24 - cf * 0.1), surface0, ink, 7.0),
    textMuted: isDefaultRadix ? pick("#b4b4b4", "#646464") : ensureMinContrast(mixHex(ink, surface0, 0.44 - cf * 0.12), surface0, ink, 4.5),
    textDim: isDefaultRadix ? pick("#7b7b7b", "#838383") : ensureMinContrast(mixHex(ink, surface0, 0.58 - cf * 0.1), surface0, ink, 3.2),
    alphaSubtle: tone(0.035, 0.025), alphaSoft: tone(0.065, 0.055), alphaMedium: tone(0.11, 0.095), alphaStrong: tone(0.18, 0.16),
    borderSubtle: isDefaultRadix ? pick("rgba(255, 255, 255, 0.06)", "rgba(0, 0, 0, 0.055)") : tone(0.055, 0.055),
    borderDefault: isDefaultRadix ? pick("rgba(255, 255, 255, 0.10)", "rgba(0, 0, 0, 0.09)") : tone(0.09, 0.095),
    borderStrong: isDefaultRadix ? pick("rgba(255, 255, 255, 0.18)", "rgba(0, 0, 0, 0.16)") : tone(0.16, 0.18),
    accent,
    accentHover: isDefaultRadix ? pick("#70b8ff", "#113264") : mixHex(accent, pick("#ffffff", "#000000"), 0.12),
    accentSoft: isDefaultRadix ? pick("#0d2847", "#e6f4fe") : rgba(accent, pick(0.16, 0.11)),
    accentFg: contrastForeground(accent),
    danger: defSem.diffRemoved,
    dangerSoft: isDefaultRadix ? pick("#3b1219", "#feebec") : rgba(defSem.diffRemoved, pick(0.15, 0.1)),
    success: defSem.diffAdded,
    warning: pick("#ffca16", "#ab6400"),
    diffAdded, diffAddedBg: isDefaultRadix ? pick("#132d21", "#e6f6eb") : rgba(diffAdded, pick(0.16, 0.1)),
    diffRemoved, diffRemovedBg: isDefaultRadix ? pick("#3b1219", "#feebec") : rgba(diffRemoved, pick(0.16, 0.1)),
    skill, skillSoft: isDefaultRadix ? pick("#291f43", "#f4f0fe") : rgba(skill, pick(0.16, 0.11)),
  }

  const cssVars: Record<string, string> = {
    "--ai4j-surface-0": t.surface0, "--ai4j-surface-1": t.surface1, "--ai4j-surface-2": t.surface2, "--ai4j-surface-3": t.surface3,
    "--ai4j-surface-elevated": t.surfaceElevated, "--ai4j-surface-overlay": t.surfaceOverlay,
    "--ai4j-text-primary": t.textPrimary, "--ai4j-text-secondary": t.textSecondary, "--ai4j-text-muted": t.textMuted, "--ai4j-text-dim": t.textDim,
    "--ai4j-alpha-subtle": t.alphaSubtle, "--ai4j-alpha-soft": t.alphaSoft, "--ai4j-alpha-medium": t.alphaMedium, "--ai4j-alpha-strong": t.alphaStrong,
    "--ai4j-border-subtle": t.borderSubtle, "--ai4j-border-default": t.borderDefault, "--ai4j-border-strong": t.borderStrong,
    "--ai4j-accent": t.accent, "--ai4j-accent-hover": t.accentHover, "--ai4j-accent-soft": t.accentSoft, "--ai4j-accent-fg": t.accentFg,
    "--ai4j-danger": t.danger, "--ai4j-danger-soft": t.dangerSoft, "--ai4j-success": t.success, "--ai4j-warning": t.warning,
    "--ai4j-diff-added": t.diffAdded, "--ai4j-diff-added-bg": t.diffAddedBg, "--ai4j-diff-removed": t.diffRemoved, "--ai4j-diff-removed-bg": t.diffRemovedBg,
    "--ai4j-skill": t.skill, "--ai4j-skill-soft": t.skillSoft,
  }
  if (spec.fonts?.ui) cssVars["--ai4j-font-sans-override"] = spec.fonts.ui
  if (spec.fonts?.code) cssVars["--ai4j-font-mono-override"] = spec.fonts.code
  return { ...t, cssVars }
}

export function exportThemeString(spec: CustomThemeSpec, format: ThemeExportFormat = "ai4j-theme-v1"): string {
  const def = defaultSemantic(spec.variant === "dark")
  const semanticColors = {
    diffAdded: spec.semanticColors?.diffAdded ?? def.diffAdded,
    diffRemoved: spec.semanticColors?.diffRemoved ?? def.diffRemoved,
    skill: spec.semanticColors?.skill ?? def.skill,
  }
  const contrast = clampContrast(spec.contrast, 50)
  if (format === "codex-theme-v1") {
    return `codex-theme-v1:${JSON.stringify({
      codeThemeId: spec.id,
      theme: { accent: spec.accent, contrast, fonts: { ui: spec.fonts?.ui ?? null, code: spec.fonts?.code ?? null }, ink: spec.ink, opaqueWindows: false, semanticColors, surface: spec.surface },
      variant: spec.variant,
    })}`
  }
  return `ai4j-theme-v1:${JSON.stringify({
    id: spec.id, label: spec.label, variant: spec.variant,
    theme: { surface: spec.surface, ink: spec.ink, accent: spec.accent, contrast, semanticColors, ...(spec.fonts ? { fonts: spec.fonts } : {}) },
  })}`
}

export function parseThemeString(raw: string): ThemeParseResult {
  const fail = (error: string): ThemeParseResult => ({ ok: false, error })
  if (typeof raw !== "string") return fail("Theme string must be a non-empty string.")
  const trimmed = raw.trim()
  if (!trimmed) return fail("Theme string is empty.")
  if (trimmed.length > MAX_IMPORT_BYTES) return fail("Theme string exceeds maximum allowed size (16 KB).")
  const prefixMatch = /^(ai4j-theme-v1|codex-theme-v1):([\s\S]*)$/.exec(trimmed)
  if (!prefixMatch) return fail("Unsupported prefix: expected 'ai4j-theme-v1:{...}' or 'codex-theme-v1:{...}'.")
  const format = prefixMatch[1] as ThemeExportFormat

  let parsed: unknown
  try {
    parsed = JSON.parse(prefixMatch[2].trim())
  } catch {
    return fail("Invalid JSON payload in theme string.")
  }
  if (!isRecord(parsed)) return fail("Theme payload must be a JSON object.")

  const themeObj = isRecord(parsed.theme) ? parsed.theme : parsed
  const surface = normalizeHexColor(themeObj.surface)
  const ink = normalizeHexColor(themeObj.ink)
  const accent = normalizeHexColor(themeObj.accent)
  if (!surface || !ink || !accent) return fail("Theme requires valid #RRGGBB hex colors for surface, ink, and accent.")
  if (parsed.variant !== undefined && parsed.variant !== "light" && parsed.variant !== "dark") {
    return fail("Invalid variant: expected 'light' or 'dark'.")
  }
  if (themeObj.contrast !== undefined) {
    const c = Number(themeObj.contrast)
    if (!Number.isFinite(c) || c < 0 || c > 100) return fail("Invalid contrast: expected a number between 0 and 100.")
  }

  let semanticColors: ThemeSemanticColors | undefined
  if (themeObj.semanticColors !== undefined) {
    if (!isRecord(themeObj.semanticColors)) return fail("semanticColors must be an object.")
    const outSem: ThemeSemanticColors = {}
    for (const key of SEMANTIC_KEYS) {
      const val = themeObj.semanticColors[key]
      if (val === undefined || val === null || val === "") continue
      const normalized = normalizeHexColor(val)
      if (!normalized) return fail(`Invalid hex color for semanticColors.${key}.`)
      outSem[key] = normalized
    }
    if (Object.keys(outSem).length > 0) semanticColors = outSem
  }

  const fonts = parseFonts(themeObj.fonts)
  const id = disambiguateCustomThemeId(parsed.id ?? parsed.codeThemeId ?? `custom-${surface.slice(1, 5)}-${accent.slice(1, 5)}`)
  const label = trimCap(parsed.label, 64) ?? trimCap(parsed.codeThemeId, 64) ?? id
  return {
    ok: true, format,
    spec: {
      id, label, variant: inferVariant(parsed.variant, surface), surface, ink, accent,
      contrast: clampContrast(themeObj.contrast, 50),
      ...(semanticColors ? { semanticColors } : {}),
      ...(fonts ? { fonts } : {}),
    },
  }
}

export function applyAppearanceToDocument(
  doc: Document, appearance: AppearanceSettings, systemPrefersDark: boolean,
): { resolvedMode: ResolvedColorMode; tokens: DerivedThemeTokens; presetId: string } {
  const { spec, resolvedMode } = resolveGuiThemeSpec(appearance, systemPrefersDark)
  const tokens = deriveThemeTokens(spec)
  const root = doc.documentElement
  const { mode, density, zoom, reduceMotion } = appearance.gui

  root.classList.toggle("dark", resolvedMode === "dark")
  Object.assign(root.dataset, { mode: resolvedMode, modePref: mode, themePreset: spec.id, density, reduceMotion: reduceMotion ? "true" : "false" })
  root.style.colorScheme = resolvedMode
  for (const [prop, val] of Object.entries(tokens.cssVars)) root.style.setProperty(prop, val)
  if (!spec.fonts?.ui) root.style.removeProperty("--ai4j-font-sans-override")
  if (!spec.fonts?.code) root.style.removeProperty("--ai4j-font-mono-override")
  root.style.backgroundColor = tokens.surface0
  root.style.color = tokens.textPrimary

  try {
    if (typeof window !== "undefined" && window.localStorage) {
      window.localStorage.setItem(LEGACY_THEME_STORAGE_KEY, resolvedMode)
      window.localStorage.setItem(
        APPEARANCE_BOOT_STORAGE_KEY,
        JSON.stringify({ mode, resolvedMode, preset: spec.id, density, zoom, reduceMotion, bg: tokens.surface0, fg: tokens.textPrimary }),
      )
    }
  } catch {
    // ignore storage quota errors
  }
  return { resolvedMode, tokens, presetId: spec.id }
}
