import { Check, Database, Info, Save, Sparkles, X } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { executeSemanticUpgradeApply } from "@/components/knowledge/KnowledgeSemanticUpgradePopover"
import { RagModelsDiscoveryBar } from "@/components/settings/RagModelsDiscoveryBar"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { resolveEmbeddingReuseProfile } from "@/lib/knowledgeV3Utils"
import {
  BASE_EMBEDDING_PROVIDERS,
  BASE_RERANKER_PROVIDERS,
  mergeRagProviderOptions,
  resolveSelectedProviderValue,
} from "@/lib/ragProviders"
import { cn } from "@/lib/utils"
import type { RagModelsSettings } from "@/types/knowledge"
import type {
  ApplyDiscoveredModelRequest,
  DiscoveredProviderOption,
  ModelDiscoveryResponse,
} from "@/types/knowledgeV3"

export interface RagModelsSectionProps {
  value: RagModelsSettings
  onSave: (next: RagModelsSettings) => Promise<void>
  kbV3Client?: KnowledgeV3ApiClient
  initialDiscovery?: ModelDiscoveryResponse | null
  discoveredProviders?: DiscoveredProviderOption[]
  onRefreshDatasets?: () => Promise<void>
  onRefreshSettings?: () => Promise<void>
  onToast?: (msg: string) => void
}

