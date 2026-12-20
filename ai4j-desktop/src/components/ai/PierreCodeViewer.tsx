import { lazy, Suspense, useEffect, useMemo, useRef, useState } from "react"
import type { SelectedLineRange, SupportedLanguages } from "@pierre/diffs/react"
import { cn } from "@/lib/utils"

const LazyPierreFile = lazy(() => import("@pierre/diffs/react").then((m) => ({ default: m.File })))
const LazyPierrePatchDiff = lazy(() => import("@pierre/diffs/react").then((m) => ({ default: m.PatchDiff })))

/** Curated software-engineering Shiki languages bundled by Vite (`ai4jShikiDietPlugin`). */
export const CURATED_PIERRE_LANGS = new Set<string>([
  "javascript", "typescript", "tsx", "jsx", "java", "python", "rust", "go",
  "json", "jsonc", "yaml", "toml", "markdown", "html", "css", "sql",
  "bash", "shellscript", "powershell", "docker", "xml", "diff", "c", "cpp",
  "kotlin", "swift", "ruby", "php", "graphql", "ini", "properties", "csharp", "bat",
  "text",
])

const LANG_ALIAS_MAP: Record<string, string> = {
  sh: "bash", shell: "bash", zsh: "bash",
  ps: "powershell", ps1: "powershell", psm1: "powershell", psd1: "powershell", pwsh: "powershell",
  yml: "yaml", py: "python", pyi: "python",
  js: "javascript", mjs: "javascript", cjs: "javascript",
  ts: "typescript", mts: "typescript", cts: "typescript",
  md: "markdown", rs: "rust", kt: "kotlin", kts: "kotlin",
  cs: "csharp", "c#": "csharp",
  "c++": "cpp", cc: "cpp", cxx: "cpp", hpp: "cpp", hh: "cpp", h: "c",
  rb: "ruby", gql: "graphql",
  htm: "html", cfg: "ini", conf: "ini",
  patch: "diff",
  batch: "bat", cmd: "bat",
  dockerfile: "docker",
  txt: "text", plain: "text", plaintext: "text",
}

export const PIERRE_UNSAFE_CSS = `
  :host { --diffs-font-family: var(--ai4j-font-mono, "JetBrains Mono", "Cascadia Code", "Fira Code", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace); --diffs-font-size: 12.5px; --diffs-line-height: 1.62; --diffs-overflow-override: auto; --diffs-gap-block: 10px; }
  pre { margin: 0 !important; }
  [data-code] { overflow: auto clip; scrollbar-gutter: auto; padding-top: 10px; padding-bottom: 10px; }
  [data-code]::-webkit-scrollbar { width: 0; height: 6px; }
  [data-code]::-webkit-scrollbar-track { background: transparent; border: 0; }
`

export function useIsDarkTheme(): boolean {
  const [dark, setDark] = useState(() => typeof document !== "undefined" && document.documentElement.classList.contains("dark"))
  useEffect(() => {
    if (typeof document === "undefined") return
    const el = document.documentElement
    const update = () => setDark(el.classList.contains("dark"))
    update()
    const obs = new MutationObserver(update)
    obs.observe(el, { attributes: true, attributeFilter: ["class"] })
    return () => obs.disconnect()
  }, [])
  return dark
}

function resolveCuratedLang(candidate: string): SupportedLanguages {
  const mapped = LANG_ALIAS_MAP[candidate] || candidate
  return (CURATED_PIERRE_LANGS.has(mapped) ? mapped : "text") as SupportedLanguages
}

export function inferPierreLang(fileName?: string, explicitLang?: string): SupportedLanguages {
  const raw = (explicitLang || "").trim().toLowerCase()
  if (raw) return resolveCuratedLang(raw)
  if (fileName) {
    const baseName = fileName.split(/[/\\]/).pop()?.toLowerCase() || ""
    if (baseName === "dockerfile" || baseName.startsWith("dockerfile.")) return "docker" as SupportedLanguages
    const dotIdx = baseName.lastIndexOf(".")
    if (dotIdx > 0 && dotIdx < baseName.length - 1) {
      return resolveCuratedLang(baseName.slice(dotIdx + 1))
    }
  }
  return "text"
}

export function normalizeUnifiedPatch(rawPatch: string, filePath?: string): string {
  const trimmed = (rawPatch || "").replace(/\r\n/g, "\n").trimEnd()
  if (!trimmed) return ""
  const safePath = (filePath || "file.txt").replace(/\\/g, "/").replace(/^\/+/, "")
  if (trimmed.includes("\n--- ") || trimmed.startsWith("--- ") || trimmed.startsWith("diff --git ")) return `${trimmed}\n`
  const header = `diff --git a/${safePath} b/${safePath}\n--- a/${safePath}\n+++ b/${safePath}\n`
  if (trimmed.startsWith("@@")) return `${header}${trimmed}\n`
  let oldCount = 0
  let newCount = 0
  const normalizedLines = trimmed.split("\n").map((line) => {
    if (line.startsWith("+")) {
      newCount++
      return line
    }
    if (line.startsWith("-")) {
      oldCount++
      return line
    }
    oldCount++
    newCount++
    return line.startsWith(" ") ? line : ` ${line}`
  })
  return `${header}@@ -1,${Math.max(1, oldCount)} +1,${Math.max(1, newCount)} @@\n${normalizedLines.join("\n")}\n`
}

