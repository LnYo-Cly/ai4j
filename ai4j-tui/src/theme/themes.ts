import { SyntaxStyle, type CliRenderer } from "@opentui/core"

export interface OpenCodeThemeSchema {
  name: string
  label: string
  variant?: "light" | "dark"
  defs: Record<string, string>
  theme: {
    background: string
    backgroundPanel: string
    backgroundElement: string
    backgroundOverlay: string
    border: string
    borderSubtle: string
    primary: string
    accent: string
    text: string
    textMuted: string
    textDim: string
    success: string
    info: string
    warning: string
    error: string
    toolSuccessBg: string
    toolErrorBg: string
    diffAddedBg: string
    diffRemovedBg: string
    diffContextBg: string
    diffAddedSign: string
    diffRemovedSign: string
    syntaxKeyword: string
    syntaxString: string
    syntaxComment: string
    syntaxNumber: string
    syntaxType: string
    syntaxFunction: string
  }
}

export interface ResolvedTheme {
  name: string
  label: string
  variant: "light" | "dark"
  background: string
  backgroundPanel: string
  backgroundElement: string
  backgroundOverlay: string
  border: string
  borderSubtle: string
  primary: string
  accent: string
  text: string
  textMuted: string
  textDim: string
  success: string
  info: string
  warning: string
  error: string
  toolSuccessBg: string
  toolErrorBg: string
  diffAddedBg: string
  diffRemovedBg: string
  diffContextBg: string
  diffAddedSign: string
  diffRemovedSign: string
  syntaxKeyword: string
  syntaxString: string
  syntaxComment: string
  syntaxNumber: string
  syntaxType: string
  syntaxFunction: string
}

