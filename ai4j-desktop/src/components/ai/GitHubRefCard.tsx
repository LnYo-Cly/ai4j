import * as PopoverPrimitive from "@radix-ui/react-popover"
import {
  CheckCircle2,
  CircleDot,
  ExternalLink,
  GitMerge,
  GitPullRequest,
  GitPullRequestClosed,
  GitPullRequestDraft,
} from "lucide-react"
import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import {
  fetchGitHubRefPreview,
  fetchGitHubWorkspaceContext,
  getCachedGitHubRefPreview,
} from "@/api/githubPreview"
import { openExternalUrl } from "@/lib/externalLinks"
import {
  formatGitHubPillLabel,
  type GitHubRefDescriptor,
  type GitHubRefKind,
  type GitHubRefPreview,
  type GitHubRefState,
  type GitHubWorkspaceRepo,
} from "@/lib/githubRefs"
import { cn } from "@/lib/utils"

interface GitHubPreviewContextValue {
  defaultRepo: GitHubWorkspaceRepo | null
  getCached: (ref: GitHubRefDescriptor) => GitHubRefPreview | null
  loadPreview: (ref: GitHubRefDescriptor, eager?: boolean) => Promise<GitHubRefPreview | null>
}

const DEFAULT_CONTEXT: GitHubPreviewContextValue = {
  defaultRepo: null,
  getCached: () => null,
  loadPreview: async () => null,
}

const GitHubPreviewContext = createContext<GitHubPreviewContextValue>(DEFAULT_CONTEXT)

export function useGitHubPreviewContext(): GitHubPreviewContextValue {
  return useContext(GitHubPreviewContext)
}

export function GitHubPreviewProvider({
  client,
  workspace,
  defaultRepoOverride,
  children,
}: {
  client: DesktopDaemonClient | null
  workspace?: string | null
  defaultRepoOverride?: GitHubWorkspaceRepo | null
  children: React.ReactNode
}) {
  const [detectedRepo, setDetectedRepo] = useState<GitHubWorkspaceRepo | null>(defaultRepoOverride ?? null)

  useEffect(() => {
    if (defaultRepoOverride !== undefined) {
      setDetectedRepo(defaultRepoOverride)
      return
    }
    if (!client) {
      setDetectedRepo(null)
      return
    }
    let cancelled = false
    void fetchGitHubWorkspaceContext(client, workspace).then((repo) => {
      if (!cancelled) {
        setDetectedRepo(repo)
      }
    })
    return () => {
      cancelled = true
    }
  }, [client, workspace, defaultRepoOverride])

  const getCached = useCallback(
    (ref: GitHubRefDescriptor) => getCachedGitHubRefPreview(client, ref),
    [client],
  )

  const loadPreview = useCallback(
    (ref: GitHubRefDescriptor, eager = false) => {
      if (!client) return Promise.resolve(null)
      return fetchGitHubRefPreview(client, ref, { eager })
    },
    [client],
  )

  const value = useMemo<GitHubPreviewContextValue>(
    () => ({
      defaultRepo: defaultRepoOverride !== undefined ? defaultRepoOverride : detectedRepo,
      getCached,
      loadPreview,
    }),
    [defaultRepoOverride, detectedRepo, getCached, loadPreview],
  )

  return <GitHubPreviewContext.Provider value={value}>{children}</GitHubPreviewContext.Provider>
}

function GitHubMark({ className }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 16 16"
      fill="currentColor"
      aria-hidden="true"
      className={cn("h-4 w-4 shrink-0", className)}
    >
      <path d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38 0-.19-.01-.82-.01-1.49-2.01.37-2.53-.49-2.69-.94-.09-.23-.48-.94-.82-1.13-.28-.15-.68-.52-.01-.53.63-.01 1.08.58 1.23.82.72 1.21 1.87.87 2.33.66.07-.52.28-.87.51-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82.64-.18 1.32-.27 2-.27.68 0 1.36.09 2 .27 1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48 0 1.07-.01 1.93-.01 2.2 0 .21.15.46.55.38A8.013 8.013 0 0 0 16 8c0-4.42-3.58-8-8-8z" />
    </svg>
  )
}

