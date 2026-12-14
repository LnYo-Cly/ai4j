import { ArrowRight, Layers, Loader2 } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HttpTransport } from "@/api/http"
import { createNativeHaClient, type NativeHaClient } from "@/api/nativeHaClient"
import { ArchiveCausalGraph } from "@/panes/ArchiveCausalGraph"
import type { HarnessRelation, HarnessTask } from "@/types"
import { EmptyState, SectionCard } from "./controlPlanePrimitives"
import { formatShortId } from "./harnessShared"

export interface HarnessRelationsSectionProps {
  client?: HttpTransport | null
  haClient?: NativeHaClient | null
  tasks: HarnessTask[]
  overviewRelations: HarnessRelation[]
  stateVersion?: number
  onInspectTask?: (taskId: string) => void
}

function hasRequestTransport(client: HttpTransport | null | undefined): client is HttpTransport {
  return Boolean(client && typeof client.request === "function")
}

export function HarnessRelationsSection({
  client,
  haClient,
  tasks,
  overviewRelations,
  stateVersion,
  onInspectTask,
}: HarnessRelationsSectionProps) {
  const { t } = useTranslation()
  const ha = useMemo(
    () => haClient ?? (hasRequestTransport(client) ? createNativeHaClient(client) : null),
    [client, haClient],
  )
  const [fetchedRelations, setFetchedRelations] = useState<HarnessRelation[] | null>(null)
  const [loading, setLoading] = useState(false)

  useEffect(() => {
    if (!ha) return
    let cancelled = false
    setLoading(true)
    void ha
      .listRelations()
      .then((list) => {
        if (!cancelled) setFetchedRelations(Array.isArray(list) ? list : [])
      })
      .catch(() => {
        if (!cancelled) setFetchedRelations(null)
      })
      .finally(() => {
        if (!cancelled) setLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [ha, stateVersion])

  const relations = fetchedRelations && fetchedRelations.length > 0 ? fetchedRelations : overviewRelations
  const taskTitleById = useMemo(() => new Map(tasks.map((tk) => [tk.taskId, tk.title])), [tasks])

  const renderEndpoint = (kind: string | undefined, id: string) => {
    const taskTitle = taskTitleById.get(id)
    const label = taskTitle || formatShortId(id)
    const isTask = Boolean(taskTitle) || (kind || "").toLowerCase() === "task"
    if (isTask && onInspectTask) {
      return (
        <button
          type="button"
          onClick={() => onInspectTask(id)}
          title={id}
          className="min-w-0 truncate cursor-pointer font-medium text-[var(--ai4j-accent)] hover:underline"
        >
          {label}
        </button>
      )
    }
    return (
      <span title={id} className="min-w-0 truncate font-mono text-xs text-[var(--ai4j-text-primary)]">
        {kind ? `${kind}:${label}` : label}
      </span>
    )
  }

  return (
    <SectionCard
      testId="harness-ledger-relations"
      icon={<Layers className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
      title={t("harness.governance.relationsTitle")}
      count={relations.length}
    >
      {loading && relations.length === 0 ? (
        <div className="flex items-center justify-center gap-2 px-5 py-7 text-xs text-[var(--ai4j-text-muted)]">
          <Loader2 className="h-3.5 w-3.5 animate-spin" />
          <span>{t("common.loading")}</span>
        </div>
      ) : relations.length === 0 ? (
        <EmptyState compact title={t("harness.governance.noRelations")} />
      ) : (
        <div className="space-y-3 p-4">
          <ArchiveCausalGraph
            tasks={tasks}
            relations={relations}
            onInspectBlocker={
              onInspectTask
                ? (ref) => onInspectTask(ref.startsWith("task/") ? ref.slice(5) : ref)
                : undefined
            }
          />
          <div
            data-testid="harness-relations-list"
            className="divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/40"
          >
            {relations.slice(0, 40).map((rel, idx) => (
              <div
                key={rel.relationId || `${rel.fromId}-${rel.type}-${rel.toId}-${idx}`}
                data-testid={`harness-relation-row-${rel.relationId || idx}`}
                className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2 text-xs"
              >
                <div className="flex min-w-0 flex-1 items-center gap-2">
                  {renderEndpoint(rel.fromKind, rel.fromId)}
                  <span className="inline-flex shrink-0 items-center gap-1 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">
                    <span>{rel.type}</span>
                    <ArrowRight className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                  </span>
                  {renderEndpoint(rel.toKind, rel.toId)}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}
    </SectionCard>
  )
}
