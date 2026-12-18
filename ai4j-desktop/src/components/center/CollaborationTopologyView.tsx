import { Activity, AlertCircle, Cpu, GitPullRequest, Pause, Play, Radio, RefreshCw, ShieldAlert, UserCheck, Zap } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { cn, formatDuration } from "@/lib/utils"

export type TopologyNodeStatus = "online" | "busy" | "offline"

export interface TopologyTaskItem {
  taskId: string
  title: string
  status?: string
  runningForMs?: number | null
  progressPct?: number
  nodeId?: string
}

export interface TopologyNodeItem {
  nodeId: string
  displayName?: string
  status: TopologyNodeStatus
  latencyMs?: number | null
  runningForMs?: number | null
  idleForMs?: number | null
  activeWorkers?: number
  activeTasks?: TopologyTaskItem[]
}

export interface TopologyNeedsYouItem {
  id: string
  title: string
  reason?: string
  taskId?: string
  nodeId?: string
}

export interface TopologyPeerRequestItem {
  id: string
  fromActorId: string
  toActorId: string
  topic?: string
  status: string
  summary?: string
}

export interface CollaborationTopologyInput {
  nodes: TopologyNodeItem[]
  pulseBuckets?: number[]
  needsYou?: TopologyNeedsYouItem[]
  parallelTasks?: TopologyTaskItem[]
  peerRequests?: TopologyPeerRequestItem[]
}

export interface CollaborationTopologyViewProps {
  data: CollaborationTopologyInput
  busy?: boolean
  onRefresh?: () => void
  onSteerTask?: (nodeId: string, taskId: string) => void
  onCancelTask?: (nodeId: string, taskId: string) => void
  onTakeoverTask?: (nodeId: string, taskId: string) => void
}

const STATUS_RING: Record<TopologyNodeStatus, string> = {
  online: "border-[var(--radix-green-6)] bg-[var(--radix-green-3)] text-[var(--radix-green-11)]",
  busy: "border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]",
  offline: "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
}
const STATUS_DOT: Record<TopologyNodeStatus, string> = {
  online: "bg-[var(--radix-green-9)]",
  busy: "bg-[var(--radix-amber-9)] animate-pulse",
  offline: "bg-[var(--ai4j-text-dim)]",
}
const PULSE_HEIGHT = [20, 35, 50, 70, 100]

