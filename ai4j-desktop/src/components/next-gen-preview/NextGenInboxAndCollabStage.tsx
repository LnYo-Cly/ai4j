import {
  AlertTriangle,
  ArrowUp,
  Bot,
  CheckCircle2,
  Inbox,
  RefreshCw,
  Search,
  Settings2,
  Shield,
  Sparkles,
  Upload,
  Users,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { filterDecisions } from "@/lib/projectLedgerSource"
import type {
  DecisionEnvelope,
  DelegationView,
  NextGenGroupTab,
  PreviewBotRecord,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
  PreviewGroupChat,
  PreviewProjectRecord,
  SourceHealthAlert,
} from "@/types/nextGenPreview"
import { NextGenDecisionCard } from "./NextGenDecisionCard"

export function NextGenInboxStage({
  projects,
  decisions,
  healthAlerts,
  onReconnectSource,
  onOpenEvidence,
  onOpenCodeDiff,
  onApprove,
  onReject,
  onFlywheelRework,
}: {
  projects: PreviewProjectRecord[]
  decisions: DecisionEnvelope[]
  healthAlerts: SourceHealthAlert[]
  onReconnectSource: (sourceId: string) => void
  onOpenEvidence: (artifact: PreviewEvidenceArtifact, all: PreviewEvidenceArtifact[]) => void
  onOpenCodeDiff: (files: PreviewDiffFile[]) => void
  onApprove: (
    decision: DecisionEnvelope,
    opts?: { autoAllowPeerReadOnly?: boolean; replyText?: string },
  ) => void
  onReject: (decision: DecisionEnvelope) => void
  onFlywheelRework: (decision: DecisionEnvelope) => void
}) {
  const { t } = useTranslation()
  const [projectFilter, setProjectFilter] = useState<string>("all")
  const [kindFilter, setKindFilter] = useState<DecisionEnvelope["kind"] | "all">("all")
  const [query, setQuery] = useState("")
  const [includeResolved, setIncludeResolved] = useState(false)

  const filtered = useMemo(
    () =>
      filterDecisions(decisions, {
        projectId: projectFilter,
        kind: kindFilter,
        includeResolved,
        query,
      }),
    [decisions, projectFilter, kindFilter, includeResolved, query],
  )

  return (
    <div
      data-testid="nextgen-inbox-stage"
      className="min-h-0 flex-1 overflow-y-auto px-6 py-5"
    >
      <div className="mx-auto max-w-4xl space-y-4">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 className="flex items-center gap-2 text-[16px] font-semibold text-[var(--ai4j-text-primary)]">
              <Inbox className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.inbox.title")}</span>
            </h2>
            <p className="mt-0.5 text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.inbox.subtitle")}
            </p>
          </div>
          <label className="flex items-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]">
            <Switch checked={includeResolved} onCheckedChange={setIncludeResolved} />
            <span>{t("nextGenPreview.inbox.showResolved")}</span>
          </label>
        </div>

        {/* Partial-Source Offline / Auth-Expired Banner (slim non-card strip) */}
        {healthAlerts.map((alert) => (
          <div
            key={alert.sourceId}
            data-testid="nextgen-source-health-banner"
            className="flex flex-wrap items-center justify-between gap-3 border-l-2 border-amber-500 bg-amber-500/8 px-3.5 py-2.5 text-[12.5px]"
          >
            <div className="flex min-w-0 items-start gap-2">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-500" />
              <div className="min-w-0">
                <span className="font-medium text-[var(--ai4j-text-primary)]">
                  {t("nextGenPreview.inbox.partialWarningTitle")}（{alert.hubLabel}）
                </span>
                <span className="ml-2 text-[12px] text-[var(--ai4j-text-muted)]">
                  {alert.affectedProjects.join("、")} · {alert.message}
                </span>
              </div>
            </div>
            <Button
              size="sm"
              variant="ghost"
              data-testid="nextgen-reconnect-source-btn"
              onClick={() => onReconnectSource(alert.sourceId)}
            >
              <RefreshCw className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.inbox.reconnectAction")}</span>
            </Button>
          </div>
        ))}

        {/* Lightweight Type Filter Pills + Project Selector + Search (Linear-style Triage Bar) */}
        <div className="flex flex-wrap items-center justify-between gap-2.5">
          <div className="flex flex-wrap items-center gap-1" role="tablist" aria-label="Decision types">
            {(
              [
                { value: "all", label: t("nextGenPreview.inbox.allTypes") },
                { value: "acceptance", label: t("nextGenPreview.inbox.typeAcceptance") },
                { value: "peer_trust", label: t("nextGenPreview.inbox.typePeer") },
                { value: "premise_challenge", label: t("nextGenPreview.inbox.typeChallenge") },
                { value: "escalation", label: t("nextGenPreview.inboxV3.typeEscalation") },
                { value: "decision_proposal", label: t("nextGenPreview.inbox.typeProposal") },
              ] as Array<{ value: DecisionEnvelope["kind"] | "all"; label: string }>
            ).map((pill) => {
              const active = kindFilter === pill.value
              return (
                <button
                  key={pill.value}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  onClick={() => setKindFilter(pill.value)}
                  className={`rounded-lg px-2.5 py-1 text-[12px] transition-colors cursor-pointer ${
                    active
                      ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                      : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"
                  }`}
                >
                  {pill.label}
                </button>
              )
            })}
          </div>
          <div className="flex flex-1 flex-wrap items-center justify-end gap-2">
            <div className="w-40">
              <SelectMenu
                value={projectFilter}
                onValueChange={setProjectFilter}
                options={[
                  { value: "all", label: t("nextGenPreview.inbox.allProjects") },
                  ...projects.map((p) => ({ value: p.id, label: p.name })),
                ]}
              />
            </div>
            <div className="relative min-w-[180px] max-w-[260px] flex-1">
              <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
              <Input
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder={t("nextGenPreview.inbox.searchPlaceholder")}
                className="h-8 pl-8 text-[12px]"
              />
            </div>
          </div>
        </div>

        {/* De-cardified Flat Hairline-Divided Decision Stream */}
        {filtered.length === 0 ? (
          <div className="py-12 text-center">
            <div className="mx-auto flex h-10 w-10 items-center justify-center rounded-xl bg-emerald-500/10 text-emerald-500">
              <CheckCircle2 className="h-5 w-5" />
            </div>
            <h3 className="mt-3 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.inbox.emptyTitle")}
            </h3>
            <p className="mx-auto mt-1 max-w-md text-[12px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.inbox.emptyDesc")}
            </p>
          </div>
        ) : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
            {filtered.map((dec) => (
              <NextGenDecisionCard
                key={dec.id}
                surface="feed"
                decision={dec}
                onOpenEvidence={onOpenEvidence}
                onOpenCodeDiff={onOpenCodeDiff}
                onApprove={onApprove}
                onReject={onReject}
                onFlywheelRework={onFlywheelRework}
              />
            ))}
          </div>
        )}
      </div>
    </div>
  )
}

