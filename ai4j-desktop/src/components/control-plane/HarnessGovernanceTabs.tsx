import {
  Activity, AlertCircle, CheckCircle2, ChevronDown, ChevronRight,
  GitBranch, HelpCircle, Loader2, ShieldCheck, XCircle,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { approveAndCompleteTaskAsOwner } from "@/api/icebergClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { formatRelativeTime } from "@/lib/utils"
import { EmptyState, PageShell, SearchField, SectionCard, SectionHeader } from "./controlPlanePrimitives"
import { HarnessRelationsSection } from "./HarnessRelationsSection"
import { formatShortId, type HarnessSubViewContext } from "./harnessShared"

const DEC_STATUS_META: Record<string, ["emerald" | "rose" | "amber", string]> = {
  ACCEPTED: ["emerald", "harness.governance.filterAccepted"],
  FALSIFIED: ["rose", "harness.governance.reckonFalsified"],
  REJECTED: ["rose", "harness.governance.filterRejected"],
}

/** Approvals Queue */
export function HarnessApprovalsTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, client, busyAction, runAction, onNavigate } = ctx
  const [escalationReply, setEscalationReply] = useState<Record<string, string>>({})
  const openEscalations = useMemo(() => (overview?.escalations ?? []).filter((e) => e.status === "OPEN"), [overview?.escalations])
  const proposedDecisions = useMemo(() => (overview?.decisions ?? []).filter((d) => d.status === "PROPOSED"), [overview?.decisions])
  const inReviewTasks = useMemo(() => (overview?.tasks ?? []).filter((item) => item.status === "IN_REVIEW"), [overview?.tasks])
  const act = (key: string, fn: () => Promise<unknown>, toast: string) => void runAction(key, async () => { await fn() }, toast)

  const submitEscalationReply = (id: string) =>
    act(`esc-${id}`, async () => {
      await client.answerEscalation({ escalationId: id, answer: escalationReply[id]?.trim() || "Approved" })
      setEscalationReply((prev) => ({ ...prev, [id]: "" }))
    }, t("harness.governance.repliedToast"))

  if (openEscalations.length + proposedDecisions.length + inReviewTasks.length === 0) {
    return (
      <div className="flex min-h-0 flex-1 items-center justify-center p-8">
        <SectionCard padded className="w-full max-w-md">
          <EmptyState
            icon={<div className="flex h-11 w-11 items-center justify-center rounded-2xl bg-emerald-500/10 text-emerald-600 dark:text-emerald-400"><CheckCircle2 className="h-5 w-5" /></div>}
            title={t("harness.governance.emptyTitle")} description={t("harness.governance.emptyDesc")}
          />
        </SectionCard>
      </div>
    )
  }

  return (
    <PageShell maxWidth="4xl" innerClassName="space-y-6">
      {openEscalations.length > 0 && (
        <section className="space-y-2.5">
          <SectionHeader icon={<AlertCircle className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} title={t("harness.governance.openQuestions")} count={openEscalations.length} className="px-1" />
          <div className="space-y-2">
            {openEscalations.map((esc) => (
              <div key={esc.escalationId} className="flex flex-wrap items-center justify-between gap-3 rounded-2xl bg-[var(--ai4j-surface-elevated)] px-5 py-4 text-[12px] shadow-[var(--ai4j-shadow-sm)] ring-1 ring-[var(--radix-amber-6)]/60">
                <div className="flex min-w-0 flex-1 items-start gap-2">
                  <HelpCircle className="mt-0.5 h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
                  <div className="min-w-0">
                    <div className="font-medium text-[var(--ai4j-text-primary)]">{esc.question}</div>
                    {esc.reason && <div className="mt-0.5 text-[12px] text-[var(--ai4j-text-dim)]">{esc.reason}</div>}
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <Input
                    type="text" value={escalationReply[esc.escalationId] ?? ""} placeholder={t("harness.governance.replyPlaceholder")}
                    onChange={(e) => setEscalationReply((prev) => ({ ...prev, [esc.escalationId]: e.target.value }))}
                    onKeyDown={(e) => {
                      if (e.key === "Enter") {
                        e.preventDefault()
                        submitEscalationReply(esc.escalationId)
                      }
                    }}
                    className="w-56 rounded-xl text-[12px]"
                  />
                  <Button size="sm" variant="primary" disabled={busyAction === `esc-${esc.escalationId}`} onClick={() => submitEscalationReply(esc.escalationId)}>{t("harness.governance.replyAction")}</Button>
                </div>
              </div>
            ))}
          </div>
        </section>
      )}

      {proposedDecisions.length > 0 && (
        <SectionCard divide title={t("harness.governance.pendingDecisions")} count={proposedDecisions.length} icon={<GitBranch className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}>
          {proposedDecisions.map((d) => (
            <div key={d.decisionId} className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12px]">
              <div className="min-w-0 flex-1">
                <div className="font-medium text-[var(--ai4j-text-primary)]">{d.question}</div>
                {d.chosenOption && <div className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">{t("harness.overview.suggestedOption")}{d.chosenOption}</div>}
              </div>
              <div className="flex shrink-0 items-center gap-2">
                <Button size="sm" variant="primary" disabled={busyAction === `dec-acc-${d.decisionId}`} onClick={() => act(`dec-acc-${d.decisionId}`, () => client.resolveHarnessDecision(d.decisionId, "ACCEPTED"), t("harness.governance.acceptedToast"))}>{t("harness.governance.accept")}</Button>
                <Button size="sm" variant="ghost" disabled={busyAction === `dec-rej-${d.decisionId}`} onClick={() => act(`dec-rej-${d.decisionId}`, () => client.resolveHarnessDecision(d.decisionId, "REJECTED"), t("harness.governance.rejectedToast"))}>{t("harness.governance.reject")}</Button>
              </div>
            </div>
          ))}
        </SectionCard>
      )}

      {inReviewTasks.length > 0 && (
        <SectionCard divide title={t("harness.governance.pendingTasks")} count={inReviewTasks.length} icon={<ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}>
          {inReviewTasks.map((item) => {
            const sub = item.submissionId ? (overview?.submissions ?? []).find((s) => s.submissionId === item.submissionId) : null
            return (
              <div key={item.taskId} className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12px]">
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2"><Badge variant="amber">{t("common.inReview")}</Badge><span className="truncate font-medium text-[var(--ai4j-text-primary)]">{item.title}</span></div>
                  <div className="mt-1 font-mono text-[12px] text-[var(--ai4j-text-dim)]" title={item.taskId}>{formatShortId(item.taskId)}{sub?.completionClaim ? ` ${sub.completionClaim}` : ""}</div>
                </div>
                <div className="flex shrink-0 items-center gap-2">
                  <Button size="sm" variant="outline" onClick={() => onNavigate("work", { taskId: item.taskId })}>{t("harness.governance.viewDetail")}</Button>
                  {sub && (
                    <Button size="sm" variant="primary" disabled={busyAction === `complete-${item.taskId}`} onClick={() => act(`complete-${item.taskId}`, () => approveAndCompleteTaskAsOwner(client, { taskId: item.taskId, submissionId: sub.submissionId, submissionDigest: sub.submissionDigest, rationale: "Approved by human owner" }), t("harness.work.approveDone"))}>
                      {busyAction === `complete-${item.taskId}` ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <CheckCircle2 className="h-3.5 w-3.5" />}<span>{t("harness.work.approveCloseout")}</span>
                    </Button>
                  )}
                </div>
              </div>
            )
          })}
        </SectionCard>
      )}
    </PageShell>
  )
}

