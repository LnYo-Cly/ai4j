import { lazy, Suspense, useEffect, useMemo, useRef, useState } from "react"
import type { SelectedLineRange, SupportedLanguages } from "@pierre/diffs/react"
import { cn } from "@/lib/utils"

const LazyPierreFile = lazy(() => import("@pierre/diffs/react").then((m) => ({ default: m.File })))
const LazyPierrePatchDiff = lazy(() => import("@pierre/diffs/react").then((m) => ({ default: m.PatchDiff })))
const LANG_ALIAS_MAP: Record<string, string> = {
  sh: "bash", shell: "bash", zsh: "bash", ps1: "powershell", pwsh: "powershell",
  yml: "yaml", py: "python", js: "javascript", ts: "typescript", md: "markdown",
  rs: "rust", kt: "kotlin", cs: "csharp", dockerfile: "docker", txt: "text", plain: "text", plaintext: "text",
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

export function inferPierreLang(fileName?: string, explicitLang?: string): SupportedLanguages {
  const raw = (explicitLang || "").trim().toLowerCase()
  if (raw) return (LANG_ALIAS_MAP[raw] || raw) as SupportedLanguages
  const ext = fileName?.split(".").pop()?.toLowerCase() || ""
  if (fileName && ext && ext !== fileName.toLowerCase()) return (LANG_ALIAS_MAP[ext] || ext) as SupportedLanguages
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

  return (
    <PierreSurfaceFrame fallbackText={code} fallbackSizeClass="text-[12.5px]" className={className}>
      <LazyPierreFile file={fileObj} selectedLines={selectedLines ?? null} options={options} disableWorkerPool />
    </PierreSurfaceFrame>
  )
}

export function PierreDiffSurface({
  patch, fileName, diffStyle = "unified", wrap = false, selectedLines, enableLineSelection = false, onLineSelectionEnd, className,
}: CommonSurfaceProps & { patch: string; diffStyle?: "unified" | "split" }) {
  const baseOptions = usePierreBaseOptions(wrap, enableLineSelection, onLineSelectionEnd)
  const normalizedPatch = useMemo(() => normalizeUnifiedPatch(patch, fileName), [patch, fileName])
  const options = useMemo(
    () => ({ ...baseOptions, diffStyle, diffIndicators: "bars" as const, hunkSeparators: "line-info" as const, expansionLineCount: 10 }),
    [baseOptions, diffStyle],
  )
  if (!normalizedPatch) return null
  return (
    <PierreSurfaceFrame fallbackText={patch} fallbackSizeClass="text-[12px]" className={className}>
      <LazyPierrePatchDiff patch={normalizedPatch} selectedLines={selectedLines ?? null} options={options} disableWorkerPool />
    </PierreSurfaceFrame>
  )
}