const RAW_THEMES: OpenCodeThemeSchema[] = [
  {
    name: "opencode",
    label: "OpenCode Dark",
    defs: {
      bg0: "#0a0a0a",
      bg1: "#141414",
      bg2: "#1e1e1e",
      bg3: "#2a2a2a",
      border: "#3a3a3a",
      apricot: "#fab283",
      violet: "#9d7cd8",
      fg: "#eeeeee",
      muted: "#8a8a8a",
      dim: "#585858",
      green: "#7fd88f",
      blue: "#61afef",
      yellow: "#f5a742",
      red: "#e06c75",
    },
    theme: {
      background: "bg0",
      backgroundPanel: "bg1",
      backgroundElement: "bg2",
      backgroundOverlay: "#161616",
      border: "border",
      borderSubtle: "bg3",
      primary: "apricot",
      accent: "violet",
      text: "fg",
      textMuted: "muted",
      textDim: "dim",
      success: "green",
      info: "blue",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#101b14",
      toolErrorBg: "#241315",
      diffAddedBg: "#13261b",
      diffRemovedBg: "#2c1518",
      diffContextBg: "bg1",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#cf8ef4",
      syntaxString: "#98c379",
      syntaxComment: "#666666",
      syntaxNumber: "#fab283",
      syntaxType: "#e5c07b",
      syntaxFunction: "#61afef",
    },
  },
  {
    name: "ai4j-neutral",
    label: "AI4J Neutral Dark",
    variant: "dark",
    defs: {
      bg0: "#0c0c0e",
      bg1: "#121216",
      bg2: "#1a1a20",
      bg3: "#24242c",
      border: "#34343f",
      blue: "#60a5fa",
      violet: "#a78bfa",
      fg: "#f4f4f5",
      muted: "#a1a1aa",
      dim: "#71717a",
      green: "#4ade80",
      cyan: "#38bdf8",
      yellow: "#fbbf24",
      red: "#fb7185",
    },
    theme: {
      background: "bg0",
      backgroundPanel: "bg1",
      backgroundElement: "bg2",
      backgroundOverlay: "#16161b",
      border: "border",
      borderSubtle: "bg3",
      primary: "blue",
      accent: "violet",
      text: "fg",
      textMuted: "muted",
      textDim: "dim",
      success: "green",
      info: "cyan",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#0f1e16",
      toolErrorBg: "#251317",
      diffAddedBg: "#11261b",
      diffRemovedBg: "#2d141a",
      diffContextBg: "bg1",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#c084fc",
      syntaxString: "#86efac",
      syntaxComment: "#71717a",
      syntaxNumber: "#93c5fd",
      syntaxType: "#fde047",
      syntaxFunction: "#60a5fa",
    },
  },
  {
    name: "ai4j-neutral-light",
    label: "AI4J Neutral Light",
    variant: "light",
    defs: {
      bg0: "#ffffff",
      bg1: "#f6f7f9",
      bg2: "#eef0f4",
      bg3: "#e2e5ec",
      border: "#cbd2dc",
      blue: "#2563eb",
      violet: "#7c3aed",
      fg: "#111113",
      muted: "#52525b",
      dim: "#71717a",
      green: "#15803d",
      cyan: "#0284c7",
      yellow: "#b45309",
      red: "#e11d48",
    },
    theme: {
      background: "bg0",
      backgroundPanel: "bg1",
      backgroundElement: "bg2",
      backgroundOverlay: "#f8fafc",
      border: "border",
      borderSubtle: "bg3",
      primary: "blue",
      accent: "violet",
      text: "fg",
      textMuted: "muted",
      textDim: "dim",
      success: "green",
      info: "cyan",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#ecfdf5",
      toolErrorBg: "#fff1f2",
      diffAddedBg: "#dcfce7",
      diffRemovedBg: "#ffe4e6",
      diffContextBg: "bg1",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#7c3aed",
      syntaxString: "#15803d",
      syntaxComment: "#6b7280",
      syntaxNumber: "#0369a1",
      syntaxType: "#b45309",
      syntaxFunction: "#2563eb",
    },
  },
  {
    name: "ai4j-light",
    label: "AI4J Studio Light",
    variant: "light",
    defs: {
      bg0: "#fafaf9",
      bg1: "#f4f4f5",
      bg2: "#e7e5e4",
      bg3: "#d6d3d1",
      border: "#c7c4bf",
      blue: "#1d4ed8",
      teal: "#0f766e",
      fg: "#1c1917",
      muted: "#57534e",
      dim: "#78716c",
      green: "#15803d",
      cyan: "#0e7490",
      yellow: "#a16207",
      red: "#be123c",
    },
    theme: {
      background: "bg0",
      backgroundPanel: "bg1",
      backgroundElement: "bg2",
      backgroundOverlay: "#f5f5f4",
      border: "border",
      borderSubtle: "bg3",
      primary: "blue",
      accent: "teal",
      text: "fg",
      textMuted: "muted",
      textDim: "dim",
      success: "green",
      info: "cyan",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#edf7f0",
      toolErrorBg: "#fdf2f4",
      diffAddedBg: "#def7e5",
      diffRemovedBg: "#fde2e7",
      diffContextBg: "bg1",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#6d28d9",
      syntaxString: "#166534",
      syntaxComment: "#78716c",
      syntaxNumber: "#0369a1",
      syntaxType: "#9a3412",
      syntaxFunction: "#1d4ed8",
    },
  },
  {
    name: "claude-warm",
    label: "Claude Warm",
    defs: {
      bg0: "#151412",
      bg1: "#1c1a17",
      bg2: "#25221e",
      bg3: "#322e28",
      border: "#443e36",
      terracotta: "#d97757",
      sand: "#c8a97e",
      fg: "#edeae4",
      muted: "#9b9387",
      dim: "#686157",
      green: "#8ab889",
      blue: "#88b3c8",
      yellow: "#dfb06a",
      red: "#d96b6b",
    },
    theme: {
      background: "bg0",
      backgroundPanel: "bg1",
      backgroundElement: "bg2",
      backgroundOverlay: "#1f1d19",
      border: "border",
      borderSubtle: "bg3",
      primary: "terracotta",
      accent: "sand",
      text: "fg",
      textMuted: "muted",
      textDim: "dim",
      success: "green",
      info: "blue",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#172017",
      toolErrorBg: "#281717",
      diffAddedBg: "#1a291b",
      diffRemovedBg: "#301919",
      diffContextBg: "bg1",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#d97757",
      syntaxString: "#a3be8c",
      syntaxComment: "#756d62",
      syntaxNumber: "#dfb06a",
      syntaxType: "#c8a97e",
      syntaxFunction: "#88b3c8",
    },
  },
  {
    name: "catppuccin",
    label: "Catppuccin Mocha",
    defs: {
      crust: "#11111b",
      mantle: "#181825",
      base: "#1e1e2e",
      surface0: "#313244",
      surface1: "#45475a",
      mauve: "#cba6f7",
      blue: "#89b4fa",
      text: "#cdd6f4",
      subtext: "#a6adc8",
      overlay: "#6c7086",
      green: "#a6e3a1",
      yellow: "#f9e2af",
      red: "#f38ba8",
    },
    theme: {
      background: "crust",
      backgroundPanel: "mantle",
      backgroundElement: "base",
      backgroundOverlay: "#1b1b2b",
      border: "surface1",
      borderSubtle: "surface0",
      primary: "mauve",
      accent: "blue",
      text: "text",
      textMuted: "subtext",
      textDim: "overlay",
      success: "green",
      info: "blue",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#15231e",
      toolErrorBg: "#2a1821",
      diffAddedBg: "#172922",
      diffRemovedBg: "#301a24",
      diffContextBg: "mantle",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#cba6f7",
      syntaxString: "#a6e3a1",
      syntaxComment: "#6c7086",
      syntaxNumber: "#fab387",
      syntaxType: "#f9e2af",
      syntaxFunction: "#89b4fa",
    },
  },
  {
    name: "tokyo-night",
    label: "Tokyo Night",
    defs: {
      bg0: "#16161e",
      bg1: "#1a1b26",
      bg2: "#24283b",
      bg3: "#2f3549",
      border: "#414868",
      blue: "#7aa2f7",
      purple: "#bb9af7",
      fg: "#c0caf5",
      muted: "#787c99",
      dim: "#565f89",
      green: "#9ece6a",
      cyan: "#7dcfff",
      yellow: "#e0af68",
      red: "#f7768e",
    },
    theme: {
      background: "bg0",
      backgroundPanel: "bg1",
      backgroundElement: "bg2",
      backgroundOverlay: "#1f2335",
      border: "border",
      borderSubtle: "bg3",
      primary: "blue",
      accent: "purple",
      text: "fg",
      textMuted: "muted",
      textDim: "dim",
      success: "green",
      info: "cyan",
      warning: "yellow",
      error: "red",
      toolSuccessBg: "#17231c",
      toolErrorBg: "#2c1821",
      diffAddedBg: "#1a2b22",
      diffRemovedBg: "#331b24",
      diffContextBg: "bg1",
      diffAddedSign: "green",
      diffRemovedSign: "red",
      syntaxKeyword: "#bb9af7",
      syntaxString: "#9ece6a",
      syntaxComment: "#565f89",
      syntaxNumber: "#ff9e64",
      syntaxType: "#2ac3de",
      syntaxFunction: "#7aa2f7",
    },
  },
]