function GitHubStateIcon({
  kind,
  state,
  className,
}: {
  kind: GitHubRefKind
  state?: GitHubRefState
  className?: string
}) {
  if (kind === "issue") {
    if (state === "closed") {
      return <CheckCircle2 className={cn("h-3.5 w-3.5 shrink-0 text-violet-600 dark:text-violet-400", className)} />
    }
    return <CircleDot className={cn("h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400", className)} />
  }
  if (state === "merged") {
    return <GitMerge className={cn("h-3.5 w-3.5 shrink-0 text-violet-600 dark:text-violet-400", className)} />
  }
  if (state === "closed") {
    return <GitPullRequestClosed className={cn("h-3.5 w-3.5 shrink-0 text-rose-600 dark:text-rose-400", className)} />
  }
  if (state === "draft") {
    return <GitPullRequestDraft className={cn("h-3.5 w-3.5 shrink-0 text-zinc-500 dark:text-zinc-400", className)} />
  }
  return <GitPullRequest className={cn("h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400", className)} />
}

const STATE_BADGE_CONFIG: Record<GitHubRefState, { label: string; className: string }> = {
  open: {
    label: "Open",
    className:
      "border-emerald-200/85 bg-emerald-50 text-emerald-700 dark:border-emerald-500/30 dark:bg-emerald-500/15 dark:text-emerald-300",
  },
  merged: {
    label: "Merged",
    className:
      "border-violet-200/85 bg-violet-50 text-violet-700 dark:border-violet-500/30 dark:bg-violet-500/15 dark:text-violet-300",
  },
  closed: {
    label: "Closed",
    className:
      "border-rose-200/85 bg-rose-50 text-rose-700 dark:border-rose-500/30 dark:bg-rose-500/15 dark:text-rose-300",
  },
  draft: {
    label: "Draft",
    className:
      "border-zinc-200/90 bg-zinc-100 text-zinc-600 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300",
  },
}

/**
 * Pure presentational body for the floating GitHub PR/Issue hover card.
 * Exported separately for deterministic unit & visual tests.
 */
