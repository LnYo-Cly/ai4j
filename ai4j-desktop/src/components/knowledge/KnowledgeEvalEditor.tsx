import { Loader2, Plus, Save, Sparkles, Trash2 } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { parseCommaList } from "@/lib/knowledgeV2Utils"
import type {
  EvalCaseItem,
  EvalDatasetRecord,
  EvalDatasetSaveRequest,
  GenerateEvalRequest,
} from "@/types/knowledgeV2"

interface DraftCaseRow {
  localKey: string
  caseId?: string
  query: string
  referenceAnswer: string
  expectedDocIdsText: string
  mustContainText: string
  difficulty: string
}

function toDraftRows(cases: EvalCaseItem[] | undefined): DraftCaseRow[] {
  return (cases || []).map((c, idx) => ({
    localKey: c.caseId || `row-${idx}`,
    caseId: c.caseId,
    query: c.query || "",
    referenceAnswer: c.referenceAnswer || "",
    expectedDocIdsText: (c.expectedDocIds || []).join(", "),
    mustContainText: (c.mustContain || []).join(", "),
    difficulty: c.difficulty || "medium",
  }))
}

export interface KnowledgeEvalEditorProps {
  datasetId: string
  evalDataset: EvalDatasetRecord | null
  loading: boolean
  disabled?: boolean
  onSave: (req: EvalDatasetSaveRequest) => Promise<void>
  onGenerate: (req: GenerateEvalRequest) => Promise<void>
}

