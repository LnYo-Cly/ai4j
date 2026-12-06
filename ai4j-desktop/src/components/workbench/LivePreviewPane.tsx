import {
  AlertCircle,
  Crosshair,
  ExternalLink,
  FileCode2,
  Globe,
  Monitor,
  RefreshCw,
  Smartphone,
  Tablet,
  X,
} from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { openExternalUrl } from "@/lib/externalLinks"
import {
  attachSameOriginElementInspector,
  formatInspectedElementQuote,
  isLikelyCrossOriginUrl,
  probeIframeSameOrigin,
} from "@/lib/previewElementInspector"
import { cn } from "@/lib/utils"
import type { DeliverableItem } from "@/types"

export interface ResolvedLivePreviewSource {
  src: string
  displayLabel: string
  isWorkspaceFile: boolean
}

export interface LivePreviewPaneProps {
  previewInput: string
  previewTarget: string
  previewViewport: "auto" | 1280 | 860 | 390
  previewNonce: number
  livePreviewResolved: ResolvedLivePreviewSource | null
  htmlDeliverables: DeliverableItem[]
  onPreviewInputChange: (val: string) => void
  onClearPreview: () => void
  onOpenInLivePreview: (target: string) => void
  onRefreshPreview: () => void
  onViewportChange: (vp: "auto" | 1280 | 860 | 390) => void
  onInspectElementToComposer?: (formattedQuote: string) => void
}

/**
 * RightDock Live Preview pane with viewport presets and same-origin DOM element inspector.
 * Cross-origin pages degrade gracefully with an inline SOP notice and zero uncaught errors.
 */
