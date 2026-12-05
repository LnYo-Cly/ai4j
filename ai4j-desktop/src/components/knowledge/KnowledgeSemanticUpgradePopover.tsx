import {
  BookOpen,
  Check,
  ChevronDown,
  Cpu,
  KeyRound,
  Loader2,
  RefreshCw,
  Settings,
  Sparkles,
  Zap,
} from "lucide-react"
import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { Button } from "@/components/ui/button"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { resolvePlainRetrievalMode } from "@/lib/knowledgeV3Utils"
import { cn } from "@/lib/utils"
import type { DatasetView } from "@/types/knowledge"
import type {
  ApplyDiscoveredModelRequest,
  DiscoveredProviderOption,
  ModelDiscoveryResponse,
} from "@/types/knowledgeV3"

export interface KnowledgeSemanticUpgradeContentProps {
  activeDataset: DatasetView | null
  discovery: ModelDiscoveryResponse | null
  loading: boolean
  applyingId: string | null
  errorMsg: string | null
  reindexPrompt: boolean
  onRefresh: () => void
  onApplyOption: (id: string, req: ApplyDiscoveredModelRequest) => void
  onRequestReindex?: () => void
  onOpenSettings?: () => void
}

export function KnowledgeSemanticUpgradeContent({
  activeDataset,
  discovery,
  loading,
  applyingId,
  errorMsg,
  reindexPrompt,
  onRefresh,
  onApplyOption,
  onRequestReindex,
  onOpenSettings,
}: KnowledgeSemanticUpgradeContentProps) {
  const { t } = useTranslation()
  const mode = resolvePlainRetrievalMode(activeDataset)
  const providers = discovery?.reusableProviders || []
  const ollama = discovery?.ollama

  return (
    <div className="space-y-3" data-testid="kb-upgrade-popover">
      <div className="flex items-start justify-between gap-2">
        <div>
          <div className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledgeV3.upgrade.title")}
          </div>
          <p className="mt-0.5 text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.upgrade.subtitle")}
          </p>
        </div>
        <button
          type="button"
          aria-label={t("knowledgeV3.upgrade.refreshBtn")}
          onClick={onRefresh}
          disabled={loading}
          className="rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
        </button>
      </div>

      {/* Plain-Language Current Mode Summary */}
      <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 space-y-1">
        <div className="text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
          {t("knowledgeV3.upgrade.currentModeLabel")}
        </div>
        <div className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
          {t(`knowledgeV3.modes.${mode}`)}
        </div>
        <p className="text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
          {t(`knowledgeV3.modes.${mode}_DESC`)}
        </p>
      </div>

      {loading && !discovery && (
        <div className="flex items-center gap-2 py-4 text-[11.5px] text-[var(--ai4j-text-muted)]">
          <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />
          <span>{t("knowledgeV3.upgrade.discovering")}</span>
        </div>
      )}

      {errorMsg && (
        <div
          role="alert"
          className="rounded-lg border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[11px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      {reindexPrompt && onRequestReindex && (
        <div className="rounded-xl border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-1)] p-2.5 space-y-2">
          <div className="text-[11.5px] font-semibold text-[var(--ai4j-warning)]">
            {t("knowledgeV3.upgrade.reindexPromptTitle")}
          </div>
          <p className="text-[11px] text-[var(--ai4j-text-secondary)]">
            {t("knowledgeV3.upgrade.reindexPromptDesc")}
          </p>
          <Button variant="primary" size="sm" className="w-full" onClick={onRequestReindex}>
            <RefreshCw className="h-3.5 w-3.5" />
            <span>{t("knowledgeV3.upgrade.reindexNowBtn")}</span>
          </Button>
        </div>
      )}

      {discovery && (
        <>
          {/* Reusable Chat Providers (never exposes raw API keys) */}
          <div className="space-y-1.5">
            <div className="flex items-center gap-1.5 text-[11px] font-semibold text-[var(--ai4j-text-secondary)]">
              <KeyRound className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span>{t("knowledgeV3.upgrade.reusableProvidersHeading")}</span>
            </div>
            <p className="text-[10.5px] text-[var(--ai4j-text-muted)]">
              {t("knowledgeV3.upgrade.reusableProvidersHint")}
            </p>
            {providers.length === 0 ? (
              <div className="rounded-lg border border-dashed border-[var(--ai4j-border-default)] px-2.5 py-2 text-[11px] text-[var(--ai4j-text-muted)]">
                {t("knowledgeV3.upgrade.noReusableProviders")}
              </div>
            ) : (
              <div className="space-y-1.5">
                {providers.map((opt: DiscoveredProviderOption) => {
                  const busy = applyingId === opt.id
                  const applyReq: ApplyDiscoveredModelRequest = opt.reuseProviderProfile
                    ? {
                        reuseProviderProfile: opt.reuseProviderProfile,
                        provider: opt.provider,
                        model: opt.recommendedModel,
                        baseUrl: opt.baseUrl || undefined,
                        dimensions: opt.dimensions,
                      }
                    : {
                        provider: opt.provider,
                        model: opt.recommendedModel,
                        baseUrl: opt.baseUrl || undefined,
                        apiKeyRef: opt.apiKeyRef,
                        dimensions: opt.dimensions,
                      }
                  return (
                    <div
                      key={opt.id}
                      data-testid={`kb-upgrade-provider-${opt.id}`}
                      className="flex items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5"
                    >
                      <div className="min-w-0">
                        <div className="flex items-center gap-1.5">
                          <span className="truncate text-[11.5px] font-semibold text-[var(--ai4j-text-primary)]">
                            {opt.profileName || opt.provider}
                          </span>
                          {opt.active && (
                            <span className="rounded-full bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[9.5px] font-medium text-[var(--ai4j-accent)]">
                              {t("knowledgeV3.upgrade.activeTag")}
                            </span>
                          )}
                        </div>
                        <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                          {opt.recommendedModel}
                          {opt.secretMasked ? ` · ${opt.secretMasked}` : ""}
                        </div>
                      </div>
                      <Button
                        variant="secondary"
                        size="sm"
                        disabled={Boolean(applyingId)}
                        onClick={() => onApplyOption(opt.id, applyReq)}
                      >
                        {busy ? (
                          <Loader2 className="h-3 w-3 animate-spin" />
                        ) : (
                          <Check className="h-3 w-3" />
                        )}
                        <span>
                          {busy
                            ? t("knowledgeV3.upgrade.applyingBtn")
                            : t("knowledgeV3.upgrade.applyBtn")}
                        </span>
                      </Button>
                    </div>
                  )
                })}
              </div>
            )}
          </div>

          {/* Local Ollama Discovery */}
          <div className="space-y-1.5">
            <div className="flex items-center justify-between gap-2 text-[11px] font-semibold text-[var(--ai4j-text-secondary)]">
              <span className="inline-flex items-center gap-1.5">
                <Cpu className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                <span>{t("knowledgeV3.upgrade.ollamaHeading")}</span>
              </span>
              <span
                className={cn(
                  "font-mono text-[10px]",
                  ollama?.reachable
                    ? "text-[var(--ai4j-success)]"
                    : "text-[var(--ai4j-text-dim)]",
                )}
              >
                {ollama?.reachable
                  ? t("knowledgeV3.upgrade.ollamaOnline", { ms: ollama.probeMs })
                  : t("knowledgeV3.upgrade.ollamaOffline")}
              </span>
            </div>
            {ollama?.reachable &&
              (ollama.installedModels.length > 0 ? (
                <div className="space-y-1.5">
                  {ollama.installedModels.map((modelName) => {
                    const id = `ollama:${modelName}`
                    const busy = applyingId === id
                    return (
                      <div
                        key={id}
                        data-testid={`kb-upgrade-ollama-${modelName}`}
                        className="flex items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2"
                      >
                        <span className="truncate font-mono text-[11.5px] text-[var(--ai4j-text-primary)]">
                          {modelName}
                        </span>
                        <Button
                          variant="secondary"
                          size="sm"
                          disabled={Boolean(applyingId)}
                          onClick={() =>
                            onApplyOption(id, {
                              provider: "ollama",
                              model: modelName,
                              baseUrl: `${ollama.baseUrl.replace(/\/+$/, "")}/`,
                            })
                          }
                        >
                          {busy && <Loader2 className="h-3 w-3 animate-spin" />}
                          <span>{t("knowledgeV3.upgrade.ollamaUseModelBtn")}</span>
                        </Button>
                      </div>
                    )
                  })}
                </div>
              ) : (
                <div className="rounded-lg border border-dashed border-[var(--ai4j-border-default)] px-2.5 py-2 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV3.upgrade.ollamaNoEmbedModels", {
                    model: ollama.recommendedModel || "nomic-embed-text",
                  })}
                </div>
              ))}
          </div>
        </>
      )}

      {onOpenSettings && (
        <div className="border-t border-[var(--ai4j-border-subtle)] pt-2">
          <Button variant="ghost" size="sm" className="w-full justify-start" onClick={onOpenSettings}>
            <Settings className="h-3.5 w-3.5" />
            <span>{t("knowledgeV3.upgrade.openSettingsBtn")}</span>
          </Button>
        </div>
      )}
    </div>
  )
}

