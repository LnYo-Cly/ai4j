import { AlertTriangle, Check, Clock, Edit3, Loader2, Play, Server, ShieldCheck, X } from "lucide-react"
import { useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  buildClientFallbackDryRun,
  buildClientFallbackProposal,
  createDefaultScheduleAutomationClient,
  type ScheduleAutomationClient,
} from "@/api/scheduleAutomationClient"
import type { ScheduleDryRunPreview, SchedulePlanProposal } from "@/api/scheduleTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"

export interface ScheduleProposalCardProps {
  automationClient?: ScheduleAutomationClient
  availableHostIds?: string[]
  defaultProjectId?: string
  defaultTimeZone?: string
  initialIntent?: string
  initialProposal?: SchedulePlanProposal | null
  busy?: boolean
  onEnableProposal?: (proposal: SchedulePlanProposal) => Promise<void> | void
  onCancel?: () => void
  variant?: "card" | "flat"
  className?: string
}

const TIMEZONE_FALLBACK = "Asia/Shanghai"
const OP_KEY_MAP: Record<string, string> = {
  RUN_SPECIFIED_TESTS: "harness.system.opRunSpecifiedTests",
  READ_LOGS: "harness.system.opReadLogs",
  CHECK_SERVICE_HEALTH: "harness.system.opCheckServiceHealth",
  READ_METRICS: "harness.system.opReadMetrics",
  APPLY_SINGLE_REPAIR_PATCH: "harness.system.opApplySingleRepair",
}

function detectBrowserTimeZone(): string {
  try {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone
    return tz && tz.includes("/") ? tz : TIMEZONE_FALLBACK
  } catch {
    return TIMEZONE_FALLBACK
  }
}

