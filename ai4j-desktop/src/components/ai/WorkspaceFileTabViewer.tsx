import {
  ArrowDown,
  ArrowUp,
  Check,
  ChevronRight,
  Columns2,
  Copy,
  FileDiff,
  Globe,
  Loader2,
  RefreshCw,
  Rows2,
  WrapText,
} from "lucide-react"
import type { SelectedLineRange } from "@pierre/diffs/react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { DiffCommentPopover } from "@/components/ai/DiffCommentPopover"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { OpenInAppMenu } from "@/components/ai/OpenInAppMenu"
import { PierreCodeSurface, PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { SelectionQuoteToolbar } from "@/components/ai/SelectionQuoteToolbar"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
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
  const { t } = useTranslation()
  const [wrap, setWrap] = useState(false)
  const [diffStyle, setDiffStyle] = useState<"unified" | "split">("unified")
  const [copied, setCopied] = useState(false)
  const [hunkIndex, setHunkIndex] = useState(0)
  const [activeLineSelection, setActiveLineSelection] = useState<SelectedLineRange | null>(null)
  const codeScrollRef = useRef<HTMLDivElement | null>(null)
  const lineReviewEnabled = Boolean(onQuoteSelection || onSideQuestionSelection)

  const patch = effectiveDiffPatch || tab.diffPatch
  const hasDiff = Boolean(patch && patch.trim().length > 0)
  const isDiffView = tab.viewMode === "diff" && hasDiff
  const isMermaid = /\.(mmd|mermaid)$/i.test(tab.path)
  const isHtml = /\.(html?|xhtml)$/i.test(tab.path)

  const hunkLineIndices = useMemo(() => {
    if (!patch) return [] as number[]
    const lines = patch.split("\n")
    const indices: number[] = []
    lines.forEach((line, idx) => {
      if (line.startsWith("@@")) indices.push(idx)
    })
    return indices
  }, [patch])

  useEffect(() => {
    setActiveLineSelection(null)
    setHunkIndex(0)
  }, [tab.path, isDiffView])

  const jumpToHunk = (delta: number) => {
    if (hunkLineIndices.length === 0) return
    const nextIdx = (hunkIndex + delta + hunkLineIndices.length) % hunkLineIndices.length
    setHunkIndex(nextIdx)
    const container = codeScrollRef.current
    if (!container) return
    const targetLine = hunkLineIndices[nextIdx]
    const totalLines = Math.max(1, (patch || "").split("\n").length)
    const ratio = targetLine / totalLines
    container.scrollTo({
      top: Math.max(0, ratio * container.scrollHeight - 40),
      behavior: "smooth",
    })
  }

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

  return (
    <div className="flex h-full min-h-0 flex-col bg-[var(--ai4j-surface-0)]">
      {(onQuoteSelection || onSideQuestionSelection) && (
        <SelectionQuoteToolbar
          containerRef={codeScrollRef}
          formatSelection={(raw) => `[${tab.path}]\n${raw}`}
          onQuote={(text) => onQuoteSelection?.(text)}
          onSideQuestion={(text) => onSideQuestionSelection?.(text)}
        />
      )}
      {/* Breadcrumb + Action Toolbar */}
      <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11.5px]">
        {/* Breadcrumb Path */}
        <div
          title={tab.path}
          className="ai4j-scroll-fade-x flex min-w-0 flex-1 items-center gap-1 overflow-x-auto whitespace-nowrap pr-2 text-[var(--ai4j-text-dim)] [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
        >
          {breadcrumbSegments.map((seg, idx) => {
            const isLast = idx === breadcrumbSegments.length - 1
            return (
              <span key={`${seg}-${idx}`} className="inline-flex shrink-0 items-center gap-1">
                {idx > 0 && <ChevronRight className="h-3 w-3 text-[var(--ai4j-border-strong)]" />}
                {isLast ? (
                  <span className="inline-flex items-center gap-1 font-medium text-[var(--ai4j-text-primary)]">
                    <WorkspaceFileIcon fileName={seg} className="h-3.5 w-3.5" />
                    <span>{seg}</span>
                    {tab.startLine && !isDiffView && (
                      <span className="font-mono text-[10.5px] font-normal text-[var(--ai4j-accent)]">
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
              <span className="hidden text-[10.5px] text-[var(--ai4j-text-dim)] xl:inline">
                {t("dockModern.allAgentEdits")}
              </span>
              {isDiffView && hunkLineIndices.length > 1 && (
                <span className="inline-flex items-center gap-0.5 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-0.5 py-0.5">
                  <button
                    type="button"
                    onClick={() => jumpToHunk(-1)}
                    title={t("dockModern.prevHunk")}
                    aria-label={t("dockModern.prevHunk")}
                    className="rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <ArrowUp className="h-3 w-3" />
                  </button>
                  <span className="px-1 font-mono text-[10px] tabular-nums text-[var(--ai4j-text-dim)]">
                    {hunkIndex + 1}/{hunkLineIndices.length}
                  </span>
                  <button
                    type="button"
                    onClick={() => jumpToHunk(1)}
                    title={t("dockModern.nextHunk")}
                    aria-label={t("dockModern.nextHunk")}
                    className="rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <ArrowDown className="h-3 w-3" />
                  </button>
                </span>
              )}
              <button
                type="button"
                onClick={() => onToggleViewMode(isDiffView ? "code" : "diff")}
                title={isDiffView ? t("dockModern.openSource") : t("dockModern.openDiff")}
                className={cn(
                  "inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 text-[11px] font-medium transition-colors cursor-pointer",
                  isDiffView
                    ? "border-[var(--ai4j-accent)]/40 bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <FileDiff className="h-3 w-3" />
                <span>{isDiffView ? t("dockModern.viewingDiff") : "Diff"}</span>
              </button>
              {isDiffView && (
                <button
                  type="button"
                  onClick={() => setDiffStyle((s) => (s === "unified" ? "split" : "unified"))}
                  title={diffStyle === "unified" ? "Split diff" : "Unified diff"}
                  className="rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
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
              title={t("chatModern.previewHtml")}
              className="rounded-md p-1 text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
            >
              <Globe className="h-3.5 w-3.5" />
            </button>
          )}

          {!isMermaid && (
            <button
              type="button"
              onClick={() => setWrap((v) => !v)}
              title="Toggle word wrap"
              className={cn(
                "rounded-md p-1 transition-colors cursor-pointer",
                wrap
                  ? "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <WrapText className="h-3.5 w-3.5" />
            </button>
          )}

          <button
            type="button"
            onClick={handleCopy}
            title={copied ? t("chatModern.copied") : t("chatModern.copyFullText")}
            className="rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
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
            title="Reload file"
            className="rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <RefreshCw className={cn("h-3.5 w-3.5", tab.loading && "animate-spin")} />
          </button>
        </div>
      </div>

      {/* Main Code/Diff Surface */}
      <div className="relative flex min-h-0 flex-1 overflow-hidden">
        <div ref={codeScrollRef} className="min-w-0 flex-1 overflow-auto">
          {tab.loading && !tab.content && !isDiffView ? (
            <div className="flex h-44 items-center justify-center gap-2 text-xs text-[var(--ai4j-text-muted)]">
              <Loader2 className="h-4 w-4 animate-spin" />
              <span>{tab.basename}…</span>
            </div>
          ) : tab.error && !isDiffView ? (
            <div className="flex h-56 flex-col items-center justify-center gap-3 p-6 text-center">
              <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-4">
                <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                  Unable to load file
                </div>
                <div className="mt-1 font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {tab.error}
                </div>
                <div className="mt-3 flex items-center justify-center gap-2">
                  <button
                    type="button"
                    onClick={onRefreshFile}
                    className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
                  >
                    <RefreshCw className="h-3 w-3" />
                    <span>Retry</span>
                  </button>
                  {onCloseTab && (
                    <button
                      type="button"
                      onClick={onCloseTab}
                      className="inline-flex items-center gap-1 rounded-lg bg-[var(--ai4j-accent)] px-2.5 py-1 text-[11.5px] font-medium text-[var(--ai4j-accent-fg)] hover:opacity-90 cursor-pointer"
                    >
                      <span>Close</span>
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
