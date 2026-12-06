import {
  APPEARANCE_BOOT_STORAGE_KEY,
  BUILTIN_GUI_PRESETS,
  BUILTIN_TUI_PREVIEWS,
  DEFAULT_GUI_APPEARANCE,
  DEFAULT_TUI_APPEARANCE,
  LEGACY_THEME_STORAGE_KEY,
  RESERVED_BUILTIN_THEME_IDS,
  type AppearanceSettings,
  type BuiltinThemePreset,
  type CustomThemeSpec,
  type DensityMode,
  type DerivedThemeTokens,
  type GuiColorMode,
  type ResolvedColorMode,
  type ThemeExportFormat,
  type ThemeFontOverrides,
  type ThemeParseResult,
  type ThemeSemanticColors,
} from "./themePresets"

import {
  clampZoomPercent,
  stepZoomPercent,
} from "./zoomScale"

export * from "./themePresets"
export { clampZoomPercent, stepZoomPercent }

const HEX_COLOR_RE = /^#[0-9a-fA-F]{6}$/
const MAX_IMPORT_BYTES = 16384

export function isValidHexColor(raw: unknown): raw is string {
  return typeof raw === "string" && HEX_COLOR_RE.test(raw.trim())
}

export function normalizeHexColor(raw: unknown): string | null {
  if (typeof raw !== "string") return null
  const trimmed = raw.trim()
  return HEX_COLOR_RE.test(trimmed) ? trimmed.toLowerCase() : null
}

export function clampContrast(value: unknown, fallback = 50): number {
  const n = typeof value === "number" ? value : typeof value === "string" ? Number(value) : Number.NaN
  return Number.isFinite(n) ? Math.max(0, Math.min(100, Math.round(n))) : fallback
}

export function hexToRgb(hex: string): [number, number, number] {
  const clean = hex.replace("#", "")
  return [
    Number.parseInt(clean.slice(0, 2), 16),
    Number.parseInt(clean.slice(2, 4), 16),
    Number.parseInt(clean.slice(4, 6), 16),
  ]
}

export function rgbToHex(r: number, g: number, b: number): string {
  const toByte = (v: number) => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, "0")
  return `#${toByte(r)}${toByte(g)}${toByte(b)}`
}

export function mixHex(baseHex: string, targetHex: string, ratio: number): string {
  const t = Math.max(0, Math.min(1, ratio))
  const [r1, g1, b1] = hexToRgb(baseHex)
  const [r2, g2, b2] = hexToRgb(targetHex)
  return rgbToHex(r1 + (r2 - r1) * t, g1 + (g2 - g1) * t, b1 + (b2 - b1) * t)
}

export function relativeLuminance(hex: string): number {
  const ch = hexToRgb(hex).map((v) => {
    const s = v / 255
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4)
  })
  return 0.2126 * ch[0] + 0.7152 * ch[1] + 0.0722 * ch[2]
}

export function contrastRatio(hex1: string, hex2: string): number {
  const l1 = relativeLuminance(hex1)
  const l2 = relativeLuminance(hex2)
  const lighter = Math.max(l1, l2)
  const darker = Math.min(l1, l2)
  return (lighter + 0.05) / (darker + 0.05)
}

export function contrastForeground(bgHex: string): string {
  return contrastRatio(bgHex, "#09090b") >= contrastRatio(bgHex, "#ffffff")
    ? "#09090b"
    : "#ffffff"
}

function ensureMinContrast(
  fgHex: string,
  bgHex: string,
  inkHex: string,
  minRatio: number,
): string {
  if (contrastRatio(fgHex, bgHex) >= minRatio) return fgHex
  if (contrastRatio(inkHex, bgHex) < minRatio) return inkHex
  // Binary search blend ratio from fgHex toward inkHex until WCAG ratio is met
  let lo = 0
  let hi = 1
  for (let i = 0; i < 10; i++) {
    const mid = (lo + hi) / 2
    if (contrastRatio(mixHex(fgHex, inkHex, mid), bgHex) >= minRatio) {
      hi = mid
    } else {
      lo = mid
    }
  }
  return mixHex(fgHex, inkHex, hi)
}