/** Decisions & Facts Ledger */
export function HarnessLedgerTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, client, busyAction, runAction, onNavigate } = ctx
  const [decFilter, setDecFilter] = useState<"all" | "PROPOSED" | "ACCEPTED" | "REJECTED">("all")
  const [factQuery, setFactQuery] = useState("")
  const [eventsExpanded, setEventsExpanded] = useState(false)
  const act = (key: string, fn: () => Promise<unknown>, toast: string) => void runAction(key, async () => { await fn() }, toast)

  const decisions = overview?.decisions ?? []
  const filteredDecisions = useMemo(() => (decFilter === "all" ? decisions : decisions.filter((d) => d.status === decFilter)), [decisions, decFilter])
  const facts = overview?.facts ?? []
  const filteredFacts = useMemo(() => {
    const q = factQuery.trim().toLowerCase()
    return q ? facts.filter((f) => `${f.statement} ${f.factId} ${f.source || ""} ${f.taskId || ""}`.toLowerCase().includes(q)) : facts
  }, [facts, factQuery])
  const events = overview?.events ?? []
  const taskTitleById = useMemo(() => new Map((overview?.tasks ?? []).map((task) => [task.taskId, task.title])), [overview?.tasks])

  const formatAuditEvent = (ev: (typeof events)[number]) => {
    const rawType = ev.eventType || ev.type || "event"
    const labelKey = `harness.governance.eventLabels.${rawType.trim().toLowerCase().replace(/\./g, "_")}`
    const translated = t(labelKey)
    const taskRef = (ev.entityRefs ?? []).find((r) => typeof r === "string" && r.startsWith("task/"))?.slice(5) ?? (ev.entityType?.toLowerCase() === "task" ? ev.entityId : undefined)
    const resolvedTitle = taskRef ? taskTitleById.get(taskRef) : undefined
    return {
      typeLabel: translated === labelKey ? rawType : translated, rawType,
      targetLabel: resolvedTitle || (taskRef ? formatShortId(taskRef) : ev.entityId ? formatShortId(ev.entityId) : ""),
      targetTaskId: resolvedTitle && taskRef ? taskRef : null,
    }
  }

  return (
    <PageShell maxWidth="4xl" innerClassName="space-y-6">
      <SectionCard
        divide title={t("harness.governance.decisionsTitle")} count={decisions.length}
        actions={
          <SegmentedControl size="sm" value={decFilter} onValueChange={setDecFilter} options={[
            { value: "all", label: t("common.all") }, { value: "PROPOSED", label: t("harness.governance.filterPending") },
            { value: "ACCEPTED", label: t("harness.governance.filterAccepted") }, { value: "REJECTED", label: t("harness.governance.filterRejected") },
          ]} />
        }
      >
        {filteredDecisions.length === 0 ? <EmptyState compact title={t("harness.governance.noDecisions")} /> : filteredDecisions.map((d) => {
          const [badgeVar, statusKey] = DEC_STATUS_META[d.status] ?? ["amber", "harness.governance.filterPending"]
          return (
            <div key={d.decisionId} className="flex items-center justify-between gap-3 px-5 py-3.5 text-[12px]">
              <div className="min-w-0">
                <div className="font-medium text-[var(--ai4j-text-primary)]">{d.question}</div>
                <div className="mt-0.5 text-[12px] text-[var(--ai4j-text-dim)]">{t(d.status === "ACCEPTED" ? "harness.governance.chosenOption" : "harness.overview.suggestedOption")}{d.chosenOption || "-"}</div>
              </div>
              <div className="flex shrink-0 items-center gap-1.5">
                {d.reckonStatus && d.reckonStatus !== "UNRECKONED" && <Badge variant={d.reckonStatus === "CONFIRMED" ? "emerald" : "rose"}>{t(d.reckonStatus === "CONFIRMED" ? "harness.governance.reckonConfirmed" : "harness.governance.reckonFalsified")}</Badge>}
                <Badge variant={badgeVar}>{t(statusKey)}</Badge>
                {d.status === "ACCEPTED" && (!d.reckonStatus || d.reckonStatus === "UNRECKONED") && (
                  <>
                    <Button size="sm" variant="outline" disabled={busyAction === `dec-reckon-ok-${d.decisionId}`} onClick={() => act(`dec-reckon-ok-${d.decisionId}`, () => client.reckonHarnessDecision({ decisionId: d.decisionId, satisfied: true, summary: "Verified outcome fulfilled" }), t("harness.governance.reckonConfirmToast"))}>{t("harness.governance.reckonConfirmBtn")}</Button>
                    <Tip content={t("harness.governance.reckonFalsifyBtn")}>
                      <button type="button" aria-label={t("harness.governance.reckonFalsifyBtn")} disabled={busyAction === `dec-reckon-no-${d.decisionId}`} onClick={() => act(`dec-reckon-no-${d.decisionId}`, () => client.reckonHarnessDecision({ decisionId: d.decisionId, satisfied: false, autoRevokeRules: true, summary: "Outcome falsified via ledger reckon" }), t("harness.governance.reckonFalsifyToast"))} className="cursor-pointer rounded-lg p-1 text-[var(--ai4j-text-dim)] hover:bg-rose-500/15 hover:text-rose-500"><XCircle className="h-3.5 w-3.5" /></button>
                    </Tip>
                  </>
                )}
                {d.status === "PROPOSED" && (
                  <>
                    <Button size="sm" variant="outline" onClick={() => act(`dec-acc-${d.decisionId}`, () => client.resolveHarnessDecision(d.decisionId, "ACCEPTED"), t("harness.governance.acceptedToast"))}>{t("harness.governance.accept")}</Button>
                    <Tip content={t("harness.governance.reject")}>
                      <button type="button" aria-label={t("harness.governance.reject")} onClick={() => act(`dec-rej-${d.decisionId}`, () => client.resolveHarnessDecision(d.decisionId, "REJECTED"), t("harness.governance.rejectedToast"))} className="cursor-pointer rounded-lg p-1 text-[var(--ai4j-text-dim)] hover:text-rose-500"><XCircle className="h-3.5 w-3.5" /></button>
                    </Tip>
                  </>
                )}
              </div>
            </div>
          )
        })}
      </SectionCard>

      <SectionCard title={t("harness.governance.factsTitle")} count={facts.length} actions={facts.length > 0 ? <SearchField value={factQuery} onChange={setFactQuery} placeholder={t("harness.governance.searchFactsPlaceholder")} className="w-56" inputClassName="h-7 text-[12px]" /> : undefined}>
        {facts.length === 0 ? (
          <EmptyState compact title={t("harness.governance.noFacts")} action={<button type="button" onClick={() => onNavigate("work")} className="cursor-pointer text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline">{t("harness.governance.goToBoard")}</button>} />
        ) : filteredFacts.length === 0 ? <EmptyState compact title={t("harness.governance.noMatchingFacts")} /> : (
          <div className="max-h-[380px] divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
            {filteredFacts.map((f) => (
              <div key={f.factId} className="space-y-1.5 px-5 py-3 text-[12px]">
                <div className="flex items-start justify-between gap-3">
                  <span className="leading-relaxed text-[var(--ai4j-text-primary)]">{f.statement}</span>
                  {f.confidence && <Badge variant="outline" className="shrink-0 font-mono text-[12px]">{f.confidence}</Badge>}
                </div>
                <div className="flex flex-wrap items-center gap-2 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                  <span>{f.factId}</span>
                  {f.source && <span className="max-w-[360px] truncate" title={f.source}> {f.source}</span>}
                  {f.taskId && <button type="button" onClick={() => onNavigate("work", { workSubTab: "list", taskId: f.taskId! })} className="inline-flex cursor-pointer items-center gap-1 font-sans text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline"> {taskTitleById.get(f.taskId) || formatShortId(f.taskId)}</button>}
                </div>
              </div>
            ))}
          </div>
        )}
        <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 px-5 py-2.5">
          <div className="flex items-center justify-between">
            <button type="button" onClick={() => setEventsExpanded((v) => !v)} className="inline-flex cursor-pointer items-center gap-1.5 text-[12px] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]">
              {eventsExpanded ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
              <Activity className="h-3.5 w-3.5" /><span>{t("harness.governance.auditEvents")}</span><span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">{events.length}</span>
            </button>
            <button type="button" onClick={() => act("rebuild-cqrs", () => client.rebuildHarnessProjection(), t("harness.governance.rebuiltToast"))} className="cursor-pointer text-[12px] text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]">{t("harness.governance.rebuildCache")}</button>
          </div>
          {eventsExpanded && (
            <div className="mt-2.5 max-h-52 space-y-1 overflow-y-auto font-mono text-[12px] text-[var(--ai4j-text-muted)]">
              {events.length === 0 ? <div className="py-2 text-[var(--ai4j-text-dim)]">{t("harness.governance.noEvents")}</div> : events.slice(0, 30).map((ev, idx) => {
                const fmt = formatAuditEvent(ev)
                return (
                  <div key={ev.eventId || idx} className="flex items-center justify-between gap-2 text-[12px]">
                    <div className="flex min-w-0 flex-1 items-center gap-2">
                      <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)]" title={fmt.rawType}>{fmt.typeLabel}</span>
                      {fmt.targetTaskId ? <button type="button" onClick={() => onNavigate("work", { workSubTab: "list", taskId: fmt.targetTaskId! })} className="cursor-pointer truncate font-sans text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)]">{fmt.targetLabel}</button> : <span className="truncate text-[var(--ai4j-text-muted)]">{fmt.targetLabel}</span>}
                    </div>
                    <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{formatRelativeTime(ev.timestampEpochMs || ev.createdAtEpochMs)}</span>
                  </div>
                )
              })}
            </div>
          )}
        </div>
      </SectionCard>

      <HarnessRelationsSection
        client={client}
        tasks={overview?.tasks ?? []}
        overviewRelations={overview?.relations ?? []}
        stateVersion={overview?.stats?.stateVersion}
        onInspectTask={(taskId) => onNavigate("work", { workSubTab: "list", taskId })}
      />
    </PageShell>
  )
}
