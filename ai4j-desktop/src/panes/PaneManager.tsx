import {
  BellDot, BookOpen, Bot, Brain, Columns2, FileCode, FileText, GitBranch,
  GitMerge, Maximize2, MessageSquare, Network, Puzzle, Settings, ShieldAlert, ShieldCheck, X,
} from "lucide-react"
import React, { useCallback } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import { usePaneLayout, usePaneState, type PaneStore } from "./paneStore"
import { isPrimaryNavPane, PRIMARY_CHAT_PANE_ID, type PaneDescriptor, type PaneKind, type PaneStreamPayload } from "./paneTypes"
import { SplitPaneLayout } from "./SplitPaneLayout"

export interface IsolatedPaneRenderContext {
  pane: PaneDescriptor
  payload: PaneStreamPayload
  isSplit: boolean
  onClose: () => void
  onToggleSplit: () => void
}

export interface PaneManagerProps {
  store: PaneStore
  primaryChatNode: React.ReactNode
  renderPane: (ctx: IsolatedPaneRenderContext) => React.ReactNode
  compact?: boolean
  className?: string
}

const PANE_ICON_MAP: Record<PaneKind, typeof MessageSquare> = {
  chat: MessageSquare,
  worker: Bot,
  diff: FileCode,
  deliverable: FileText,
  knowledge: BookOpen,
  fleet: ShieldCheck,
  "fleet-topology": Network,
  docsync: GitMerge,
  duty: ShieldAlert,
  "sandbox-plugin": Puzzle,
  settings: Settings,
  "needs-you": BellDot,
  memory: Brain,
  trajectory: GitBranch,
}

export function renderPaneIcon(kind: PaneKind, className = "h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]") {
  const Icon = PANE_ICON_MAP[kind] ?? FileText
  return <Icon className={className} />
}

export const PrimaryChatSlot = React.memo(function PrimaryChatSlot({
  visible,
  children,
}: {
  visible: boolean
  children: React.ReactNode
}) {
  return (
    <div
      data-testid="pane-primary-chat-slot"
      data-pane-visible={visible ? "true" : "false"}
      aria-hidden={!visible || undefined}
      inert={!visible || undefined}
      className={cn(
        "flex min-h-0 flex-1 flex-col overflow-hidden",
        !visible && "pointer-events-none invisible absolute inset-0",
      )}
    >
      {children}
    </div>
  )
})

/**
 * Isolated per-pane subscriber boundary: ONLY re-renders when `pane.id`'s own payload changes.
 * Sibling panes remain completely untouched during high-frequency streaming deltas.
 */
export const IsolatedPaneHost = React.memo(function IsolatedPaneHost({
  store,
  pane,
  isSplit,
  renderPane,
  className,
}: {
  store: PaneStore
  pane: PaneDescriptor
  isSplit: boolean
  renderPane: (ctx: IsolatedPaneRenderContext) => React.ReactNode
  className?: string
}) {
  const payload = usePaneState(store, pane.id)
  const onClose = useCallback(() => store.closePane(pane.id), [store, pane.id])
  const onToggleSplit = useCallback(() => store.toggleSplitPane(pane.id), [store, pane.id])
  return (
    <div
      data-testid={`pane-host-${pane.id}`}
      data-pane-revision={payload.revision}
      className={cn("flex min-h-0 flex-1 flex-col overflow-hidden", className)}
    >
      {renderPane({
        pane,
        payload,
        isSplit,
        onClose,
        onToggleSplit,
      })}
    </div>
  )
})

