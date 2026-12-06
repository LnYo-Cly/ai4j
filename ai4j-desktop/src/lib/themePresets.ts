import { DEFAULT_GUI_ZOOM, GUI_ZOOM_STEP, MAX_GUI_ZOOM, MIN_GUI_ZOOM } from "./zoomScale"

export { DEFAULT_GUI_ZOOM, GUI_ZOOM_STEP, MAX_GUI_ZOOM, MIN_GUI_ZOOM }

export type GuiColorMode = "light" | "dark" | "system"
export type ResolvedColorMode = "light" | "dark"
export type DensityMode = "compact" | "comfortable"
export type ThemeExportFormat = "ai4j-theme-v1" | "codex-theme-v1"

export interface ThemeSemanticColors {
  diffAdded?: string
  diffRemoved?: string
  skill?: string
}

export interface ThemeFontOverrides {
  ui?: string | null
  code?: string | null
}

export interface CustomThemeSpec {
  id: string
  label: string
  variant: ResolvedColorMode
  surface: string
  ink: string
  accent: string
  contrast: number
  semanticColors?: ThemeSemanticColors
  fonts?: ThemeFontOverrides
}

export interface GuiAppearanceConfig {
  mode: GuiColorMode
  preset: string
  density: DensityMode
  contrast: number
  zoom: number
  reduceMotion: boolean
}

export interface TuiAppearanceConfig {
  preset: string
  followGui: boolean
}

export interface AppearanceSettings {
  gui: GuiAppearanceConfig
  tui: TuiAppearanceConfig
  customThemes: CustomThemeSpec[]
}

export interface BuiltinThemePalette {
  surface: string
  ink: string
  accent: string
  contrast: number
  semanticColors: Required<ThemeSemanticColors>
}

export interface BuiltinThemePreset {
  id: string
  label: string
  descriptionZh: string
  descriptionEn: string
  light: BuiltinThemePalette
  dark: BuiltinThemePalette
}

export interface TuiBuiltinPreview {
  id: string
  label: string
  variant: ResolvedColorMode
  surface: string
  ink: string
  accent: string
  secondary: string
}

export interface DerivedThemeTokens {
  variant: ResolvedColorMode
  contrast: number
  surface0: string
  surface1: string
  surface2: string
  surface3: string
  surfaceElevated: string
  surfaceOverlay: string
  textPrimary: string
  textSecondary: string
  textMuted: string
  textDim: string
  borderSubtle: string
  borderDefault: string
  borderStrong: string
  alphaSubtle: string
  alphaSoft: string
  alphaMedium: string
  alphaStrong: string
  accent: string
  accentHover: string
  accentSoft: string
  accentFg: string
  danger: string
  dangerSoft: string
  success: string
  warning: string
  diffAdded: string
  diffAddedBg: string
  diffRemoved: string
  diffRemovedBg: string
  skill: string
  skillSoft: string
  cssVars: Record<string, string>
}

export type ThemeParseResult =
  | { ok: true; format: ThemeExportFormat; spec: CustomThemeSpec }
  | { ok: false; error: string }

export const APPEARANCE_BOOT_STORAGE_KEY = "ai4j-desktop-appearance-boot"
export const LEGACY_THEME_STORAGE_KEY = "ai4j-desktop-theme"

export const RESERVED_BUILTIN_THEME_IDS: ReadonlySet<string> = new Set([
  "ai4j-neutral",
  "ai4j-neutral-light",
  "ai4j-light",
  "claude-warm",
  "opencode",
  "catppuccin",
  "tokyo-night",
  "midnight-rose",
])

export const DEFAULT_GUI_APPEARANCE: GuiAppearanceConfig = {
  mode: "light",
  preset: "ai4j-neutral",
  density: "compact",
  contrast: 50,
  zoom: DEFAULT_GUI_ZOOM,
  reduceMotion: false,
}

export const DEFAULT_TUI_APPEARANCE: TuiAppearanceConfig = {
  preset: "opencode",
  followGui: false,
}