function rgba(hex: string, alpha: number): string {
  const [r, g, b] = hexToRgb(hex)
  return `rgba(${r}, ${g}, ${b}, ${Math.max(0, Math.min(1, alpha)).toFixed(3)})`
}

export function sanitizeThemeId(raw: unknown): string | null {
  if (typeof raw !== "string") return null
  const clean = raw.trim().toLowerCase().replace(/[\s.]+/g, "-").replace(/[^a-z0-9_-]/g, "").slice(0, 64)
  return clean.length > 0 ? clean : null
}

export function disambiguateCustomThemeId(rawId: unknown): string {
  const base = sanitizeThemeId(rawId) ?? `custom-${Date.now().toString(36)}`
  if (!RESERVED_BUILTIN_THEME_IDS.has(base)) return base
  const suffix = "-custom"
  return `${base.slice(0, 64 - suffix.length)}${suffix}`
}

function sanitizeCustomTheme(raw: unknown): CustomThemeSpec | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null
  const rec = raw as Record<string, unknown>
  const rawId = sanitizeThemeId(rec.id)
  const id = rawId ? disambiguateCustomThemeId(rawId) : null
  const surface = normalizeHexColor(rec.surface)
  const ink = normalizeHexColor(rec.ink)
  const accent = normalizeHexColor(rec.accent)
  if (!id || !surface || !ink || !accent) return null
  const label = typeof rec.label === "string" && rec.label.trim() ? rec.label.trim().slice(0, 64) : id
  const variant: ResolvedColorMode =
    rec.variant === "light" || rec.variant === "dark"
      ? rec.variant
      : relativeLuminance(surface) >= 0.45 ? "light" : "dark"
  const out: CustomThemeSpec = { id, label, variant, surface, ink, accent, contrast: clampContrast(rec.contrast, 50) }
  if (rec.semanticColors && typeof rec.semanticColors === "object" && !Array.isArray(rec.semanticColors)) {
    const sem = rec.semanticColors as Record<string, unknown>
    const diffAdded = normalizeHexColor(sem.diffAdded) ?? undefined
    const diffRemoved = normalizeHexColor(sem.diffRemoved) ?? undefined
    const skill = normalizeHexColor(sem.skill) ?? undefined
    if (diffAdded || diffRemoved || skill) out.semanticColors = { ...(diffAdded ? { diffAdded } : {}), ...(diffRemoved ? { diffRemoved } : {}), ...(skill ? { skill } : {}) }
  }
  if (rec.fonts && typeof rec.fonts === "object" && !Array.isArray(rec.fonts)) {
    const f = rec.fonts as Record<string, unknown>
    const ui = typeof f.ui === "string" && f.ui.trim() ? f.ui.trim().slice(0, 120) : undefined
    const code = typeof f.code === "string" && f.code.trim() ? f.code.trim().slice(0, 120) : undefined
    if (ui || code) out.fonts = { ...(ui ? { ui } : {}), ...(code ? { code } : {}) }
  }
  return out
}

