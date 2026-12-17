import { BookOpen, ChevronDown, ChevronRight, Database, SlidersHorizontal, Sparkles, X } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { executeSemanticUpgradeApply } from "@/components/knowledge/KnowledgeSemanticUpgradePopover"
import { RagModelsConfigModal, type RagEditModalKind, type RagModelsDraft } from "@/components/settings/RagModelsConfigModal"
import { SETTINGS_CARD_CLS, SettingsAlert, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { resolveEmbeddingReuseProfile } from "@/lib/knowledgeV3Utils"
import { BASE_EMBEDDING_PROVIDERS, BASE_RERANKER_PROVIDERS, formatRagProviderLabel, mergeRagProviderOptions, resolveSelectedProviderValue } from "@/lib/ragProviders"
import { cn } from "@/lib/utils"
import type { RagModelsSettings } from "@/types/knowledge"
import type { ApplyDiscoveredModelRequest, DiscoveredProviderOption, ModelDiscoveryResponse } from "@/types/knowledgeV3"

export interface RagModelsSectionProps {
  value: RagModelsSettings
  onSave: (next: RagModelsSettings) => Promise<void>
  kbV3Client?: KnowledgeV3ApiClient
  initialDiscovery?: ModelDiscoveryResponse | null
  discoveredProviders?: DiscoveredProviderOption[]
  initialExpanded?: boolean
  initialModal?: RagEditModalKind
  onRefreshDatasets?: () => Promise<void>
  onRefreshSettings?: () => Promise<void>
  onToast?: (msg: string) => void
}

const toDraft = (v: RagModelsSettings): RagModelsDraft => ({
  embedding: { ...v.embedding, provider: v.embedding.provider || "openai", reuseProviderProfile: v.embedding.reuseProviderProfile || "" },
  reranker: { ...v.reranker, provider: v.reranker.provider || "jina" },
  wikiCompilerModel: v.wikiCompilerModel || "",
  dimText: v.embedding.dimensions ? String(v.embedding.dimensions) : "",
})

export function RagModelsSection({
  value, onSave, kbV3Client, initialDiscovery = null, discoveredProviders,
  initialExpanded, initialModal = null, onRefreshDatasets, onRefreshSettings, onToast,
}: RagModelsSectionProps) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState<RagModelsDraft>(() => toDraft(value))
  const [discovery, setDiscovery] = useState<ModelDiscoveryResponse | null>(initialDiscovery)
  const [expanded, setExpanded] = useState<boolean>(() =>
    initialExpanded ?? Boolean(value.embedding.model.trim() || value.reranker.enabled || value.wikiCompilerModel?.trim()),
  )
  const [editModal, setEditModal] = useState<RagEditModalKind>(initialModal)
  const [ui, setUi] = useState({ discovering: false, applyingId: null as string | null, saving: false, savedFlash: false, errorMsg: null as string | null })

  const patchUi = useCallback((p: Partial<typeof ui>) => setUi((prev) => ({ ...prev, ...p })), [])
  const patchEmb = useCallback(({ dimText, ...emb }: Partial<RagModelsSettings["embedding"]> & { dimText?: string }) => {
    setDraft((prev) => ({ ...prev, dimText: dimText ?? prev.dimText, embedding: { ...prev.embedding, ...emb } }))
  }, [])
  const patchRr = useCallback((p: Partial<RagModelsSettings["reranker"]>) => {
    setDraft((prev) => ({ ...prev, reranker: { ...prev.reranker, ...p } }))
  }, [])

  useEffect(() => {
    setDraft(toDraft(value))
    patchUi({ errorMsg: null })
  }, [value, patchUi])
  useEffect(() => { if (initialDiscovery) setDiscovery(initialDiscovery) }, [initialDiscovery])

  const loadDiscovery = useCallback(async () => {
    if (!kbV3Client) return
    patchUi({ discovering: true, errorMsg: null })
    try {
      setDiscovery(await kbV3Client.discoverModels())
    } catch (err) {
      patchUi({ errorMsg: t("knowledgeV3.upgrade.discoverFailed", { message: toErrMsg(err) }) })
    } finally {
      patchUi({ discovering: false })
    }
  }, [kbV3Client, patchUi, t])

  useEffect(() => {
    if (kbV3Client && !initialDiscovery && editModal === "embedding" && !discovery) {
      void loadDiscovery()
    }
  }, [kbV3Client, initialDiscovery, editModal, discovery, loadDiscovery])

  const allProviders = useMemo(() => {
    const seen = new Set<string>()
    return [...(discoveredProviders || []), ...(discovery?.reusableProviders || [])].filter((item) => {
      const key = `${item.id}:${item.provider}`.toLowerCase()
      return !seen.has(key) && Boolean(seen.add(key))
    })
  }, [discoveredProviders, discovery?.reusableProviders])

  const embOpts = useMemo(
    () => mergeRagProviderOptions({ baseOptions: BASE_EMBEDDING_PROVIDERS, currentProvider: draft.embedding.provider, discoveredProviders: allProviders }),
    [draft.embedding.provider, allProviders],
  )
  const rrOpts = useMemo(
    () => mergeRagProviderOptions({ baseOptions: BASE_RERANKER_PROVIDERS, currentProvider: draft.reranker.provider, discoveredProviders: allProviders }),
    [draft.reranker.provider, allProviders],
  )
  const selectedEmb = resolveSelectedProviderValue(draft.embedding.provider, embOpts, "openai")
  const selectedRr = resolveSelectedProviderValue(draft.reranker.provider, rrOpts, "jina")
  const embConfigured = draft.embedding.model.trim().length > 0
  const effectiveReuseProfile = resolveEmbeddingReuseProfile({
    initialProvider: value.embedding.provider || "openai",
    initialBaseUrl: value.embedding.baseUrl || "",
    currentReuseProfile: draft.embedding.reuseProviderProfile || "",
    provider: selectedEmb,
    model: draft.embedding.model,
    baseUrl: draft.embedding.baseUrl,
    apiKeyRef: draft.embedding.apiKeyRef,
    apiKey: draft.embedding.apiKey,
  })

  const buildPayload = useCallback((nextDraft: RagModelsDraft, reuseProfile: string): RagModelsSettings => {
    const dim = /^\d+$/.test(nextDraft.dimText.trim()) ? Number(nextDraft.dimText.trim()) : null
    const effEmb = resolveSelectedProviderValue(nextDraft.embedding.provider, embOpts, "openai")
    const effRr = resolveSelectedProviderValue(nextDraft.reranker.provider, rrOpts, "jina")
    return {
      embedding: {
        provider: effEmb.trim(),
        model: nextDraft.embedding.model.trim(),
        baseUrl: nextDraft.embedding.baseUrl.trim(),
        apiKeyRef: nextDraft.embedding.apiKeyRef.trim(),
        apiKey: nextDraft.embedding.apiKey.trim(),
        dimensions: dim && dim > 0 ? dim : null,
        reuseProviderProfile: reuseProfile,
      },
      reranker: {
        enabled: nextDraft.reranker.enabled,
        provider: effRr.trim(),
        model: nextDraft.reranker.model.trim(),
        baseUrl: nextDraft.reranker.baseUrl.trim(),
        apiKeyRef: nextDraft.reranker.apiKeyRef.trim(),
        apiKey: nextDraft.reranker.apiKey.trim(),
      },
      wikiCompilerModel: nextDraft.wikiCompilerModel.trim(),
    }
  }, [embOpts, rrOpts])

  const persistDraft = useCallback(async (nextDraft: RagModelsDraft, reuseProfile: string, closeOnSuccess = true) => {
    patchUi({ saving: true, errorMsg: null })
    try {
      await onSave(buildPayload(nextDraft, reuseProfile))
      patchUi({ savedFlash: true })
      window.setTimeout(() => patchUi({ savedFlash: false }), 1500)
      if (closeOnSuccess) setEditModal(null)
    } catch (err) {
      patchUi({ errorMsg: t("ragModels.saveFailed", { message: toErrMsg(err) }) })
    } finally {
      patchUi({ saving: false })
    }
  }, [buildPayload, onSave, patchUi, t])

  const applyToForm = (req: ApplyDiscoveredModelRequest) => patchEmb({
    ...(req.provider ? { provider: req.provider } : {}),
    ...(req.model ? { model: req.model } : {}),
    ...(req.baseUrl !== undefined ? { baseUrl: req.baseUrl || "" } : {}),
    ...(req.dimensions ? { dimText: String(req.dimensions) } : {}),
    ...(req.apiKeyRef ? { apiKeyRef: req.apiKeyRef } : {}),
    apiKey: "",
    reuseProviderProfile: req.reuseProviderProfile || "",
  })

  const handleApplyDiscovered = async (id: string, req: ApplyDiscoveredModelRequest) => {
    if (ui.applyingId) return
    if (!kbV3Client) return applyToForm(req)
    patchUi({ applyingId: id, errorMsg: null })
    try {
      const { embedding: emb } = (await executeSemanticUpgradeApply({ kbV3Client, req, onRefreshDatasets, onRefreshSettings })).ragModels
      applyToForm({
        provider: emb.provider || req.provider,
        model: emb.model || req.model,
        baseUrl: emb.baseUrl || req.baseUrl,
        dimensions: emb.dimensions ?? req.dimensions,
        apiKeyRef: emb.apiKeyRef || req.apiKeyRef,
        reuseProviderProfile: emb.reuseProviderProfile || req.reuseProviderProfile,
      })
      onToast?.(t("knowledgeV3.upgrade.appliedToast", { model: emb.model || req.model || "" }))
    } catch (err) {
      patchUi({ errorMsg: toErrMsg(err) })
    } finally {
      patchUi({ applyingId: null })
    }
  }

  const handleDetachReuseProfile = () => {
    const nextDraft: RagModelsDraft = { ...draft, embedding: { ...draft.embedding, reuseProviderProfile: "" } }
    setDraft(nextDraft)
    void persistDraft(nextDraft, "", false)
  }

  const handleClearEmbedding = () => {
    const nextDraft: RagModelsDraft = {
      ...draft,
      dimText: "",
      embedding: { ...draft.embedding, model: "", baseUrl: "", apiKeyRef: "", apiKey: "", dimensions: null, reuseProviderProfile: "" },
    }
    setDraft(nextDraft)
    void persistDraft(nextDraft, "", true)
  }

  const handleToggleReranker = (enabled: boolean) => {
    const nextDraft: RagModelsDraft = { ...draft, reranker: { ...draft.reranker, enabled } }
    setDraft(nextDraft)
    if (enabled && !nextDraft.reranker.model.trim()) {
      setEditModal("reranker")
      return
    }
    void persistDraft(nextDraft, effectiveReuseProfile, false)
  }

  const embSummary = embConfigured
    ? `${formatRagProviderLabel(selectedEmb)} · ${draft.embedding.model.trim()}`
    : t("ragModels.embeddingUnconfiguredSummary")
  const rerankerSummary = !draft.reranker.enabled
    ? t("ragModels.rerankerDisabledSummary")
    : draft.reranker.model.trim()
      ? `${formatRagProviderLabel(selectedRr)} · ${draft.reranker.model.trim()}`
      : t("ragModels.rerankerPendingModel")
  const wikiSummary = draft.wikiCompilerModel.trim() || t("ragModels.wikiFollowDefault")

  return (
    <section data-testid="rag-models-section" className={cn(SETTINGS_CARD_CLS, "overflow-hidden p-0")}>
      <button
        type="button"
        data-testid="rag-models-toggle"
        aria-expanded={expanded}
        onClick={() => setExpanded((v) => !v)}
        className="flex w-full cursor-pointer flex-wrap items-center justify-between gap-3 px-4 py-3.5 text-left transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
      >
        <Tip content={t("ragModels.sectionSubtitle")}>
          <span className="flex min-w-0 items-center gap-2">
            <Database className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
            <span className="text-[14px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("ragModels.sectionTitle")}</span>
          </span>
        </Tip>
        <span className="flex shrink-0 items-center gap-2">
          <span className={cn("inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium", embConfigured ? "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]")}>
            <span className={cn("h-1.5 w-1.5 rounded-full", embConfigured ? "bg-[var(--ai4j-accent)]" : "bg-[var(--ai4j-success-solid)]")} />
            <span>{t(embConfigured ? "ragModels.statusHybrid" : "ragModels.statusBm25")}</span>
          </span>
          {expanded ? <ChevronDown className="h-4 w-4 text-[var(--ai4j-text-muted)]" /> : <ChevronRight className="h-4 w-4 text-[var(--ai4j-text-muted)]" />}
        </span>
      </button>

      {expanded && (
        <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
          <div data-testid="rag-row-embedding" className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
            <div className="min-w-0 flex-1 space-y-1">
              <div className="flex flex-wrap items-center gap-2">
                <Sparkles className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("ragModels.embeddingTitle")}</span>
                {effectiveReuseProfile && (
                  <span data-testid="rag-reuse-profile-pill" className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">
                    <span>{t("knowledgeV3.upgrade.reuseProfileBadge", { profile: effectiveReuseProfile })}</span>
                    <Tip content={t("knowledgeV3.upgrade.detachReuseProfileBtn")}>
                      <button
                        type="button"
                        data-testid="rag-reuse-profile-detach-btn"
                        disabled={ui.saving}
                        onClick={handleDetachReuseProfile}
                        className="inline-flex cursor-pointer items-center rounded-full p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-surface-0)] hover:text-[var(--ai4j-text-primary)]"
                      >
                        <X className="h-2.5 w-2.5" />
                      </button>
                    </Tip>
                  </span>
                )}
              </div>
              <div className="truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">{embSummary}</div>
            </div>
            <Button
              type="button"
              variant="outline"
              size="sm"
              data-testid="rag-configure-embedding-btn"
              onClick={() => { patchUi({ errorMsg: null }); setEditModal("embedding") }}
            >
              {t("ragModels.configureBtn")}
            </Button>
          </div>

          <div data-testid="rag-row-reranker" className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
            <div className="min-w-0 flex-1 space-y-1">
              <div className="flex items-center gap-2">
                <SlidersHorizontal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("ragModels.rerankerTitle")}</span>
              </div>
              <div className="truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">{rerankerSummary}</div>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {draft.reranker.enabled && (
                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  data-testid="rag-configure-reranker-btn"
                  onClick={() => { patchUi({ errorMsg: null }); setEditModal("reranker") }}
                >
                  {t("ragModels.configureBtn")}
                </Button>
              )}
              <Switch
                data-testid="rag-reranker-switch"
                aria-label={t("ragModels.enableReranker")}
                checked={draft.reranker.enabled}
                disabled={ui.saving}
                onCheckedChange={handleToggleReranker}
              />
            </div>
          </div>

          <div data-testid="rag-row-wiki" className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
            <div className="min-w-0 flex-1 space-y-1">
              <div className="flex items-center gap-2">
                <BookOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("ragModels.wikiRowTitle")}</span>
              </div>
              <div className="truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">{wikiSummary}</div>
            </div>
            <Button
              type="button"
              variant="outline"
              size="sm"
              data-testid="rag-configure-wiki-btn"
              onClick={() => { patchUi({ errorMsg: null }); setEditModal("wiki") }}
            >
              {t("ragModels.configureBtn")}
            </Button>
          </div>

          {ui.savedFlash && !editModal && (
            <div className="px-4 py-2 text-xs text-[var(--ai4j-success)]">{t("ragModels.savedButton")}</div>
          )}
          {ui.errorMsg && !editModal && (
            <div className="px-4 py-3">
              <SettingsAlert role="alert" testId="rag-models-error" icon={null} className="border-[var(--ai4j-danger)]">{ui.errorMsg}</SettingsAlert>
            </div>
          )}
        </div>
      )}

      <RagModelsConfigModal
        kind={editModal}
        draft={draft}
        selectedEmb={selectedEmb}
        selectedRr={selectedRr}
        embOpts={embOpts}
        rrOpts={rrOpts}
        effectiveReuseProfile={effectiveReuseProfile}
        canRefreshDiscovery={Boolean(kbV3Client)}
        discovering={ui.discovering}
        applyingId={ui.applyingId}
        saving={ui.saving}
        savedFlash={ui.savedFlash}
        errorMsg={ui.errorMsg}
        allProviders={allProviders}
        discovery={discovery}
        onClose={() => { setDraft(toDraft(value)); patchUi({ errorMsg: null }); setEditModal(null) }}
        onPatchEmb={patchEmb}
        onPatchRr={patchRr}
        onChangeWikiModel={(wikiCompilerModel) => setDraft((p) => ({ ...p, wikiCompilerModel }))}
        onRefreshDiscovery={() => void loadDiscovery()}
        onApplyDiscovered={(id, req) => void handleApplyDiscovered(id, req)}
        onClearEmbedding={handleClearEmbedding}
        onSave={() => persistDraft(draft, effectiveReuseProfile, true)}
      />
    </section>
  )
}