export function RagModelsSection({
  value,
  onSave,
  kbV3Client,
  initialDiscovery = null,
  discoveredProviders,
  onRefreshDatasets,
  onRefreshSettings,
  onToast,
}: RagModelsSectionProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [embProvider, setEmbProvider] = useState(value.embedding.provider || "openai")
  const [embModel, setEmbModel] = useState(value.embedding.model)
  const [embBaseUrl, setEmbBaseUrl] = useState(value.embedding.baseUrl)
  const [embDimensions, setEmbDimensions] = useState(
    value.embedding.dimensions ? String(value.embedding.dimensions) : "",
  )
  const [embApiKeyRef, setEmbApiKeyRef] = useState(value.embedding.apiKeyRef)
  const [embApiKey, setEmbApiKey] = useState(value.embedding.apiKey)
  const [embReuseProfile, setEmbReuseProfile] = useState(
    value.embedding.reuseProviderProfile || "",
  )

  const [rrEnabled, setRrEnabled] = useState(value.reranker.enabled)
  const [rrProvider, setRrProvider] = useState(value.reranker.provider || "jina")
  const [rrModel, setRrModel] = useState(value.reranker.model)
  const [rrBaseUrl, setRrBaseUrl] = useState(value.reranker.baseUrl)
  const [rrApiKeyRef, setRrApiKeyRef] = useState(value.reranker.apiKeyRef)
  const [rrApiKey, setRrApiKey] = useState(value.reranker.apiKey)
  const [wikiCompilerModel, setWikiCompilerModel] = useState(value.wikiCompilerModel || "")

  const [discovery, setDiscovery] = useState<ModelDiscoveryResponse | null>(initialDiscovery)
  const [discovering, setDiscovering] = useState(false)
  const [applyingId, setApplyingId] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [savedFlash, setSavedFlash] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  useEffect(() => {
    setEmbProvider(value.embedding.provider || "openai")
    setEmbModel(value.embedding.model)
    setEmbBaseUrl(value.embedding.baseUrl)
    setEmbDimensions(value.embedding.dimensions ? String(value.embedding.dimensions) : "")
    setEmbApiKeyRef(value.embedding.apiKeyRef)
    setEmbApiKey(value.embedding.apiKey)
    setEmbReuseProfile(value.embedding.reuseProviderProfile || "")
    setRrEnabled(value.reranker.enabled)
    setRrProvider(value.reranker.provider || "jina")
    setRrModel(value.reranker.model)
    setRrBaseUrl(value.reranker.baseUrl)
    setRrApiKeyRef(value.reranker.apiKeyRef)
    setRrApiKey(value.reranker.apiKey)
    setWikiCompilerModel(value.wikiCompilerModel || "")
    setErrorMsg(null)
  }, [value])

  useEffect(() => {
    if (initialDiscovery) setDiscovery(initialDiscovery)
  }, [initialDiscovery])

  const loadDiscovery = useCallback(async () => {
    if (!kbV3Client) return
    setDiscovering(true)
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
      setDiscovering(false)
    }
  }, [kbV3Client, t])

  useEffect(() => {
    if (kbV3Client && !initialDiscovery) {
      void loadDiscovery()
    }
  }, [kbV3Client, initialDiscovery, loadDiscovery])

  const allDiscoveredProviders = useMemo<DiscoveredProviderOption[]>(() => {
    const out: DiscoveredProviderOption[] = []
    const seen = new Set<string>()
    for (const item of [...(discoveredProviders || []), ...(discovery?.reusableProviders || [])]) {
      const key = `${item.id}:${item.provider}`.toLowerCase()
      if (seen.has(key)) continue
      seen.add(key)
      out.push(item)
    }
    return out
  }, [discoveredProviders, discovery?.reusableProviders])

  const embeddingProviderOptions = useMemo(
    () =>
      mergeRagProviderOptions({
        baseOptions: BASE_EMBEDDING_PROVIDERS,
        currentProvider: embProvider,
        discoveredProviders: allDiscoveredProviders,
      }),
    [embProvider, allDiscoveredProviders],
  )

  const rerankerProviderOptions = useMemo(
    () =>
      mergeRagProviderOptions({
        baseOptions: BASE_RERANKER_PROVIDERS,
        currentProvider: rrProvider,
        discoveredProviders: allDiscoveredProviders,
      }),
    [rrProvider, allDiscoveredProviders],
  )

  const selectedEmbProvider = resolveSelectedProviderValue(
    embProvider,
    embeddingProviderOptions,
    "openai",
  )
  const selectedRrProvider = resolveSelectedProviderValue(
    rrProvider,
    rerankerProviderOptions,
    "jina",
  )

  const embeddingConfigured = embModel.trim().length > 0
  const effectiveReuseProfile = resolveEmbeddingReuseProfile({
    initialProvider: value.embedding.provider || "openai",
    initialBaseUrl: value.embedding.baseUrl || "",
    currentReuseProfile: embReuseProfile,
    provider: selectedEmbProvider,
    model: embModel,
    baseUrl: embBaseUrl,
    apiKeyRef: embApiKeyRef,
    apiKey: embApiKey,
  })

  const applyDiscoveredToForm = (req: ApplyDiscoveredModelRequest) => {
    if (req.provider) setEmbProvider(req.provider)
    if (req.model) setEmbModel(req.model)
    if (req.baseUrl !== undefined) setEmbBaseUrl(req.baseUrl || "")
    if (req.dimensions) setEmbDimensions(String(req.dimensions))
    if (req.apiKeyRef) setEmbApiKeyRef(req.apiKeyRef)
    setEmbApiKey("")
    setEmbReuseProfile(req.reuseProviderProfile || "")
  }

  const handleApplyDiscovered = async (id: string, req: ApplyDiscoveredModelRequest) => {
    if (applyingId) return
    if (!kbV3Client) {
      applyDiscoveredToForm(req)
      return
    }
    setApplyingId(id)
    setErrorMsg(null)
    try {
      const res = await executeSemanticUpgradeApply({
        kbV3Client,
        req,
        onRefreshDatasets,
        onRefreshSettings,
      })
      applyDiscoveredToForm({
        provider: res.ragModels.embedding.provider || req.provider,
        model: res.ragModels.embedding.model || req.model,
        baseUrl: res.ragModels.embedding.baseUrl || req.baseUrl,
        dimensions: res.ragModels.embedding.dimensions ?? req.dimensions,
        apiKeyRef: res.ragModels.embedding.apiKeyRef || req.apiKeyRef,
        reuseProviderProfile:
          res.ragModels.embedding.reuseProviderProfile || req.reuseProviderProfile,
      })
      onToast?.(
        t("knowledgeV3.upgrade.appliedToast", {
          model: res.ragModels.embedding.model || req.model || "",
        }),
      )
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setApplyingId(null)
    }
  }

  const handleSave = async () => {
    setSaving(true)
    setErrorMsg(null)
    try {
      const parsedDim = /^\d+$/.test(embDimensions.trim()) ? Number(embDimensions.trim()) : null
      await onSave({
        embedding: {
          provider: selectedEmbProvider.trim(),
          model: embModel.trim(),
          baseUrl: embBaseUrl.trim(),
          apiKeyRef: embApiKeyRef.trim(),
          apiKey: embApiKey.trim(),
          dimensions: parsedDim && parsedDim > 0 ? parsedDim : null,
          reuseProviderProfile: effectiveReuseProfile,
        },
        reranker: {
          enabled: rrEnabled,
          provider: selectedRrProvider.trim(),
          model: rrModel.trim(),
          baseUrl: rrBaseUrl.trim(),
          apiKeyRef: rrApiKeyRef.trim(),
          apiKey: rrApiKey.trim(),
        },
        wikiCompilerModel: wikiCompilerModel.trim(),
      })
      setSavedFlash(true)
      window.setTimeout(() => setSavedFlash(false), 1800)
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err)
      setErrorMsg(t("ragModels.saveFailed", { message }))
    } finally {
      setSaving(false)
    }
  }

  const handleInputKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (ime.shouldIgnoreKeyDown(e)) return
    if (e.key === "Enter" && (e.metaKey || e.ctrlKey)) {
      e.preventDefault()
      void handleSave()
    }
  }

  const ollamaModels = discovery?.ollama?.reachable ? discovery.ollama.installedModels || [] : []
  const showDiscoveryPanel =
    Boolean(kbV3Client) || allDiscoveredProviders.length > 0 || ollamaModels.length > 0

  return (
    <section
      data-testid="rag-models-section"
      className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-5 shadow-[var(--ai4j-shadow-sm)]"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2">
            <Database className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
              {t("ragModels.sectionTitle")}
            </h3>
          </div>
          <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("ragModels.sectionSubtitle")}
          </p>
        </div>

        <span
          className={cn(
            "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[11px] font-medium",
            embeddingConfigured
              ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
              : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-success)]",
          )}
        >
          <span
            className="h-1.5 w-1.5 rounded-full"
            style={{
              backgroundColor: embeddingConfigured
                ? "var(--ai4j-accent)"
                : "var(--ai4j-success)",
            }}
          />
          {embeddingConfigured ? t("ragModels.statusHybrid") : t("ragModels.statusBm25")}
        </span>
      </div>

      {/* Zero-Config BM25 Notice */}
      <div className="mt-4 flex items-start gap-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-3">
        <Info className="mt-0.5 h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
        <div className="min-w-0">
          <div className="text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
            {t("ragModels.bm25NoticeTitle")}
          </div>
          <p className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("ragModels.bm25NoticeDesc")}
          </p>
        </div>
      </div>

      {/* Integrated V3 1-Click Provider & Ollama Discovery */}
      {showDiscoveryPanel && (
        <RagModelsDiscoveryBar
          canRefresh={Boolean(kbV3Client)}
          discovering={discovering}
          applyingId={applyingId}
          providers={allDiscoveredProviders}
          discovery={discovery}
          onRefresh={() => void loadDiscovery()}
          onApplyOption={(id, req) => void handleApplyDiscovered(id, req)}
        />
      )}

      <div className="mt-4 grid grid-cols-1 gap-4 lg:grid-cols-2">
        {/* Embedding Model Card */}
        <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4">
          <div className="flex flex-wrap items-center justify-between gap-2 text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            <span className="inline-flex items-center gap-2">
              <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span>{t("ragModels.embeddingTitle")}</span>
            </span>
            {effectiveReuseProfile && (
              <span
                data-testid="rag-reuse-profile-pill"
                className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)]"
              >
                <span>
                  {t("knowledgeV3.upgrade.reuseProfileBadge", {
                    profile: effectiveReuseProfile,
                  })}
                </span>
                <button
                  type="button"
                  data-testid="rag-reuse-profile-detach-btn"
                  onClick={() => setEmbReuseProfile("")}
                  title={t("knowledgeV3.upgrade.detachReuseProfileBtn")}
                  className="inline-flex items-center gap-0.5 rounded-full px-1 py-0.5 text-[10px] hover:bg-[var(--ai4j-surface-0)] cursor-pointer"
                >
                  <X className="h-2.5 w-2.5" />
                  <span>{t("knowledgeV3.upgrade.detachReuseProfileBtn")}</span>
                </button>
              </span>
            )}
          </div>

          <div className="grid grid-cols-2 gap-2.5">
            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.providerLabel")}
              </label>
              <select
                data-testid="rag-embedding-provider-select"
                value={selectedEmbProvider}
                onChange={(e) => setEmbProvider(e.target.value)}
                className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)]"
              >
                {embeddingProviderOptions.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.label}
                  </option>
                ))}
              </select>
            </div>
            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.dimensionsLabel")}
              </label>
              <Input
                value={embDimensions}
                onChange={(e) => setEmbDimensions(e.target.value)}
                onKeyDown={handleInputKeyDown}
                {...ime.compositionProps}
                placeholder={t("ragModels.dimensionsPlaceholder")}
                className="h-8 font-mono text-[12px]"
              />
            </div>
          </div>

          <div>
            <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
              {t("ragModels.modelLabel")}
            </label>
            <Input
              value={embModel}
              onChange={(e) => setEmbModel(e.target.value)}
              onKeyDown={handleInputKeyDown}
              {...ime.compositionProps}
              placeholder={t("ragModels.embeddingModelPlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
          </div>

          <div>
            <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
              {t("ragModels.baseUrlLabel")}
            </label>
            <Input
              value={embBaseUrl}
              onChange={(e) => setEmbBaseUrl(e.target.value)}
              onKeyDown={handleInputKeyDown}
              {...ime.compositionProps}
              placeholder={t("ragModels.baseUrlPlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
          </div>

          <div className="grid grid-cols-2 gap-2.5">
            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.apiKeyRefLabel")}
              </label>
              <Input
                value={embApiKeyRef}
                onChange={(e) => setEmbApiKeyRef(e.target.value)}
                onKeyDown={handleInputKeyDown}
                {...ime.compositionProps}
                placeholder={t("ragModels.apiKeyRefPlaceholder")}
                className="h-8 font-mono text-[12px]"
              />
            </div>
            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.apiKeyLabel")}
              </label>
              <Input
                type="password"
                value={embApiKey}
                onChange={(e) => setEmbApiKey(e.target.value)}
                onKeyDown={handleInputKeyDown}
                {...ime.compositionProps}
                placeholder={t("ragModels.apiKeyPlaceholder")}
                className="h-8 font-mono text-[12px]"
              />
            </div>
          </div>
        </div>

        {/* Reranker Model Card */}
        <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4">
          <div className="flex items-center justify-between gap-2">
            <span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
              {t("ragModels.rerankerTitle")}
            </span>
            <label className="inline-flex items-center gap-2 text-[11.5px] text-[var(--ai4j-text-muted)] cursor-pointer">
              <span>{t("ragModels.enableReranker")}</span>
              <Switch checked={rrEnabled} onCheckedChange={setRrEnabled} />
            </label>
          </div>

          <div className={cn("space-y-3 transition-opacity", !rrEnabled && "opacity-55")}>
            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.providerLabel")}
              </label>
              <select
                data-testid="rag-reranker-provider-select"
                value={selectedRrProvider}
                onChange={(e) => setRrProvider(e.target.value)}
                className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)]"
              >
                {rerankerProviderOptions.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.label}
                  </option>
                ))}
              </select>
            </div>

            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.modelLabel")}
              </label>
              <Input
                value={rrModel}
                onChange={(e) => setRrModel(e.target.value)}
                onKeyDown={handleInputKeyDown}
                {...ime.compositionProps}
                placeholder={t("ragModels.rerankerModelPlaceholder")}
                className="h-8 font-mono text-[12px]"
              />
            </div>

            <div>
              <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("ragModels.baseUrlLabel")}
              </label>
              <Input
                value={rrBaseUrl}
                onChange={(e) => setRrBaseUrl(e.target.value)}
                onKeyDown={handleInputKeyDown}
                {...ime.compositionProps}
                placeholder={t("ragModels.baseUrlPlaceholder")}
                className="h-8 font-mono text-[12px]"
              />
            </div>

            <div className="grid grid-cols-2 gap-2.5">
              <div>
                <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {t("ragModels.apiKeyRefLabel")}
                </label>
                <Input
                  value={rrApiKeyRef}
                  onChange={(e) => setRrApiKeyRef(e.target.value)}
                  onKeyDown={handleInputKeyDown}
                  {...ime.compositionProps}
                  placeholder={t("ragModels.apiKeyRefPlaceholder")}
                  className="h-8 font-mono text-[12px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {t("ragModels.apiKeyLabel")}
                </label>
                <Input
                  type="password"
                  value={rrApiKey}
                  onChange={(e) => setRrApiKey(e.target.value)}
                  onKeyDown={handleInputKeyDown}
                  {...ime.compositionProps}
                  placeholder={t("ragModels.apiKeyPlaceholder")}
                  className="h-8 font-mono text-[12px]"
                />
              </div>
            </div>
          </div>
        </div>
      </div>

      {/* Optional Dedicated Wiki Compiler Model (V3) */}
      <div className="mt-4 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4 space-y-2">
        <label className="block text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledgeV3.upgrade.wikiCompilerModelLabel")}
        </label>
        <Input
          value={wikiCompilerModel}
          onChange={(e) => setWikiCompilerModel(e.target.value)}
          onKeyDown={handleInputKeyDown}
          {...ime.compositionProps}
          data-testid="rag-wiki-compiler-model-input"
          placeholder={t("knowledgeV3.upgrade.wikiCompilerModelPlaceholder")}
          className="h-8 font-mono text-[12px]"
        />
        <p className="text-[11px] text-[var(--ai4j-text-muted)]">
          {t("knowledgeV3.upgrade.wikiCompilerModelHint")}
        </p>
      </div>

      {errorMsg && (
        <div
          role="alert"
          data-testid="rag-models-error"
          className="mt-4 rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3.5 py-2.5 text-[12px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      <div className="mt-4 flex items-center justify-end gap-2">
        <Button variant="primary" size="sm" disabled={saving} onClick={() => void handleSave()}>
          {savedFlash ? <Check className="h-3.5 w-3.5" /> : <Save className="h-3.5 w-3.5" />}
          <span>{savedFlash ? t("ragModels.savedButton") : t("ragModels.saveButton")}</span>
        </Button>
      </div>
    </section>
  )
}
