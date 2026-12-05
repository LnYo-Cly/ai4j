import {
  ChevronDown,
  ChevronUp,
  ExternalLink,
  Globe,
  Loader2,
  XCircle,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { ChatProcessMode } from "@/components/ai/AgentBlocks"
import { Shimmer } from "@/components/ai/Shimmer"
import { openExternalUrl } from "@/lib/externalLinks"
import { cn, formatDuration } from "@/lib/utils"
import { parseWebToolPayload, type WebSearchResultItem } from "@/lib/webSearchParser"
import type { ChatToolCall } from "@/types"

const INITIAL_VISIBLE_RESULTS = 9

function SiteFavicon({
  faviconUrl,
  domain,
}: {
  faviconUrl?: string
  domain: string
}) {
  const [failed, setFailed] = useState(false)

  if (!faviconUrl || failed) {
    return (
      <Globe
        aria-hidden="true"
        className="h-3.5 w-3.5 shrink-0 text-zinc-400 dark:text-zinc-500"
      />
    )
  }

  return (
    <img
      src={faviconUrl}
      alt={domain}
      loading="lazy"
      referrerPolicy="no-referrer"
      onError={() => setFailed(true)}
      className="h-3.5 w-3.5 shrink-0 rounded-[3px] object-contain dark:bg-white/85 dark:p-[1px]"
    />
  )
}

function SearchResultCell({ item }: { item: WebSearchResultItem }) {
  const tooltip = item.snippet
    ? `${item.title}\n${item.domain}\n${item.snippet}`
    : `${item.title}\n${item.domain}`

  return (
    <a
      href={item.url}
      target="_blank"
      rel="noopener noreferrer"
      title={tooltip}
      onClick={(e) => {
        e.preventDefault()
        void openExternalUrl(item.url)
      }}
      className="group/cell flex min-w-0 items-center gap-1.5 rounded-md px-1.5 py-1 text-left transition-colors hover:bg-zinc-100/85 dark:hover:bg-zinc-800/65"
    >
      <SiteFavicon faviconUrl={item.faviconUrl} domain={item.domain} />
      <span className="min-w-0 flex-1 truncate text-[12px] leading-snug text-zinc-600 transition-colors group-hover/cell:text-zinc-900 dark:text-zinc-300 dark:group-hover/cell:text-zinc-100">
        {item.title}
      </span>
    </a>
  )
}

export function WebSearchToolCard({
  tool,
  nested = false,
  processMode = "concise",
}: {
  tool: ChatToolCall
  nested?: boolean
  processMode?: ChatProcessMode
}) {
  const { t } = useTranslation()
  const parsed = useMemo(() => parseWebToolPayload(tool), [tool])

  const isRunning = tool.status === "running" || tool.status === "awaiting_approval"
  const isError = tool.status === "error"
  const defaultOpen =
    nested ||
    isError ||
    processMode === "expanded" ||
    processMode === "detailed" ||
    parsed.results.length > 0

  const [open, setOpen] = useState(defaultOpen)
  const [showAll, setShowAll] = useState(false)

  const headerTitle = (() => {
    if (parsed.kind === "fetch") {
      if (isRunning) return t("webSearchTool.fetchingLive")
      if (isError) return t("webSearchTool.fetchFailed")
      return t("webSearchTool.fetchedDone")
    }
    if (isRunning) return t("webSearchTool.searchingLive")
    if (isError) return t("webSearchTool.searchFailed")
    if (parsed.count > 0) {
      return t("webSearchTool.searchedWithCount", { count: parsed.count })
    }
    return t("webSearchTool.searchedDone")
  })()

  const headerSubtitle =
    parsed.kind === "fetch"
      ? parsed.fetchDomain || tool.target
      : parsed.query

  const hasBody =
    isError ||
    parsed.results.length > 0 ||
    Boolean(parsed.fetchExcerpt) ||
    Boolean(parsed.answer) ||
    (!isRunning && Boolean(tool.summary || tool.rawOutput))

  const visibleResults = showAll
    ? parsed.results
    : parsed.results.slice(0, INITIAL_VISIBLE_RESULTS)
  const remainingCount = Math.max(0, parsed.results.length - INITIAL_VISIBLE_RESULTS)

  return (
    <div className={cn(nested ? "my-1" : "my-0.5")}>
      <button
        type="button"
        disabled={!hasBody}
        onClick={() => hasBody && setOpen((v) => !v)}
        className={cn(
          "group flex w-full items-center gap-1.5 rounded-md px-1 py-[3px] text-left text-[12.5px] transition-colors",
          isError
            ? "bg-rose-50/90 text-rose-700 hover:bg-rose-100/80 dark:bg-rose-500/12 dark:text-rose-300 dark:hover:bg-rose-500/18"
            : "text-zinc-600 hover:bg-zinc-100/75 hover:text-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
          hasBody && "cursor-pointer",
        )}
      >
        {isRunning ? (
          <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500 dark:text-blue-400" />
        ) : isError ? (
          <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
        ) : (
          <Globe className="h-3.5 w-3.5 shrink-0 text-zinc-400 dark:text-zinc-500" />
        )}

        {isRunning ? (
          <Shimmer className="shrink-0 font-medium">{headerTitle}</Shimmer>
        ) : (
          <span
            className={cn(
              "shrink-0 font-medium",
              isError
                ? "text-rose-700 dark:text-rose-300"
                : "text-zinc-700 dark:text-zinc-200",
            )}
          >
            {headerTitle}
          </span>
        )}

        {headerSubtitle && (
          <>
            <span className="shrink-0 text-zinc-300 dark:text-zinc-600">·</span>
            <span className="min-w-0 truncate text-[12px] text-zinc-400 dark:text-zinc-500">
              {headerSubtitle}
            </span>
          </>
        )}

        {hasBody &&
          (open ? (
            <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
          ) : (
            <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
          ))}

        <span className="min-w-2 flex-1" />

        {tool.durationMs > 0 && (
          <span
            className={cn(
              "shrink-0 font-mono text-[11px]",
              isError ? "text-rose-600 dark:text-rose-400" : "text-zinc-400",
            )}
          >
            {formatDuration(tool.durationMs)}
          </span>
        )}
      </button>

      {open && hasBody && (
        <div className="mt-1 mb-1.5 ml-[10px] border-l border-zinc-200/90 pl-3.5 dark:border-zinc-700/75">
          {isError ? (
            <div className="rounded-lg bg-rose-50/75 px-3 py-2 font-mono text-[11.5px] leading-relaxed text-rose-700 dark:bg-rose-500/10 dark:text-rose-300">
              {tool.summary || tool.rawOutput}
            </div>
          ) : parsed.kind === "fetch" && parsed.fetchUrl ? (
            <div className="space-y-1 py-0.5">
              <a
                href={parsed.fetchUrl}
                target="_blank"
                rel="noopener noreferrer"
                title={t("webSearchTool.openExternal")}
                onClick={(e) => {
                  e.preventDefault()
                  if (parsed.fetchUrl) void openExternalUrl(parsed.fetchUrl)
                }}
                className="group/fetch inline-flex max-w-full items-center gap-1.5 rounded-md px-1 py-0.5 text-[12px] font-medium text-zinc-700 transition-colors hover:bg-zinc-100/80 hover:text-blue-600 dark:text-zinc-200 dark:hover:bg-zinc-800/65 dark:hover:text-blue-400"
              >
                <SiteFavicon
                  faviconUrl={parsed.fetchFaviconUrl}
                  domain={parsed.fetchDomain || "web"}
                />
                <span className="truncate">{parsed.fetchTitle || parsed.fetchDomain}</span>
                {parsed.status && (
                  <span className="shrink-0 rounded bg-zinc-100 px-1 py-[1px] font-mono text-[10px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                    {parsed.status}
                  </span>
                )}
                <ExternalLink className="h-3 w-3 shrink-0 text-zinc-400 opacity-70 group-hover/fetch:opacity-100" />
              </a>
              {parsed.fetchExcerpt && (
                <p className="line-clamp-3 px-1 text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                  {parsed.fetchExcerpt}
                </p>
              )}
            </div>
          ) : parsed.results.length > 0 ? (
            <div className="space-y-1.5 py-0.5">
              <div className="grid grid-cols-1 gap-x-3 gap-y-0.5 sm:grid-cols-2 lg:grid-cols-3">
                {visibleResults.map((item) => (
                  <SearchResultCell key={item.url} item={item} />
                ))}
              </div>
              {remainingCount > 0 && (
                <button
                  type="button"
                  onClick={() => setShowAll((v) => !v)}
                  className="px-1.5 py-0.5 text-[11.5px] font-medium text-zinc-400 transition-colors hover:text-zinc-700 dark:text-zinc-500 dark:hover:text-zinc-300 cursor-pointer"
                >
                  {showAll
                    ? t("webSearchTool.showLess")
                    : t("webSearchTool.showMore", { count: remainingCount })}
                </button>
              )}
            </div>
          ) : (
            <div className="px-1 py-0.5 text-[12px] leading-relaxed text-zinc-500 dark:text-zinc-400">
              {parsed.answer || tool.summary || t("webSearchTool.noResults")}
            </div>
          )}
        </div>
      )}
    </div>
  )
}