export function LivePreviewPane({
  previewInput,
  previewTarget,
  previewViewport,
  previewNonce,
  livePreviewResolved,
  htmlDeliverables,
  onPreviewInputChange,
  onClearPreview,
  onOpenInLivePreview,
  onRefreshPreview,
  onViewportChange,
  onInspectElementToComposer,
}: LivePreviewPaneProps) {
  const { t } = useTranslation()
  const iframeRef = useRef<HTMLIFrameElement | null>(null)
  const cleanupInspectorRef = useRef<(() => void) | null>(null)
  const [inspectActive, setInspectActive] = useState(false)
  const [inspectNotice, setInspectNotice] = useState<"cross_origin" | "not_ready" | null>(null)

  const stopInspector = useCallback(() => {
    cleanupInspectorRef.current?.()
    cleanupInspectorRef.current = null
    setInspectActive(false)
  }, [])

  // Reset inspector cleanly whenever preview target reloads or unmounts
  useEffect(() => {
    stopInspector()
    setInspectNotice(null)
    return () => {
      cleanupInspectorRef.current?.()
      cleanupInspectorRef.current = null
    }
  }, [livePreviewResolved?.src, previewNonce, stopInspector])

  const handleToggleInspect = useCallback(() => {
    if (inspectActive) {
      stopInspector()
      return
    }
    if (!livePreviewResolved) return

    const hostOrigin = typeof window !== "undefined" ? window.location.origin : ""
    const likelyCrossOrigin =
      hostOrigin && isLikelyCrossOriginUrl(livePreviewResolved.src, hostOrigin)
    const probe = probeIframeSameOrigin(iframeRef.current)

    if (!probe.accessible) {
      setInspectActive(false)
      setInspectNotice(likelyCrossOrigin ? "cross_origin" : probe.reason ?? "cross_origin")
      return
    }

    setInspectNotice(null)
    setInspectActive(true)
    cleanupInspectorRef.current = attachSameOriginElementInspector(iframeRef.current, {
      onPick: (snapshot) => {
        cleanupInspectorRef.current = null
        setInspectActive(false)
        setInspectNotice(null)
        onInspectElementToComposer?.(formatInspectedElementQuote(snapshot))
      },
      onCancel: () => {
        cleanupInspectorRef.current = null
        setInspectActive(false)
      },
      onBlocked: (reason) => {
        cleanupInspectorRef.current = null
        setInspectActive(false)
        setInspectNotice(reason)
      },
    })
  }, [inspectActive, livePreviewResolved, onInspectElementToComposer, stopInspector])

  return (
    <div className="flex h-full flex-col">
      {/* Address / Source Toolbar */}
      <div className="space-y-1.5 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-2">
        <form
          onSubmit={(e) => {
            e.preventDefault()
            onOpenInLivePreview(previewInput)
          }}
          className="flex items-center gap-1"
        >
          <div className="relative flex min-w-0 flex-1 items-center">
            <Globe className="pointer-events-none absolute left-2 h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
            <input
              type="text"
              value={previewInput}
              onChange={(e) => onPreviewInputChange(e.target.value)}
              placeholder={t("rightDock.preview.urlPlaceholder")}
              className="h-7 w-full rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] pr-6 pl-7 font-mono text-[11px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
            />
            {previewInput && (
              <button
                type="button"
                onClick={onClearPreview}
                title={t("rightDock.preview.clearUrl")}
                aria-label={t("rightDock.preview.clearUrl")}
                className="absolute right-1.5 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <X className="h-3 w-3" />
              </button>
            )}
          </div>
          <button
            type="button"
            disabled={!livePreviewResolved}
            onClick={() => {
              if (previewInput.trim() && previewInput.trim() !== previewTarget) {
                onOpenInLivePreview(previewInput)
              } else {
                onRefreshPreview()
              }
            }}
            title={t("rightDock.preview.refreshPreview")}
            aria-label={t("rightDock.preview.refreshPreview")}
            className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
          >
            <RefreshCw className="h-3.5 w-3.5" />
          </button>
          {livePreviewResolved ? (
            <a
              href={livePreviewResolved.src}
              target="_blank"
              rel="noopener noreferrer"
              onClick={(e) => {
                e.preventDefault()
                void openExternalUrl(livePreviewResolved.src)
              }}
              title={t("rightDock.preview.openInNewWindow")}
              aria-label={t("rightDock.preview.openInNewWindow")}
              className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
            >
              <ExternalLink className="h-3.5 w-3.5" />
            </a>
          ) : (
            <span
              title={t("rightDock.preview.openInNewWindow")}
              className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-dim)] opacity-50"
            >
              <ExternalLink className="h-3.5 w-3.5" />
            </span>
          )}
        </form>

        {/* Viewport Width Switcher + Element Inspector Toggle */}
        <div className="flex items-center justify-between gap-2">
          <div className="inline-flex items-center gap-0.5 rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
            {(
              [
                {
                  id: "auto",
                  label: t("rightDock.preview.viewportAuto"),
                  title: t("rightDock.preview.viewportAutoTitle"),
                  icon: null,
                },
                {
                  id: 1280,
                  label: "1280",
                  title: t("rightDock.preview.viewportDesktopTitle"),
                  icon: <Monitor className="h-3 w-3" />,
                },
                {
                  id: 860,
                  label: "860",
                  title: t("rightDock.preview.viewportTabletTitle"),
                  icon: <Tablet className="h-3 w-3" />,
                },
                {
                  id: 390,
                  label: "390",
                  title: t("rightDock.preview.viewportMobileTitle"),
                  icon: <Smartphone className="h-3 w-3" />,
                },
              ] as const
            ).map((vp) => {
              const active = previewViewport === vp.id
              return (
                <button
                  key={String(vp.id)}
                  type="button"
                  title={vp.title}
                  onClick={() => onViewportChange(vp.id)}
                  className={cn(
                    "inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                    active
                      ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs"
                      : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  {vp.icon}
                  <span>{vp.label}</span>
                </button>
              )
            })}
          </div>

          <div className="flex min-w-0 items-center gap-1.5">
            {livePreviewResolved && onInspectElementToComposer && (
              <button
                type="button"
                data-preview-inspect-btn="1"
                aria-pressed={inspectActive}
                onClick={handleToggleInspect}
                title={t("previewInspector.inspectTooltip")}
                className={cn(
                  "inline-flex shrink-0 items-center gap-1 rounded-md border px-2 py-0.5 text-[10.5px] font-medium transition-colors cursor-pointer",
                  inspectActive
                    ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <Crosshair className="h-3 w-3" />
                <span>
                  {inspectActive
                    ? t("previewInspector.inspectActive")
                    : t("previewInspector.inspectButton")}
                </span>
              </button>
            )}
            {livePreviewResolved && (
              <span className="hidden truncate font-mono text-[10px] text-[var(--ai4j-text-dim)] xl:inline">
                {livePreviewResolved.isWorkspaceFile
                  ? t("rightDock.preview.sourceWorkspaceHtml")
                  : t("rightDock.preview.sourceLiveServer")}
              </span>
            )}
          </div>
        </div>

        {/* Active Inspector Hint */}
        {inspectActive && (
          <div className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-2.5 py-1 text-[11px] text-[var(--ai4j-accent)]">
            <span className="truncate">{t("previewInspector.activeHint")}</span>
            <button
              type="button"
              onClick={stopInspector}
              className="shrink-0 rounded px-1 text-[10.5px] font-medium hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
            >
              Esc
            </button>
          </div>
        )}

        {/* Safe Cross-Origin / Not-Ready Degradation Banner */}
        {inspectNotice && (
          <div
            data-preview-inspect-notice={inspectNotice}
            className="flex items-start gap-2 rounded-lg border border-amber-500/35 bg-amber-500/12 px-2.5 py-1.5 text-[11px] text-amber-800 dark:text-amber-200"
          >
            <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" />
            <div className="min-w-0 flex-1 leading-relaxed">
              {inspectNotice === "cross_origin" ? (
                <>
                  <span className="font-medium">{t("previewInspector.crossOriginTitle")}：</span>
                  <span>{t("previewInspector.crossOriginHint")}</span>
                </>
              ) : (
                <span>{t("previewInspector.notReadyHint")}</span>
              )}
            </div>
            <button
              type="button"
              onClick={() => setInspectNotice(null)}
              aria-label={t("rightDock.preview.clearUrl")}
              className="shrink-0 rounded p-0.5 text-amber-600/80 hover:bg-amber-500/20 dark:text-amber-300 cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          </div>
        )}
      </div>

      {/* Frame Viewport Body or Quick-Fill Empty State */}
      {livePreviewResolved ? (
        <div className="flex min-h-0 flex-1 flex-col overflow-auto bg-[var(--ai4j-surface-2)]">
          {previewViewport !== "auto" && (
            <div className="flex shrink-0 items-center justify-center border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] py-1 text-[10.5px] text-[var(--ai4j-text-muted)]">
              <span className="rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 font-mono text-[10px]">
                {previewViewport}px ·{" "}
                {previewViewport === 1280
                  ? t("rightDock.preview.viewportDesktop")
                  : previewViewport === 860
                    ? t("rightDock.preview.viewportTablet")
                    : t("rightDock.preview.viewportMobile")}
              </span>
            </div>
          )}
          <div
            className={cn(
              "flex min-h-0 flex-1",
              previewViewport === "auto"
                ? "w-full"
                : "items-stretch justify-start overflow-x-auto p-3",
            )}
          >
            <div
              style={
                previewViewport === "auto"
                  ? { width: "100%" }
                  : { width: `${previewViewport}px`, minWidth: `${previewViewport}px` }
              }
              className={cn(
                "flex h-full flex-col bg-[var(--ai4j-surface-0)]",
                previewViewport !== "auto" &&
                  "mx-auto overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] shadow-md",
              )}
            >
              <iframe
                ref={iframeRef}
                key={`${livePreviewResolved.src}#${previewNonce}`}
                src={livePreviewResolved.src}
                title={t("rightDock.preview.iframeTitle", { label: livePreviewResolved.displayLabel })}
                sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-modals allow-downloads"
                className="h-full min-h-[420px] w-full flex-1 border-0 bg-white"
              />
            </div>
          </div>
        </div>
      ) : (
        <div className="flex flex-1 flex-col items-center justify-center gap-4 overflow-y-auto bg-[var(--ai4j-surface-0)] p-5 text-center">
          <div className="flex h-10 w-10 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-accent)]">
            <Globe className="h-5 w-5" />
          </div>
          <div className="space-y-1">
            <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
              {t("rightDock.preview.emptyTitle")}
            </div>
            <p className="max-w-[280px] text-[11.5px] leading-relaxed text-[var(--ai4j-text-dim)]">
              {t("rightDock.preview.emptyDescPrefix")}
              <code className="font-mono">.html</code>
              {t("rightDock.preview.emptyDescSuffix")}
            </p>
          </div>

          {/* Common Local Dev Server Pills */}
          <div className="w-full max-w-[320px] space-y-2 text-left">
            <div className="text-[10.5px] font-medium text-[var(--ai4j-text-dim)]">
              {t("rightDock.preview.commonPorts")}
            </div>
            <div className="flex flex-wrap gap-1.5">
              {["http://127.0.0.1:3000", "http://127.0.0.1:5173", "http://127.0.0.1:8080"].map((url) => (
                <button
                  key={url}
                  type="button"
                  onClick={() => onOpenInLivePreview(url)}
                  className="inline-flex items-center gap-1 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 font-mono text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent)] cursor-pointer"
                >
                  <Globe className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                  <span>{url}</span>
                </button>
              ))}
            </div>
          </div>

          {/* 1-Click HTML Deliverables */}
          {htmlDeliverables.length > 0 && (
            <div className="w-full max-w-[320px] space-y-2 text-left">
              <div className="text-[10.5px] font-medium text-[var(--ai4j-text-dim)]">
                {t("rightDock.preview.sessionHtmlDeliverables")}
              </div>
              <div className="flex flex-wrap gap-1.5">
                {htmlDeliverables.map((d) => (
                  <button
                    key={d.id}
                    type="button"
                    onClick={() => d.path && onOpenInLivePreview(d.path)}
                    title={d.path}
                    className="inline-flex max-w-full items-center gap-1.5 rounded-full border border-[var(--ai4j-accent)]/35 bg-[var(--ai4j-accent-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ai4j-accent)] transition-colors hover:opacity-85 cursor-pointer"
                  >
                    <FileCode2 className="h-3 w-3 shrink-0" />
                    <span className="truncate">{d.title}</span>
                  </button>
                ))}
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  )
}