export function normalizeAppearanceSettings(values?: Record<string, Record<string, unknown>> | null): AppearanceSettings {
  const general = (values?.general ?? {}) as Record<string, unknown>
  const rawApp = (values?.appearance ?? {}) as Record<string, unknown>
  const rawGui = (rawApp.gui && typeof rawApp.gui === "object" ? rawApp.gui : {}) as Record<string, unknown>
  const rawTui = (rawApp.tui && typeof rawApp.tui === "object" ? rawApp.tui : {}) as Record<string, unknown>
  const pickMode = (v: unknown): GuiColorMode | null => (v === "light" || v === "dark" || v === "system" ? v : null)
  const mode: GuiColorMode = pickMode(rawGui.mode) ?? pickMode(general.theme) ?? DEFAULT_GUI_APPEARANCE.mode
  const preset = typeof rawGui.preset === "string" && rawGui.preset.trim() ? rawGui.preset.trim() : DEFAULT_GUI_APPEARANCE.preset
  const density: DensityMode = rawGui.density === "comfortable" ? "comfortable" : DEFAULT_GUI_APPEARANCE.density
  const tuiPreset = typeof rawTui.preset === "string" && rawTui.preset.trim() ? rawTui.preset.trim() : DEFAULT_TUI_APPEARANCE.preset
  const customThemes: CustomThemeSpec[] = []
  const seen = new Set<string>()
  if (Array.isArray(rawApp.customThemes)) {
    for (const item of rawApp.customThemes) {
      const clean = sanitizeCustomTheme(item)
      if (clean && !seen.has(clean.id)) {
        seen.add(clean.id)
        customThemes.push(clean)
      }
    }
  }
  return {
    gui: {
      mode,
      preset,
      density,
      contrast: clampContrast(rawGui.contrast, DEFAULT_GUI_APPEARANCE.contrast),
      zoom: clampZoomPercent(rawGui.zoom, DEFAULT_GUI_APPEARANCE.zoom),
      reduceMotion: Boolean(rawGui.reduceMotion),
    },
    tui: { preset: tuiPreset, followGui: Boolean(rawTui.followGui) },
    customThemes,
  }
}

export function resolveColorMode(mode: GuiColorMode, systemPrefersDark: boolean): ResolvedColorMode {
  return mode === "system" ? (systemPrefersDark ? "dark" : "light") : mode
}

export function findBuiltinPreset(presetId: string): BuiltinThemePreset | undefined {
  return BUILTIN_GUI_PRESETS.find((p) => p.id === presetId)
}

export function resolveGuiThemeSpec(
  appearance: AppearanceSettings,
  systemPrefersDark: boolean,
): { spec: CustomThemeSpec; resolvedMode: ResolvedColorMode; isCustom: boolean } {
  const resolvedMode = resolveColorMode(appearance.gui.mode, systemPrefersDark)
  const custom = appearance.customThemes.find((t) => t.id === appearance.gui.preset)
  if (custom && custom.variant === resolvedMode) {
    return { spec: { ...custom, contrast: appearance.gui.contrast }, resolvedMode, isCustom: true }
  }
  const builtin = findBuiltinPreset(appearance.gui.preset) ?? BUILTIN_GUI_PRESETS[0]
  const pal = resolvedMode === "dark" ? builtin.dark : builtin.light
  return {
    spec: { id: builtin.id, label: builtin.label, variant: resolvedMode, surface: pal.surface, ink: pal.ink, accent: pal.accent, contrast: appearance.gui.contrast, semanticColors: pal.semanticColors },
    resolvedMode,
    isCustom: false,
  }
}

