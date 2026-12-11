import { FileCode2, Folder } from "lucide-react"
import { useEffect, useState } from "react"
import { extractRawFilePathFromUrl } from "@/lib/externalLinks"
import { cn } from "@/lib/utils"

type SymbolIconsModule = typeof import("@react-symbols/icons/utils")
let cachedSymbolIcons: SymbolIconsModule | null = null
let symbolIconsPromise: Promise<SymbolIconsModule | null> | null = null

function loadSymbolIcons(): Promise<SymbolIconsModule | null> {
  if (cachedSymbolIcons) return Promise.resolve(cachedSymbolIcons)
  if (!symbolIconsPromise) {
    symbolIconsPromise = import("@react-symbols/icons/utils")
      .then((mod) => {
        cachedSymbolIcons = mod
        return mod
      })
      .catch(() => null)
  }
  return symbolIconsPromise
}

function useSymbolIcons(): SymbolIconsModule | null {
  const [mod, setMod] = useState<SymbolIconsModule | null>(() => cachedSymbolIcons)
  useEffect(() => {
    if (mod || typeof window === "undefined") return
    let alive = true
    void loadSymbolIcons().then((loaded) => {
      if (alive && loaded) setMod(loaded)
    })
    return () => {
      alive = false
    }
  }, [mod])
  return mod
}

export interface ParsedFileRef {
  path: string
  basename: string
  dirPath: string
  startLine?: number
  endLine?: number
  lineLabel?: string
}

const LOCAL_FILE_SCHEME_RE = /^(?:file|sandbox|computer|attachment|deliverable):/i

/**
 * Parses `file:///g:/path/Foo.java#L12-L34`, `sandbox:/mnt/data/report.docx`,
 * `/files/raw?path=...`, or `src/App.tsx#L42` into clean path + line range metadata.
 */
export function parseFileRef(rawHref: string): ParsedFileRef {
  const trimmed = (rawHref || "").trim()
  const rawEndpoint = extractRawFilePathFromUrl(trimmed)
  if (rawEndpoint) {
    const normalizedRaw = rawEndpoint.path.replace(/\\/g, "/")
    const lastSlash = normalizedRaw.lastIndexOf("/")
    const basename = lastSlash >= 0 ? normalizedRaw.slice(lastSlash + 1) : normalizedRaw
    const dirPath = lastSlash >= 0 ? normalizedRaw.slice(0, lastSlash) : ""
    return {
      path: rawEndpoint.path,
      basename: basename || rawEndpoint.path,
      dirPath,
    }
  }

  const hashIdx = trimmed.indexOf("#")
  const rawPathPart = hashIdx >= 0 ? trimmed.slice(0, hashIdx) : trimmed
  const hashPart = hashIdx >= 0 ? trimmed.slice(hashIdx + 1) : ""

  let path = rawPathPart.replace(
    /^(?:file:\/\/(?:localhost)?|sandbox:(?:\/\/(?:localhost)?)?|computer:(?:\/\/(?:localhost)?)?|attachment:(?:\/\/)?|deliverable:(?:\/\/)?)/i,
    "",
  )
  // Handle Windows file:///C:/... or sandbox:///C:/... -> C:/...
  if (/^\/[a-zA-Z]:[\\/]/.test(path)) {
    path = path.slice(1)
  }
  try {
    path = decodeURIComponent(path)
  } catch {
    // keep raw path if malformed URI component
  }

  const normalized = path.replace(/\\/g, "/")
  const lastSlash = normalized.lastIndexOf("/")
  const basename = lastSlash >= 0 ? normalized.slice(lastSlash + 1) : normalized
  const dirPath = lastSlash >= 0 ? normalized.slice(0, lastSlash) : ""

  let startLine: number | undefined
  let endLine: number | undefined
  const lineMatch = /^L?(\d+)(?:-L?(\d+))?$/i.exec(hashPart.trim())
  if (lineMatch) {
    const s = Number(lineMatch[1])
    const e = lineMatch[2] ? Number(lineMatch[2]) : undefined
    if (Number.isFinite(s) && s > 0) {
      startLine = s
      if (e !== undefined && Number.isFinite(e) && e >= s) {
        endLine = e
      }
    }
  }

  const lineLabel =
    startLine !== undefined
      ? endLine !== undefined && endLine !== startLine
        ? `#L${startLine}-${endLine}`
        : `#L${startLine}`
      : undefined

  return { path, basename: basename || path, dirPath, startLine, endLine, lineLabel }
}