export const DEFAULT_APPEARANCE_SETTINGS: AppearanceSettings = {
  gui: { ...DEFAULT_GUI_APPEARANCE },
  tui: { ...DEFAULT_TUI_APPEARANCE },
  customThemes: [],
}

export const BUILTIN_GUI_PRESETS: readonly BuiltinThemePreset[] = [
  {
    id: "ai4j-neutral",
    label: "AI4J Neutral",
    descriptionZh: "极简高对比中性基底与克制蓝强调（默认）",
    descriptionEn: "Minimalist high-contrast neutral with restrained blue accent (default)",
    light: {
      surface: "#ffffff",
      ink: "#111113",
      accent: "#2563eb",
      contrast: 50,
      semanticColors: { diffAdded: "#15803d", diffRemoved: "#e11d48", skill: "#7c3aed" },
    },
    dark: {
      surface: "#0c0c0e",
      ink: "#f4f4f5",
      accent: "#60a5fa",
      contrast: 50,
      semanticColors: { diffAdded: "#4ade80", diffRemoved: "#fb7185", skill: "#a78bfa" },
    },
  },
  {
    id: "claude-warm",
    label: "Claude Warm",
    descriptionZh: "温润纸感暖灰与陶土橙强调",
    descriptionEn: "Warm clay parchment surface with terracotta accent",
    light: {
      surface: "#faf7f2",
      ink: "#1f1d1a",
      accent: "#b55130",
      contrast: 52,
      semanticColors: { diffAdded: "#2e7d4b", diffRemoved: "#d1435b", skill: "#7c5cbf" },
    },
    dark: {
      surface: "#151412",
      ink: "#edeae4",
      accent: "#d97757",
      contrast: 52,
      semanticColors: { diffAdded: "#8ab889", diffRemoved: "#e06c75", skill: "#b392f0" },
    },
  },
  {
    id: "opencode",
    label: "OpenCode",
    descriptionZh: "纯粹工程黑底与杏橙/紫罗兰点缀",
    descriptionEn: "Crisp engineering neutral with apricot and violet accents",
    light: {
      surface: "#fafafa",
      ink: "#141414",
      accent: "#b45309",
      contrast: 54,
      semanticColors: { diffAdded: "#16a34a", diffRemoved: "#e11d48", skill: "#7c3aed" },
    },
    dark: {
      surface: "#0a0a0a",
      ink: "#eeeeee",
      accent: "#fab283",
      contrast: 54,
      semanticColors: { diffAdded: "#7fd88f", diffRemoved: "#e06c75", skill: "#9d7cd8" },
    },
  },
  {
    id: "catppuccin",
    label: "Catppuccin",
    descriptionZh: "柔和粉彩 Latte / Mocha 舒适护眼配色",
    descriptionEn: "Soft pastel Latte & Mocha palette",
    light: {
      surface: "#eff1f5",
      ink: "#4c4f69",
      accent: "#8839ef",
      contrast: 48,
      semanticColors: { diffAdded: "#40a02b", diffRemoved: "#d20f39", skill: "#7287fd" },
    },
    dark: {
      surface: "#11111b",
      ink: "#cdd6f4",
      accent: "#cba6f7",
      contrast: 50,
      semanticColors: { diffAdded: "#a6e3a1", diffRemoved: "#f38ba8", skill: "#b4befe" },
    },
  },
  {
    id: "tokyo-night",
    label: "Tokyo Night",
    descriptionZh: "深靛夜景与清澈电光蓝语法层次",
    descriptionEn: "Deep indigo night canvas with electric blue highlights",
    light: {
      surface: "#e1e2e7",
      ink: "#1e2a4a",
      accent: "#2563d4",
      contrast: 52,
      semanticColors: { diffAdded: "#3b6b28", diffRemoved: "#d61f55", skill: "#7847bd" },
    },
    dark: {
      surface: "#16161e",
      ink: "#c0caf5",
      accent: "#7aa2f7",
      contrast: 52,
      semanticColors: { diffAdded: "#9ece6a", diffRemoved: "#f7768e", skill: "#bb9af7" },
    },
  },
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