export function buildGuiModeChangePatch(
  appearance: AppearanceSettings,
  nextMode: GuiColorMode,
  systemPrefersDark: boolean,
): { mode: GuiColorMode; preset?: string } {
  const nextResolved = resolveColorMode(nextMode, systemPrefersDark)
  const activeCustom = appearance.customThemes.find((t) => t.id === appearance.gui.preset)
  if (activeCustom && activeCustom.variant !== nextResolved) {
    return { mode: nextMode, preset: DEFAULT_GUI_APPEARANCE.preset }
  }
  return { mode: nextMode }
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
  variant: ResolvedColorMode
  surface: string
  ink: string
  accent: string
  contrast: number
  semanticColors?: ThemeSemanticColors
  fonts?: ThemeFontOverrides
}): DerivedThemeTokens {
  const contrast = clampContrast(spec.contrast, 50)
  const cf = contrast / 100
  const isDark = spec.variant === "dark"
  const surface0 = normalizeHexColor(spec.surface) ?? (isDark ? "#0c0c0e" : "#ffffff")
  const ink = normalizeHexColor(spec.ink) ?? (isDark ? "#f4f4f5" : "#111113")
  const accent = normalizeHexColor(spec.accent) ?? (isDark ? "#60a5fa" : "#2563eb")
  const stepTarget = isDark ? mixHex("#ffffff", ink, 0.45) : mixHex("#000000", ink, 0.55)
  const scale = 0.7 + cf * 0.65

  const surface1 = mixHex(surface0, stepTarget, (isDark ? 0.038 : 0.028) * scale)
  const surface2 = mixHex(surface0, stepTarget, (isDark ? 0.072 : 0.056) * scale)
  const surface3 = mixHex(surface0, stepTarget, (isDark ? 0.115 : 0.095) * scale)
  const surfaceElevated = isDark ? surface3 : mixHex(surface0, "#ffffff", 0.6)
  const surfaceOverlay = rgba(isDark ? surface3 : "#ffffff", isDark ? 0.96 : 0.98)

  const textPrimary = ink
  const textSecondary = ensureMinContrast(mixHex(ink, surface0, 0.24 - cf * 0.1), surface0, ink, 7.0)
  const textMuted = ensureMinContrast(mixHex(ink, surface0, 0.44 - cf * 0.12), surface0, ink, 4.5)
  const textDim = ensureMinContrast(mixHex(ink, surface0, 0.58 - cf * 0.1), surface0, ink, 3.2)

  const alphaBase = isDark ? "#ffffff" : ink
  const alphaSubtle = rgba(alphaBase, (isDark ? 0.04 : 0.035) * scale)
  const alphaSoft = rgba(alphaBase, (isDark ? 0.075 : 0.065) * scale)
  const alphaMedium = rgba(alphaBase, (isDark ? 0.12 : 0.11) * scale)
  const alphaStrong = rgba(alphaBase, (isDark ? 0.19 : 0.18) * scale)
  const borderSubtle = rgba(alphaBase, (isDark ? 0.065 : 0.075) * scale)
  const borderDefault = rgba(alphaBase, (isDark ? 0.1 : 0.125) * scale)
  const borderStrong = rgba(alphaBase, (isDark ? 0.18 : 0.22) * scale)

  const accentHover = mixHex(accent, isDark ? "#ffffff" : "#000000", 0.12)
  const accentSoft = rgba(accent, isDark ? 0.16 : 0.11)
  const accentFg = contrastForeground(accent)
  const danger = isDark ? "#fb7185" : "#e11d48"
  const dangerSoft = rgba(danger, isDark ? 0.15 : 0.1)
  const success = isDark ? "#4ade80" : "#15803d"
  const warning = isDark ? "#fbbf24" : "#d97706"
  const diffAdded = normalizeHexColor(spec.semanticColors?.diffAdded) ?? success
  const diffRemoved = normalizeHexColor(spec.semanticColors?.diffRemoved) ?? danger
  const diffAddedBg = rgba(diffAdded, isDark ? 0.16 : 0.1)
  const diffRemovedBg = rgba(diffRemoved, isDark ? 0.16 : 0.1)
  const skill = normalizeHexColor(spec.semanticColors?.skill) ?? (isDark ? "#a78bfa" : "#7c3aed")
  const skillSoft = rgba(skill, isDark ? 0.16 : 0.11)

  const cssVars: Record<string, string> = {
    "--ai4j-surface-0": surface0, "--ai4j-surface-1": surface1, "--ai4j-surface-2": surface2, "--ai4j-surface-3": surface3,
    "--ai4j-surface-elevated": surfaceElevated, "--ai4j-surface-overlay": surfaceOverlay,
    "--ai4j-text-primary": textPrimary, "--ai4j-text-secondary": textSecondary, "--ai4j-text-muted": textMuted, "--ai4j-text-dim": textDim,
    "--ai4j-alpha-subtle": alphaSubtle, "--ai4j-alpha-soft": alphaSoft, "--ai4j-alpha-medium": alphaMedium, "--ai4j-alpha-strong": alphaStrong,
    "--ai4j-border-subtle": borderSubtle, "--ai4j-border-default": borderDefault, "--ai4j-border-strong": borderStrong,
    "--ai4j-accent": accent, "--ai4j-accent-hover": accentHover, "--ai4j-accent-soft": accentSoft, "--ai4j-accent-fg": accentFg,
    "--ai4j-danger": danger, "--ai4j-danger-soft": dangerSoft, "--ai4j-success": success, "--ai4j-warning": warning,
    "--ai4j-diff-added": diffAdded, "--ai4j-diff-added-bg": diffAddedBg, "--ai4j-diff-removed": diffRemoved, "--ai4j-diff-removed-bg": diffRemovedBg,
    "--ai4j-skill": skill, "--ai4j-skill-soft": skillSoft,
  }
  if (spec.fonts?.ui) cssVars["--ai4j-font-sans-override"] = spec.fonts.ui
  if (spec.fonts?.code) cssVars["--ai4j-font-mono-override"] = spec.fonts.code

  return {
    variant: spec.variant, contrast, surface0, surface1, surface2, surface3, surfaceElevated, surfaceOverlay,
    textPrimary, textSecondary, textMuted, textDim, borderSubtle, borderDefault, borderStrong,
    alphaSubtle, alphaSoft, alphaMedium, alphaStrong, accent, accentHover, accentSoft, accentFg,
    danger, dangerSoft, success, warning, diffAdded, diffAddedBg, diffRemoved, diffRemovedBg, skill, skillSoft, cssVars,
  }
}