export function ScheduleProposalCard({
  automationClient,
  availableHostIds,
  defaultProjectId,
  defaultTimeZone,
  initialIntent = "",
  initialProposal = null,
  busy = false,
  onEnableProposal,
  onCancel,
  variant = "card",
  className,
}: ScheduleProposalCardProps) {
  const flat = variant === "flat"
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const colon = isEn ? ": " : "："
  const clientRef = useRef<ScheduleAutomationClient | null>(automationClient ?? null)
  if (automationClient && clientRef.current !== automationClient) {
    clientRef.current = automationClient
  }
  const getClient = () => {
    if (!clientRef.current) {
      clientRef.current = createDefaultScheduleAutomationClient()
    }
    return clientRef.current
  }

  // Local draft state is intentionally detached from parent re-renders so open forms never reset user edits.
  const [intent, setIntent] = useState(initialIntent)
  const [proposal, setProposal] = useState<SchedulePlanProposal | null>(initialProposal)
  const [editing, setEditing] = useState(false)
  const [dryRunPreview, setDryRunPreview] = useState<ScheduleDryRunPreview | null>(null)
  const [planning, setPlanning] = useState(false)
  const [dryRunning, setDryRunning] = useState(false)
  const [enabling, setEnabling] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  const effectiveTz = defaultTimeZone || detectBrowserTimeZone()
  const formatOp = (op: string) => {
    const key = OP_KEY_MAP[op]
    return key ? t(key) : op
  }

  const handleGenerate = async () => {
    const trimmed = intent.trim()
    if (!trimmed) return
    setPlanning(true)
    setErrorMsg(null)
    setDryRunPreview(null)
    try {
      const resp = await getClient().proposeSchedule({
        intent: trimmed,
        projectId: defaultProjectId,
        timeZone: effectiveTz,
        availableHostIds,
      })
      setProposal(resp.proposal)
      setEditing(false)
    } catch {
      const fallback = buildClientFallbackProposal(trimmed, {
        projectId: defaultProjectId,
        timeZone: effectiveTz,
        availableHostIds,
      })
      setProposal(fallback)
      setEditing(false)
    } finally {
      setPlanning(false)
    }
  }

  const handleDryRun = async () => {
    if (!proposal) return
    setDryRunning(true)
    setErrorMsg(null)
    try {
      const resp = await getClient().dryRunSchedule({
        name: proposal.name,
        projectId: proposal.projectId,
        timeZone: proposal.timeZone,
        cronExpression: proposal.cronExpression,
        checkCommand: proposal.checkCommand,
        allowedOperations: proposal.allowedOperations,
        writeCapable: proposal.writeCapable,
        assignedHostId: proposal.assignedHostId,
        maxRunsPerDay: proposal.maxRunsPerDay,
        maxDurationSeconds: proposal.maxDurationSeconds,
      })
      setDryRunPreview(resp.preview)
    } catch {
      setDryRunPreview(buildClientFallbackDryRun(proposal))
    } finally {
      setDryRunning(false)
    }
  }

  const handleEnable = async () => {
    if (!proposal || !onEnableProposal) return
    setEnabling(true)
    setErrorMsg(null)
    try {
      await onEnableProposal(proposal)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setEnabling(false)
    }
  }

  const handleCancel = () => {
    setProposal(null)
    setDryRunPreview(null)
    setEditing(false)
    setErrorMsg(null)
    onCancel?.()
  }

  const patchProposal = (patch: Partial<SchedulePlanProposal>) => {
    setProposal((prev) => (prev ? { ...prev, ...patch } : prev))
  }

  const isUnassignedHost = Boolean(
    proposal && (!proposal.canRun || !proposal.assignedHostId || proposal.assignedHostId === "UNASSIGNED_HOST"),
  )

  return (
    <div
      data-testid="schedule-nl-planner"
      className={cn(
        flat
          ? "flex flex-col gap-3"
          : "flex flex-col gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4",
        className,
      )}
    >
      <div className="flex flex-col gap-2">
        {!flat && (
          <label
            htmlFor="schedule-nl-intent-input"
            className="text-xs font-medium text-[var(--ai4j-text-secondary)]"
          >
            {t("harness.system.nlIntentLabel")}
          </label>
        )}
        <div className="flex flex-col gap-2 sm:flex-row sm:items-center">
          <Input
            id="schedule-nl-intent-input"
            data-testid="schedule-nl-intent-input"
            aria-label={t("harness.system.nlIntentLabel")}
            value={intent}
            onChange={(e) => setIntent(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && intent.trim() && !planning) {
                e.preventDefault()
                void handleGenerate()
              }
            }}
            placeholder={t("harness.system.nlIntentPlaceholder")}
            className={cn("flex-1", flat ? "h-9 rounded-lg border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] text-xs" : "text-[14px]")}
          />
          <Button
            type="button"
            variant={flat ? (intent.trim() ? "default" : "outline") : "primary"}
            size="sm"
            data-testid="schedule-nl-generate-btn"
            disabled={!intent.trim() || planning || busy}
            onClick={() => void handleGenerate()}
          >
            {planning ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Clock className="h-3.5 w-3.5" />}
            <span>{t(planning ? "harness.system.nlGenerating" : "harness.system.nlGenerateBtn")}</span>
          </Button>
        </div>
      </div>

      {errorMsg && (
        <div
          role="alert"
          className="rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      {proposal && (
        <section
          data-testid="schedule-proposal-card"
          aria-label={t("harness.system.nlProposalTitle")}
          className="flex flex-col gap-3 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3.5"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex min-w-0 flex-wrap items-center gap-2">
              <span className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                {proposal.name}
              </span>
              <Badge variant="blue">{t("harness.system.nlReadOnlyBadge")}</Badge>
              <span className="rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-secondary)]">
                {proposal.cronExpression}
              </span>
            </div>
            <span className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">
              {proposal.proposalId}
            </span>
          </div>

          {isUnassignedHost && (
            <div
              data-testid="schedule-unassigned-host-warning"
              role="status"
              className="flex items-start gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-warning)]"
            >
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
              <span>{proposal.hostWarning || t("harness.system.nlUnassignedHostWarning")}</span>
            </div>
          )}

          {editing ? (
            <div
              data-testid="schedule-proposal-edit-form"
              className="grid grid-cols-1 gap-2.5 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3 sm:grid-cols-2"
            >
              <div className="flex flex-col gap-1">
                <label className="text-[12px] text-[var(--ai4j-text-muted)]">{t("harness.system.nlProjectLabel")}</label>
                <Input
                  data-testid="schedule-edit-project"
                  value={proposal.projectId}
                  onChange={(e) => patchProposal({ projectId: e.target.value })}
                  className="text-[12px]"
                />
              </div>
              <div className="flex flex-col gap-1">
                <label className="text-[12px] text-[var(--ai4j-text-muted)]">{t("harness.system.nlTimeZoneLabel")}</label>
                <Input
                  data-testid="schedule-edit-timezone"
                  value={proposal.timeZone}
                  onChange={(e) => patchProposal({ timeZone: e.target.value })}
                  className="font-mono text-[12px]"
                />
              </div>
              <div className="flex flex-col gap-1">
                <label className="text-[12px] text-[var(--ai4j-text-muted)]">{t("harness.system.scheduleCronLabel")}</label>
                <Input
                  data-testid="schedule-edit-cron"
                  value={proposal.cronExpression}
                  onChange={(e) => patchProposal({ cronExpression: e.target.value })}
                  className="font-mono text-[12px]"
                />
              </div>
              <div className="flex flex-col gap-1">
                <label className="text-[12px] text-[var(--ai4j-text-muted)]">{t("harness.system.scheduleCheckCmdLabel")}</label>
                <Input
                  data-testid="schedule-edit-check-cmd"
                  value={proposal.checkCommand ?? ""}
                  onChange={(e) => patchProposal({ checkCommand: e.target.value })}
                  className="font-mono text-[12px]"
                />
              </div>
              <div className="flex flex-col gap-1">
                <label className="text-[12px] text-[var(--ai4j-text-muted)]">
                  {t("harness.system.nlQuotaLabel")}
                  {isEn ? ` (${t("harness.system.nlQuotaRunsUnit")})` : `（${t("harness.system.nlQuotaRunsUnit")}）`}
                </label>
                <Input
                  type="number"
                  min={1}
                  max={288}
                  data-testid="schedule-edit-max-runs"
                  value={proposal.maxRunsPerDay}
                  onChange={(e) => patchProposal({ maxRunsPerDay: Math.max(1, Number(e.target.value) || 1) })}
                  className="font-mono text-[12px] tabular-nums"
                />
              </div>
              <div className="flex flex-col gap-1">
                <label className="text-[12px] text-[var(--ai4j-text-muted)]">
                  {t("harness.system.nlQuotaLabel")}
                  {isEn ? ` (${t("harness.system.nlQuotaDurationUnit")})` : `（${t("harness.system.nlQuotaDurationUnit")}）`}
                </label>
                <Input
                  type="number"
                  min={10}
                  max={3600}
                  data-testid="schedule-edit-max-duration"
                  value={proposal.maxDurationSeconds}
                  onChange={(e) => patchProposal({ maxDurationSeconds: Math.max(10, Number(e.target.value) || 60) })}
                  className="font-mono text-[12px] tabular-nums"
                />
              </div>
            </div>
          ) : (
            <div className="grid grid-cols-1 gap-2 text-[12px] sm:grid-cols-2">
              <div className="rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-surface-elevated)] px-3 py-2">
                <div className="text-[var(--ai4j-text-muted)]">{t("harness.system.nlProjectLabel")}</div>
                <div className="mt-0.5 font-medium text-[var(--ai4j-text-primary)]">{proposal.projectId}</div>
              </div>
              <div className="rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-surface-elevated)] px-3 py-2">
                <div className="text-[var(--ai4j-text-muted)]">{t("harness.system.nlTimeZoneLabel")} / {t("harness.system.nlFirstRunLabel")}</div>
                <div className="mt-0.5 font-mono tabular-nums text-[var(--ai4j-text-primary)]">
                  {proposal.timeZone} · {proposal.firstRunAt}
                </div>
              </div>
              <div className="rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-surface-elevated)] px-3 py-2">
                <div className="flex items-center gap-1.5 text-[var(--ai4j-text-muted)]">
                  <Server className="h-3.5 w-3.5" />
                  <span>{t("harness.system.nlHostLabel")}</span>
                </div>
                <div className="mt-0.5 font-mono text-[var(--ai4j-text-primary)]">
                  {isUnassignedHost ? t("harness.system.nlUnassignedHostShort") : proposal.assignedHostId}
                </div>
              </div>
              <div className="rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-surface-elevated)] px-3 py-2">
                <div className="text-[var(--ai4j-text-muted)]">{t("harness.system.nlQuotaLabel")}</div>
                <div data-testid="schedule-proposal-quotas" className="mt-0.5 font-mono tabular-nums text-[var(--ai4j-text-primary)]">
                  {proposal.maxRunsPerDay} {t("harness.system.nlQuotaRunsUnit")} · {proposal.maxDurationSeconds} {t("harness.system.nlQuotaDurationUnit")}
                </div>
              </div>
            </div>
          )}

          <div className="flex flex-wrap items-center gap-1.5 text-[12px]">
            <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span className="text-[var(--ai4j-text-muted)]">{t("harness.system.nlAllowedOpsLabel")}{colon}</span>
            {proposal.allowedOperations.map((op) => (
              <Badge key={op} variant="outline" className="text-[12px]">
                {formatOp(op)}
              </Badge>
            ))}
          </div>

          {dryRunPreview && (
            <div
              data-testid="schedule-dry-run-preview"
              className="flex flex-col gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] p-3 text-[12px]"
            >
              <div className="flex flex-wrap items-center justify-between gap-2 font-medium text-[var(--ai4j-accent-text)]">
                <span>{t("harness.system.nlDryRunPreviewTitle")}</span>
                <span className="font-mono tabular-nums">{dryRunPreview.timeZone}</span>
              </div>
              <ul className="flex flex-col gap-1 text-[var(--ai4j-text-secondary)]">
                {dryRunPreview.simulatedSteps.map((step, i) => (
                  <li key={i} className="font-mono leading-relaxed">
                    {step}
                  </li>
                ))}
              </ul>
              {dryRunPreview.nextTriggers.length > 0 && (
                <div className="flex flex-wrap items-center gap-1.5 pt-1 text-[var(--ai4j-text-muted)]">
                  <span>{t("harness.system.nlNextTriggersLabel")}{colon}</span>
                  {dryRunPreview.nextTriggers.map((ts) => (
                    <span key={ts} className="rounded bg-[var(--ai4j-surface-elevated)] px-1.5 py-0.5 font-mono tabular-nums text-[var(--ai4j-text-primary)]">
                      {ts}
                    </span>
                  ))}
                </div>
              )}
            </div>
          )}

          <div className="flex flex-wrap items-center justify-end gap-2 pt-1">
            <Button
              type="button"
              variant="outline"
              size="sm"
              data-testid="schedule-dry-run-btn"
              disabled={dryRunning || busy}
              onClick={() => void handleDryRun()}
            >
              {dryRunning ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Play className="h-3.5 w-3.5" />}
              <span>{t("harness.system.nlDryRunBtn")}</span>
            </Button>
            <Button
              type="button"
              variant="ghost"
              size="sm"
              data-testid="schedule-proposal-modify-btn"
              onClick={() => setEditing((v) => !v)}
            >
              <Edit3 className="h-3.5 w-3.5" />
              <span>{t(editing ? "harness.system.nlDoneEditBtn" : "harness.system.nlModifyBtn")}</span>
            </Button>
            <Button
              type="button"
              variant="ghost"
              size="sm"
              data-testid="schedule-proposal-cancel-btn"
              onClick={handleCancel}
            >
              <X className="h-3.5 w-3.5" />
              <span>{t("harness.system.nlCancelBtn")}</span>
            </Button>
            {onEnableProposal && (
              <Button
                type="button"
                variant="primary"
                size="sm"
                data-testid="schedule-proposal-enable-btn"
                disabled={enabling || busy}
                onClick={() => void handleEnable()}
              >
                {enabling ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />}
                <span>{t("harness.system.nlEnableBtn")}</span>
              </Button>
            )}
          </div>
        </section>
      )}
    </div>
  )
}