export interface KnowledgeSemanticUpgradePopoverProps {
  activeDataset: DatasetView | null
  kbV3Client?: KnowledgeV3ApiClient
  initialDiscovery?: ModelDiscoveryResponse | null
  onRefreshDatasets?: () => Promise<void>
  onRefreshSettings?: () => Promise<void>
  onRequestReindex?: (dataset: DatasetView) => void
  onOpenSettings?: () => void
  onToast?: (msg: string) => void
}

/**
 * Applies a discovered embedding model and immediately refreshes both datasets and
 * global daemon settings so `App.tsx` / `RagModelsSection` never hold stale empty
 * embedding fields after 1-click semantic upgrade.
 */
export async function executeSemanticUpgradeApply(params: {
  kbV3Client: Pick<KnowledgeV3ApiClient, "applyDiscoveredModel">
  req: ApplyDiscoveredModelRequest
  onRefreshDatasets?: () => Promise<void>
  onRefreshSettings?: () => Promise<void>
}) {
  const res = await params.kbV3Client.applyDiscoveredModel(params.req)
  await Promise.all([
    params.onRefreshDatasets?.(),
    params.onRefreshSettings?.(),
  ])
  return res
}

export function KnowledgeSemanticUpgradePopover({
  activeDataset,
  kbV3Client,
  initialDiscovery = null,
  onRefreshDatasets,
  onRefreshSettings,
  onRequestReindex,
  onOpenSettings,
  onToast,
}: KnowledgeSemanticUpgradePopoverProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [discovery, setDiscovery] = useState<ModelDiscoveryResponse | null>(initialDiscovery)
  const [loading, setLoading] = useState(false)
  const [applyingId, setApplyingId] = useState<string | null>(null)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [reindexPrompt, setReindexPrompt] = useState(false)

  const mode = resolvePlainRetrievalMode(activeDataset)

  const loadDiscovery = useCallback(async () => {
    if (!kbV3Client) return
    setLoading(true)
    setErrorMsg(null)
    try {
      const res = await kbV3Client.discoverModels()
      setDiscovery(res)
    } catch (err) {
      setErrorMsg(
        t("knowledgeV3.upgrade.discoverFailed", {
          message: err instanceof Error ? err.message : String(err),
        }),
      )
    } finally {
      setLoading(false)
    }
  }, [kbV3Client, t])

  useEffect(() => {
    if (open && kbV3Client) {
      void loadDiscovery()
    }
  }, [open, kbV3Client, loadDiscovery])

  const handleApply = async (id: string, req: ApplyDiscoveredModelRequest) => {
    if (!kbV3Client || applyingId) return
    setApplyingId(id)
    setErrorMsg(null)
    try {
      const res = await executeSemanticUpgradeApply({
        kbV3Client,
        req,
        onRefreshDatasets,
        onRefreshSettings,
      })
      onToast?.(
        t("knowledgeV3.upgrade.appliedToast", {
          model: res.ragModels.embedding.model || req.model || "",
        }),
      )
      setReindexPrompt(Boolean(res.reindexRequired && activeDataset))
      void loadDiscovery()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setApplyingId(null)
    }
  }

  const ModeIcon =
    mode === "SEMANTIC_ENHANCED" ? Sparkles : mode === "WIKI_INDEX" ? BookOpen : Zap

  const badgeButton = (
    <button
      type="button"
      data-testid="kb-mode-badge"
      data-plain-mode={mode}
      className={cn(
        "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[10.5px] font-medium transition-colors cursor-pointer",
        mode === "SEMANTIC_ENHANCED"
          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
          : mode === "WIKI_INDEX"
            ? "border-[var(--ai4j-success)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-success)]"
            : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)]",
      )}
    >
      <ModeIcon className="h-3 w-3 shrink-0" />
      <span>{t(`knowledgeV3.modes.${mode}`)}</span>
      {kbV3Client && <ChevronDown className="h-3 w-3 opacity-70" />}
    </button>
  )

  if (!kbV3Client) return badgeButton

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>{badgeButton}</PopoverTrigger>
      <PopoverContent align="start" className="w-[360px] p-3.5">
        <KnowledgeSemanticUpgradeContent
          activeDataset={activeDataset}
          discovery={discovery}
          loading={loading}
          applyingId={applyingId}
          errorMsg={errorMsg}
          reindexPrompt={reindexPrompt}
          onRefresh={() => void loadDiscovery()}
          onApplyOption={(id, req) => void handleApply(id, req)}
          onRequestReindex={
            activeDataset && onRequestReindex
              ? () => {
                  setOpen(false)
                  onRequestReindex(activeDataset)
                }
              : undefined
          }
          onOpenSettings={
            onOpenSettings
              ? () => {
                  setOpen(false)
                  onOpenSettings()
                }
              : undefined
          }
        />
      </PopoverContent>
    </Popover>
  )
}