export function exportThemeString(spec: CustomThemeSpec, format: ThemeExportFormat = "ai4j-theme-v1"): string {
  const semanticColors = {
    diffAdded: spec.semanticColors?.diffAdded ?? (spec.variant === "dark" ? "#4ade80" : "#15803d"),
    diffRemoved: spec.semanticColors?.diffRemoved ?? (spec.variant === "dark" ? "#fb7185" : "#e11d48"),
    skill: spec.semanticColors?.skill ?? (spec.variant === "dark" ? "#a78bfa" : "#7c3aed"),
  }
  if (format === "codex-theme-v1") {
    return `codex-theme-v1:${JSON.stringify({
      codeThemeId: spec.id,
      theme: { accent: spec.accent, contrast: clampContrast(spec.contrast, 50), fonts: { ui: spec.fonts?.ui ?? null, code: spec.fonts?.code ?? null }, ink: spec.ink, opaqueWindows: false, semanticColors, surface: spec.surface },
      variant: spec.variant,
    })}`
  }
  return `ai4j-theme-v1:${JSON.stringify({
    id: spec.id,
    label: spec.label,
    variant: spec.variant,
    theme: { surface: spec.surface, ink: spec.ink, accent: spec.accent, contrast: clampContrast(spec.contrast, 50), semanticColors, ...(spec.fonts ? { fonts: spec.fonts } : {}) },
  })}`
}

