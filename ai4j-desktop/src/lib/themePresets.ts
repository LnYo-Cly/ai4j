import { DEFAULT_GUI_ZOOM, GUI_ZOOM_STEP, MAX_GUI_ZOOM, MIN_GUI_ZOOM } from "./zoomScale"

export { DEFAULT_GUI_ZOOM, GUI_ZOOM_STEP, MAX_GUI_ZOOM, MIN_GUI_ZOOM }

export type GuiColorMode = "light" | "dark" | "system"
export type ResolvedColorMode = "light" | "dark"
export type DensityMode = "compact" | "comfortable"
export type ThemeExportFormat = "ai4j-theme-v1" | "codex-theme-v1"

export interface ThemeSemanticColors { diffAdded?: string; diffRemoved?: string; skill?: string }
export interface ThemeFontOverrides { ui?: string | null; code?: string | null }
export interface CustomThemeSpec {
  id: string; label: string; variant: ResolvedColorMode; surface: string; ink: string; accent: string; contrast: number
  semanticColors?: ThemeSemanticColors; fonts?: ThemeFontOverrides
}
export interface GuiAppearanceConfig {
  mode: GuiColorMode; preset: string; density: DensityMode; contrast: number; zoom: number; reduceMotion: boolean
}
export interface TuiAppearanceConfig { preset: string; followGui: boolean }
export interface AppearanceSettings { gui: GuiAppearanceConfig; tui: TuiAppearanceConfig; customThemes: CustomThemeSpec[] }
export interface BuiltinThemePalette {
  surface: string; ink: string; accent: string; contrast: number; semanticColors: Required<ThemeSemanticColors>
}
export interface BuiltinThemePreset {
  id: string; label: string; descriptionZh: string; descriptionEn: string
  light: BuiltinThemePalette; dark: BuiltinThemePalette
}
export interface TuiBuiltinPreview {
  id: string; label: string; variant: ResolvedColorMode; surface: string; ink: string; accent: string; secondary: string
}

type DerivedColorTokenKey =
  | "surface0" | "surface1" | "surface2" | "surface3" | "surfaceElevated" | "surfaceOverlay"
  | "textPrimary" | "textSecondary" | "textMuted" | "textDim"
  | "borderSubtle" | "borderDefault" | "borderStrong"
  | "alphaSubtle" | "alphaSoft" | "alphaMedium" | "alphaStrong"
  | "accent" | "accentHover" | "accentSoft" | "accentFg"
  | "danger" | "dangerSoft" | "success" | "warning"
  | "diffAdded" | "diffAddedBg" | "diffRemoved" | "diffRemovedBg" | "skill" | "skillSoft"

export type DerivedThemeTokens = {
  variant: ResolvedColorMode; contrast: number; cssVars: Record<string, string>
} & Record<DerivedColorTokenKey, string>

export type ThemeParseResult =
  | { ok: true; format: ThemeExportFormat; spec: CustomThemeSpec }
  | { ok: false; error: string }

export const APPEARANCE_BOOT_STORAGE_KEY = "ai4j-desktop-appearance-boot"
export const LEGACY_THEME_STORAGE_KEY = "ai4j-desktop-theme"
export const RESERVED_BUILTIN_THEME_IDS: ReadonlySet<string> = new Set([
  "ai4j-neutral", "ai4j-neutral-light", "ai4j-light", "claude-warm", "opencode", "catppuccin", "tokyo-night", "midnight-rose",
])
export const DEFAULT_GUI_APPEARANCE: GuiAppearanceConfig = {
  mode: "light", preset: "ai4j-neutral", density: "compact", contrast: 50, zoom: DEFAULT_GUI_ZOOM, reduceMotion: false,
}
export const DEFAULT_TUI_APPEARANCE: TuiAppearanceConfig = { preset: "opencode", followGui: false }
export const DEFAULT_APPEARANCE_SETTINGS: AppearanceSettings = {
  gui: { ...DEFAULT_GUI_APPEARANCE }, tui: { ...DEFAULT_TUI_APPEARANCE }, customThemes: [],
}