export function GitHubRefHoverCardBody({
  reference,
  preview,
  loading,
}: {
  reference: GitHubRefDescriptor
  preview: GitHubRefPreview | null
  loading: boolean
}) {
  const targetUrl = preview?.url || reference.url
  const stateMeta = preview?.found && preview.state ? STATE_BADGE_CONFIG[preview.state] : null
  const showBranch = Boolean(preview?.found && preview.kind === "pull" && (preview.headRef || preview.baseRef))
  const branchText = showBranch
    ? preview?.headRef && preview?.baseRef
      ? `${preview.headRef} → ${preview.baseRef}`
      : preview?.headRef || preview?.baseRef || ""
    : ""

  const fallbackNote =
    preview?.error === "rate_limited"
      ? "GitHub API 请求频率受限，点击在浏览器打开"
      : preview?.error === "not_found"
        ? "未获取到详情（可能为私有仓库或编号不存在），点击在 GitHub 查看"
        : "点击在 GitHub 中查看完整详情"

  return (
    <div className="w-full text-left">
      {/* Header Row: GitHub mark + owner/repo#number + status badge */}
      <div className="flex items-center gap-2">
        <GitHubMark className="h-4 w-4 shrink-0 text-zinc-900 dark:text-zinc-100" />
        <a
          href={targetUrl}
          target="_blank"
          rel="noopener noreferrer"
          onClick={(e) => {
            e.preventDefault()
            void openExternalUrl(targetUrl)
          }}
          className="min-w-0 truncate text-[12.5px] font-medium text-blue-600 no-underline hover:underline dark:text-blue-400"
        >
          {reference.fullName}#{reference.number}
        </a>
        {stateMeta && (
          <span
            className={cn(
              "inline-flex shrink-0 items-center rounded-full border px-2 py-[1px] text-[11px] font-medium leading-[1.35]",
              stateMeta.className,
            )}
          >
            {stateMeta.label}
          </span>
        )}
      </div>

      {/* Loading Skeleton */}
      {loading && !preview && (
        <div className="mt-2.5 space-y-2" aria-busy="true">
          <div className="h-4 w-5/6 animate-pulse rounded bg-zinc-200/80 dark:bg-zinc-800" />
          <div className="h-3 w-2/3 animate-pulse rounded bg-zinc-100 dark:bg-zinc-800/70" />
          <div className="h-3 w-1/2 animate-pulse rounded bg-zinc-100 dark:bg-zinc-800/70" />
          <div className="mt-2 h-9 w-full animate-pulse rounded bg-zinc-100/90 dark:bg-zinc-800/50" />
        </div>
      )}

      {/* Resolved PR / Issue Details */}
      {preview?.found && (
        <>
          <a
            href={targetUrl}
            target="_blank"
            rel="noopener noreferrer"
            onClick={(e) => {
              e.preventDefault()
              void openExternalUrl(targetUrl)
            }}
            className="mt-2 block line-clamp-2 text-[14px] font-semibold leading-[1.36] text-zinc-900 no-underline transition-colors hover:text-blue-600 dark:text-zinc-100 dark:hover:text-blue-400"
          >
            {preview.title || `${reference.fullName}#${reference.number}`}
          </a>

          {(showBranch || preview.author) && (
            <div className="mt-2.5 grid grid-cols-[52px_minmax(0,1fr)] items-baseline gap-x-2 gap-y-1 text-[12px]">
              {showBranch && (
                <>
                  <span className="text-zinc-500 dark:text-zinc-400">Branch</span>
                  <span
                    className="truncate font-mono text-[11.5px] text-zinc-800 dark:text-zinc-200"
                    title={branchText}
                  >
                    {branchText}
                  </span>
                </>
              )}
              {preview.author && (
                <>
                  <span className="text-zinc-500 dark:text-zinc-400">Author</span>
                  <span className="truncate text-zinc-800 dark:text-zinc-200">@{preview.author}</span>
                </>
              )}
            </div>
          )}

          {preview.bodyPreview && (
            <p className="mt-2.5 line-clamp-3 border-t border-zinc-100 pt-2.5 text-[12px] leading-[1.55] text-zinc-500 dark:border-white/[0.06] dark:text-zinc-400">
              {preview.bodyPreview}
            </p>
          )}
        </>
      )}

      {/* Offline / Unavailable / Fallback View */}
      {!loading && (!preview || !preview.found) && (
        <a
          href={targetUrl}
          target="_blank"
          rel="noopener noreferrer"
          onClick={(e) => {
            e.preventDefault()
            void openExternalUrl(targetUrl)
          }}
          className="mt-2.5 flex items-center justify-between gap-2 rounded-lg border border-zinc-200/80 bg-zinc-50/90 px-2.5 py-2 text-[12px] text-zinc-600 no-underline transition-colors hover:border-blue-300/80 hover:bg-blue-50/50 hover:text-blue-700 dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300 dark:hover:border-blue-800 dark:hover:bg-blue-500/10 dark:hover:text-blue-300"
        >
          <span className="min-w-0 truncate">{fallbackNote}</span>
          <ExternalLink className="h-3.5 w-3.5 shrink-0 opacity-75" />
        </a>
      )}
    </div>
  )
}