export const PaneManager = React.memo(function PaneManager({
  store,
  primaryChatNode,
  renderPane,
  compact = false,
  className,
}: PaneManagerProps) {
  const { t } = useTranslation()
  const layout = usePaneLayout(store)
  const activePane = layout.tabs.find((tab) => tab.id === layout.activePaneId) ?? layout.tabs[0]
  const activeIsPrimaryNav = isPrimaryNavPane(activePane)
  const rawSplitPane = !compact && !activeIsPrimaryNav && layout.splitPaneId && layout.splitPaneId !== PRIMARY_CHAT_PANE_ID
    ? (layout.tabs.find((tab) => tab.id === layout.splitPaneId) ?? null)
    : null
  const splitPane = rawSplitPane && !isPrimaryNavPane(rawSplitPane) ? rawSplitPane : null
  const isSplitMode = Boolean(splitPane && !compact)
  const secondaryTabs = layout.tabs.filter((tab) => tab.id !== PRIMARY_CHAT_PANE_ID && !isPrimaryNavPane(tab))
  const topBarTabs = layout.tabs.filter((tab) => tab.id === PRIMARY_CHAT_PANE_ID || !isPrimaryNavPane(tab))
  const showTopTabBar = !isSplitMode && !activeIsPrimaryNav && secondaryTabs.length > 0
  const primaryShowsChat = activePane.id === PRIMARY_CHAT_PANE_ID
  const canSplitCurrent = secondaryTabs.length > 0 && !compact

  const handleSplitRatioChange = useCallback((ratio: number) => store.setSplitRatio(ratio), [store])
  const handleResetSplitRatio = useCallback(() => store.resetSplitRatio(), [store])
  const handleExpandSecondary = useCallback(() => store.expandSplitToFull(), [store])
  const splitPaneId = splitPane?.id ?? null
  const handleCloseSecondary = useCallback(() => {
    if (splitPaneId) store.closePane(splitPaneId)
  }, [splitPaneId, store])

  const primaryContent = (
    <div className="relative flex min-h-0 flex-1 flex-col overflow-hidden">
      <PrimaryChatSlot visible={primaryShowsChat}>{primaryChatNode}</PrimaryChatSlot>
      {!primaryShowsChat && activePane && (
        <IsolatedPaneHost
          store={store}
          pane={activePane}
          isSplit={false}
          renderPane={renderPane}
          className="relative z-10 bg-[var(--ai4j-surface-0)]"
        />
      )}
    </div>
  )

  const secondaryHeader = isSplitMode && splitPane ? (
    <div
      data-testid="split-pane-header"
      className="flex h-9 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 px-2.5"
    >
      {secondaryTabs.length <= 1 ? (
        <div
          data-testid={`pane-tab-${splitPane.id}`}
          className="flex min-w-0 flex-1 items-center gap-1.5 pl-0.5 text-[13px] font-medium text-[var(--ai4j-text-primary)]"
        >
          {renderPaneIcon(splitPane.kind)}
          <span className="truncate">{splitPane.title}</span>
        </div>
      ) : (
        <div
          role="tablist"
          aria-label={t("panes.tabBarLabel")}
          className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]"
        >
          {secondaryTabs.map((tab) => {
            const isSelected = tab.id === splitPane.id
            return (
              <div
                key={tab.id}
                className={cn(
                  "group flex h-7 max-w-[180px] shrink-0 items-center gap-1 rounded-lg px-2 text-[13px] transition-colors",
                  isSelected
                    ? "bg-[var(--ai4j-surface-0)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs ring-1 ring-[var(--ai4j-border-subtle)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <button
                  type="button"
                  role="tab"
                  data-testid={`pane-tab-${tab.id}`}
                  aria-selected={isSelected}
                  onClick={() => {
                    if (!isSelected) store.toggleSplitPane(tab.id)
                  }}
                  className="flex min-w-0 flex-1 cursor-pointer items-center gap-1.5 text-left"
                >
                  {renderPaneIcon(tab.kind)}
                  <span className="truncate">{tab.title}</span>
                </button>
                {tab.closable && !isSelected && (
                  <button
                    type="button"
                    data-testid={`pane-tab-close-${tab.id}`}
                    aria-label={t("panes.closePane")}
                    onClick={(e) => {
                      e.stopPropagation()
                      store.closePane(tab.id)
                    }}
                    className="inline-flex h-4 w-4 shrink-0 cursor-pointer items-center justify-center rounded text-[var(--ai4j-text-dim)] opacity-70 hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] hover:opacity-100"
                  >
                    <X className="h-3 w-3" />
                  </button>
                )}
              </div>
            )
          })}
        </div>
      )}

      <div className="flex shrink-0 items-center gap-1">
        <button
          type="button"
          data-testid="split-pane-expand-btn"
          title={t("panes.expandFull")}
          aria-label={t("panes.expandFull")}
          onClick={handleExpandSecondary}
          className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
        >
          <Maximize2 className="h-3.5 w-3.5" />
        </button>
        {splitPane.closable && (
          <button
            type="button"
            data-testid="split-pane-close-btn"
            title={t("panes.closePane")}
            aria-label={t("panes.closePane")}
            onClick={handleCloseSecondary}
            className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        )}
      </div>
    </div>
  ) : null

  const secondaryContent = splitPane ? (
    <IsolatedPaneHost store={store} pane={splitPane} isSplit renderPane={renderPane} />
  ) : null

  return (
    <div data-testid="pane-manager" data-compact={compact ? "true" : "false"} className={cn("flex min-h-0 flex-1 flex-col overflow-hidden", className)}>
      {showTopTabBar && (
        <div
          data-testid="pane-manager-tabbar"
          role="tablist"
          aria-label={t("panes.tabBarLabel")}
          className="flex h-9 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 px-2.5"
        >
          <div className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]">
            {topBarTabs.map((tab) => {
              const isActive = tab.id === layout.activePaneId
              return (
                <div
                  key={tab.id}
                  className={cn(
                    "group flex h-7 max-w-[200px] shrink-0 items-center gap-1 rounded-lg px-2 text-[13px] transition-colors",
                    isActive
                      ? "bg-[var(--ai4j-surface-0)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs ring-1 ring-[var(--ai4j-border-subtle)]"
                      : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <button
                    type="button"
                    role="tab"
                    data-testid={`pane-tab-${tab.id}`}
                    aria-selected={isActive}
                    onClick={() => store.focusPane(tab.id, { forceFull: compact })}
                    className="flex min-w-0 flex-1 cursor-pointer items-center gap-1.5 text-left"
                  >
                    {renderPaneIcon(tab.kind)}
                    <span className="truncate">{tab.title}</span>
                  </button>
                  {tab.closable && (
                    <button
                      type="button"
                      data-testid={`pane-tab-close-${tab.id}`}
                      aria-label={t("panes.closePane")}
                      onClick={(e) => {
                        e.stopPropagation()
                        store.closePane(tab.id)
                      }}
                      className="inline-flex h-4 w-4 shrink-0 cursor-pointer items-center justify-center rounded text-[var(--ai4j-text-dim)] opacity-70 hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] hover:opacity-100"
                    >
                      <X className="h-3 w-3" />
                    </button>
                  )}
                </div>
              )
            })}
          </div>
          {canSplitCurrent && (
            <button
              type="button"
              data-testid="pane-toggle-split"
              title={t("panes.splitAlongsideChat")}
              aria-label={t("panes.splitAlongsideChat")}
              onClick={() => store.toggleSplitPane()}
              className="inline-flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
            >
              <Columns2 className="h-3.5 w-3.5" />
            </button>
          )}
        </div>
      )}

      <SplitPaneLayout
        primaryNode={primaryContent}
        secondaryPane={splitPane}
        secondaryHeader={secondaryHeader}
        secondaryNode={secondaryContent}
        splitRatio={layout.splitRatio}
        compact={compact}
        onSplitRatioChange={handleSplitRatioChange}
        onResetSplitRatio={handleResetSplitRatio}
      />
    </div>
  )
})