export function parseThemeString(raw: string): ThemeParseResult {
  if (typeof raw !== "string") return { ok: false, error: "Theme string must be a non-empty string." }
  const trimmed = raw.trim()
  if (!trimmed) return { ok: false, error: "Theme string is empty." }
  if (trimmed.length > MAX_IMPORT_BYTES) return { ok: false, error: "Theme string exceeds maximum allowed size (16 KB)." }

  let format: ThemeExportFormat
  let jsonBody: string
  if (trimmed.startsWith("ai4j-theme-v1:")) {
    format = "ai4j-theme-v1"
    jsonBody = trimmed.slice("ai4j-theme-v1:".length).trim()
  } else if (trimmed.startsWith("codex-theme-v1:")) {
    format = "codex-theme-v1"
    jsonBody = trimmed.slice("codex-theme-v1:".length).trim()
  } else {
    return { ok: false, error: "Unsupported prefix: expected 'ai4j-theme-v1:{...}' or 'codex-theme-v1:{...}'." }
  }

  let parsed: unknown
  try {
    parsed = JSON.parse(jsonBody)
  } catch {
    return { ok: false, error: "Invalid JSON payload in theme string." }
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { ok: false, error: "Theme payload must be a JSON object." }
  }

  const root = parsed as Record<string, unknown>
  const themeObj = root.theme && typeof root.theme === "object" && !Array.isArray(root.theme) ? (root.theme as Record<string, unknown>) : root
  const surface = normalizeHexColor(themeObj.surface)
  const ink = normalizeHexColor(themeObj.ink)
  const accent = normalizeHexColor(themeObj.accent)
  if (!surface || !ink || !accent) return { ok: false, error: "Theme requires valid #RRGGBB hex colors for surface, ink, and accent." }
  if (root.variant !== undefined && root.variant !== "light" && root.variant !== "dark") return { ok: false, error: "Invalid variant: expected 'light' or 'dark'." }

  const variant: ResolvedColorMode =
    root.variant === "light" || root.variant === "dark" ? root.variant : relativeLuminance(surface) >= 0.45 ? "light" : "dark"
  if (themeObj.contrast !== undefined) {
    const c = Number(themeObj.contrast)
    if (!Number.isFinite(c) || c < 0 || c > 100) return { ok: false, error: "Invalid contrast: expected a number between 0 and 100." }
  }

  let semanticColors: ThemeSemanticColors | undefined
  if (themeObj.semanticColors !== undefined) {
    if (!themeObj.semanticColors || typeof themeObj.semanticColors !== "object" || Array.isArray(themeObj.semanticColors)) {
      return { ok: false, error: "semanticColors must be an object." }
    }
    const sem = themeObj.semanticColors as Record<string, unknown>
    const outSem: ThemeSemanticColors = {}
    for (const key of ["diffAdded", "diffRemoved", "skill"] as const) {
      if (sem[key] !== undefined && sem[key] !== null && sem[key] !== "") {
        const normalized = normalizeHexColor(sem[key])
        if (!normalized) return { ok: false, error: `Invalid hex color for semanticColors.${key}.` }
        outSem[key] = normalized
      }
    }
    if (Object.keys(outSem).length > 0) semanticColors = outSem
  }

  let fonts: ThemeFontOverrides | undefined
  if (themeObj.fonts && typeof themeObj.fonts === "object" && !Array.isArray(themeObj.fonts)) {
    const f = themeObj.fonts as Record<string, unknown>
    const ui = typeof f.ui === "string" && f.ui.trim() ? f.ui.trim().slice(0, 120) : undefined
    const code = typeof f.code === "string" && f.code.trim() ? f.code.trim().slice(0, 120) : undefined
    if (ui || code) fonts = { ...(ui ? { ui } : {}), ...(code ? { code } : {}) }
  }

  const rawId = root.id ?? root.codeThemeId ?? `custom-${surface.slice(1, 5)}-${accent.slice(1, 5)}`
  const id = disambiguateCustomThemeId(rawId)
  const label = typeof root.label === "string" && root.label.trim()
    ? root.label.trim().slice(0, 64)
    : typeof root.codeThemeId === "string" && root.codeThemeId.trim() ? root.codeThemeId.trim().slice(0, 64) : id

  return {
    ok: true,
    format,
    spec: { id, label, variant, surface, ink, accent, contrast: clampContrast(themeObj.contrast, 50), ...(semanticColors ? { semanticColors } : {}), ...(fonts ? { fonts } : {}) },
  }
}

export function applyAppearanceToDocument(
  doc: Document,
  appearance: AppearanceSettings,
  systemPrefersDark: boolean,
): { resolvedMode: ResolvedColorMode; tokens: DerivedThemeTokens; presetId: string } {
  const { spec, resolvedMode } = resolveGuiThemeSpec(appearance, systemPrefersDark)
  const tokens = deriveThemeTokens(spec)
  const root = doc.documentElement

  root.classList.toggle("dark", resolvedMode === "dark")
  root.dataset.mode = resolvedMode
  root.dataset.modePref = appearance.gui.mode
  root.dataset.themePreset = spec.id
  root.dataset.density = appearance.gui.density
  root.dataset.reduceMotion = appearance.gui.reduceMotion ? "true" : "false"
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
        JSON.stringify({ mode: appearance.gui.mode, resolvedMode, preset: spec.id, density: appearance.gui.density, zoom: appearance.gui.zoom, reduceMotion: appearance.gui.reduceMotion, bg: tokens.surface0, fg: tokens.textPrimary }),
      )
    }
  } catch {
    // ignore storage quota errors
  }

  return { resolvedMode, tokens, presetId: spec.id }
}
