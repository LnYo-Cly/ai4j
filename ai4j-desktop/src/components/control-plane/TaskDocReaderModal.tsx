import {
  BookOpen,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  ClipboardList,
  Code2,
  Copy,
  FileCheck2,
  FileCode2,
  FileJson,
  FileText,
  Folder,
  FolderOpen,
  Globe,
  ListChecks,
  Maximize2,
  ScrollText,
  Search,
  ShieldCheck,
  Sparkles,
  X,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Badge } from "@/components/ui/badge"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { HarnessTask, HarnessTaskDocItem } from "@/types"
import { formatShortId, statusMeta } from "./harnessShared"

export type TaskDocKind = "html" | "markdown" | "json" | "code" | "text"

/** Stable unique key for a file inside a task package (never collide on same basename in subdirs). */
export function docKey(doc: HarnessTaskDocItem): string {
  return doc.relativePath || doc.name
}

export function resolveDocKind(doc: HarnessTaskDocItem): TaskDocKind {
  if (
    doc.kind === "html" ||
    doc.kind === "markdown" ||
    doc.kind === "json" ||
    doc.kind === "code" ||
    doc.kind === "text"
  ) {
    return doc.kind
  }
  const lower = (doc.relativePath || doc.name).toLowerCase()
  if (lower.endsWith(".html") || lower.endsWith(".htm")) return "html"
  if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "markdown"
  if (lower.endsWith(".json")) return "json"
  if (lower.endsWith(".yaml") || lower.endsWith(".yml") || lower.endsWith(".xml") || lower.endsWith(".svg")) {
    return "code"
  }
  return "text"
}

/**
 * Human-readable task deliverables (Markdown plans/logs/reviews/closeouts & HTML reports).
 * Excludes machine metadata / schema files such as task-contract.json, code-doc-anchors.json,
 * submission.json, agent.json, squad.json, etc.
 */
export function isHumanReadableTaskDoc(doc: HarnessTaskDocItem): boolean {
  const kind = resolveDocKind(doc)
  return kind === "html" || kind === "markdown"
}

export interface DocSemanticMeta {
  key: "plan" | "progress" | "facts" | "closeout" | "review" | "spec" | "html" | "json" | "other"
  icon: typeof FileText
  accent: string
  bg: string
}

export function resolveDocSemantic(nameOrDoc: string | HarnessTaskDocItem): DocSemanticMeta {
  const name = typeof nameOrDoc === "string" ? nameOrDoc : nameOrDoc.name
  const kind =
    typeof nameOrDoc === "string"
      ? name.toLowerCase().endsWith(".html") || name.toLowerCase().endsWith(".htm")
        ? "html"
        : name.toLowerCase().endsWith(".json")
          ? "json"
          : "markdown"
      : resolveDocKind(nameOrDoc)

  if (kind === "html") {
    return {
      key: "html",
      icon: Globe,
      accent: "text-emerald-600 dark:text-emerald-400",
      bg: "bg-emerald-500/10",
    }
  }
  if (kind === "json") {
    return {
      key: "json",
      icon: FileJson,
      accent: "text-amber-600 dark:text-amber-400",
      bg: "bg-amber-500/10",
    }
  }
  if (kind === "code") {
    return {
      key: "other",
      icon: FileCode2,
      accent: "text-cyan-600 dark:text-cyan-400",
      bg: "bg-cyan-500/10",
    }
  }

  const lower = name.toLowerCase()
  if (lower.includes("plan")) {
    return {
      key: "plan",
      icon: ClipboardList,
      accent: "text-blue-600 dark:text-blue-400",
      bg: "bg-blue-500/10",
    }
  }
  if (lower.includes("progress")) {
    return {
      key: "progress",
      icon: ListChecks,
      accent: "text-indigo-600 dark:text-indigo-400",
      bg: "bg-indigo-500/10",
    }
  }
  if (lower.includes("fact")) {
    return {
      key: "facts",
      icon: Sparkles,
      accent: "text-violet-600 dark:text-violet-400",
      bg: "bg-violet-500/10",
    }
  }
  if (lower.includes("closeout")) {
    return {
      key: "closeout",
      icon: FileCheck2,
      accent: "text-emerald-600 dark:text-emerald-400",
      bg: "bg-emerald-500/10",
    }
  }
  if (lower.includes("review")) {
    return {
      key: "review",
      icon: CheckCircle2,
      accent: "text-amber-600 dark:text-amber-400",
      bg: "bg-amber-500/10",
    }
  }
  if (lower.includes("spec")) {
    return {
      key: "spec",
      icon: BookOpen,
      accent: "text-cyan-600 dark:text-cyan-400",
      bg: "bg-cyan-500/10",
    }
  }
  return {
    key: "other",
    icon: ScrollText,
    accent: "text-zinc-500 dark:text-zinc-400",
    bg: "bg-zinc-500/10",
  }
}

