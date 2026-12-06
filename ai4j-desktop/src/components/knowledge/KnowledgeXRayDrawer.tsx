import {
  Activity,
  AlertTriangle,
  ArrowRight,
  FileText,
  Loader2,
  Search,
  ShieldAlert,
  Sparkles,
  X,
} from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { useImeGuard } from "@/hooks/useImeGuard"
import { cn } from "@/lib/utils"
import type {
  DatasetView,
  KnowledgeSearchHit,
  KnowledgeSearchResponse,
} from "@/types/knowledge"

export interface KnowledgeXRayDrawerProps {
  width: number
  activeDataset: DatasetView | null
  allDatasetIds: string[]
  selectedHitChunkId: string | null
  searching: boolean
  result: KnowledgeSearchResponse | null
  externalQuery?: string | null
  resolveMediaUrl: (url: string) => string
  onRunSearch: (query: string, scope: "current" | "all", topK: number) => Promise<void>
  onSelectHit: (hit: KnowledgeSearchHit) => void
  onClose: () => void
}

function fmtScore(val: number | null | undefined): string {
  if (typeof val !== "number" || !Number.isFinite(val)) return "—"
  return val.toFixed(3)
}

export function KnowledgeXRayDrawer({
  width,
  activeDataset,
  allDatasetIds,
  selectedHitChunkId,
  searching,
  result,
  externalQuery,
  resolveMediaUrl,
  onRunSearch,
  onSelectHit,
  onClose,
}: KnowledgeXRayDrawerProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [query, setQuery] = useState(externalQuery || "")
  const [scope, setScope] = useState<"current" | "all">("current")
  const [topK, setTopK] = useState(6)

  useEffect(() => {
    if (typeof externalQuery === "string" && externalQuery.trim()) {
      setQuery(externalQuery)
    }
  }, [externalQuery])

  const handleSubmit = async () => {
    const trimmed = query.trim()
    if (!trimmed || searching) return
    await onRunSearch(trimmed, scope, topK)
  }

  const confidenceLabel =
    result?.confidenceStatus === "LOW_CONFIDENCE"
      ? t("knowledge.xray.confidenceLow")
      : result?.confidenceStatus === "AMBIGUOUS_ENTITIES"
        ? t("knowledge.xray.confidenceAmbiguous")
        : t("knowledge.xray.confidenceSufficient")

  const confidenceColor =
    result?.confidenceStatus === "LOW_CONFIDENCE"
      ? "var(--ai4j-danger)"
      : result?.confidenceStatus === "AMBIGUOUS_ENTITIES"
        ? "var(--ai4j-warning)"
        : "var(--ai4j-success)"

  const trace = result?.trace
  const datasetErrorEntries = Object.entries(result?.datasetErrors || {}).filter(
    ([, msg]) => Boolean(msg && String(msg).trim()),
  )
  const traceWarnings = (trace?.warnings || []).filter((w) => Boolean(w && w.trim()))
  const candidateEntities =
    result?.candidateEntities && result.candidateEntities.length > 0
      ? result.candidateEntities
      : trace?.detectedEntities || []

  return (
    <aside
      style={{ width }}
      className="flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]"
    >
      {/* Header */}
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
        <div className="flex min-w-0 items-center gap-1.5">
          <Activity className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledge.xray.title")}
          </span>
        </div>
        <button
          type="button"
          aria-label={t("common.close")}
          onClick={onClose}
          className="rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {/* Search Form */}
      <div className="space-y-2.5 border-b border-[var(--ai4j-border-subtle)] p-3">
        <div className="flex items-center gap-1.5">
          <Input
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            {...ime.compositionProps}
            onKeyDown={(e) => {
              if (ime.shouldIgnoreKeyDown(e)) return
              if (e.key === "Enter") {
                e.preventDefault()
                void handleSubmit()
              }
            }}
            placeholder={t("knowledge.actions.searchPlaceholder")}
            className="h-8 text-[12px]"
          />
          <Button
            variant="primary"
            size="sm"
            disabled={searching || !query.trim() || (scope === "current" ? !activeDataset : allDatasetIds.length === 0)}
            onClick={() => void handleSubmit()}
          >
            {searching ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Search className="h-3.5 w-3.5" />}
          </Button>
        </div>

        <div className="flex items-center justify-between gap-2">
          <SegmentedControl
            size="sm"
            value={scope}
            onValueChange={(v) => setScope(v as "current" | "all")}
            options={[
              { value: "current", label: t("knowledge.xray.scopeCurrent") },
              { value: "all", label: t("knowledge.xray.scopeAll") },
            ]}
          />
          <label className="inline-flex items-center gap-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
            <span>{t("knowledge.xray.topKLabel")}</span>
            <select
              value={topK}
              onChange={(e) => setTopK(Number(e.target.value))}
              className="h-6 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-1.5 font-mono text-[11px] text-[var(--ai4j-text-primary)]"
            >
              {[3, 5, 6, 8, 12].map((k) => (
                <option key={k} value={k}>
                  {k}
                </option>
              ))}
            </select>
          </label>
        </div>
      </div>

      {/* Results & Pipeline X-Ray Chain */}
      <div className="min-h-0 flex-1 overflow-y-auto p-3 space-y-3">
        {!result ? (
          <div className="flex flex-col items-center justify-center rounded-xl border border-dashed border-[var(--ai4j-border-default)] px-4 py-10 text-center">
            <Sparkles className="h-6 w-6 text-[var(--ai4j-text-dim)]" />
            <p className="mt-2 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
              {t("knowledge.xray.emptyHint")}
            </p>
          </div>
        ) : (
          <>
            {/* Pipeline X-Ray Hop Chain */}
            <div
              data-testid="xray-pipeline-chain"
              className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-2"
            >
              <div className="flex items-center justify-between text-[11px] text-[var(--ai4j-text-muted)]">
                <span>{t("knowledge.xray.hitsCount", { count: result.hits.length })}</span>
                <span className="font-mono">
                  {t("knowledge.xray.elapsedMs", { ms: result.elapsedMs })}
                </span>
              </div>

              <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
                <span className="rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-[var(--ai4j-text-secondary)]">
                  {t("knowledge.xray.stagePlan")}
                  <span className="ml-1 font-mono text-[10px] text-[var(--ai4j-text-muted)]">
                    {trace?.planningDurationMs ?? 0}ms
                  </span>
                </span>
                <ArrowRight className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                <span className="rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-[var(--ai4j-text-secondary)]">
                  {t("knowledge.xray.stageRecall")}
                  <span className="ml-1 font-mono text-[10px] text-[var(--ai4j-text-muted)]">
                    {trace?.retrieveDurationMs ?? 0}ms
                  </span>
                </span>
                <ArrowRight className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                <span className="rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-[var(--ai4j-text-secondary)]">
                  {t("knowledge.xray.stageRerank")}
                  <span className="ml-1 font-mono text-[10px] text-[var(--ai4j-text-muted)]">
                    {trace?.rerankDurationMs ?? 0}ms
                  </span>
                </span>
                <ArrowRight className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                <span
                  className="rounded-md border px-2 py-0.5 font-medium"
                  style={{ borderColor: confidenceColor, color: confidenceColor }}
                >
                  {t("knowledge.xray.stageConfidence")}: {confidenceLabel}
                </span>
              </div>

              {result.degradedToLexical && (
                <div className="flex items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-2)] px-2.5 py-1 text-[11px] text-[var(--ai4j-text-secondary)]">
                  <ShieldAlert className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" />
                  <span>{t("knowledge.xray.degradedBm25")}</span>
                </div>
              )}

              {trace?.queryPlan?.rewrittenQuery && trace.queryPlan.rewrittenQuery !== result.query && (
                <div className="rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
                  <span className="font-medium text-[var(--ai4j-text-secondary)]">
                    {t("knowledge.xray.rewriteLabel")}{" "}
                  </span>
                  <span>{trace.queryPlan.rewrittenQuery}</span>
                </div>
              )}

              {candidateEntities.length > 0 && (
                <div
                  data-testid="xray-candidate-entities"
                  className="flex flex-wrap items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[11px]"
                >
                  <span className="font-medium text-[var(--ai4j-text-secondary)]">
                    {t("knowledge.xray.candidateEntitiesLabel")}
                  </span>
                  {candidateEntities.map((entity) => (
                    <span
                      key={entity}
                      className="rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 font-mono text-[10px] text-[var(--ai4j-accent)]"
                    >
                      {entity}
                    </span>
                  ))}
                </div>
              )}

              {traceWarnings.length > 0 && (
                <div
                  data-testid="xray-trace-warnings"
                  className="rounded-lg border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 text-[11px] text-[var(--ai4j-warning)] space-y-1"
                >
                  <div className="flex items-center gap-1.5 font-semibold">
                    <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                    <span>{t("knowledge.xray.warningsHeading")}</span>
                  </div>
                  <ul className="space-y-0.5 pl-5 list-disc text-[var(--ai4j-text-secondary)]">
                    {traceWarnings.map((w, idx) => (
                      <li key={idx}>{w}</li>
                    ))}
                  </ul>
                </div>
              )}

              {datasetErrorEntries.length > 0 && (
                <div
                  role="alert"
                  data-testid="xray-dataset-errors"
                  className="rounded-lg border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-2.5 py-2 text-[11px] text-[var(--ai4j-danger)] space-y-1"
                >
                  <div className="flex items-center gap-1.5 font-semibold">
                    <ShieldAlert className="h-3.5 w-3.5 shrink-0" />
                    <span>{t("knowledge.xray.datasetErrorsHeading")}</span>
                  </div>
                  <ul className="space-y-0.5 pl-4 list-disc">
                    {datasetErrorEntries.map(([dsId, msg]) => (
                      <li key={dsId}>
                        <span className="font-mono font-semibold">{dsId}</span>: {msg}
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </div>

            {/* Hit Cards */}
            {result.hits.length === 0 ? (
              <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] p-5 text-center text-[12px] text-[var(--ai4j-text-muted)]">
                {t("knowledge.xray.noHits")}
              </div>
            ) : (
              <div className="space-y-2">
                {result.hits.map((hit) => {
                  const isActive = selectedHitChunkId === hit.chunkId
                  return (
                    <button
                      key={`${hit.datasetId}:${hit.chunkId}:${hit.citationId}`}
                      type="button"
                      onClick={() => onSelectHit(hit)}
                      className={cn(
                        "w-full rounded-xl border p-3 text-left transition-all cursor-pointer",
                        isActive
                          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                          : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]",
                      )}
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="flex min-w-0 items-center gap-1.5">
                          <span className="shrink-0 rounded bg-[var(--ai4j-accent)] px-1.5 py-0.5 font-mono text-[10px] font-semibold text-[var(--ai4j-accent-fg)]">
                            {hit.citationId}
                          </span>
                          <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                          <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-primary)]">
                            {hit.sourceName || hit.documentId}
                          </span>
                        </div>
                        <span className="shrink-0 font-mono text-[11px] font-semibold text-[var(--ai4j-accent)]">
                          {fmtScore(hit.score)}
                        </span>
                      </div>

                      {(hit.datasetName || hit.datasetId || hit.sectionTitle || hit.pageNumber != null || hit.retrieverSource) && (
                        <div className="mt-1 flex flex-wrap items-center gap-1.5 text-[10.5px] text-[var(--ai4j-text-muted)]">
                          <span data-testid="xray-hit-dataset-name">{hit.datasetName || hit.datasetId}</span>
                          {hit.sectionTitle && <span>· {hit.sectionTitle}</span>}
                          {hit.pageNumber != null && (
                            <span>· {t("knowledge.chat.citationPage", { page: hit.pageNumber })}</span>
                          )}
                          {hit.retrieverSource && (
                            <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0 font-mono text-[10px]">
                              {hit.retrieverSource}
                            </span>
                          )}
                        </div>
                      )}

                      <p className="mt-1.5 line-clamp-3 text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">
                        {hit.displayContent || hit.content}
                      </p>

                      {/* Score Breakdown Pills */}
                      <div className="mt-2 flex flex-wrap items-center gap-1.5 font-mono text-[10px] text-[var(--ai4j-text-muted)]">
                        {hit.retrievalScore != null && (
                          <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5">
                            {t("knowledge.xray.scoreRetrieval")} {fmtScore(hit.retrievalScore)}
                          </span>
                        )}
                        {hit.fusionScore != null && (
                          <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5">
                            {t("knowledge.xray.scoreFusion")} {fmtScore(hit.fusionScore)}
                          </span>
                        )}
                        {hit.rerankScore != null && (
                          <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5">
                            {t("knowledge.xray.scoreRerank")} {fmtScore(hit.rerankScore)}
                          </span>
                        )}
                      </div>

                      {hit.mediaRefs && hit.mediaRefs.length > 0 && (
                        <div className="mt-2 flex flex-wrap gap-1.5">
                          {hit.mediaRefs.slice(0, 3).map((ref) => (
                            <img
                              key={ref.assetId}
                              src={resolveMediaUrl(ref.thumbnailUrl || ref.url || "")}
                              alt={ref.caption || ref.assetId}
                              className="h-12 w-16 rounded border border-[var(--ai4j-border-subtle)] object-cover"
                            />
                          ))}
                        </div>
                      )}
                    </button>
                  )
                })}
              </div>
            )}
          </>
        )}
      </div>
    </aside>
  )
}