/**
 * Detects whether a Markdown link href points to a local/workspace file (Image 1 inline file chips).
 */
export function isLikelyFileHref(rawHref: string): boolean {
  const href = (rawHref || "").trim()
  if (!href) return false
  if (extractRawFilePathFromUrl(href)) return true
  if (/^(https?:|mailto:|tel:|mark:|cite:|ghref:|#)/i.test(href)) return false
  if (LOCAL_FILE_SCHEME_RE.test(href)) return true
  if (/^[a-zA-Z]:[\\/]/.test(href)) return true
  const withoutHash = href.split("#")[0]
  // Relative/absolute path with a file extension (e.g. `Foo.java`, `src/App.tsx`, `docs/README.md`)
  return /(?:^|[/\\])[^/\\]+\.[a-zA-Z0-9]{1,10}$/.test(withoutHash)
}

/**
 * Renders a crisp VS Code Symbols language icon for any file path or language alias.
 */
export function WorkspaceFileIcon({
  fileName,
  lang,
  className,
}: {
  fileName?: string
  lang?: string
  className?: string
}) {
  const resolvedName = (() => {
    if (fileName) {
      const clean = fileName.replace(/\\/g, "/").split("/").pop() || fileName
      if (clean.includes(".")) return clean
    }
    const l = (lang || "").toLowerCase().trim()
    if (!l) return fileName || "file.txt"
    const extMap: Record<string, string> = {
      java: "file.java",
      ts: "file.ts",
      typescript: "file.ts",
      tsx: "file.tsx",
      js: "file.js",
      javascript: "file.js",
      jsx: "file.jsx",
      py: "file.py",
      python: "file.py",
      go: "file.go",
      rs: "file.rs",
      rust: "file.rs",
      json: "file.json",
      yaml: "file.yaml",
      yml: "file.yml",
      xml: "file.xml",
      html: "file.html",
      css: "file.css",
      scss: "file.scss",
      md: "file.md",
      markdown: "file.md",
      sql: "file.sql",
      sh: "file.sh",
      bash: "file.sh",
      shell: "file.sh",
      zsh: "file.sh",
      ps1: "file.ps1",
      powershell: "file.ps1",
      dockerfile: "Dockerfile",
      docker: "Dockerfile",
      toml: "file.toml",
      gradle: "build.gradle",
      kotlin: "file.kt",
      kt: "file.kt",
      swift: "file.swift",
      dart: "file.dart",
      cpp: "file.cpp",
      c: "file.c",
      csharp: "file.cs",
      cs: "file.cs",
      diff: "file.diff",
      patch: "file.diff",
      mermaid: "file.mmd",
      mmd: "file.mmd",
    }
    return extMap[l] || `file.${l}`
  })()

  const symbolIcons = useSymbolIcons()
  if (symbolIcons) {
    const FileIcon = symbolIcons.FileIcon
    return (
      <FileIcon
        fileName={resolvedName}
        autoAssign
        className={cn("inline-block h-3.5 w-3.5 shrink-0", className)}
      />
    )
  }
  return (
    <FileCode2
      aria-hidden="true"
      data-file-icon-fallback={resolvedName}
      className={cn("inline-block h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]", className)}
    />
  )
}

export function WorkspaceFolderIcon({
  folderName,
  className,
}: {
  folderName: string
  className?: string
}) {
  const symbolIcons = useSymbolIcons()
  if (symbolIcons) {
    const FolderIcon = symbolIcons.FolderIcon
    return (
      <FolderIcon
        folderName={folderName}
        className={cn("inline-block h-3.5 w-3.5 shrink-0", className)}
      />
    )
  }
  return (
    <Folder
      aria-hidden="true"
      data-folder-icon-fallback={folderName}
      className={cn("inline-block h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]", className)}
    />
  )
}