export function extractDocSnippet(doc: HarnessTaskDocItem): string {
  const kind = resolveDocKind(doc)
  if (kind === "html") {
    const titleMatch = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(doc.content)
    const h1Match = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(doc.content)
    const raw = (h1Match?.[1] || titleMatch?.[1] || doc.content)
      .replace(/<style[\s\S]*?<\/style>/gi, " ")
      .replace(/<script[\s\S]*?<\/script>/gi, " ")
      .replace(/<[^>]+>/g, " ")
      .replace(/\s+/g, " ")
      .trim()
    return raw.length > 90 ? `${raw.slice(0, 90)}…` : raw
  }
  if (kind === "json") {
    try {
      const parsed = JSON.parse(doc.content)
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        const keys = Object.keys(parsed).slice(0, 5).join(", ")
        return keys ? `{ ${keys}${Object.keys(parsed).length > 5 ? ", …" : ""} }` : "{}"
      }
    } catch {
      // fall through
    }
  }
  const lines = doc.content
    .replace(/\r\n/g, "\n")
    .split("\n")
    .map((l) => l.trim())
    .filter((l) => l && !l.startsWith("#") && !l.startsWith("---") && !l.startsWith("```"))
  const first = lines[0] || ""
  const clean = first.replace(/^[-*>\d.)\s]+/, "").replace(/[*_`]/g, "").trim()
  return clean.length > 90 ? `${clean.slice(0, 90)}…` : clean
}

/**
 * Injects strict local-only CSP into HTML content so `<iframe sandbox="">` renders styles & inline
 * data images safely while completely blocking script execution and outbound network calls.
 */
const SANDBOX_CSP_META =
  `<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src data:; font-src data:;">`

const SANDBOX_BASE_STYLE = `<style>
  html, body { margin: 0; padding: 0; background: #ffffff; color: #18181b; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif; line-height: 1.65; }
  body { padding: 24px 28px; box-sizing: border-box; }
  img, svg, table { max-width: 100%; }
  pre, code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
</style>`

export function buildSandboxedHtml(rawHtml: string): string {
  const trimmed = rawHtml.trim()
  if (/<head[\s>]/i.test(trimmed)) {
    return trimmed.replace(/<head([^>]*)>/i, `<head$1>\n${SANDBOX_CSP_META}\n`)
  }
  if (/<html[\s>]/i.test(trimmed)) {
    return trimmed.replace(/<html([^>]*)>/i, `<html$1>\n<head>${SANDBOX_CSP_META}</head>\n`)
  }
  return `<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8" />
${SANDBOX_CSP_META}
${SANDBOX_BASE_STYLE}
</head>
<body>
${rawHtml}
</body>
</html>`
}

function formatJsonPretty(raw: string): { formatted: string; valid: boolean } {
  try {
    return { formatted: JSON.stringify(JSON.parse(raw), null, 2), valid: true }
  } catch {
    return { formatted: raw, valid: false }
  }
}

export function formatBytesCompact(sizeBytes?: number): string {
  if (typeof sizeBytes !== "number" || Number.isNaN(sizeBytes)) return ""
  if (sizeBytes < 1024) return `${sizeBytes} B`
  if (sizeBytes < 1024 * 1024) return `${(sizeBytes / 1024).toFixed(1)} KB`
  return `${(sizeBytes / (1024 * 1024)).toFixed(1)} MB`
}

interface HeadingTocItem {
  id: string
  level: number
  text: string
  occurrence: number
}

function extractMarkdownHeadings(markdown: string): HeadingTocItem[] {
  const out: HeadingTocItem[] = []
  const lines = markdown.replace(/\r\n/g, "\n").split("\n")
  let inCode = false
  for (const line of lines) {
    if (line.trim().startsWith("```")) {
      inCode = !inCode
      continue
    }
    if (inCode) continue
    const m = /^(#{1,3})\s+(.+?)\s*#*\s*$/.exec(line)
    if (m) {
      const text = m[2].replace(/[*_`[\]()]/g, "").trim()
      if (!text) continue
      out.push({
        id: `h-${out.length}`,
        level: m[1].length,
        text,
        occurrence: out.length,
      })
    }
  }
  return out
}

// ---------------------------------------------------------------------------
// Recursive Task Package File Tree (matching official HA GUI "任务文件")
// ---------------------------------------------------------------------------

interface TreeFolderNode {
  type: "folder"
  path: string
  name: string
  children: TreeNode[]
  fileCount: number
}

interface TreeFileNode {
  type: "file"
  path: string
  name: string
  doc: HarnessTaskDocItem
}

type TreeNode = TreeFolderNode | TreeFileNode

const TOP_FOLDER_ORDER: Record<string, number> = {
  artifacts: 1,
  executions: 2,
  reviews: 3,
  consents: 4,
}

function buildTaskFileTree(docs: HarnessTaskDocItem[]): TreeNode[] {
  const rootFolders = new Map<string, TreeFolderNode>()
  const rootFiles: TreeFileNode[] = []

  const getOrCreateFolder = (
    folderMap: Map<string, TreeFolderNode>,
    parentChildren: TreeNode[] | null,
    fullPath: string,
    segment: string,
  ): TreeFolderNode => {
    let existing = folderMap.get(fullPath)
    if (!existing) {
      existing = {
        type: "folder",
        path: fullPath,
        name: segment,
        children: [],
        fileCount: 0,
      }
      folderMap.set(fullPath, existing)
      if (parentChildren) {
        parentChildren.push(existing)
      }
    }
    return existing
  }

  for (const doc of docs) {
    const rel = docKey(doc).replace(/^\/+/, "")
    const parts = rel.split("/").filter(Boolean)
    if (parts.length <= 1) {
      rootFiles.push({
        type: "file",
        path: rel,
        name: doc.name,
        doc,
      })
      continue
    }

    let currentFolder: TreeFolderNode | null = null
    let accPath = ""
    for (let i = 0; i < parts.length - 1; i++) {
      const seg = parts[i]
      accPath = accPath ? `${accPath}/${seg}` : seg
      currentFolder = getOrCreateFolder(
        rootFolders,
        currentFolder ? currentFolder.children : null,
        accPath,
        seg,
      )
      currentFolder.fileCount += 1
    }

    if (currentFolder) {
      currentFolder.children.push({
        type: "file",
        path: rel,
        name: parts[parts.length - 1],
        doc,
      })
    }
  }

  // Collect only top-level folders (no "/" in path)
  const topFolders: TreeFolderNode[] = []
  for (const f of rootFolders.values()) {
    if (!f.path.includes("/")) {
      topFolders.push(f)
    }
  }

  const sortNodes = (nodes: TreeNode[], isTopLevel: boolean): TreeNode[] => {
    const sorted = [...nodes].sort((a, b) => {
      if (a.type !== b.type) return a.type === "folder" ? -1 : 1
      if (a.type === "folder" && b.type === "folder" && isTopLevel) {
        const ra = TOP_FOLDER_ORDER[a.name.toLowerCase()] ?? 50
        const rb = TOP_FOLDER_ORDER[b.name.toLowerCase()] ?? 50
        if (ra !== rb) return ra - rb
      }
      if (a.type === "file" && b.type === "file") {
        // Put .html reports ahead of other files inside the same folder
        const ka = resolveDocKind(a.doc) === "html" ? 0 : 1
        const kb = resolveDocKind(b.doc) === "html" ? 0 : 1
        if (ka !== kb) return ka - kb
      }
      return a.name.localeCompare(b.name)
    })
    for (const node of sorted) {
      if (node.type === "folder") {
        node.children = sortNodes(node.children, false)
      }
    }
    return sorted
  }

  const sortedTopFolders = sortNodes(topFolders, true)
  // Preserve backend order for root files (task_plan, progress, facts, closeout, INDEX, task-contract)
  return [...sortedTopFolders, ...rootFiles]
}

export function TaskFilesTree({
  docs,
  activeDocKey,
  onSelectDoc,
  compact = false,
  hiddenCount = 0,
  showAllFiles = false,
  onToggleShowAllFiles,
}: {
  docs: HarnessTaskDocItem[]
  activeDocKey: string | null
  onSelectDoc: (key: string) => void
  compact?: boolean
  hiddenCount?: number
  showAllFiles?: boolean
  onToggleShowAllFiles?: () => void
}) {
  const { t } = useTranslation()
  const [query, setQuery] = useState("")
  const [collapsed, setCollapsed] = useState<Record<string, boolean>>({})

  const filteredDocs = useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return docs
    return docs.filter(
      (d) =>
        d.name.toLowerCase().includes(q) ||
        (d.relativePath || "").toLowerCase().includes(q),
    )
  }, [docs, query])

  const tree = useMemo(() => buildTaskFileTree(filteredDocs), [filteredDocs])

  const toggleFolder = (folderPath: string) => {
    setCollapsed((prev) => ({ ...prev, [folderPath]: !prev[folderPath] }))
  }

  const renderNode = (node: TreeNode, depth: number) => {
    if (node.type === "folder") {
      // Auto-expand when filtering; default-expand top-level folders, collapse deep nested folders unless active
      const hasActiveDescendant =
        activeDocKey != null && activeDocKey.startsWith(`${node.path}/`)
      const defaultCollapsed = depth >= 1 && !hasActiveDescendant
      const isCollapsed = query.trim()
        ? false
        : collapsed[node.path] !== undefined
          ? collapsed[node.path]
          : defaultCollapsed

      return (
        <div key={`dir:${node.path}`} className="select-none">
          <button
            type="button"
            onClick={() => toggleFolder(node.path)}
            style={{ paddingLeft: `${depth * 14 + 8}px` }}
            className="group flex w-full items-center justify-between gap-1.5 rounded-lg py-1.5 pr-2 text-left text-[12px] font-medium text-zinc-600 transition-colors hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800/60 dark:hover:text-zinc-100 cursor-pointer"
          >
            <span className="flex min-w-0 items-center gap-1.5">
              {isCollapsed ? (
                <ChevronRight className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
              ) : (
                <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
              )}
              {isCollapsed ? (
                <Folder className="h-3.5 w-3.5 shrink-0 text-amber-500/80 dark:text-amber-400/80" />
              ) : (
                <FolderOpen className="h-3.5 w-3.5 shrink-0 text-amber-500/90 dark:text-amber-400/90" />
              )}
              <span className="truncate font-mono text-[12px]">{node.name}/</span>
            </span>
            <span className="shrink-0 font-mono text-[10.5px] text-zinc-400">
              {node.fileCount}
            </span>
          </button>
          {!isCollapsed && (
            <div className="space-y-0.5">
              {node.children.map((child) => renderNode(child, depth + 1))}
            </div>
          )}
        </div>
      )
    }

    const key = docKey(node.doc)
    const active = key === activeDocKey
    const meta = resolveDocSemantic(node.doc)
    const kind = resolveDocKind(node.doc)
    const Icon = meta.icon

    return (
      <button
        key={`file:${key}`}
        type="button"
        onClick={() => onSelectDoc(key)}
        title={`${key}${node.doc.sizeBytes ? ` (${formatBytesCompact(node.doc.sizeBytes)})` : ""}`}
        style={{ paddingLeft: `${depth * 14 + (depth > 0 ? 18 : 10)}px` }}
        className={cn(
          "group flex w-full items-center gap-2 rounded-lg py-1.5 pr-2 text-left transition-colors cursor-pointer",
          active
            ? "bg-white font-medium text-zinc-900 shadow-2xs ring-1 ring-zinc-200/90 dark:bg-zinc-800/95 dark:text-zinc-100 dark:ring-zinc-700"
            : "text-zinc-600 hover:bg-white/75 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-900/60 dark:hover:text-zinc-200",
        )}
      >
        <Icon className={cn("h-3.5 w-3.5 shrink-0", meta.accent)} />
        <span className="min-w-0 flex-1 truncate font-mono text-[12px]">{node.name}</span>
        {kind === "html" && (
          <span className="shrink-0 rounded bg-emerald-500/12 px-1 py-0.5 font-mono text-[9.5px] font-semibold text-emerald-700 dark:text-emerald-300">
            HTML
          </span>
        )}
        {kind === "json" && !compact && (
          <span className="shrink-0 rounded bg-amber-500/12 px-1 py-0.5 font-mono text-[9.5px] text-amber-700 dark:text-amber-300">
            JSON
          </span>
        )}
      </button>
    )
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      {docs.length > 6 && (
        <div className="shrink-0 px-2 pb-2">
          <div className="relative">
            <Search className="pointer-events-none absolute top-1/2 left-2.5 z-10 h-3 w-3 -translate-y-1/2 text-zinc-400" />
            <Input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={t("harness.work.reader.filterFilesPlaceholder")}
              className="h-7 rounded-lg pr-6 pl-7 text-[11.5px]"
            />
            {query && (
              <Tip content={t("harness.work.clearSearch")}>
                <button
                  type="button"
                  onClick={() => setQuery("")}
                  aria-label={t("harness.work.clearSearch")}
                  className="absolute top-1/2 right-1.5 -translate-y-1/2 text-zinc-400 hover:text-zinc-700 cursor-pointer dark:hover:text-zinc-200"
                >
                  <X className="h-3 w-3" />
                </button>
              </Tip>
            )}
          </div>
        </div>
      )}
      <div className="min-h-0 flex-1 space-y-0.5 overflow-y-auto px-1.5 pb-3" style={{ scrollbarWidth: "thin" }}>
        {tree.length === 0 ? (
          <div className="px-2 py-4 text-center text-[11.5px] text-zinc-400">
            {t("harness.work.noDocs")}
          </div>
        ) : (
          tree.map((node) => renderNode(node, 0))
        )}
      </div>
      {hiddenCount > 0 && onToggleShowAllFiles && (
        <div className="shrink-0 border-t border-zinc-200/70 px-2.5 py-2 dark:border-zinc-800/80">
          <button
            type="button"
            onClick={onToggleShowAllFiles}
            className="flex w-full items-center justify-between rounded-lg px-2 py-1 text-[11px] text-zinc-500 transition-colors hover:bg-zinc-200/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800/70 dark:hover:text-zinc-200 cursor-pointer"
          >
            <span>
              {showAllFiles
                ? t("harness.work.reader.hideRawFiles")
                : t("harness.work.reader.showRawFiles", { count: hiddenCount })}
            </span>
            <span className="font-mono text-[10px] opacity-70">{showAllFiles ? "ON" : `+${hiddenCount}`}</span>
          </button>
        </div>
      )}
    </div>
  )
}

/** Semantic Document Card for the Task Overview Drawer (clicks open the wide Reader!) */
export function TaskDocSummaryCard({
  doc,
  onOpen,
}: {
  doc: HarnessTaskDocItem
  onOpen: () => void
}) {
  const { t } = useTranslation()
  const meta = resolveDocSemantic(doc)
  const Icon = meta.icon
  const lineCount = useMemo(() => doc.content.split(/\r?\n/).length, [doc.content])
  const snippet = useMemo(() => extractDocSnippet(doc), [doc])
  const displayName = doc.relativePath || doc.name

  return (
    <button
      type="button"
      onClick={onOpen}
      className="group flex w-full items-start gap-3 rounded-xl border border-zinc-200/85 bg-white p-3 text-left transition-all hover:border-blue-400/80 hover:bg-blue-50/20 hover:shadow-xs dark:border-zinc-800 dark:bg-zinc-900/60 dark:hover:border-blue-700/70 dark:hover:bg-blue-500/12 cursor-pointer"
    >
      <div className={cn("mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg", meta.bg)}>
        <Icon className={cn("h-4 w-4", meta.accent)} />
      </div>
      <div className="min-w-0 flex-1">
        <div className="flex items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-1.5">
            <span className="truncate font-mono text-[12px] font-semibold text-zinc-900 group-hover:text-blue-700 dark:text-zinc-100 dark:group-hover:text-blue-300">
              {displayName}
            </span>
            <span className="shrink-0 rounded bg-zinc-100 px-1.5 py-0.5 text-[10px] font-medium text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
              {t(`harness.work.docTypes.${meta.key}`)}
            </span>
          </div>
          <span className="inline-flex shrink-0 items-center gap-1 font-mono text-[10.5px] text-zinc-400">
            <span>{t("harness.work.reader.linesCount", { count: lineCount })}</span>
            <Maximize2 className="h-3 w-3 opacity-0 transition-opacity group-hover:opacity-100 group-hover:text-blue-500" />
          </span>
        </div>
        {snippet && (
          <p className="mt-1 line-clamp-2 text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
            {snippet}
          </p>
        )}
      </div>
    </button>
  )
}

/**
 * Reusable Multi-Format Task Document Body Pane ("正文")
 * Supports:
 * - `.html`/`.htm`: sandboxed isolated iframe preview (`sandbox=""` + strict local CSP) + Source toggle
 * - `.json`: auto pretty-printed formatted JSON viewer
 * - `.md`/`.markdown`: editorial Markdown prose + Source toggle
 * - `.yaml`/`.txt`/`.log`/etc.: clean monospace viewer
 */
export function TaskDocBodyPane({
  doc,
  viewMode,
  onViewModeChange,
  scrollRef,
  compact = false,
}: {
  doc: HarnessTaskDocItem
  viewMode: "preview" | "source"
  onViewModeChange: (mode: "preview" | "source") => void
  scrollRef?: React.RefObject<HTMLDivElement | null>
  compact?: boolean
}) {
  const { t } = useTranslation()
  const kind = resolveDocKind(doc)
  const displayRel = doc.relativePath || doc.name
  const sandboxedHtml = useMemo(
    () => (kind === "html" ? buildSandboxedHtml(doc.content) : ""),
    [kind, doc.content],
  )
  const prettyJson = useMemo(
    () => (kind === "json" ? formatJsonPretty(doc.content) : null),
    [kind, doc.content],
  )
  const canTogglePreview = kind === "html" || kind === "markdown"

  return (
    <div className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-white dark:bg-[#0C0C0E]">
      {/* HA-GUI Style Document Path & Safety Bar */}
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-zinc-200/80 bg-[#FAFAFB] px-4 py-2 dark:border-zinc-800/80 dark:bg-[#161619]">
        <div className="flex min-w-0 items-center gap-2">
          <span className="truncate font-mono text-[12px] font-medium text-zinc-700 dark:text-zinc-200" title={doc.path}>
            {displayRel}
          </span>
          {doc.truncated && (
            <Badge variant="amber">{t("harness.work.truncatedNote")}</Badge>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-2">
          {kind === "html" && viewMode === "preview" && (
            <span className="inline-flex items-center gap-1 text-[11px] text-zinc-500 dark:text-zinc-400">
              <ShieldCheck className="h-3.5 w-3.5 text-emerald-500" />
              <span>{t("harness.work.reader.sandboxNotice")}</span>
            </span>
          )}
          {canTogglePreview && (
            <SegmentedControl<"preview" | "source">
              size="xs"
              value={viewMode}
              onValueChange={onViewModeChange}
              options={[
                { value: "preview", label: t("harness.work.reader.previewMode") },
                {
                  value: "source",
                  label: t("harness.work.reader.sourceMode"),
                  icon: Code2,
                },
              ]}
            />
          )}
        </div>
      </div>

      {/* Body Content */}
      {kind === "html" && viewMode === "preview" ? (
        <div className="min-h-0 flex-1 bg-white">
          <iframe
            key={docKey(doc)}
            title={displayRel}
            sandbox=""
            srcDoc={sandboxedHtml}
            className="h-full w-full border-0 bg-white"
          />
        </div>
      ) : (
        <div
          ref={scrollRef}
          className={cn(
            "min-h-0 flex-1 overflow-y-auto bg-white dark:bg-[#0C0C0E]",
            compact ? "px-5 py-4" : "px-8 py-6",
          )}
        >
          {kind === "markdown" && viewMode === "preview" ? (
            <div className={cn("mx-auto", compact ? "max-w-[720px]" : "max-w-[780px]")}>
              <div className="min-w-0 break-words [&_h1]:mt-0 [&_h1]:mb-3 [&_h1]:text-[20px] [&_h1]:font-semibold [&_h2]:mt-6 [&_h2]:mb-2.5 [&_h2]:border-b [&_h2]:border-zinc-100 [&_h2]:pb-1.5 [&_h2]:text-[16px] [&_h2]:font-semibold dark:[&_h2]:border-zinc-800/80 [&_h3]:mt-4 [&_h3]:mb-1.5 [&_h3]:text-[14px] [&_h3]:font-semibold [&_p]:my-2.5 [&_p]:text-[13.5px] [&_p]:leading-7 [&_li]:text-[13.5px] [&_li]:leading-7">
                <MarkdownRenderer content={doc.content} />
              </div>
            </div>
          ) : kind === "json" ? (
            <pre className="mx-auto max-w-[960px] overflow-x-auto rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-4 font-mono text-[12px] leading-6 text-zinc-800 dark:border-zinc-800 dark:bg-zinc-950/70 dark:text-zinc-200">
              {prettyJson?.formatted ?? doc.content}
            </pre>
          ) : (
            <pre className="mx-auto max-w-[960px] overflow-x-auto whitespace-pre-wrap break-words rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-4 font-mono text-[12px] leading-6 text-zinc-800 dark:border-zinc-800 dark:bg-zinc-950/70 dark:text-zinc-200">
              {doc.content}
            </pre>
          )}
        </div>
      )}
    </div>
  )
}

/** Wide-Screen HA-GUI Style Radix Dialog Task Files Reader (Tree + Body + Auto Markdown TOC) */
export function TaskDocReaderModal({
  open,
  onOpenChange,
  task,
  docs,
  activeDocKey,
  onSelectDoc,
  packageDir,
  hiddenCount = 0,
  showAllFiles = false,
  onToggleShowAllFiles,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  task: HarnessTask | null
  docs: HarnessTaskDocItem[]
  activeDocKey: string | null
  onSelectDoc: (key: string) => void
  packageDir: string | null
  hiddenCount?: number
  showAllFiles?: boolean
  onToggleShowAllFiles?: () => void
}) {
  const { t } = useTranslation()
  const [copiedBody, setCopiedBody] = useState(false)
  const [copiedPath, setCopiedPath] = useState(false)
  const [viewMode, setViewMode] = useState<"preview" | "source">("preview")
  const [activeHeadingIdx, setActiveHeadingIdx] = useState(0)
  const scrollRef = useRef<HTMLDivElement | null>(null)

  const activeDoc = useMemo(
    () => docs.find((d) => docKey(d) === activeDocKey) ?? docs[0] ?? null,
    [docs, activeDocKey],
  )

  const activeKind = activeDoc ? resolveDocKind(activeDoc) : "text"
  const showOutline = activeKind === "markdown" && viewMode === "preview"

  const headings = useMemo(
    () => (activeDoc && activeKind === "markdown" ? extractMarkdownHeadings(activeDoc.content) : []),
    [activeDoc, activeKind],
  )

  useEffect(() => {
    setActiveHeadingIdx(0)
    setViewMode("preview")
    if (scrollRef.current) {
      scrollRef.current.scrollTop = 0
    }
  }, [activeDoc ? docKey(activeDoc) : "", open])

  const scrollToHeading = (idx: number) => {
    setActiveHeadingIdx(idx)
    const container = scrollRef.current
    if (!container) return
    const headingEls = container.querySelectorAll("h1, h2, h3")
    const target = headingEls[idx] as HTMLElement | undefined
    if (target) {
      target.scrollIntoView({ behavior: "smooth", block: "start" })
    }
  }

  if (!task || !activeDoc) return null
  const st = statusMeta(task.status)

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        hideClose
        className="flex h-[90vh] w-[min(1340px,calc(100vw-32px))] max-w-none flex-col overflow-hidden p-0"
      >
        {/* Top Reader Header */}
        <div className="flex shrink-0 items-center justify-between gap-3 border-b border-zinc-200/80 bg-white px-5 py-3 dark:border-zinc-800 dark:bg-[#0C0C0E]">
          <div className="flex min-w-0 items-center gap-2.5">
            <Badge variant={st.variant}>{st.label}</Badge>
            <span className="shrink-0 font-mono text-[11.5px] text-zinc-400">
              {formatShortId(task.taskId)}
            </span>
            <span className="h-3.5 w-px shrink-0 bg-zinc-200 dark:bg-zinc-800" />
            <DialogTitle className="truncate text-[14px] font-semibold text-zinc-900 dark:text-zinc-100">
              {task.title}
            </DialogTitle>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              onClick={() => {
                void navigator.clipboard?.writeText(activeDoc.path || packageDir || "")
                setCopiedPath(true)
                window.setTimeout(() => setCopiedPath(false), 1400)
              }}
              className="inline-flex h-7 items-center gap-1.5 rounded-lg border border-zinc-200/90 bg-white px-2.5 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
            >
              {copiedPath ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
              <span>{copiedPath ? t("common.copied") : t("harness.work.reader.copyPath")}</span>
            </button>
            <button
              type="button"
              onClick={() => {
                void navigator.clipboard?.writeText(activeDoc.content)
                setCopiedBody(true)
                window.setTimeout(() => setCopiedBody(false), 1400)
              }}
              className="inline-flex h-7 items-center gap-1.5 rounded-lg border border-zinc-200/90 bg-white px-2.5 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
            >
              {copiedBody ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
              <span>{copiedBody ? t("common.copied") : t("harness.work.reader.copyMarkdown")}</span>
            </button>
            <Tip content={t("common.close")}>
              <button
                type="button"
                onClick={() => onOpenChange(false)}
                aria-label={t("common.close")}
                className="ml-1 flex h-7 w-7 items-center justify-center rounded-lg text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </Tip>
          </div>
        </div>

        {/* HA-GUI Split Body: Left Task Files Tree | Center Body (HTML/MD/JSON) | Right Markdown TOC */}
        <div className="flex min-h-0 flex-1 overflow-hidden">
          {/* Left Recursive Task Files Tree */}
          <aside className="flex w-[256px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#F8F9FB] dark:border-zinc-800/80 dark:bg-[#111113]">
            <div className="flex shrink-0 items-center justify-between px-3.5 pt-3 pb-2 text-[11px] font-semibold tracking-wider text-zinc-500 uppercase dark:text-zinc-400">
              <span>{t("harness.work.reader.docsList")}</span>
              <span className="font-mono text-[10.5px] text-zinc-400">{docs.length}</span>
            </div>
            <TaskFilesTree
              docs={docs}
              activeDocKey={docKey(activeDoc)}
              onSelectDoc={onSelectDoc}
              hiddenCount={hiddenCount}
              showAllFiles={showAllFiles}
              onToggleShowAllFiles={onToggleShowAllFiles}
            />
          </aside>

          {/* Center Body Pane ("正文") */}
          <div className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden">
            <TaskDocBodyPane
              doc={activeDoc}
              viewMode={viewMode}
              onViewModeChange={setViewMode}
              scrollRef={scrollRef}
            />
          </div>

          {/* Right Auto-Extracted Outline TOC (Markdown preview only, so HTML/JSON get full width!) */}
          {showOutline && (
            <aside className="hidden w-[212px] shrink-0 flex-col border-l border-zinc-200/80 bg-[#FAFAFB] lg:flex dark:border-zinc-800/80 dark:bg-[#111113]">
              <div className="px-3.5 pt-3 pb-2 text-[11px] font-semibold tracking-wider text-zinc-400 uppercase">
                {t("harness.work.reader.outline")}
              </div>
              <div className="min-h-0 flex-1 space-y-0.5 overflow-y-auto px-2.5 pb-4">
                {headings.length === 0 ? (
                  <div className="px-1.5 py-2 text-[11.5px] text-zinc-400">
                    {t("harness.work.reader.noHeadings")}
                  </div>
                ) : (
                  headings.map((h, idx) => (
                    <button
                      key={h.id}
                      type="button"
                      onClick={() => scrollToHeading(idx)}
                      style={{ paddingLeft: `${(h.level - 1) * 10 + 8}px` }}
                      className={cn(
                        "block w-full truncate rounded-lg py-1 pr-2 text-left text-[11.5px] transition-colors cursor-pointer",
                        activeHeadingIdx === idx
                          ? "bg-blue-50/80 font-medium text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                          : "text-zinc-500 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/60 dark:hover:text-zinc-100",
                      )}
                      title={h.text}
                    >
                      {h.text}
                    </button>
                  ))
                )}
              </div>
            </aside>
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}