function resolveColor(defs: Record<string, string>, val: string): string {
  return defs[val] ?? val
}

export function resolveTheme(schema: OpenCodeThemeSchema): ResolvedTheme {
  const t = schema.theme
  const d = schema.defs
  return {
    name: schema.name,
    label: schema.label,
    variant: schema.variant ?? "dark",
    background: resolveColor(d, t.background),
    backgroundPanel: resolveColor(d, t.backgroundPanel),
    backgroundElement: resolveColor(d, t.backgroundElement),
    backgroundOverlay: resolveColor(d, t.backgroundOverlay),
    border: resolveColor(d, t.border),
    borderSubtle: resolveColor(d, t.borderSubtle),
    primary: resolveColor(d, t.primary),
    accent: resolveColor(d, t.accent),
    text: resolveColor(d, t.text),
    textMuted: resolveColor(d, t.textMuted),
    textDim: resolveColor(d, t.textDim),
    success: resolveColor(d, t.success),
    info: resolveColor(d, t.info),
    warning: resolveColor(d, t.warning),
    error: resolveColor(d, t.error),
    toolSuccessBg: resolveColor(d, t.toolSuccessBg),
    toolErrorBg: resolveColor(d, t.toolErrorBg),
    diffAddedBg: resolveColor(d, t.diffAddedBg),
    diffRemovedBg: resolveColor(d, t.diffRemovedBg),
    diffContextBg: resolveColor(d, t.diffContextBg),
    diffAddedSign: resolveColor(d, t.diffAddedSign),
    diffRemovedSign: resolveColor(d, t.diffRemovedSign),
    syntaxKeyword: resolveColor(d, t.syntaxKeyword),
    syntaxString: resolveColor(d, t.syntaxString),
    syntaxComment: resolveColor(d, t.syntaxComment),
    syntaxNumber: resolveColor(d, t.syntaxNumber),
    syntaxType: resolveColor(d, t.syntaxType),
    syntaxFunction: resolveColor(d, t.syntaxFunction),
  }
}

export const BUILTIN_THEMES: ResolvedTheme[] = RAW_THEMES.map(resolveTheme)

export function getThemeByName(name: string): ResolvedTheme {
  return BUILTIN_THEMES.find((t) => t.name === name) ?? BUILTIN_THEMES[0]
}

export function buildSyntaxStyle(theme: ResolvedTheme, renderer: CliRenderer): SyntaxStyle {
  return SyntaxStyle.fromStyles(
    {
      default: { fg: theme.text },
      keyword: { fg: theme.syntaxKeyword, bold: true },
      "keyword.control": { fg: theme.syntaxKeyword, bold: true },
      "keyword.operator": { fg: theme.syntaxKeyword },
      string: { fg: theme.syntaxString },
      comment: { fg: theme.syntaxComment, italic: true },
      number: { fg: theme.syntaxNumber },
      type: { fg: theme.syntaxType },
      "type.builtin": { fg: theme.syntaxType },
      function: { fg: theme.syntaxFunction },
      "function.call": { fg: theme.syntaxFunction },
      variable: { fg: theme.text },
      property: { fg: theme.primary },
      punctuation: { fg: theme.textMuted },
      "markup.heading": { fg: theme.primary, bold: true },
      "markup.heading.1": { fg: theme.primary, bold: true },
      "markup.heading.2": { fg: theme.accent, bold: true },
      "markup.strong": { fg: theme.text, bold: true },
      "markup.italic": { fg: theme.textMuted, italic: true },
      "markup.raw": { fg: theme.primary, bg: theme.backgroundElement },
      "markup.link": { fg: theme.accent, underline: true },
      "markup.quote": { fg: theme.textMuted, italic: true },
      "markup.list": { fg: theme.primary },
    },
    renderer.nativeScene,
  )
}
