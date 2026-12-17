import { Check, ChevronDown, ChevronRight, RotateCcw, Save, X } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { RagModelsDiscoveryBar } from "@/components/settings/RagModelsDiscoveryBar"
import { LabeledField, SettingsAlert } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Tip } from "@/components/ui/tooltip"
import { useImeGuard } from "@/hooks/useImeGuard"
import type { RagProviderOption } from "@/lib/ragProviders"
import type { RagModelsSettings } from "@/types/knowledge"
import type { ApplyDiscoveredModelRequest, DiscoveredProviderOption, ModelDiscoveryResponse } from "@/types/knowledgeV3"

export type RagEditModalKind = "embedding" | "reranker" | "wiki" | null

export interface RagModelsDraft {
  embedding: RagModelsSettings["embedding"] & { reuseProviderProfile: string }
  reranker: RagModelsSettings["reranker"]
  wikiCompilerModel: string
  dimText: string
}

export interface RagModelsConfigModalProps {
  kind: RagEditModalKind
  draft: RagModelsDraft
  selectedEmb: string
  selectedRr: string
  embOpts: readonly RagProviderOption[]
  rrOpts: readonly RagProviderOption[]
  effectiveReuseProfile: string
  canRefreshDiscovery: boolean
  discovering: boolean
  applyingId: string | null
  saving: boolean
  savedFlash: boolean
  errorMsg: string | null
  allProviders: DiscoveredProviderOption[]
  discovery: ModelDiscoveryResponse | null
  onClose: () => void
  onPatchEmb: (p: Partial<RagModelsSettings["embedding"]> & { dimText?: string }) => void
  onPatchRr: (p: Partial<RagModelsSettings["reranker"]>) => void
  onChangeWikiModel: (next: string) => void
  onRefreshDiscovery: () => void
  onApplyDiscovered: (id: string, req: ApplyDiscoveredModelRequest) => void
  onClearEmbedding: () => void
  onSave: () => Promise<void>
}

const SELECT_CLS =
  "h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-xs text-[var(--ai4j-text-primary)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)]"

