import { Cpu, KeyRound, Loader2, RefreshCw, Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { formatRagProviderLabel } from "@/lib/ragProviders"
import { cn } from "@/lib/utils"
import type { ApplyDiscoveredModelRequest, DiscoveredProviderOption, ModelDiscoveryResponse } from "@/types/knowledgeV3"

export interface RagModelsDiscoveryBarProps {
  canRefresh: boolean; discovering: boolean; applyingId: string | null; providers: DiscoveredProviderOption[]
  discovery: ModelDiscoveryResponse | null; onRefresh: () => void; onApplyOption: (id: string, req: ApplyDiscoveredModelRequest) => void
}

const CHIP = "inline-flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-left text-[12px] transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer disabled:opacity-60"

export function RagModelsDiscoveryBar({ canRefresh, discovering, applyingId, providers, discovery, onRefresh, onApplyOption }: RagModelsDiscoveryBarProps) {
  const { t } = useTranslation()
  const ollamaModels = discovery?.ollama?.reachable ? discovery.ollama.installedModels || [] : []
  const ollamaBase = `${(discovery?.ollama?.baseUrl || "http://127.0.0.1:11434").replace(/\/+$/, "")}/`
  const seenChips = new Set<string>()
  const uniqueProviders = providers.filter((opt) => {
    const title = opt.profileName?.trim() || formatRagProviderLabel(opt.provider, opt.profileName)
    const dedupKey = `${title.toLowerCase()}::${opt.provider.toLowerCase()}::${(opt.recommendedModel || "").toLowerCase()}::${(opt.baseUrl || "").toLowerCase()}`
    if (seenChips.has(dedupKey)) return false
    seenChips.add(dedupKey)
    return true
  })
  return (
    <div data-testid="rag-models-discovery-bar" className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="inline-flex items-center gap-1.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)]"><KeyRound className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("ragModels.discoveredHeading")}</span></span>
        {canRefresh && <Button variant="ghost" size="sm" data-testid="rag-models-discover-btn" disabled={discovering} onClick={onRefresh}><RefreshCw className={cn("h-3 w-3", discovering && "animate-spin")} /><span>{t(discovering ? "ragModels.discoveringBtn" : "ragModels.discoverBtn")}</span></Button>}
      </div>
      {uniqueProviders.length === 0 && ollamaModels.length === 0 ? (
        <p className="text-[12px] text-[var(--ai4j-text-muted)]">{t(discovering ? "knowledgeV3.upgrade.discovering" : "ragModels.discoverEmpty")}</p>
      ) : (
        <div className="flex flex-wrap gap-1.5">
          {uniqueProviders.map((opt) => {
            const profileTitle = opt.profileName?.trim()
            const primaryLabel = profileTitle && profileTitle.toLowerCase() !== "default"
              ? profileTitle
              : formatRagProviderLabel(opt.provider, opt.profileName)
            return (
              <button key={opt.id} type="button" data-testid={`rag-discovered-provider-${opt.provider}`} disabled={Boolean(applyingId)} className={CHIP} onClick={() => onApplyOption(opt.id, { provider: opt.provider, model: opt.recommendedModel, baseUrl: opt.baseUrl || undefined, dimensions: opt.dimensions, ...(opt.reuseProviderProfile ? { reuseProviderProfile: opt.reuseProviderProfile } : { apiKeyRef: opt.apiKeyRef }) })}>
                {applyingId === opt.id ? <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]" /> : <Sparkles className="h-3 w-3 text-[var(--ai4j-text-muted)]" />}
                <span className="font-medium text-[var(--ai4j-text-primary)]">{primaryLabel}</span>
                <span className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">{opt.recommendedModel}</span>
              </button>
            )
          })}
          {ollamaModels.map((modelName) => {
            const id = `ollama:${modelName}`
            return (
              <button key={id} type="button" data-testid={`rag-discovered-ollama-${modelName}`} disabled={Boolean(applyingId)} onClick={() => onApplyOption(id, { provider: "ollama", model: modelName, baseUrl: ollamaBase })} className={CHIP}>
                {applyingId === id ? <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]" /> : <Cpu className="h-3 w-3 text-[var(--ai4j-text-muted)]" />}
                <span className="font-medium text-[var(--ai4j-text-primary)]">Ollama</span>
                <span className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">{modelName}</span>
              </button>
            )
          })}
        </div>
      )}
    </div>
  )
}
