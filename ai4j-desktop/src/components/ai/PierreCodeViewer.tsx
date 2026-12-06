import { lazy, Suspense, useEffect, useMemo, useRef, useState } from "react"
import type { SelectedLineRange, SupportedLanguages } from "@pierre/diffs/react"
import { cn } from "@/lib/utils"

const LazyPierreFile = lazy(() =>
  import("@pierre/diffs/react").then((m) => ({ default: m.File })),
)

const LazyPierrePatchDiff = lazy(() =>
  import("@pierre/diffs/react").then((m) => ({ default: m.PatchDiff })),
)

/**
 * Observes `document.documentElement.classList.contains("dark")` so every `@pierre/diffs`
 * Shadow DOM surface switches Light <-> Dark seamlessly without prop drilling.
 */
export function useIsDarkTheme(): boolean {
  const [dark, setDark] = useState(() =>
    typeof document !== "undefined" && document.documentElement.classList.contains("dark"),
  )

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

const LANG_ALIAS_MAP: Record<string, string> = {
  sh: "bash",
  shell: "bash",
  zsh: "bash",
  ps1: "powershell",
  pwsh: "powershell",
  yml: "yaml",
  py: "python",
  js: "javascript",
  ts: "typescript",
  md: "markdown",
  rs: "rust",
  kt: "kotlin",
  cs: "csharp",
  dockerfile: "docker",
  txt: "text",
  plain: "text",
  plaintext: "text",
}

export function inferPierreLang(fileName?: string, explicitLang?: string): SupportedLanguages {
  const raw = (explicitLang || "").trim().toLowerCase()
  if (raw) {
    return (LANG_ALIAS_MAP[raw] || raw) as SupportedLanguages
  }
  if (fileName) {
    const ext = fileName.split(".").pop()?.toLowerCase() || ""
    if (ext && ext !== fileName.toLowerCase()) {
      return (LANG_ALIAS_MAP[ext] || ext) as SupportedLanguages
    }
  }
  return "text"
}

export function normalizeUnifiedPatch(rawPatch: string, filePath?: string): string {
  const trimmed = (rawPatch || "").replace(/\r\n/g, "\n").trimEnd()
  if (!trimmed) return ""
  const safePath = (filePath || "file.txt").replace(/\\/g, "/").replace(/^\/+/, "")
  const hasFileHeader =
    trimmed.includes("\n--- ") ||
    trimmed.startsWith("--- ") ||
    trimmed.startsWith("diff --git ")
  if (hasFileHeader) {
    return `${trimmed}\n`
  }
  if (trimmed.startsWith("@@")) {
    return `diff --git a/${safePath} b/${safePath}\n--- a/${safePath}\n+++ b/${safePath}\n${trimmed}\n`
  }
  // Bare +/- lines without hunk header: synthesize a valid unified diff hunk
  const lines = trimmed.split("\n")
  let oldCount = 0
  let newCount = 0
  const normalizedLines = lines.map((line) => {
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
  return `diff --git a/${safePath} b/${safePath}\n--- a/${safePath}\n+++ b/${safePath}\n@@ -1,${Math.max(1, oldCount)} +1,${Math.max(1, newCount)} @@\n${normalizedLines.join("\n")}\n`
}

export const PIERRE_UNSAFE_CSS = `
  :host {
    --diffs-font-family: var(--ai4j-font-mono, "JetBrains Mono", "Cascadia Code", "Fira Code", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
    --diffs-font-size: 12.5px;
    --diffs-line-height: 1.62;
    --diffs-overflow-override: auto;
    --diffs-gap-block: 10px;
  }
  pre {
    margin: 0 !important;
  }
  [data-code] {
    overflow: auto clip;
    scrollbar-gutter: auto;
    padding-top: 10px;
    padding-bottom: 10px;
  }
  [data-code]::-webkit-scrollbar {
    width: 0;
    height: 6px;
  }
  [data-code]::-webkit-scrollbar-track {
    background: transparent;
    border: 0;
  }
`

export function PierreCodeSurface({
  code,
  fileName,
  lang,
  showLineNumbers = true,
  wrap = false,
  selectedLines,
  enableLineSelection = false,
  onLineSelectionEnd,
  className,
}: {
  code: string
  fileName?: string
  lang?: string
  showLineNumbers?: boolean
  wrap?: boolean
  selectedLines?: SelectedLineRange | null
  enableLineSelection?: boolean
  onLineSelectionEnd?: (range: SelectedLineRange | null) => void
  className?: string
}) {
  const isDark = useIsDarkTheme()
  const onLineSelectionEndRef = useRef(onLineSelectionEnd)
  onLineSelectionEndRef.current = onLineSelectionEnd
  // Mildly debounce rapid streaming updates (90ms) while remaining instant on initial/static mount
  const [debouncedCode, setDebouncedCode] = useState(code)
  useEffect(() => {
    if (code === debouncedCode) return
    const timer = window.setTimeout(() => setDebouncedCode(code), 90)
    return () => window.clearTimeout(timer)
  }, [code, debouncedCode])

  const resolvedLang = useMemo(() => inferPierreLang(fileName, lang), [fileName, lang])
  const resolvedName = useMemo(() => {
    if (fileName) return fileName
    return resolvedLang === "text" ? "snippet.txt" : `snippet.${resolvedLang}`
  }, [fileName, resolvedLang])

  const fileObj = useMemo(
    () => ({
      name: resolvedName,
      contents: debouncedCode,
      lang: resolvedLang,
    }),
    [resolvedName, debouncedCode, resolvedLang],
  )

  const options = useMemo(
    () => ({
      theme: { light: "github-light", dark: "github-dark" },
      themeType: (isDark ? "dark" : "light") as "dark" | "light",
      disableFileHeader: true,
      disableLineNumbers: !showLineNumbers,
      overflow: (wrap ? "wrap" : "scroll") as "wrap" | "scroll",
      enableLineSelection,
      ...(enableLineSelection
        ? {
            onLineSelectionEnd: (range: SelectedLineRange | null) => {
              onLineSelectionEndRef.current?.(range)
            },
          }
        : {}),
      unsafeCSS: PIERRE_UNSAFE_CSS,
    }),
    [isDark, showLineNumbers, wrap, enableLineSelection],
  )

  return (
    <div className={cn("ai4j-pierre-surface w-full overflow-x-auto", className)}>
      <Suspense
        fallback={
          <pre className="m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12.5px] leading-relaxed text-zinc-700 dark:text-zinc-300">
            {code}
          </pre>
        }
      >
        <LazyPierreFile
          file={fileObj}
          selectedLines={selectedLines ?? null}
          options={options}
          disableWorkerPool
        />
      </Suspense>
    </div>
  )
}

export function PierreDiffSurface({
  patch,
  fileName,
  diffStyle = "unified",
  wrap = false,
  selectedLines,
  enableLineSelection = false,
  onLineSelectionEnd,
  className,
}: {
  patch: string
  fileName?: string
  diffStyle?: "unified" | "split"
  wrap?: boolean
  selectedLines?: SelectedLineRange | null
  enableLineSelection?: boolean
  onLineSelectionEnd?: (range: SelectedLineRange | null) => void
  className?: string
}) {
  const isDark = useIsDarkTheme()
  const onLineSelectionEndRef = useRef(onLineSelectionEnd)
  onLineSelectionEndRef.current = onLineSelectionEnd
  const normalizedPatch = useMemo(
    () => normalizeUnifiedPatch(patch, fileName),
    [patch, fileName],
  )

  const options = useMemo(
    () => ({
      theme: { light: "github-light", dark: "github-dark" },
      themeType: (isDark ? "dark" : "light") as "dark" | "light",
      diffStyle,
      diffIndicators: "bars" as const,
      hunkSeparators: "line-info" as const,
      expansionLineCount: 10,
      disableFileHeader: true,
      overflow: (wrap ? "wrap" : "scroll") as "wrap" | "scroll",
      enableLineSelection,
      ...(enableLineSelection
        ? {
            onLineSelectionEnd: (range: SelectedLineRange | null) => {
              onLineSelectionEndRef.current?.(range)
            },
          }
        : {}),
      unsafeCSS: PIERRE_UNSAFE_CSS,
    }),
    [isDark, diffStyle, wrap, enableLineSelection],
  )

  if (!normalizedPatch) return null

  return (
    <div className={cn("ai4j-pierre-surface w-full overflow-x-auto", className)}>
      <Suspense
        fallback={
          <pre className="m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12px] leading-relaxed text-zinc-700 dark:text-zinc-300">
            {patch}
          </pre>
        }
      >
        <LazyPierrePatchDiff
          patch={normalizedPatch}
          selectedLines={selectedLines ?? null}
          options={options}
          disableWorkerPool
        />
      </Suspense>
    </div>
  )
}