export function KnowledgeEvalEditor({
  datasetId,
  evalDataset,
  loading,
  disabled = false,
  onSave,
  onGenerate,
}: KnowledgeEvalEditorProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()

  const [rows, setRows] = useState<DraftCaseRow[]>(() => toDraftRows(evalDataset?.cases))
  const [dirty, setDirty] = useState(false)
  const [maxCases, setMaxCases] = useState(6)
  const [overwrite, setOverwrite] = useState(false)
  const [saving, setSaving] = useState(false)
  const [generating, setGenerating] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  useEffect(() => {
    setRows(toDraftRows(evalDataset?.cases))
    setDirty(false)
    setErrorMsg(null)
  }, [datasetId, evalDataset?.updatedAt, evalDataset?.cases.length])

  const updateRow = (localKey: string, patch: Partial<DraftCaseRow>) => {
    setRows((prev) => prev.map((r) => (r.localKey === localKey ? { ...r, ...patch } : r)))
    setDirty(true)
    setErrorMsg(null)
  }

  const handleAddRow = () => {
    const key = `draft-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
    setRows((prev) => [
      ...prev,
      {
        localKey: key,
        query: "",
        referenceAnswer: "",
        expectedDocIdsText: "",
        mustContainText: "",
        difficulty: "medium",
      },
    ])
    setDirty(true)
    setErrorMsg(null)
  }

  const handleDeleteRow = (localKey: string) => {
    setRows((prev) => prev.filter((r) => r.localKey !== localKey))
    setDirty(true)
    setErrorMsg(null)
  }

  const handleSave = async () => {
    if (disabled || saving) return
    setSaving(true)
    setErrorMsg(null)
    try {
      const cases: EvalCaseItem[] = rows
        .filter((r) => r.query.trim().length > 0)
        .map((r) => ({
          caseId: r.caseId,
          query: r.query.trim(),
          dataset: datasetId,
          referenceAnswer: r.referenceAnswer.trim() || undefined,
          expectedDocIds: parseCommaList(r.expectedDocIdsText),
          mustContain: parseCommaList(r.mustContainText),
          difficulty: r.difficulty || "medium",
        }))
      await onSave({
        name: evalDataset?.name,
        version: evalDataset?.version || "1.0",
        description: evalDataset?.description ?? undefined,
        cases,
      })
      setDirty(false)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  const handleGenerate = async () => {
    if (disabled || generating) return
    setGenerating(true)
    setErrorMsg(null)
    try {
      await onGenerate({
        maxCases: Math.max(4, Math.min(12, Math.round(maxCases) || 6)),
        overwrite,
      })
      setDirty(false)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setGenerating(false)
    }
  }

  return (
    <div className="space-y-3" data-testid="kb-eval-editor">
      {/* Header & Seed QA Generator Bar */}
      <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-2.5">
        <div className="flex items-center justify-between gap-2">
          <span className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledgeV2.autoTune.eval.heading")}
          </span>
          <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)]">
            {t("knowledgeV2.autoTune.eval.countBadge", { count: rows.length })}
          </span>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <label className="inline-flex items-center gap-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
            <span>{t("knowledgeV2.autoTune.eval.generateMaxCasesLabel")}</span>
            <Input
              type="number"
              min={4}
              max={12}
              disabled={disabled || generating}
              value={maxCases}
              onChange={(e) => setMaxCases(Number(e.target.value) || 6)}
              {...ime.compositionProps}
              className="h-7 w-16 font-mono text-[11.5px]"
            />
          </label>
          <Button
            variant="secondary"
            size="sm"
            disabled={disabled || generating || loading}
            onClick={() => void handleGenerate()}
          >
            {generating ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            )}
            <span>
              {generating
                ? t("knowledgeV2.autoTune.eval.generating")
                : t("knowledgeV2.autoTune.eval.generateBtn")}
            </span>
          </Button>
          <Button
            variant="ghost"
            size="sm"
            disabled={disabled || loading}
            onClick={handleAddRow}
          >
            <Plus className="h-3.5 w-3.5" />
            <span>{t("knowledgeV2.autoTune.eval.addCaseBtn")}</span>
          </Button>
        </div>

        <label className="flex items-center justify-between gap-2 text-[11px] text-[var(--ai4j-text-muted)] cursor-pointer">
          <span>{t("knowledgeV2.autoTune.eval.generateOverwriteLabel")}</span>
          <Switch
            disabled={disabled || generating}
            checked={overwrite}
            onCheckedChange={setOverwrite}
          />
        </label>
      </div>

      {errorMsg && (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[11.5px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      {loading ? (
        <div className="flex items-center justify-center gap-2 py-8 text-[12px] text-[var(--ai4j-text-muted)]">
          <Loader2 className="h-4 w-4 animate-spin" />
          <span>{t("common.loading")}</span>
        </div>
      ) : rows.length === 0 ? (
        <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-4 text-center space-y-1.5">
          <div className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledgeV2.autoTune.eval.emptyTitle")}
          </div>
          <p className="text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV2.autoTune.eval.emptyDesc")}
          </p>
        </div>
      ) : (
        <div className="space-y-2.5">
          {rows.map((row, idx) => (
            <div
              key={row.localKey}
              data-testid={`kb-eval-case-${idx}`}
              className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5 space-y-2"
            >
              <div className="flex items-center justify-between gap-2">
                <span className="font-mono text-[10.5px] font-semibold text-[var(--ai4j-text-muted)]">
                  #{idx + 1} {row.caseId ? `· ${row.caseId}` : ""}
                </span>
                <div className="flex items-center gap-1.5">
                  <select
                    disabled={disabled}
                    aria-label={t("knowledgeV2.autoTune.eval.difficultyLabel")}
                    value={row.difficulty}
                    onChange={(e) => updateRow(row.localKey, { difficulty: e.target.value })}
                    className="h-6 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-1.5 text-[10.5px] text-[var(--ai4j-text-secondary)]"
                  >
                    <option value="easy">{t("knowledgeV2.autoTune.eval.difficulties.easy")}</option>
                    <option value="medium">{t("knowledgeV2.autoTune.eval.difficulties.medium")}</option>
                    <option value="hard">{t("knowledgeV2.autoTune.eval.difficulties.hard")}</option>
                  </select>
                  <button
                    type="button"
                    disabled={disabled}
                    aria-label={t("knowledgeV2.autoTune.eval.deleteCase")}
                    onClick={() => handleDeleteRow(row.localKey)}
                    className="rounded-md p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] cursor-pointer disabled:opacity-50"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
              </div>

              <div>
                <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.eval.queryLabel")}
                </label>
                <Input
                  disabled={disabled}
                  value={row.query}
                  onChange={(e) => updateRow(row.localKey, { query: e.target.value })}
                  {...ime.compositionProps}
                  placeholder={t("knowledgeV2.autoTune.eval.queryPlaceholder")}
                  className="h-8 text-[12px]"
                />
              </div>

              <div>
                <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.eval.refAnswerLabel")}
                </label>
                <textarea
                  rows={2}
                  disabled={disabled}
                  value={row.referenceAnswer}
                  onChange={(e) => updateRow(row.localKey, { referenceAnswer: e.target.value })}
                  {...ime.compositionProps}
                  placeholder={t("knowledgeV2.autoTune.eval.refAnswerPlaceholder")}
                  className="w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
                />
              </div>

              <div className="grid grid-cols-2 gap-2">
                <div>
                  <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                    {t("knowledgeV2.autoTune.eval.expectedDocsLabel")}
                  </label>
                  <Input
                    disabled={disabled}
                    value={row.expectedDocIdsText}
                    onChange={(e) => updateRow(row.localKey, { expectedDocIdsText: e.target.value })}
                    {...ime.compositionProps}
                    placeholder={t("knowledgeV2.autoTune.eval.expectedDocsPlaceholder")}
                    className="h-7 font-mono text-[11px]"
                  />
                </div>
                <div>
                  <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                    {t("knowledgeV2.autoTune.eval.mustContainLabel")}
                  </label>
                  <Input
                    disabled={disabled}
                    value={row.mustContainText}
                    onChange={(e) => updateRow(row.localKey, { mustContainText: e.target.value })}
                    {...ime.compositionProps}
                    placeholder={t("knowledgeV2.autoTune.eval.mustContainPlaceholder")}
                    className="h-7 text-[11px]"
                  />
                </div>
              </div>
            </div>
          ))}
        </div>
      )}

      {/* Save Bar */}
      <div className="flex items-center justify-between gap-2 pt-1">
        <span className="text-[11px] text-[var(--ai4j-warning)]">
          {dirty ? t("knowledgeV2.autoTune.eval.unsavedHint") : ""}
        </span>
        <Button
          variant="primary"
          size="sm"
          disabled={disabled || saving || loading}
          onClick={() => void handleSave()}
        >
          {saving ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Save className="h-3.5 w-3.5" />}
          <span>
            {saving
              ? t("knowledgeV2.autoTune.eval.saving")
              : t("knowledgeV2.autoTune.eval.saveBtn")}
          </span>
        </Button>
      </div>
    </div>
  )
}