export function RagModelsConfigModal({
  kind, draft, selectedEmb, selectedRr, embOpts, rrOpts, effectiveReuseProfile,
  canRefreshDiscovery, discovering, applyingId, saving, savedFlash, errorMsg,
  allProviders, discovery, onClose, onPatchEmb, onPatchRr, onChangeWikiModel,
  onRefreshDiscovery, onApplyDiscovered, onClearEmbedding, onSave,
}: RagModelsConfigModalProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [advancedOpen, setAdvancedOpen] = useState(false)

  useEffect(() => {
    if (kind === "embedding") {
      setAdvancedOpen(Boolean(!effectiveReuseProfile && (draft.embedding.baseUrl.trim() || draft.embedding.apiKeyRef.trim() || draft.dimText.trim())))
    } else if (kind === "reranker") {
      setAdvancedOpen(Boolean(draft.reranker.baseUrl.trim() || draft.reranker.apiKeyRef.trim()))
    } else {
      setAdvancedOpen(false)
    }
  }, [kind, effectiveReuseProfile, draft.embedding.baseUrl, draft.embedding.apiKeyRef, draft.dimText, draft.reranker.baseUrl, draft.reranker.apiKeyRef])

  const textInput = (val: string, onChange: (v: string) => void, placeholder: string, opts?: { type?: string; testId?: string }) => (
    <Input
      type={opts?.type}
      data-testid={opts?.testId}
      value={val}
      onChange={(e) => onChange(e.target.value)}
      onKeyDown={(e) => {
        if (ime.shouldIgnoreKeyDown(e) || e.key !== "Enter" || (!e.metaKey && !e.ctrlKey)) return
        e.preventDefault()
        void onSave()
      }}
      {...ime.compositionProps}
      placeholder={placeholder}
      className="h-8 font-mono text-[12px]"
    />
  )

  const title = kind === "embedding"
    ? t("ragModels.embeddingModalTitle")
    : kind === "reranker"
      ? t("ragModels.rerankerModalTitle")
      : t("ragModels.wikiModalTitle")

  const showDiscovery = kind === "embedding" && (canRefreshDiscovery || allProviders.length > 0 || Boolean(discovery?.ollama?.reachable && discovery.ollama.installedModels?.length))

  return (
    <Dialog open={kind !== null} onOpenChange={(next) => { if (!next && !saving) onClose() }}>
      <DialogContent data-testid="rag-config-modal" className="max-w-lg gap-0 overflow-hidden p-0">
        <DialogHeader className="border-b border-[var(--ai4j-border-subtle)] px-5 py-4 pr-12">
          <DialogTitle className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{title}</DialogTitle>
          <DialogDescription className="sr-only">{title}</DialogDescription>
        </DialogHeader>

        <div className="max-h-[68vh] space-y-4 overflow-y-auto px-5 py-4">
          {kind === "embedding" && (
            <>
              {showDiscovery && (
                <RagModelsDiscoveryBar
                  canRefresh={canRefreshDiscovery}
                  discovering={discovering}
                  applyingId={applyingId}
                  providers={allProviders}
                  discovery={discovery}
                  onRefresh={onRefreshDiscovery}
                  onApplyOption={onApplyDiscovered}
                />
              )}

              {effectiveReuseProfile && (
                <div className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-xs">
                  <span data-testid="rag-modal-reuse-profile-pill" className="font-medium text-[var(--ai4j-text-primary)]">
                    {t("knowledgeV3.upgrade.reuseProfileBadge", { profile: effectiveReuseProfile })}
                  </span>
                  <Tip content={t("knowledgeV3.upgrade.detachReuseProfileBtn")}>
                    <button
                      type="button"
                      onClick={() => onPatchEmb({ reuseProviderProfile: "" })}
                      className="inline-flex cursor-pointer items-center gap-1 rounded-md px-1.5 py-0.5 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]"
                    >
                      <X className="h-3 w-3" />
                      <span>{t("knowledgeV3.upgrade.detachReuseProfileBtn")}</span>
                    </button>
                  </Tip>
                </div>
              )}

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <LabeledField label={t("ragModels.providerLabel")}>
                  <select
                    data-testid="rag-embedding-provider-select"
                    value={selectedEmb}
                    onChange={(e) => onPatchEmb({ provider: e.target.value })}
                    className={SELECT_CLS}
                  >
                    {embOpts.map((p) => <option key={p.id} value={p.id}>{p.label}</option>)}
                  </select>
                </LabeledField>
                <LabeledField label={t("ragModels.modelLabel")}>
                  {textInput(draft.embedding.model, (model) => onPatchEmb({ model }), t("ragModels.embeddingModelPlaceholder"), { testId: "rag-embedding-model-input" })}
                </LabeledField>
              </div>

              <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                <button
                  type="button"
                  data-testid="rag-embedding-advanced-toggle"
                  onClick={() => setAdvancedOpen((v) => !v)}
                  className="flex w-full cursor-pointer items-center justify-between text-xs font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"
                >
                  <span>{t("ragModels.advancedEndpointToggle")}</span>
                  {advancedOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                </button>
                {advancedOpen && (
                  <div className="mt-3 space-y-3">
                    <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                      <div className="sm:col-span-2">
                        <LabeledField label={t("ragModels.baseUrlLabel")}>
                          {textInput(draft.embedding.baseUrl, (baseUrl) => onPatchEmb({ baseUrl }), t("ragModels.baseUrlPlaceholder"))}
                        </LabeledField>
                      </div>
                      <LabeledField label={t("ragModels.dimensionsLabel")}>
                        {textInput(draft.dimText, (dimText) => onPatchEmb({ dimText }), t("ragModels.dimensionsPlaceholder"))}
                      </LabeledField>
                    </div>
                    <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                      <LabeledField label={t("ragModels.apiKeyRefLabel")}>
                        {textInput(draft.embedding.apiKeyRef, (apiKeyRef) => onPatchEmb({ apiKeyRef }), t("ragModels.apiKeyRefPlaceholder"))}
                      </LabeledField>
                      <LabeledField label={t("ragModels.apiKeyLabel")}>
                        {textInput(draft.embedding.apiKey, (apiKey) => onPatchEmb({ apiKey }), t("ragModels.apiKeyPlaceholder"), { type: "password" })}
                      </LabeledField>
                    </div>
                  </div>
                )}
              </div>
            </>
          )}

          {kind === "reranker" && (
            <>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <LabeledField label={t("ragModels.providerLabel")}>
                  <select
                    data-testid="rag-reranker-provider-select"
                    value={selectedRr}
                    onChange={(e) => onPatchRr({ provider: e.target.value })}
                    className={SELECT_CLS}
                  >
                    {rrOpts.map((p) => <option key={p.id} value={p.id}>{p.label}</option>)}
                  </select>
                </LabeledField>
                <LabeledField label={t("ragModels.modelLabel")}>
                  {textInput(draft.reranker.model, (model) => onPatchRr({ model }), t("ragModels.rerankerModelPlaceholder"), { testId: "rag-reranker-model-input" })}
                </LabeledField>
              </div>

              <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                <button
                  type="button"
                  data-testid="rag-reranker-advanced-toggle"
                  onClick={() => setAdvancedOpen((v) => !v)}
                  className="flex w-full cursor-pointer items-center justify-between text-xs font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"
                >
                  <span>{t("ragModels.advancedRerankerToggle")}</span>
                  {advancedOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                </button>
                {advancedOpen && (
                  <div className="mt-3 space-y-3">
                    <LabeledField label={t("ragModels.baseUrlLabel")}>
                      {textInput(draft.reranker.baseUrl, (baseUrl) => onPatchRr({ baseUrl }), t("ragModels.baseUrlPlaceholder"))}
                    </LabeledField>
                    <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                      <LabeledField label={t("ragModels.apiKeyRefLabel")}>
                        {textInput(draft.reranker.apiKeyRef, (apiKeyRef) => onPatchRr({ apiKeyRef }), t("ragModels.apiKeyRefPlaceholder"))}
                      </LabeledField>
                      <LabeledField label={t("ragModels.apiKeyLabel")}>
                        {textInput(draft.reranker.apiKey, (apiKey) => onPatchRr({ apiKey }), t("ragModels.apiKeyPlaceholder"), { type: "password" })}
                      </LabeledField>
                    </div>
                  </div>
                )}
              </div>
            </>
          )}

          {kind === "wiki" && (
            <div className="space-y-2.5">
              <Tip content={t("knowledgeV3.upgrade.wikiCompilerModelHint")}>
                <div>
                  <LabeledField label={t("knowledgeV3.upgrade.wikiCompilerModelLabel")}>
                    {textInput(draft.wikiCompilerModel, onChangeWikiModel, t("knowledgeV3.upgrade.wikiCompilerModelPlaceholder"), { testId: "rag-wiki-compiler-model-input" })}
                  </LabeledField>
                </div>
              </Tip>
              {draft.wikiCompilerModel.trim() && (
                <button
                  type="button"
                  onClick={() => onChangeWikiModel("")}
                  className="inline-flex cursor-pointer items-center gap-1 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)]"
                >
                  <RotateCcw className="h-3 w-3" />
                  <span>{t("ragModels.resetWikiToDefault")}</span>
                </button>
              )}
            </div>
          )}

          {errorMsg && <SettingsAlert role="alert" testId="rag-modal-error" icon={null} className="border-[var(--ai4j-danger)]">{errorMsg}</SettingsAlert>}
        </div>

        <DialogFooter className="flex-row items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 px-5 py-3">
          <div>
            {kind === "embedding" && draft.embedding.model.trim() && (
              <Button type="button" variant="ghost" size="sm" disabled={saving} onClick={onClearEmbedding}>
                <RotateCcw className="h-3.5 w-3.5" />
                <span>{t("ragModels.clearToBm25Btn")}</span>
              </Button>
            )}
          </div>
          <div className="flex items-center gap-2">
            <Button type="button" variant="ghost" size="sm" disabled={saving} onClick={onClose}>{t("common.cancel")}</Button>
            <Button type="button" variant="default" size="sm" data-testid="rag-modal-save-btn" disabled={saving} onClick={() => void onSave()}>
              {savedFlash ? <Check className="h-3.5 w-3.5" /> : <Save className="h-3.5 w-3.5" />}
              <span>{savedFlash ? t("ragModels.savedButton") : t("ragModels.saveButton")}</span>
            </Button>
          </div>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