export function CollaborationTopologyView({
  data,
  busy = false,
  onRefresh,
  onSteerTask,
  onCancelTask,
  onTakeoverTask,
}: CollaborationTopologyViewProps) {
  const { t } = useTranslation()
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)
  const { nodes, needsYou = [], parallelTasks = [], peerRequests = [], pulseBuckets = [] } = data

  const selectedNode = useMemo(() => nodes.find((n) => n.nodeId === selectedNodeId) ?? null, [nodes, selectedNodeId])
  const statusLabel: Record<TopologyNodeStatus, string> = useMemo(
    () => ({
      online: t("collabTopology.statusOnline"),
      busy: t("collabTopology.statusBusy"),
      offline: t("collabTopology.statusOffline"),
    }),
    [t],
  )
  const maxPulse = Math.max(1, ...pulseBuckets)
  const tasksForSelected = selectedNode
    ? (selectedNode.activeTasks ?? parallelTasks.filter((task) => task.nodeId === selectedNode.nodeId))
    : []

  return (
    <div data-testid="collaboration-topology-view" className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Radio className="h-4 w-4 text-[var(--ai4j-accent)]" />
          <span>{t("collabTopology.title")}</span>
        </div>
        {onRefresh && (
          <Button size="sm" variant="ghost" disabled={busy} onClick={onRefresh}>
            <RefreshCw className={cn("h-3.5 w-3.5", busy && "animate-spin")} />
            <span>{t("collabTopology.refresh")}</span>
          </Button>
        )}
      </div>

      <div className="grid grid-cols-1 gap-3 lg:grid-cols-3">
        <div className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-3 lg:col-span-2">
          <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3">
            {nodes.length === 0 && <p className="col-span-full py-6 text-center text-xs text-[var(--ai4j-text-muted)]">{t("collabTopology.nodesEmpty")}</p>}
            {nodes.map((node) => {
              const isSelected = node.nodeId === selectedNodeId
              return (
                <button
                  key={node.nodeId}
                  type="button"
                  data-testid={`topology-node-${node.nodeId}`}
                  data-status={node.status}
                  onClick={() => setSelectedNodeId((cur) => (cur === node.nodeId ? null : node.nodeId))}
                  className={cn(
                    "flex min-w-0 flex-col gap-1.5 rounded-xl border p-3 text-left transition-colors",
                    STATUS_RING[node.status],
                    isSelected && "ring-2 ring-[var(--ai4j-accent)]",
                  )}
                >
                  <div className="flex min-w-0 items-center gap-1.5">
                    <span className={cn("h-2 w-2 shrink-0 rounded-full", STATUS_DOT[node.status])} />
                    <span className="min-w-0 flex-1 truncate text-xs font-semibold text-[var(--ai4j-text-primary)]">
                      {node.displayName || node.nodeId}
                    </span>
                    <span data-testid={`topology-node-status-${node.nodeId}`} className="shrink-0 text-xs">
                      {statusLabel[node.status]}
                    </span>
                  </div>
                  <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 font-mono text-xs tabular-nums text-[var(--ai4j-text-secondary)]">
                    <span data-testid={`topology-node-latency-${node.nodeId}`}>
                      {typeof node.latencyMs === "number"
                        ? t("collabTopology.latency", { ms: node.latencyMs })
                        : t("collabTopology.latencyUnknown")}
                    </span>
                    <span data-testid={`topology-node-running-${node.nodeId}`}>
                      {t("collabTopology.running", { dur: formatDuration(node.runningForMs ?? 0) })}
                    </span>
                    <span data-testid={`topology-node-idle-${node.nodeId}`}>
                      {t("collabTopology.idle", { dur: formatDuration(node.idleForMs ?? 0) })}
                    </span>
                  </div>
                  <div className="flex items-center gap-1 text-xs text-[var(--ai4j-text-muted)]">
                    <Cpu className="h-3 w-3 shrink-0" />
                    <span>{t("collabTopology.workers", { count: node.activeWorkers ?? node.activeTasks?.length ?? 0 })}</span>
                  </div>
                </button>
              )
            })}
          </div>
        </div>

        <div className="space-y-3">
          <div
            data-testid="topology-needs-you-card"
            className="rounded-2xl border border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)] p-3"
          >
            <div className="flex items-center gap-1.5 text-xs font-semibold text-[var(--radix-amber-11)]">
              <ShieldAlert className="h-4 w-4" />
              <span>{t("collabTopology.needsYouTitle")}</span>
            </div>
            {needsYou.length === 0 ? (
              <p className="mt-1.5 text-xs text-[var(--ai4j-text-secondary)]">{t("collabTopology.needsYouEmpty")}</p>
            ) : (
              <ul className="mt-2 space-y-1.5">
                {needsYou.slice(0, 4).map((item) => (
                  <li key={item.id} data-testid={`topology-needs-you-${item.id}`} className="min-w-0">
                    <div className="truncate text-xs font-medium text-[var(--ai4j-text-primary)]">{item.title}</div>
                    {item.reason && <div className="truncate text-xs text-[var(--ai4j-text-secondary)]">{item.reason}</div>}
                  </li>
                ))}
              </ul>
            )}
          </div>

          <div
            data-testid="topology-pulse-bar"
            className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-3"
          >
            <div className="flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">
              <Activity className="h-3.5 w-3.5" />
              <span>{t("collabTopology.pulseTitle")}</span>
            </div>
            <div className="mt-2 flex h-10 items-end gap-1">
              {(pulseBuckets.length > 0 ? pulseBuckets : Array.from({ length: 12 }, () => 0)).map((value, idx) => {
                const level = Math.max(0, Math.min(PULSE_HEIGHT.length - 1, Math.ceil((value / maxPulse) * (PULSE_HEIGHT.length - 1))))
                const heightPct = value > 0 ? PULSE_HEIGHT[Math.max(1, level)] : 8
                return <span key={idx} data-testid={`topology-pulse-bar-${idx}`} className={cn("flex-1 rounded-sm", value > 0 ? "bg-[var(--ai4j-accent)]/70" : "bg-[var(--ai4j-surface-2)]")} style={{ height: `${heightPct}%` }} title={String(value)} />
              })}
            </div>
          </div>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-3 lg:grid-cols-2">
        <div
          data-testid="topology-parallel-tasks"
          className="space-y-2 rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-3"
        >
          <div className="flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">
            <Zap className="h-3.5 w-3.5" />
            <span>{t("collabTopology.parallelTasksTitle")}</span>
          </div>
          {parallelTasks.length === 0 ? (
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("collabTopology.parallelTasksEmpty")}</p>
          ) : (
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              {parallelTasks.slice(0, 6).map((task) => (
                <div
                  key={task.taskId}
                  data-testid={`topology-task-card-${task.taskId}`}
                  className="min-w-0 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5"
                >
                  <div className="truncate text-xs font-medium text-[var(--ai4j-text-primary)]">{task.title}</div>
                  <div className="mt-0.5 flex items-center justify-between gap-2 font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                    <span className="truncate">{task.status || t("collabTopology.taskRunning")}</span>
                    <span>{formatDuration(task.runningForMs ?? 0)}</span>
                  </div>
                  <div className="mt-1.5 h-1 overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]">
                    <div
                      className="h-full rounded-full bg-[var(--ai4j-accent)]"
                      style={{ width: `${Math.max(4, Math.min(100, task.progressPct ?? 0))}%` }}
                    />
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>

        <div
          data-testid="topology-peer-stream"
          className="space-y-2 rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-3"
        >
          <div className="flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">
            <GitPullRequest className="h-3.5 w-3.5" />
            <span>{t("collabTopology.peerStreamTitle")}</span>
          </div>
          {peerRequests.length === 0 ? (
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("collabTopology.peerStreamEmpty")}</p>
          ) : (
            <ul className="space-y-1.5">
              {peerRequests.slice(0, 6).map((req) => (
                <li
                  key={req.id}
                  data-testid={`topology-peer-request-${req.id}`}
                  className="flex min-w-0 items-center gap-2 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-xs"
                >
                  <span className="min-w-0 flex-1 truncate text-[var(--ai4j-text-primary)]">
                    {req.fromActorId} → {req.toActorId}
                    {req.topic ? ` · ${req.topic}` : ""}
                  </span>
                  <span className="shrink-0 rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-secondary)]">
                    {req.status}
                  </span>
                </li>
              ))}
            </ul>
          )}
        </div>
      </div>

      {selectedNode && (
        <div
          data-testid="topology-node-drawer"
          className="space-y-2.5 rounded-2xl border border-[var(--ai4j-accent)]/40 bg-[var(--ai4j-surface-elevated)] p-3.5"
        >
          <div className="flex items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-2">
              <UserCheck className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="truncate text-sm font-semibold text-[var(--ai4j-text-primary)]">
                {selectedNode.displayName || selectedNode.nodeId}
              </span>
            </div>
            <Button size="sm" variant="ghost" onClick={() => setSelectedNodeId(null)}>
              {t("collabTopology.closeDrawer")}
            </Button>
          </div>
          {tasksForSelected.length === 0 ? <p className="text-xs text-[var(--ai4j-text-muted)]">{t("collabTopology.drawerEmpty")}</p> : (
            <ul className="space-y-2">
              {tasksForSelected.map((task) => (
                <li
                  key={task.taskId}
                  data-testid={`topology-drawer-task-${task.taskId}`}
                  className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5"
                >
                  <div className="min-w-0 flex-1">
                    <div className="truncate text-xs font-medium text-[var(--ai4j-text-primary)]">{task.title}</div>
                    <div className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                      {task.taskId} · {formatDuration(task.runningForMs ?? 0)}
                    </div>
                  </div>
                  <div className="flex shrink-0 items-center gap-1.5">
                    <Button
                      size="sm"
                      variant="secondary"
                      data-testid={`topology-steer-${task.taskId}`}
                      onClick={() => onSteerTask?.(selectedNode.nodeId, task.taskId)}
                    >
                      <Play className="h-3 w-3" />
                      <span>{t("collabTopology.steer")}</span>
                    </Button>
                    <Button
                      size="sm"
                      variant="ghost"
                      data-testid={`topology-cancel-${task.taskId}`}
                      onClick={() => onCancelTask?.(selectedNode.nodeId, task.taskId)}
                    >
                      <Pause className="h-3 w-3" />
                      <span>{t("collabTopology.cancel")}</span>
                    </Button>
                    <Button
                      size="sm"
                      variant="outline"
                      data-testid={`topology-takeover-${task.taskId}`}
                      onClick={() => onTakeoverTask?.(selectedNode.nodeId, task.taskId)}
                    >
                      <AlertCircle className="h-3 w-3" />
                      <span>{t("collabTopology.takeover")}</span>
                    </Button>
                  </div>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  )
}