type CommonSurfaceProps = {
  fileName?: string; wrap?: boolean; selectedLines?: SelectedLineRange | null
  enableLineSelection?: boolean; onLineSelectionEnd?: (range: SelectedLineRange | null) => void; className?: string
  /** Inline widget rows rendered directly below the annotated line (native `@pierre/diffs` annotation slot). */
  lineAnnotations?: Array<{ lineNumber: number; side?: "deletions" | "additions" }>
  renderAnnotation?: (annotation: { lineNumber: number; side?: "deletions" | "additions" }) => React.ReactNode
}

function usePierreBaseOptions(wrap: boolean, enableLineSelection: boolean, onLineSelectionEnd?: (range: SelectedLineRange | null) => void) {
  const isDark = useIsDarkTheme()
  const cbRef = useRef(onLineSelectionEnd)
  cbRef.current = onLineSelectionEnd
  return useMemo(() => ({
    theme: { light: "github-light", dark: "github-dark" },
    themeType: (isDark ? "dark" : "light") as "dark" | "light",
    disableFileHeader: true,
    overflow: (wrap ? "wrap" : "scroll") as "wrap" | "scroll",
    enableLineSelection,
    ...(enableLineSelection ? { onLineSelectionEnd: (range: SelectedLineRange | null) => cbRef.current?.(range) } : {}),
    unsafeCSS: PIERRE_UNSAFE_CSS,
  }), [isDark, wrap, enableLineSelection])
}

function PierreSurfaceFrame({ fallbackText, fallbackSizeClass, className, children }: { fallbackText: string; fallbackSizeClass: string; className?: string; children: React.ReactNode }) {
  return (
    <div className={cn("ai4j-pierre-surface w-full overflow-x-auto", className)}>
      <Suspense fallback={<pre className={cn("m-0 overflow-x-auto px-3.5 py-3 font-mono leading-relaxed text-zinc-700 dark:text-zinc-300", fallbackSizeClass)}>{fallbackText}</pre>}>
        {children}
      </Suspense>
    </div>
  )
}

export function PierreCodeSurface({
  code, fileName, lang, showLineNumbers = true, wrap = false, selectedLines, enableLineSelection = false, onLineSelectionEnd, className,
  lineAnnotations, renderAnnotation,
}: CommonSurfaceProps & { code: string; lang?: string; showLineNumbers?: boolean }) {
  const baseOptions = usePierreBaseOptions(wrap, enableLineSelection, onLineSelectionEnd)
  const [debouncedCode, setDebouncedCode] = useState(code)
  useEffect(() => {
    if (code === debouncedCode) return
    const timer = window.setTimeout(() => setDebouncedCode(code), 90)
    return () => window.clearTimeout(timer)
  }, [code, debouncedCode])
  const resolvedLang = useMemo(() => inferPierreLang(fileName, lang), [fileName, lang])
  const resolvedName = fileName || (resolvedLang === "text" ? "snippet.txt" : `snippet.${resolvedLang}`)
  const fileObj = useMemo(() => ({ name: resolvedName, contents: debouncedCode, lang: resolvedLang }), [resolvedName, debouncedCode, resolvedLang])
  const options = useMemo(() => ({ ...baseOptions, disableLineNumbers: !showLineNumbers }), [baseOptions, showLineNumbers])
  const fileAnnotations = useMemo(
    () => (lineAnnotations ?? []).map((a) => ({ lineNumber: a.lineNumber, metadata: undefined as unknown })),
    [lineAnnotations],
  )

  return (
    <PierreSurfaceFrame fallbackText={code} fallbackSizeClass="text-[12px]" className={className}>
      <LazyPierreFile file={fileObj} selectedLines={selectedLines ?? null} options={options} lineAnnotations={fileAnnotations} renderAnnotation={renderAnnotation} disableWorkerPool />
    </PierreSurfaceFrame>
  )
}

export function PierreDiffSurface({
  patch, fileName, diffStyle = "unified", wrap = false, selectedLines, enableLineSelection = false, onLineSelectionEnd, className,
  lineAnnotations, renderAnnotation,
}: CommonSurfaceProps & { patch: string; diffStyle?: "unified" | "split" }) {
  const baseOptions = usePierreBaseOptions(wrap, enableLineSelection, onLineSelectionEnd)
  const normalizedPatch = useMemo(() => normalizeUnifiedPatch(patch, fileName), [patch, fileName])
  const options = useMemo(
    () => ({ ...baseOptions, diffStyle, diffIndicators: "bars" as const, hunkSeparators: "line-info" as const, expansionLineCount: 10 }),
    [baseOptions, diffStyle],
  )
  const diffAnnotations = useMemo(
    () => (lineAnnotations ?? []).map((a) => ({ lineNumber: a.lineNumber, side: (a.side ?? "additions") as "deletions" | "additions", metadata: undefined as unknown })),
    [lineAnnotations],
  )
  if (!normalizedPatch) return null
  return (
    <PierreSurfaceFrame fallbackText={patch} fallbackSizeClass="text-[12px]" className={className}>
      <LazyPierrePatchDiff patch={normalizedPatch} selectedLines={selectedLines ?? null} options={options} lineAnnotations={diffAnnotations} renderAnnotation={renderAnnotation} disableWorkerPool />
    </PierreSurfaceFrame>
  )
}