export function GitHubRefPill({
  reference,
  label,
  initialPreview,
}: {
  reference: GitHubRefDescriptor
  label?: string
  initialPreview?: GitHubRefPreview | null
}) {
  const ctx = useGitHubPreviewContext()
  const [open, setOpen] = useState(false)
  const [preview, setPreview] = useState<GitHubRefPreview | null>(
    () => initialPreview ?? ctx.getCached(reference),
  )
  const [loading, setLoading] = useState(false)
  const openTimerRef = useRef<number | null>(null)
  const closeTimerRef = useRef<number | null>(null)

  const refKey = `${reference.owner}/${reference.repo}#${reference.number}:${reference.kind}`

  useEffect(() => {
    if (initialPreview) {
      setPreview(initialPreview)
      return
    }
    const cached = ctx.getCached(reference)
    if (cached) {
      setPreview(cached)
      return
    }
    let cancelled = false
    void ctx.loadPreview(reference, true).then((res) => {
      if (!cancelled && res) {
        setPreview(res)
      }
    })
    return () => {
      cancelled = true
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refKey, initialPreview, ctx.loadPreview, ctx.getCached])

  useEffect(() => {
    return () => {
      if (openTimerRef.current !== null) window.clearTimeout(openTimerRef.current)
      if (closeTimerRef.current !== null) window.clearTimeout(closeTimerRef.current)
    }
  }, [])

  const ensureLoaded = useCallback(() => {
    if (preview) return
    const cached = ctx.getCached(reference)
    if (cached) {
      setPreview(cached)
      return
    }
    setLoading(true)
    void ctx
      .loadPreview(reference, false)
      .then((res) => {
        if (res) setPreview(res)
      })
      .finally(() => setLoading(false))
  }, [ctx, preview, reference])

  const cancelTimers = () => {
    if (openTimerRef.current !== null) {
      window.clearTimeout(openTimerRef.current)
      openTimerRef.current = null
    }
    if (closeTimerRef.current !== null) {
      window.clearTimeout(closeTimerRef.current)
      closeTimerRef.current = null
    }
  }

  const handleEnter = () => {
    cancelTimers()
    ensureLoaded()
    openTimerRef.current = window.setTimeout(() => {
      setOpen(true)
    }, 110)
  }

  const handleLeave = () => {
    cancelTimers()
    closeTimerRef.current = window.setTimeout(() => {
      setOpen(false)
    }, 170)
  }

  const pillLabel = formatGitHubPillLabel(reference, label ?? "", ctx.defaultRepo)
  const effectiveKind: GitHubRefKind = preview?.found ? preview.kind : reference.kind
  const effectiveState: GitHubRefState | undefined = preview?.found ? preview.state : undefined
  const targetUrl = preview?.url || reference.url

  return (
    <PopoverPrimitive.Root open={open} onOpenChange={setOpen}>
      <PopoverPrimitive.Anchor asChild>
        <a
          href={targetUrl}
          target="_blank"
          rel="noopener noreferrer"
          onClick={(e) => {
            e.preventDefault()
            void openExternalUrl(targetUrl)
          }}
          onMouseEnter={handleEnter}
          onMouseLeave={handleLeave}
          onFocus={handleEnter}
          onBlur={handleLeave}
          className={cn(
            "ai4j-gh-pill mx-0.5 inline-flex items-center gap-1 rounded-[6px] border px-1.5 py-[0.5px] align-baseline font-medium text-[0.88em] leading-[1.35] no-underline transition-colors",
            "border-zinc-200/85 bg-zinc-100/85 text-blue-600 hover:border-zinc-300 hover:bg-zinc-200/70 hover:text-blue-700",
            "dark:border-white/[0.1] dark:bg-white/[0.07] dark:text-blue-400 dark:hover:border-white/[0.18] dark:hover:bg-white/[0.12] dark:hover:text-blue-300",
          )}
        >
          <GitHubStateIcon kind={effectiveKind} state={effectiveState} className="h-3.5 w-3.5 translate-y-[0.5px]" />
          <span>{pillLabel}</span>
        </a>
      </PopoverPrimitive.Anchor>

      <PopoverPrimitive.Portal>
        <PopoverPrimitive.Content
          side="top"
          align="start"
          sideOffset={8}
          collisionPadding={12}
          onOpenAutoFocus={(e) => e.preventDefault()}
          onCloseAutoFocus={(e) => e.preventDefault()}
          onMouseEnter={cancelTimers}
          onMouseLeave={handleLeave}
          className={cn(
            "z-[120] w-[360px] max-w-[calc(100vw-24px)] rounded-2xl border border-zinc-200/90 bg-white/98 p-3.5 text-zinc-900 shadow-[0_14px_38px_rgba(15,23,42,0.12)] outline-none backdrop-blur-md",
            "dark:border-white/[0.1] dark:bg-[#1B1B1F]/98 dark:text-zinc-100 dark:shadow-[0_18px_42px_rgba(0,0,0,0.62)]",
            "ai4j-popover-anim",
          )}
        >
          <GitHubRefHoverCardBody reference={reference} preview={preview} loading={loading} />
        </PopoverPrimitive.Content>
      </PopoverPrimitive.Portal>
    </PopoverPrimitive.Root>
  )
}
