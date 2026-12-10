import { Check, Database, Info, Save, Sparkles, X } from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { executeSemanticUpgradeApply } from "@/components/knowledge/KnowledgeSemanticUpgradePopover"
import { RagModelsDiscoveryBar } from "@/components/settings/RagModelsDiscoveryBar"
import { LabeledField, SettingsAlert, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { resolveEmbeddingReuseProfile } from "@/lib/knowledgeV3Utils"
import { BASE_EMBEDDING_PROVIDERS, BASE_RERANKER_PROVIDERS, mergeRagProviderOptions, resolveSelectedProviderValue } from "@/lib/ragProviders"
import { cn } from "@/lib/utils"
import type { RagModelsSettings } from "@/types/knowledge"
import type { ApplyDiscoveredModelRequest, DiscoveredProviderOption, ModelDiscoveryResponse } from "@/types/knowledgeV3"

export interface RagModelsSectionProps {
  value: RagModelsSettings; onSave: (next: RagModelsSettings) => Promise<void>; kbV3Client?: KnowledgeV3ApiClient
  initialDiscovery?: ModelDiscoveryResponse | null; discoveredProviders?: DiscoveredProviderOption[]
  onRefreshDatasets?: () => Promise<void>; onRefreshSettings?: () => Promise<void>; onToast?: (msg: string) => void
}

const SELECT_CLS = "h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)]"
const SUBCARD_CLS = "space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4"
const toDraft = (v: RagModelsSettings) => ({
  embedding: { ...v.embedding, provider: v.embedding.provider || "openai", reuseProviderProfile: v.embedding.reuseProviderProfile || "" },
  reranker: { ...v.reranker, provider: v.reranker.provider || "jina" },
  wikiCompilerModel: v.wikiCompilerModel || "", dimText: v.embedding.dimensions ? String(v.embedding.dimensions) : "",
})

export function RagModelsSection({ value, onSave, kbV3Client, initialDiscovery = null, discoveredProviders, onRefreshDatasets, onRefreshSettings, onToast }: RagModelsSectionProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [draft, setDraft] = useState(() => toDraft(value))
  const [discovery, setDiscovery] = useState<ModelDiscoveryResponse | null>(initialDiscovery)
  const [ui, setUi] = useState({ discovering: false, applyingId: null as string | null, saving: false, savedFlash: false, errorMsg: null as string | null })

  const patchUi = useCallback((p: Partial<typeof ui>) => setUi((prev) => ({ ...prev, ...p })), [])
  const patchEmb = ({ dimText, ...emb }: Partial<RagModelsSettings["embedding"]> & { dimText?: string }) =>
    setDraft((prev) => ({ ...prev, dimText: dimText ?? prev.dimText, embedding: { ...prev.embedding, ...emb } }))
  const patchRr = (p: Partial<RagModelsSettings["reranker"]>) => setDraft((prev) => ({ ...prev, reranker: { ...prev.reranker, ...p } }))

  useEffect(() => {
    setDraft(toDraft(value))
    patchUi({ errorMsg: null })
  }, [value, patchUi])
  useEffect(() => { if (initialDiscovery) setDiscovery(initialDiscovery) }, [initialDiscovery])

  const loadDiscovery = useCallback(async () => {
    if (!kbV3Client) return
    patchUi({ discovering: true, errorMsg: null })
    try { setDiscovery(await kbV3Client.discoverModels()) } catch (err) { patchUi({ errorMsg: t("knowledgeV3.upgrade.discoverFailed", { message: toErrMsg(err) }) }) } finally { patchUi({ discovering: false }) }
  }, [kbV3Client, patchUi, t])

  useEffect(() => { if (kbV3Client && !initialDiscovery) void loadDiscovery() }, [kbV3Client, initialDiscovery, loadDiscovery])

  const allProviders = useMemo(() => {
    const seen = new Set<string>()
    return [...(discoveredProviders || []), ...(discovery?.reusableProviders || [])].filter((item) => {
      const key = `${item.id}:${item.provider}`.toLowerCase()
      return !seen.has(key) && Boolean(seen.add(key))
    })
  }, [discoveredProviders, discovery?.reusableProviders])

  const embOpts = useMemo(() => mergeRagProviderOptions({ baseOptions: BASE_EMBEDDING_PROVIDERS, currentProvider: draft.embedding.provider, discoveredProviders: allProviders }), [draft.embedding.provider, allProviders])
  const rrOpts = useMemo(() => mergeRagProviderOptions({ baseOptions: BASE_RERANKER_PROVIDERS, currentProvider: draft.reranker.provider, discoveredProviders: allProviders }), [draft.reranker.provider, allProviders])
  const selectedEmb = resolveSelectedProviderValue(draft.embedding.provider, embOpts, "openai")
  const selectedRr = resolveSelectedProviderValue(draft.reranker.provider, rrOpts, "jina")
  const embConfigured = draft.embedding.model.trim().length > 0
  const effectiveReuseProfile = resolveEmbeddingReuseProfile({ initialProvider: value.embedding.provider || "openai", initialBaseUrl: value.embedding.baseUrl || "", currentReuseProfile: draft.embedding.reuseProviderProfile || "", provider: selectedEmb, model: draft.embedding.model, baseUrl: draft.embedding.baseUrl, apiKeyRef: draft.embedding.apiKeyRef, apiKey: draft.embedding.apiKey })

  const applyToForm = (req: ApplyDiscoveredModelRequest) => patchEmb({ ...(req.provider ? { provider: req.provider } : {}), ...(req.model ? { model: req.model } : {}), ...(req.baseUrl !== undefined ? { baseUrl: req.baseUrl || "" } : {}), ...(req.dimensions ? { dimText: String(req.dimensions) } : {}), ...(req.apiKeyRef ? { apiKeyRef: req.apiKeyRef } : {}), apiKey: "", reuseProviderProfile: req.reuseProviderProfile || "" })

  const handleApplyDiscovered = async (id: string, req: ApplyDiscoveredModelRequest) => {
    if (ui.applyingId) return
    if (!kbV3Client) return applyToForm(req)
    patchUi({ applyingId: id, errorMsg: null })
    try {
      const { embedding: emb } = (await executeSemanticUpgradeApply({ kbV3Client, req, onRefreshDatasets, onRefreshSettings })).ragModels
      applyToForm({ provider: emb.provider || req.provider, model: emb.model || req.model, baseUrl: emb.baseUrl || req.baseUrl, dimensions: emb.dimensions ?? req.dimensions, apiKeyRef: emb.apiKeyRef || req.apiKeyRef, reuseProviderProfile: emb.reuseProviderProfile || req.reuseProviderProfile })
      onToast?.(t("knowledgeV3.upgrade.appliedToast", { model: emb.model || req.model || "" }))
    } catch (err) { patchUi({ errorMsg: toErrMsg(err) }) } finally { patchUi({ applyingId: null }) }
  }

  const handleSave = async () => {
    patchUi({ saving: true, errorMsg: null })
    try {
      const dim = /^\d+$/.test(draft.dimText.trim()) ? Number(draft.dimText.trim()) : null
      await onSave({
        embedding: { provider: selectedEmb.trim(), model: draft.embedding.model.trim(), baseUrl: draft.embedding.baseUrl.trim(), apiKeyRef: draft.embedding.apiKeyRef.trim(), apiKey: draft.embedding.apiKey.trim(), dimensions: dim && dim > 0 ? dim : null, reuseProviderProfile: effectiveReuseProfile },
        reranker: { enabled: draft.reranker.enabled, provider: selectedRr.trim(), model: draft.reranker.model.trim(), baseUrl: draft.reranker.baseUrl.trim(), apiKeyRef: draft.reranker.apiKeyRef.trim(), apiKey: draft.reranker.apiKey.trim() },
        wikiCompilerModel: draft.wikiCompilerModel.trim(),
      })
      patchUi({ savedFlash: true })
      window.setTimeout(() => patchUi({ savedFlash: false }), 1800)
    } catch (err) { patchUi({ errorMsg: t("ragModels.saveFailed", { message: toErrMsg(err) }) }) } finally { patchUi({ saving: false }) }
  }

  const textInput = (val: string, onChange: (v: string) => void, placeholder: string, opts?: { type?: string; testId?: string }) => (
    <Input type={opts?.type} data-testid={opts?.testId} value={val} onChange={(e) => onChange(e.target.value)} onKeyDown={(e) => {
      if (ime.shouldIgnoreKeyDown(e) || e.key !== "Enter" || (!e.metaKey && !e.ctrlKey)) return
      e.preventDefault()
      void handleSave()
    }} {...ime.compositionProps} placeholder={placeholder} className="h-8 font-mono text-[12px]" />
  )

  const renderEndpoint = (
    selectTestId: string, provider: string, options: Array<{ id: string; label: string }>,
    ep: { model: string; baseUrl: string; apiKeyRef: string; apiKey: string }, modelPh: string,
    onChange: (p: { provider?: string; model?: string; baseUrl?: string; apiKeyRef?: string; apiKey?: string }) => void, extra?: React.ReactNode,
  ) => (
    <>
      <div className={extra ? "grid grid-cols-2 gap-2.5" : undefined}>
        <LabeledField label={t("ragModels.providerLabel")}><select data-testid={selectTestId} value={provider} onChange={(e) => onChange({ provider: e.target.value })} className={SELECT_CLS}>{options.map((p) => <option key={p.id} value={p.id}>{p.label}</option>)}</select></LabeledField>
        {extra}
      </div>
      <LabeledField label={t("ragModels.modelLabel")}>{textInput(ep.model, (model) => onChange({ model }), modelPh)}</LabeledField>
      <LabeledField label={t("ragModels.baseUrlLabel")}>{textInput(ep.baseUrl, (baseUrl) => onChange({ baseUrl }), t("ragModels.baseUrlPlaceholder"))}</LabeledField>
      <div className="grid grid-cols-2 gap-2.5">
        <LabeledField label={t("ragModels.apiKeyRefLabel")}>{textInput(ep.apiKeyRef, (apiKeyRef) => onChange({ apiKeyRef }), t("ragModels.apiKeyRefPlaceholder"))}</LabeledField>
        <LabeledField label={t("ragModels.apiKeyLabel")}>{textInput(ep.apiKey, (apiKey) => onChange({ apiKey }), t("ragModels.apiKeyPlaceholder"), { type: "password" })}</LabeledField>
      </div>
    </>
  )

  return (
    <section data-testid="rag-models-section" className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-5 shadow-[var(--ai4j-shadow-sm)]">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2"><Database className="h-4 w-4 text-[var(--ai4j-accent)]" /><h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{t("ragModels.sectionTitle")}</h3></div>
          <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">{t("ragModels.sectionSubtitle")}</p>
        </div>
        <span className={cn("inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[11px] font-medium", embConfigured ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-success)]")}>
          <span className="h-1.5 w-1.5 rounded-full" style={{ backgroundColor: embConfigured ? "var(--ai4j-accent)" : "var(--ai4j-success)" }} />{t(embConfigured ? "ragModels.statusHybrid" : "ragModels.statusBm25")}
        </span>
      </div>
      <div className="mt-4 flex items-start gap-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-3">
        <Info className="mt-0.5 h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
        <div className="min-w-0"><div className="text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">{t("ragModels.bm25NoticeTitle")}</div><p className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">{t("ragModels.bm25NoticeDesc")}</p></div>
      </div>
      {(Boolean(kbV3Client) || allProviders.length > 0 || Boolean(discovery?.ollama?.reachable && discovery.ollama.installedModels?.length)) && (
        <RagModelsDiscoveryBar canRefresh={Boolean(kbV3Client)} discovering={ui.discovering} applyingId={ui.applyingId} providers={allProviders} discovery={discovery} onRefresh={() => void loadDiscovery()} onApplyOption={(id, req) => void handleApplyDiscovered(id, req)} />
      )}
      <div className="mt-4 grid grid-cols-1 gap-4 lg:grid-cols-2">
        <div className={SUBCARD_CLS}>
          <div className="flex flex-wrap items-center justify-between gap-2 text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            <span className="inline-flex items-center gap-2"><Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("ragModels.embeddingTitle")}</span></span>
            {effectiveReuseProfile && (
              <span data-testid="rag-reuse-profile-pill" className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)]">
                <span>{t("knowledgeV3.upgrade.reuseProfileBadge", { profile: effectiveReuseProfile })}</span>
                <button type="button" data-testid="rag-reuse-profile-detach-btn" onClick={() => patchEmb({ reuseProviderProfile: "" })} title={t("knowledgeV3.upgrade.detachReuseProfileBtn")} className="inline-flex items-center gap-0.5 rounded-full px-1 py-0.5 text-[10px] hover:bg-[var(--ai4j-surface-0)] cursor-pointer"><X className="h-2.5 w-2.5" /><span>{t("knowledgeV3.upgrade.detachReuseProfileBtn")}</span></button>
              </span>
            )}
          </div>
          {renderEndpoint("rag-embedding-provider-select", selectedEmb, embOpts, draft.embedding, t("ragModels.embeddingModelPlaceholder"), patchEmb, <LabeledField label={t("ragModels.dimensionsLabel")}>{textInput(draft.dimText, (dimText) => patchEmb({ dimText }), t("ragModels.dimensionsPlaceholder"))}</LabeledField>)}
        </div>
        <div className={SUBCARD_CLS}>
          <div className="flex items-center justify-between gap-2">
            <span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">{t("ragModels.rerankerTitle")}</span>
            <label className="inline-flex items-center gap-2 text-[11.5px] text-[var(--ai4j-text-muted)] cursor-pointer"><span>{t("ragModels.enableReranker")}</span><Switch checked={draft.reranker.enabled} onCheckedChange={(enabled) => patchRr({ enabled })} /></label>
          </div>
          <div className={cn("space-y-3 transition-opacity", !draft.reranker.enabled && "opacity-55")}>{renderEndpoint("rag-reranker-provider-select", selectedRr, rrOpts, draft.reranker, t("ragModels.rerankerModelPlaceholder"), patchRr)}</div>
        </div>
      </div>
      <div className="mt-4 space-y-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4">
        <label className="block text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{t("knowledgeV3.upgrade.wikiCompilerModelLabel")}</label>
        {textInput(draft.wikiCompilerModel, (wikiCompilerModel) => setDraft((p) => ({ ...p, wikiCompilerModel })), t("knowledgeV3.upgrade.wikiCompilerModelPlaceholder"), { testId: "rag-wiki-compiler-model-input" })}
        <p className="text-[11px] text-[var(--ai4j-text-muted)]">{t("knowledgeV3.upgrade.wikiCompilerModelHint")}</p>
      </div>
      {ui.errorMsg && <SettingsAlert role="alert" testId="rag-models-error" icon={null} className="mt-4 border-[var(--ai4j-danger)]">{ui.errorMsg}</SettingsAlert>}
      <div className="mt-4 flex items-center justify-end gap-2"><Button variant="primary" size="sm" disabled={ui.saving} onClick={() => void handleSave()}>{ui.savedFlash ? <Check className="h-3.5 w-3.5" /> : <Save className="h-3.5 w-3.5" />}<span>{ui.savedFlash ? t("ragModels.savedButton") : t("ragModels.saveButton")}</span></Button></div>
    </section>
  )
}