export function NextGenBotStage({
  bot,
  creating,
  projects,
  onOpenBotConfig,
  onCreateBot,
}: {
  bot: PreviewBotRecord | null
  creating: boolean
  projects: PreviewProjectRecord[]
  onOpenBotConfig: () => void
  onCreateBot: (draft: {
    name: string
    roleTitle: string
    summary: string
    boundProjectId: string | null
    patrolSchedule: string
  }) => void
}) {
  const { t } = useTranslation()
  const [prompt, setPrompt] = useState("")
  const [boundProjectId, setBoundProjectId] = useState<string>("none")
  const [previewReady, setPreviewReady] = useState(false)

  if (creating || !bot) {
    const inferredName =
      prompt.trim().length > 0
        ? `${prompt.trim().slice(0, 12)} Bot`
        : "项目守护 CEO Bot"
    const selectedProj = projects.find((p) => p.id === boundProjectId)

    return (
      <div
        data-testid="nextgen-bot-creator"
        className="min-h-0 flex-1 overflow-y-auto px-6 py-6"
      >
        <div className="mx-auto max-w-2xl space-y-4">
          <div>
            <h2 className="flex items-center gap-2 text-[16px] font-semibold text-[var(--ai4j-text-primary)]">
              <Sparkles className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.bots.creatorTitle")}</span>
            </h2>
            <p className="mt-1 text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.bots.creatorDesc")}
            </p>
          </div>

          <div className="flex flex-wrap gap-2">
            {[
              t("nextGenPreview.bots.templatePatrol"),
              t("nextGenPreview.bots.templateDoc"),
              t("nextGenPreview.bots.templatePersonal"),
            ].map((tpl) => (
              <button
                key={tpl}
                type="button"
                onClick={() => {
                  setPrompt(tpl)
                  setPreviewReady(true)
                }}
                className="rounded-lg bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[12px] text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
              >
                {tpl}
              </button>
            ))}
          </div>

          <div className="space-y-3 border-t border-[var(--ai4j-border-subtle)] pt-4">
            <textarea
              rows={3}
              value={prompt}
              onChange={(e) => setPrompt(e.target.value)}
              placeholder={t("nextGenPreview.bots.promptPlaceholder")}
              className="w-full resize-none rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[13px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
            />
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="w-56">
                <SelectMenu
                  value={boundProjectId}
                  onValueChange={setBoundProjectId}
                  options={[
                    { value: "none", label: t("nextGenPreview.bots.unbound") },
                    ...projects.map((p) => ({ value: p.id, label: p.name })),
                  ]}
                />
              </div>
              <div className="flex items-center gap-2">
                <Button
                  size="sm"
                  variant="ghost"
                  onClick={() => {
                    setPrompt("导入自定义 agent.json 巡检 Bot")
                    setPreviewReady(true)
                  }}
                >
                  <Upload className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.bots.importJson")}</span>
                </Button>
                <Button size="sm" onClick={() => setPreviewReady(true)}>
                  <span>{t("nextGenPreview.bots.generateCard")}</span>
                </Button>
              </div>
            </div>
            <div className="flex items-center gap-1.5 text-[11.5px] text-[var(--ai4j-text-dim)]">
              <Shield className="h-3.5 w-3.5 text-emerald-500" />
              <span>{t("nextGenPreview.bots.singleProjectRule")}</span>
            </div>
          </div>

          {previewReady && (
            <div className="space-y-2.5 border-l-2 border-[var(--ai4j-accent)] pl-4 py-1">
              <div className="flex items-center justify-between">
                <span className="text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
                  {inferredName}
                </span>
                <Badge variant="emerald">{t("nextGenPreview.bots.sleeping")}</Badge>
              </div>
              <p className="text-[12px] text-[var(--ai4j-text-muted)]">
                {prompt.trim() || t("nextGenPreview.bots.templatePatrol")}
              </p>
              <div className="text-[11.5px] text-[var(--ai4j-text-dim)]">
                {selectedProj
                  ? t("nextGenPreview.bots.boundSingle", { project: selectedProj.name })
                  : t("nextGenPreview.bots.unbound")}
              </div>
              <div className="flex justify-end">
                <Button
                  size="sm"
                  data-testid="nextgen-confirm-create-bot"
                  onClick={() => {
                    onCreateBot({
                      name: inferredName,
                      roleTitle: selectedProj ? "常驻项目管家 · 24/7" : "个人私有助理",
                      summary: prompt.trim() || t("nextGenPreview.bots.templatePatrol"),
                      boundProjectId: selectedProj ? selectedProj.id : null,
                      patrolSchedule: "每日 09:00 巡检 · 事件唤醒",
                    })
                    setPrompt("")
                    setPreviewReady(false)
                  }}
                >
                  <CheckCircle2 className="h-3.5 w-3.5" />
                  <span>{t("nextGenPreview.bots.confirmCreate")}</span>
                </Button>
              </div>
            </div>
          )}
        </div>
      </div>
    )
  }

  return (
    <div data-testid="nextgen-bot-stage" className="min-h-0 flex-1 overflow-y-auto px-6 py-6">
      <div className="mx-auto max-w-3xl space-y-6">
        <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] pb-5">
          <div className="space-y-1.5">
            <div className="flex flex-wrap items-center gap-2">
              <Bot className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <h2 className="text-[16px] font-semibold text-[var(--ai4j-text-primary)]">
                {bot.name}
              </h2>
              <Badge variant="emerald">{t("nextGenPreview.bots.sleeping")}</Badge>
            </div>
            <div className="text-[12px] text-[var(--ai4j-text-dim)]">{bot.roleTitle}</div>
            <p className="text-[13px] leading-relaxed text-[var(--ai4j-text-muted)]">
              {bot.summary}
            </p>
            <div className="pt-1">
              <Badge variant={bot.boundProjectName ? "blue" : "default"}>
                {bot.boundProjectName
                  ? t("nextGenPreview.bots.boundSingle", { project: bot.boundProjectName })
                  : t("nextGenPreview.bots.unbound")}
              </Badge>
            </div>
          </div>
          <Button size="sm" variant="outline" onClick={onOpenBotConfig}>
            <Settings2 className="h-3.5 w-3.5" />
            <span>{t("nextGenPreview.bots.settingsTitle")}</span>
          </Button>
        </div>

        <div>
          <h3 className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.bots.activityTitle")}
          </h3>
          <div className="mt-2 divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
            {bot.recentActivity.map((item) => (
              <div
                key={item.id}
                className="flex items-start justify-between gap-3 py-2.5 text-[12.5px]"
              >
                <span className="text-[var(--ai4j-text-primary)]">{item.summary}</span>
                <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                  {item.time}
                </span>
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  )
}

export function NextGenGroupStage({
  group,
  groupTab,
  decisionsById,
  linkedTasks,
  onSendMessage,
  onOpenMembersDrawer,
  onSelectTask,
  onOpenEvidence,
  onOpenCodeDiff,
  onApproveDecision,
  onRejectDecision,
  onFlywheelRework,
}: {
  group: PreviewGroupChat
  groupTab: NextGenGroupTab
  decisionsById: Record<string, DecisionEnvelope>
  linkedTasks: DelegationView[]
  onSendMessage: (groupId: string, content: string) => void
  onOpenMembersDrawer: () => void
  onSelectTask: (task: DelegationView) => void
  onOpenEvidence: (artifact: PreviewEvidenceArtifact, all: PreviewEvidenceArtifact[]) => void
  onOpenCodeDiff: (files: PreviewDiffFile[]) => void
  onApproveDecision: (
    decision: DecisionEnvelope,
    opts?: { autoAllowPeerReadOnly?: boolean; replyText?: string },
  ) => void
  onRejectDecision: (decision: DecisionEnvelope) => void
  onFlywheelRework: (decision: DecisionEnvelope) => void
}) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState("")

  const handleSend = () => {
    const trimmed = draft.trim()
    if (!trimmed) return
    onSendMessage(group.id, trimmed)
    setDraft("")
  }

  if (groupTab === "tasks") {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
        <div className="mx-auto max-w-3xl space-y-2">
          <div className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.groups.linkedTasksTitle")} ({linkedTasks.length})
          </div>
          <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
            {linkedTasks.map((task) => (
              <button
                key={task.id}
                type="button"
                onClick={() => onSelectTask(task)}
                className="flex w-full items-center justify-between gap-3 px-2 py-3.5 text-left transition-colors hover:bg-[var(--ai4j-surface-1)] cursor-pointer"
              >
                <div>
                  <div className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{task.id}</div>
                  <div className="mt-0.5 text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                    {task.title}
                  </div>
                  <div className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">
                    {task.accountableCeo} · {task.executorIdentity}
                  </div>
                </div>
                <Badge variant={task.status === "in_review" ? "violet" : "blue"}>
                  {task.status}
                </Badge>
              </button>
            ))}
          </div>
        </div>
      </div>
    )
  }

  return (
    <div data-testid="nextgen-group-stage" className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-6 py-2.5">
        <span className="truncate text-[12px] text-[var(--ai4j-text-muted)]">
          {group.description}
        </span>
        <button
          type="button"
          onClick={onOpenMembersDrawer}
          className="inline-flex shrink-0 items-center gap-1.5 rounded-lg px-2.5 py-1 text-[12px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <Users className="h-3.5 w-3.5" />
          <span>{t("nextGenPreview.groups.membersCount", { count: group.members.length })}</span>
        </button>
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-4">
        <div className="mx-auto max-w-3xl divide-y divide-[var(--ai4j-border-subtle)]">
          {group.messages.map((msg) => {
            const linkedDecision = msg.decisionId ? decisionsById[msg.decisionId] : undefined
            return (
              <div key={msg.id} className="space-y-3 py-4 first:pt-1">
                <div>
                  <div className="flex items-center justify-between gap-2 text-[12px]">
                    <div className="flex items-center gap-2">
                      <Badge variant={msg.senderKind === "bot" ? "blue" : "default"}>
                        {msg.senderName}
                      </Badge>
                      <span className="text-[11px] text-[var(--ai4j-text-dim)]">
                        {msg.senderRole}
                      </span>
                    </div>
                    <span className="text-[11px] text-[var(--ai4j-text-dim)]">{msg.timestamp}</span>
                  </div>
                  <p className="mt-2 text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
                    {msg.content}
                  </p>
                </div>
                {linkedDecision && (
                  <NextGenDecisionCard
                    compact
                    decision={linkedDecision}
                    onOpenEvidence={onOpenEvidence}
                    onOpenCodeDiff={onOpenCodeDiff}
                    onApprove={onApproveDecision}
                    onReject={onRejectDecision}
                    onFlywheelRework={onFlywheelRework}
                  />
                )}
              </div>
            )
          })}
        </div>
      </div>

      <div className="shrink-0 px-4 pt-1 pb-4 sm:px-6">
        <div className="mx-auto flex max-w-3xl items-center gap-2 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3.5 py-2 shadow-[0_2px_12px_rgba(15,23,42,0.04)]">
          <input
            type="text"
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") handleSend()
            }}
            placeholder={t("nextGenPreview.groups.composerPlaceholder")}
            className="flex-1 bg-transparent text-[13px] text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]"
          />
          <Button size="sm" disabled={!draft.trim()} onClick={handleSend}>
            <ArrowUp className="h-3.5 w-3.5" />
            <span>{t("nextGenPreview.groups.send")}</span>
          </Button>
        </div>
      </div>
    </div>
  )
}