const pal = (
  surface: string, ink: string, accent: string, contrast: number,
  diffAdded: string, diffRemoved: string, skill: string,
): BuiltinThemePalette => ({ surface, ink, accent, contrast, semanticColors: { diffAdded, diffRemoved, skill } })

const preset = (
  id: string, label: string, descriptionZh: string, descriptionEn: string,
  light: BuiltinThemePalette, dark: BuiltinThemePalette,
): BuiltinThemePreset => ({ id, label, descriptionZh, descriptionEn, light, dark })

export const BUILTIN_GUI_PRESETS: readonly BuiltinThemePreset[] = [
  preset(
    "ai4j-neutral", "AI4J Neutral", "极简高对比中性基底与克制蓝强调（默认）",
    "Minimalist high-contrast neutral with restrained blue accent (default)",
    pal("#ffffff", "#111113", "#2563eb", 50, "#15803d", "#e11d48", "#7c3aed"),
    pal("#0c0c0e", "#f4f4f5", "#60a5fa", 50, "#4ade80", "#fb7185", "#a78bfa"),
  ),
  preset(
    "claude-warm", "Claude Warm", "温润纸感暖灰与陶土橙强调", "Warm clay parchment surface with terracotta accent",
    pal("#faf7f2", "#1f1d1a", "#b55130", 52, "#2e7d4b", "#d1435b", "#7c5cbf"),
    pal("#151412", "#edeae4", "#d97757", 52, "#8ab889", "#e06c75", "#b392f0"),
  ),
  preset(
    "opencode", "OpenCode", "纯粹工程黑底与杏橙/紫罗兰点缀", "Crisp engineering neutral with apricot and violet accents",
    pal("#fafafa", "#141414", "#b45309", 54, "#16a34a", "#e11d48", "#7c3aed"),
    pal("#0a0a0a", "#eeeeee", "#fab283", 54, "#7fd88f", "#e06c75", "#9d7cd8"),
  ),
  preset(
    "catppuccin", "Catppuccin", "柔和粉彩 Latte / Mocha 舒适护眼配色", "Soft pastel Latte & Mocha palette",
    pal("#eff1f5", "#4c4f69", "#8839ef", 48, "#40a02b", "#d20f39", "#7287fd"),
    pal("#11111b", "#cdd6f4", "#cba6f7", 50, "#a6e3a1", "#f38ba8", "#b4befe"),
  ),
  preset(
    "tokyo-night", "Tokyo Night", "深靛夜景与清澈电光蓝语法层次", "Deep indigo night canvas with electric blue highlights",
    pal("#e1e2e7", "#1e2a4a", "#2563d4", 52, "#3b6b28", "#d61f55", "#7847bd"),
    pal("#16161e", "#c0caf5", "#7aa2f7", 52, "#9ece6a", "#f7768e", "#bb9af7"),
  ),
]

export const BUILTIN_TUI_PREVIEWS: readonly TuiBuiltinPreview[] = [
  { id: "opencode", label: "OpenCode Dark", variant: "dark", surface: "#0a0a0a", ink: "#eeeeee", accent: "#fab283", secondary: "#9d7cd8" },
  { id: "ai4j-neutral", label: "AI4J Neutral Dark", variant: "dark", surface: "#0c0c0e", ink: "#f4f4f5", accent: "#60a5fa", secondary: "#a78bfa" },
  { id: "ai4j-neutral-light", label: "AI4J Neutral Light", variant: "light", surface: "#ffffff", ink: "#111113", accent: "#2563eb", secondary: "#7c3aed" },
  { id: "ai4j-light", label: "AI4J Studio Light", variant: "light", surface: "#fafaf9", ink: "#1c1917", accent: "#2563eb", secondary: "#0f766e" },
  { id: "claude-warm", label: "Claude Warm", variant: "dark", surface: "#151412", ink: "#edeae4", accent: "#d97757", secondary: "#c8a97e" },
  { id: "catppuccin", label: "Catppuccin Mocha", variant: "dark", surface: "#11111b", ink: "#cdd6f4", accent: "#cba6f7", secondary: "#89b4fa" },
  { id: "tokyo-night", label: "Tokyo Night", variant: "dark", surface: "#16161e", ink: "#c0caf5", accent: "#7aa2f7", secondary: "#bb9af7" },
]
