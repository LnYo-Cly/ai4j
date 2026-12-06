import { Cpu, KeyRound, Loader2, RefreshCw, Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { formatRagProviderLabel } from "@/lib/ragProviders"
import { cn } from "@/lib/utils"
import type {
  ApplyDiscoveredModelRequest,
  DiscoveredProviderOption,
  ModelDiscoveryResponse,
} from "@/types/knowledgeV3"

export interface RagModelsDiscoveryBarProps {
  canRefresh: boolean
  discovering: boolean
  applyingId: string | null
  providers: DiscoveredProviderOption[]
  discovery: ModelDiscoveryResponse | null
  onRefresh: () => void
  onApplyOption: (id: string, req: ApplyDiscoveredModelRequest) => void
}

export function RagModelsDiscoveryBar({
  canRefresh,
  discovering,
  applyingId,
  providers,
  discovery,
  onRefresh,
  onApplyOption,
}: RagModelsDiscoveryBarProps) {
  const { t } = useTranslation()
  const ollamaModels = discovery?.ollama?.reachable ? discovery.ollama.installedModels || [] : []

  return (
    <div
      data-testid="rag-models-discovery-bar"
      className="mt-4 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3.5 space-y-2.5"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="inline-flex items-center gap-1.5 text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
          <KeyRound className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
          <span>{t("ragModels.discoveredHeading")}</span>
        </span>
        {canRefresh && (
          <Button
            variant="secondary"
            size="sm"
            data-testid="rag-models-discover-btn"
            disabled={discovering}
            onClick={onRefresh}
          >
            <RefreshCw className={cn("h-3 w-3", discovering && "animate-spin")} />
            <span>{discovering ? t("ragModels.discoveringBtn") : t("ragModels.discoverBtn")}</span>
          </Button>
        )}
      </div>

      {providers.length === 0 && ollamaModels.length === 0 ? (
        <p className="text-[11.5px] text-[var(--ai4j-text-muted)]">
          {discovering ? t("knowledgeV3.upgrade.discovering") : t("ragModels.discoverEmpty")}
        </p>
      ) : (
        <div className="flex flex-wrap gap-2">
          {providers.map((opt) => {
            const busy = applyingId === opt.id
            const providerLabel = formatRagProviderLabel(opt.provider, opt.profileName)
            const req: ApplyDiscoveredModelRequest = opt.reuseProviderProfile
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
              <button
                key={opt.id}
                type="button"
                data-testid={`rag-discovered-provider-${opt.provider}`}
                disabled={Boolean(applyingId)}
                onClick={() => onApplyOption(opt.id, req)}
                className="inline-flex items-center gap-2 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-left text-[11.5px] transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer disabled:opacity-60"
              >
                {busy ? (
                  <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]" />
                ) : (
                  <Sparkles className="h-3 w-3 text-[var(--ai4j-accent)]" />
                )}
                <span className="font-semibold text-[var(--ai4j-text-primary)]">
                  {providerLabel}
                </span>
                <span className="font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                  {opt.recommendedModel}
                </span>
                <span className="rounded bg-[var(--ai4j-surface-2)] px-1 py-0 text-[9.5px] text-[var(--ai4j-accent)]">
                  {t("ragModels.customProviderTag")}
                </span>
              </button>
            )
          })}
          {ollamaModels.map((modelName) => {
            const id = `ollama:${modelName}`
            const busy = applyingId === id
            return (
              <button
                key={id}
                type="button"
                data-testid={`rag-discovered-ollama-${modelName}`}
                disabled={Boolean(applyingId)}
                onClick={() =>
                  onApplyOption(id, {
                    provider: "ollama",
                    model: modelName,
                    baseUrl: `${(discovery?.ollama?.baseUrl || "http://127.0.0.1:11434").replace(/\/+$/, "")}/`,
                  })
                }
                className="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-[11.5px] transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer disabled:opacity-60"
              >
                {busy ? (
                  <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]" />
                ) : (
                  <Cpu className="h-3 w-3 text-[var(--ai4j-accent)]" />
                )}
                <span className="font-semibold text-[var(--ai4j-text-primary)]">Ollama</span>
                <span className="font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                  {modelName}
                </span>
              </button>
            )
          })}
        </div>
      )}
    </div>
  )
}
