import {
  Check,
  ChevronDown,
  ChevronRight,
  Columns2,
  Copy,
  FileDiff,
  FolderTree,
  Globe,
  Loader2,
  RefreshCw,
  Rows2,
  WrapText,
} from "lucide-react"
import type { SelectedLineRange } from "@pierre/diffs/react"
import { useEffect, useMemo, useRef, useState } from "react"
import { DiffCommentPopover } from "@/components/ai/DiffCommentPopover"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { OpenInAppMenu } from "@/components/ai/OpenInAppMenu"
import { PierreCodeSurface, PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { SelectionQuoteToolbar } from "@/components/ai/SelectionQuoteToolbar"
import { WorkspaceFileIcon, WorkspaceFolderIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"
import { SlotChainView, type SlotRenderProps, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ExternalAppTarget, FileTreeEntry } from "@/types"

export interface OpenFileTabItem {
  path: string
  basename: string
  content: string
  size: number
  truncated?: boolean
  loading?: boolean
  error?: string | null
  startLine?: number
  endLine?: number
  diffPatch?: string
  viewMode: "code" | "diff"
}

interface WorkspaceFileTabViewerProps {
  tab: OpenFileTabItem
  effectiveDiffPatch?: string
  workspaceName?: string
  dockWidth?: number
  treeEntries: FileTreeEntry[]
  expandedDirs: Record<string, FileTreeEntry[]>
  treeLoading: boolean
  onToggleDir: (dirPath: string) => void
  onRefreshTree: () => void
  onOpenFile: (path: string) => void
  onToggleViewMode: (next: "code" | "diff") => void
  onRefreshFile: () => void
  onCloseTab?: () => void
  onOpenInLivePreview?: (path: string) => void
  onOpenInApp?: (path: string, app: ExternalAppTarget, line?: number) => void
  onQuoteSelection?: (text: string) => void
  onSideQuestionSelection?: (text: string) => void
  slotRegistry?: UiSlotRegistry
  slotProps?: SlotRenderProps
  onDisablePlugin?: (pluginId: string) => void
}

export function WorkspaceFileTabViewer({
  tab,
  effectiveDiffPatch,
  workspaceName,
  dockWidth = 540,
  treeEntries,
  expandedDirs,
  treeLoading,
  onToggleDir,
  onRefreshTree,
  onOpenFile,
  onToggleViewMode,
  onRefreshFile,
  onCloseTab,
  onOpenInLivePreview,
  onOpenInApp,
  onQuoteSelection,
  onSideQuestionSelection,
  slotRegistry,
  slotProps,
  onDisablePlugin,
}: WorkspaceFileTabViewerProps) {
  const [wrap, setWrap] = useState(false)
  const [diffStyle, setDiffStyle] = useState<"unified" | "split">("unified")
  const [copied, setCopied] = useState(false)
  const [treeDrawerOpen, setTreeDrawerOpen] = useState(false)
  const [activeLineSelection, setActiveLineSelection] = useState<SelectedLineRange | null>(null)
  const codeScrollRef = useRef<HTMLDivElement | null>(null)
  const overlayTreeDrawer = dockWidth < 540
  const lineReviewEnabled = Boolean(onQuoteSelection || onSideQuestionSelection)

  useEffect(() => {
    if (treeDrawerOpen && treeEntries.length === 0) {
      onRefreshTree()
    }
  }, [treeDrawerOpen, treeEntries.length, onRefreshTree])

  const patch = effectiveDiffPatch || tab.diffPatch
  const hasDiff = Boolean(patch && patch.trim().length > 0)
  const isDiffView = tab.viewMode === "diff" && hasDiff
  const isMermaid = /\.(mmd|mermaid)$/i.test(tab.path)
  const isHtml = /\.(html?|xhtml)$/i.test(tab.path)

  useEffect(() => {
    setActiveLineSelection(null)
  }, [tab.path, isDiffView])

  // Smoothly scroll to `#Lstart-end` target line when opening/jumping to a line range
  useEffect(() => {
    if (!tab.startLine || isDiffView || isMermaid || tab.loading || !tab.content) return
    const timer = window.setTimeout(() => {
      const container = codeScrollRef.current
      if (!container) return
      const approxLineHeight = 20.5
      const top = Math.max(0, (tab.startLine! - 5) * approxLineHeight)
      container.scrollTo({ top, behavior: "smooth" })
    }, 120)
    return () => window.clearTimeout(timer)
  }, [tab.path, tab.startLine, tab.loading, tab.content, isDiffView, isMermaid])

  const breadcrumbSegments = useMemo(() => {
    const clean = tab.path.replace(/\\/g, "/").replace(/^\/+/, "")
    return clean.split("/").filter(Boolean)
  }, [tab.path])

  const selectedLines = useMemo(() => {
    if (!tab.startLine) return null
    return {
      start: tab.startLine,
      end: tab.endLine ?? tab.startLine,
    }
  }, [tab.startLine, tab.endLine])

  const handleCopy = () => {
    const payload = isDiffView && patch ? patch : tab.content
    void navigator.clipboard?.writeText(payload)
    setCopied(true)
    window.setTimeout(() => setCopied(false), 1500)
  }

  const normalizedActivePath = tab.path.replace(/\\/g, "/")

  const renderDrawerTree = (entries: FileTreeEntry[], depth = 0) => {
    return entries.map((entry) => {
      const isExpanded = Boolean(expandedDirs[entry.path])
      const isActive = !entry.isDir && entry.path.replace(/\\/g, "/") === normalizedActivePath
      // Compact single-child directory chain when already expanded (Antigravity Image 3 style)
      let displayLabel = entry.name
      let leafEntry = entry
      let leafExpanded = isExpanded
      if (entry.isDir && isExpanded) {
        let cur = entry
        const parts = [entry.name]
        while (true) {
          const kids = expandedDirs[cur.path]
          if (kids && kids.length === 1 && kids[0].isDir && expandedDirs[kids[0].path]) {
            cur = kids[0]
            parts.push(cur.name)
          } else {
            break
          }
        }
        if (parts.length > 1) {
          displayLabel = parts.join(" / ")
          leafEntry = cur
          leafExpanded = Boolean(expandedDirs[cur.path])
        }
      }
      return (
        <div key={entry.path}>
          <button
            type="button"
            onClick={() => {
              if (leafEntry.isDir) {
                onToggleDir(leafEntry.path)
              } else {
                onOpenFile(leafEntry.path)
                if (overlayTreeDrawer) setTreeDrawerOpen(false)
              }
            }}
            style={{ paddingLeft: `${8 + depth * 12}px` }}
            title={leafEntry.path}
            className={cn(
              "flex w-full items-center gap-1.5 rounded-md px-2 py-1 text-left text-[11.5px] transition-colors cursor-pointer",
              isActive
                ? "bg-zinc-200/75 font-medium text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                : "text-zinc-600 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:text-zinc-100 dark:text-zinc-300 dark:hover:bg-zinc-800/70",
            )}
          >
            {leafEntry.isDir ? (
              <>
                {leafExpanded ? (
                  <ChevronDown className="h-3 w-3 shrink-0 text-zinc-400" />
                ) : (
                  <ChevronRight className="h-3 w-3 shrink-0 text-zinc-400" />
                )}
                <WorkspaceFolderIcon folderName={leafEntry.name} className="h-3.5 w-3.5 shrink-0" />
              </>
            ) : (
              <>
                <span className="w-3 shrink-0" />
                <WorkspaceFileIcon fileName={leafEntry.name} className="h-3.5 w-3.5 shrink-0" />
              </>
            )}
            <span className="min-w-0 flex-1 truncate">{displayLabel}</span>
          </button>
          {leafEntry.isDir &&
            leafExpanded &&
            expandedDirs[leafEntry.path] &&
            renderDrawerTree(expandedDirs[leafEntry.path], depth + 1)}
        </div>
      )
    })
  }

  return (
    <div className="flex h-full min-h-0 flex-col bg-white dark:bg-[#0C0C0E]">
      {(onQuoteSelection || onSideQuestionSelection) && (
        <SelectionQuoteToolbar
          containerRef={codeScrollRef}
          formatSelection={(raw) => `[${tab.path}]\n${raw}`}
          onQuote={(text) => onQuoteSelection?.(text)}
          onSideQuestion={(text) => onSideQuestionSelection?.(text)}
        />
      )}
      {/* Breadcrumb + Action Toolbar (Antigravity Images 1-3 parity) */}
      <div className="flex shrink-0 items-center justify-between gap-2 border-b border-zinc-200/80 bg-[#FAFAFB] px-3 py-1.5 text-[11.5px] dark:border-zinc-800 dark:bg-[#161619]">
        {/* Breadcrumb Path */}
        <div
          title={tab.path}
          className="ai4j-scroll-fade-x flex min-w-0 flex-1 items-center gap-1 overflow-x-auto whitespace-nowrap pr-2 text-zinc-400 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        >
          {breadcrumbSegments.map((seg, idx) => {
            const isLast = idx === breadcrumbSegments.length - 1
            return (
              <span key={`${seg}-${idx}`} className="inline-flex shrink-0 items-center gap-1">
                {idx > 0 && <ChevronRight className="h-3 w-3 text-zinc-300 dark:text-zinc-600" />}
                {isLast ? (
                  <span className="inline-flex items-center gap-1 font-medium text-zinc-800 dark:text-zinc-100">
                    <WorkspaceFileIcon fileName={seg} className="h-3.5 w-3.5" />
                    <span>{seg}</span>
                    {tab.startLine && !isDiffView && (
                      <span className="font-mono text-[10.5px] font-normal text-blue-600 dark:text-blue-400">
                        #L{tab.startLine}
                        {tab.endLine && tab.endLine !== tab.startLine ? `-${tab.endLine}` : ""}
                      </span>
                    )}
                  </span>
                ) : (
                  <span>{seg}</span>
                )}
              </span>
            )
          })}
        </div>

        {/* Right Utility Actions */}
        <div className="flex shrink-0 items-center gap-1">
          {hasDiff && (
            <>
              <span className="hidden text-[10.5px] text-zinc-400 xl:inline">
                (all agent edits)
              </span>
              <button
                type="button"
                onClick={() => onToggleViewMode(isDiffView ? "code" : "diff")}
                title={isDiffView ? "切回完整源码视图" : "切换为 Agent 变更 Diff 视图"}
                className={cn(
                  "inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 text-[11px] font-medium transition-colors cursor-pointer",
                  isDiffView
                    ? "border-blue-200 bg-blue-50 text-blue-700 dark:border-blue-800 dark:bg-blue-500/16 dark:text-blue-300"
                    : "border-zinc-200/90 bg-white text-zinc-600 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800",
                )}
              >
                <FileDiff className="h-3 w-3" />
                <span>{isDiffView ? "Viewing Diff" : "Diff"}</span>
              </button>
              {isDiffView && (
                <button
                  type="button"
                  onClick={() => setDiffStyle((s) => (s === "unified" ? "split" : "unified"))}
                  title={diffStyle === "unified" ? "切换双栏对比" : "切换单栏对比"}
                  className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                >
                  {diffStyle === "unified" ? (
                    <Columns2 className="h-3.5 w-3.5" />
                  ) : (
                    <Rows2 className="h-3.5 w-3.5" />
                  )}
                </button>
              )}
            </>
          )}

          {onOpenInApp && (
            <OpenInAppMenu
              path={tab.path}
              line={tab.startLine}
              onOpenInApp={onOpenInApp}
            />
          )}

          {isHtml && onOpenInLivePreview && (
            <button
              type="button"
              onClick={() => onOpenInLivePreview(tab.path)}
              title="在实时预览中打开"
              className="rounded-md p-1 text-blue-500 transition-colors hover:bg-blue-50 hover:text-blue-700 dark:hover:text-blue-300 dark:hover:bg-blue-500/16 cursor-pointer"
            >
              <Globe className="h-3.5 w-3.5" />
            </button>
          )}

          {!isMermaid && (
            <button
              type="button"
              onClick={() => setWrap((v) => !v)}
              title={wrap ? "取消自动换行" : "切换自动换行"}
              className={cn(
                "rounded-md p-1 transition-colors cursor-pointer",
                wrap
                  ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
                  : "text-zinc-400 hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
              )}
            >
              <WrapText className="h-3.5 w-3.5" />
            </button>
          )}

          <button
            type="button"
            onClick={handleCopy}
            title={isDiffView ? "复制 Diff" : "复制源码"}
            className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            {copied ? (
              <Check className="h-3.5 w-3.5 text-emerald-500" />
            ) : (
              <Copy className="h-3.5 w-3.5" />
            )}
          </button>

          <button
            type="button"
            onClick={onRefreshFile}
            title="重新加载文件"
            className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            <RefreshCw className={cn("h-3.5 w-3.5", tab.loading && "animate-spin")} />
          </button>

          <button
            type="button"
            onClick={() => setTreeDrawerOpen((v) => !v)}
            title={treeDrawerOpen ? "收起工作区文件树" : "展开工作区文件树"}
            aria-pressed={treeDrawerOpen}
            className={cn(
              "rounded-md p-1 transition-colors cursor-pointer",
              treeDrawerOpen
                ? "bg-zinc-200/80 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                : "text-zinc-400 hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
            )}
          >
            <FolderTree className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>

      {/* Main Split Body: Code/Diff Surface + Optional Collapsible Right File Tree Drawer */}
      <div className="relative flex min-h-0 flex-1 overflow-hidden">
        <div ref={codeScrollRef} className="min-w-0 flex-1 overflow-auto">
          {tab.loading && !tab.content && !isDiffView ? (
            <div className="flex h-44 items-center justify-center gap-2 text-xs text-zinc-400">
              <Loader2 className="h-4 w-4 animate-spin" />
              <span>正在读取 {tab.basename}...</span>
            </div>
          ) : tab.error && !isDiffView ? (
            <div className="flex h-56 flex-col items-center justify-center gap-3 p-6 text-center">
              <div className="rounded-xl border border-zinc-200/85 bg-[#FAFAFB] px-5 py-4 dark:border-zinc-800 dark:bg-zinc-900/60">
                <div className="text-[13px] font-medium text-zinc-700 dark:text-zinc-200">
                  无法加载文件
                </div>
                <div className="mt-1 font-mono text-[11.5px] text-zinc-400">
                  {tab.error}
                </div>
                <div className="mt-3 flex items-center justify-center gap-2">
                  <button
                    type="button"
                    onClick={onRefreshFile}
                    className="inline-flex items-center gap-1 rounded-lg border border-zinc-200 bg-white px-2.5 py-1 text-[11.5px] text-zinc-700 hover:bg-zinc-50 dark:hover:bg-white/[0.07] dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-200 cursor-pointer"
                  >
                    <RefreshCw className="h-3 w-3" />
                    <span>重试</span>
                  </button>
                  {onCloseTab && (
                    <button
                      type="button"
                      onClick={onCloseTab}
                      className="inline-flex items-center gap-1 rounded-lg bg-zinc-900 px-2.5 py-1 text-[11.5px] font-medium text-white hover:bg-zinc-800 dark:bg-zinc-200 dark:text-zinc-950 dark:hover:bg-white cursor-pointer"
                    >
                      <span>关闭标签</span>
                    </button>
                  )}
                </div>
              </div>
            </div>
          ) : isDiffView && patch ? (
            <PierreDiffSurface
              patch={patch}
              fileName={tab.path}
              diffStyle={diffStyle}
              wrap={wrap}
              selectedLines={activeLineSelection}
              enableLineSelection={lineReviewEnabled}
              onLineSelectionEnd={setActiveLineSelection}
            />
          ) : isMermaid ? (
            <div className="p-3">
              <MermaidDiagramBlock source={tab.content} title={tab.basename} />
            </div>
          ) : slotRegistry ? (
            <SlotChainView
              registry={slotRegistry}
              slotId="file.preview"
              props={{
                ...(slotProps ?? {}),
                file: tab,
                path: tab.path,
                content: tab.content,
              }}
              onDisablePlugin={onDisablePlugin}
              fallback={
                <PierreCodeSurface
                  code={tab.content}
                  fileName={tab.path}
                  showLineNumbers
                  wrap={wrap}
                  selectedLines={activeLineSelection ?? selectedLines}
                  enableLineSelection={lineReviewEnabled}
                  onLineSelectionEnd={setActiveLineSelection}
                />
              }
            />
          ) : (
            <PierreCodeSurface
              code={tab.content}
              fileName={tab.path}
              showLineNumbers
              wrap={wrap}
              selectedLines={activeLineSelection ?? selectedLines}
              enableLineSelection={lineReviewEnabled}
              onLineSelectionEnd={setActiveLineSelection}
            />
          )}
        </div>

        {/* Collapsible Right Workspace File Tree Side-Drawer (floating overlay when dock < 540px, side-by-side when wide) */}
        {treeDrawerOpen && (
          <>
            {overlayTreeDrawer && (
              <div
                onClick={() => setTreeDrawerOpen(false)}
                className="absolute inset-0 z-10 bg-black/15 backdrop-blur-[1px]"
              />
            )}
            <div
              className={cn(
                "flex w-[220px] shrink-0 flex-col border-l border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800 dark:bg-[#111113]",
                overlayTreeDrawer && "absolute inset-y-0 right-0 z-20 shadow-xl",
              )}
            >
            <div className="flex items-center justify-between border-b border-zinc-200/70 px-2.5 py-1.5 text-[11.5px] font-medium text-zinc-600 dark:border-zinc-800 dark:text-zinc-300">
              <span className="truncate">{workspaceName || "Workspace"}</span>
              <button
                type="button"
                onClick={onRefreshTree}
                title="刷新目录"
                className="rounded p-0.5 text-zinc-400 hover:bg-zinc-200/70 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <RefreshCw className={cn("h-3 w-3", treeLoading && "animate-spin")} />
              </button>
            </div>
            <div className="ai4j-scroll-fade-b min-h-0 flex-1 overflow-y-auto p-1">
              {treeEntries.length === 0 ? (
                <div className="p-3 text-center text-[11px] text-zinc-400">
                  {treeLoading ? "加载目录..." : "暂无文件"}
                </div>
              ) : (
                renderDrawerTree(treeEntries)
              )}
            </div>
          </div>
          </>
        )}
      </div>

      {/* Line-Anchored Diff/Code Review Comment Popover */}
      {activeLineSelection && onQuoteSelection && !isMermaid && (
        <DiffCommentPopover
          filePath={tab.path}
          viewMode={isDiffView ? "diff" : "code"}
          selectedRange={activeLineSelection}
          content={tab.content}
          patch={patch}
          onSubmitToComposer={onQuoteSelection}
          onSubmitToSideQuestion={onSideQuestionSelection}
          onCancel={() => setActiveLineSelection(null)}
        />
      )}
    </div>
  )
}
