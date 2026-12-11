import { Activity, Bot, Cpu, Loader2, Maximize2, Minus, Plus, ShieldCheck, Sparkles, Users } from "lucide-react"
import type { TFunction } from "i18next"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { cn, formatDuration } from "@/lib/utils"
import type { ActiveGoal, AgentsSnapshot, HarnessBlueprint, HarnessSquadRun } from "@/types"

type NodeKind = "root" | "subagent" | "team" | "worker" | "reviewer" | "blueprint" | "squad" | "member"
type NodeStatus = "running" | "completed" | "failed" | "ready"
type EdgeTone = "blue" | "emerald" | "violet" | "amber" | "neutral"
export interface OrchestrationCanvasProps {
  agents: AgentsSnapshot | null
  blueprints?: HarnessBlueprint[]
  squadRuns?: HarnessSquadRun[]
  activeGoal?: ActiveGoal | null
  workspaceName?: string
  activeModel?: string
  ledgerBackend?: string
  client?: DesktopDaemonClient
  compact?: boolean
  selectedWorkerId?: string | null
  onSelectWorker?: (workerId: string) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDiff?: boolean }) => void
  onInspectAgent?: (agentId: string) => void
  onFollowUpAgent?: (prompt: string) => void
  onRefresh?: () => void
  onToast?: (msg: string) => void
}
const NODE_ACCENT = {
  root: { ring: "border-[var(--ai4j-border-strong)]", label: "Main", icon: <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /> },
  team: { ring: "border-blue-400/50", label: "Team", icon: <Users className="h-3.5 w-3.5 text-blue-500" /> },
  squad: { ring: "border-blue-400/50", label: "Squad", icon: <Users className="h-3.5 w-3.5 text-blue-500" /> },
  worker: { ring: "border-emerald-400/50", label: "Worker", icon: <Cpu className="h-3.5 w-3.5 text-emerald-500" /> },
  reviewer: { ring: "border-amber-400/50", label: "Reviewer", icon: <ShieldCheck className="h-3.5 w-3.5 text-amber-500" /> },
  subagent: { ring: "border-violet-400/50", label: "SubAgent", icon: <Bot className="h-3.5 w-3.5 text-violet-500" /> },
  member: { ring: "border-[var(--ai4j-border-default)]", label: "Agent", icon: <Bot className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /> },
  blueprint: { ring: "border-[var(--ai4j-border-default)]", label: "Blueprint", icon: <Bot className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /> },
} as const
const EDGE_STROKE: Record<EdgeTone, string> = { blue: "stroke-blue-400/80 dark:stroke-blue-500/70", emerald: "stroke-emerald-400/80 dark:stroke-emerald-500/70", violet: "stroke-violet-400/80 dark:stroke-violet-500/70", amber: "stroke-amber-400/80 dark:stroke-amber-500/70", neutral: "stroke-[var(--ai4j-border-strong)]" }
const STATUS_META: Record<NodeStatus, [string, string]> = { running: ["common.running", "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"], failed: ["common.failed", "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"], completed: ["common.completed", "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300"], ready: ["common.ready", "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-dim)]"] }
const normalizeStatus = (raw?: string): NodeStatus => {
  const s = (raw || "").toLowerCase()
  return /^(running|in_progress|active|pending)$/.test(s) ? "running" : /^(failed|error|cancelled|rejected)$/.test(s) ? "failed" : s === "ready" || s === "idle" ? "ready" : "completed"
}
const bpRuntime = (bp?: HarnessBlueprint, fallback = "agent") => (bp?.capabilities?.find((c) => c.startsWith("runtime:")) || "").replace(/^runtime:/i, "") || bp?.model || fallback

function buildTopologyGraph(agents: AgentsSnapshot | null, blueprints: HarnessBlueprint[], squadRuns: HarnessSquadRun[], activeGoal: ActiveGoal | null | undefined, workspaceName: string | undefined, activeModel: string | undefined, t: TFunction) {
  type RawNode = { id: string; parentId: string | null; kind: NodeKind; activityId?: string; title: string; subtitle: string; runtimeLabel?: string; status: NodeStatus; durationMs?: number; stepCount?: number; fileCount?: number }
  const rawNodes: RawNode[] = []
  const edges: Array<{ id: string; from: string; to: string; animated: boolean; tone: EdgeTone }> = []
  const add = (node: RawNode, tone?: EdgeTone) => {
    rawNodes.push(node)
    if (node.parentId && tone) edges.push({ id: `e:${node.parentId}->${node.id}`, from: node.parentId, to: node.id, animated: node.status === "running", tone })
  }
  const running = (agents?.subagentRunning ?? 0) + (agents?.teamRunning ?? 0) + (agents?.workerRunning ?? 0)
  add({ id: "session-root", parentId: null, kind: "root", title: t("overviewPanel.mainSessionNode"), subtitle: activeGoal?.title || t("overviewPanel.mainSessionSub", { workspace: workspaceName || "AI4J" }), runtimeLabel: activeModel || "ai4j-sdk", status: running > 0 ? "running" : "ready" })
  for (const act of (agents?.activities ?? []).slice(0, 18)) {
    const status = normalizeStatus(act.status)
    const kind: NodeKind = act.category === "team" ? "team" : act.category === "subagent" ? "subagent" : (act.label || "").toLowerCase().includes("reviewer") ? "reviewer" : "worker"
    const nodeId = `act:${act.id}`
    const tone: EdgeTone = kind === "team" ? "blue" : kind === "subagent" ? "violet" : kind === "reviewer" ? "amber" : "emerald"
    add({ id: nodeId, parentId: "session-root", kind, activityId: act.id, title: act.label || act.id, subtitle: act.summary || (act.taskId ? `task:${act.taskId}` : act.category), runtimeLabel: act.model || act.runtimeInstanceId || act.runtimeType || "ai4j-sdk", status, durationMs: act.durationMs, stepCount: act.steps?.length ?? 0, fileCount: act.changedFiles?.length ?? 0 }, tone)
    if (act.category === "team" && act.members?.length) {
      for (const m of act.members.slice(0, 6)) add({ id: `act-mem:${act.id}:${m}`, parentId: nodeId, kind: "member", activityId: act.id, title: m, subtitle: `${t("overviewPanel.canvasSquadMember")} ${act.label}`, runtimeLabel: act.runtimeType || "ai4j-sdk", status }, "blue")
    }
  }
  const memberRefs = new Set<string>()
  for (const sq of squadRuns.slice(0, 8)) {
    const sqId = `squad:${sq.squadRunId}`
    const status = normalizeStatus(sq.status)
    add({ id: sqId, parentId: "session-root", kind: "squad", title: sq.objective || sq.squadRunId, subtitle: `${t("overviewPanel.canvasLeaderPrefix")}: ${sq.leaderId}`, runtimeLabel: typeof sq.leaderTurnBudget === "number" ? `${sq.leaderTurnsUsed ?? 0}/${sq.leaderTurnBudget}` : "Squad", status }, "blue")
    for (const m of Array.from(new Set([sq.leaderId, ...(sq.memberIds ?? [])].filter(Boolean))).slice(0, 6)) {
      memberRefs.add(m)
      const bp = blueprints.find((b) => b.name === m || b.blueprintId === m)
      add({ id: `sq-mem:${sq.squadRunId}:${m}`, parentId: sqId, kind: "member", title: m, subtitle: m === sq.leaderId ? `${t("overviewPanel.canvasLeaderPrefix")}${bp?.description ? ` ${bp.description}` : ""}` : bp?.description || t("overviewPanel.canvasSquadMember"), runtimeLabel: bpRuntime(bp), status }, "blue")
    }
  }
  for (const bp of blueprints.slice(0, 10)) {
    if (!memberRefs.has(bp.name)) add({ id: `bp:${bp.name}`, parentId: "session-root", kind: "blueprint", title: bp.name, subtitle: bp.description || `Agent v${bp.version}`, runtimeLabel: bpRuntime(bp, `v${bp.version}`), status: "ready" }, "neutral")
  }
  const [nodeW, nodeH, gapX, gapY, padX, padY] = [184, 72, 16, 56, 20, 24]
  const children = new Map<string, string[]>()
  for (const n of rawNodes) if (n.parentId) (children.get(n.parentId) ?? children.set(n.parentId, []).get(n.parentId)!).push(n.id)
  const widths = new Map<string, number>()
  const calcW = (id: string): number => {
    const kids = children.get(id) ?? []
    const w = kids.length ? Math.max(nodeW, kids.reduce((a, k, i) => a + (i > 0 ? gapX : 0) + calcW(k), 0)) : nodeW
    widths.set(id, w)
    return w
  }
  const totalW = calcW("session-root")
  const pos = new Map<string, { x: number; y: number }>()
  let maxDepth = 0
  const place = (id: string, left: number, depth: number) => {
    maxDepth = Math.max(maxDepth, depth)
    const w = widths.get(id) ?? nodeW
    pos.set(id, { x: left + (w - nodeW) / 2, y: padY + depth * (nodeH + gapY) })
    const kids = children.get(id) ?? []
    let cursor = left + Math.max(0, (w - kids.reduce((a, k, i) => a + (i > 0 ? gapX : 0) + (widths.get(k) ?? nodeW), 0)) / 2)
    for (const k of kids) {
      place(k, cursor, depth + 1)
      cursor += (widths.get(k) ?? nodeW) + gapX
    }
  }
  place("session-root", padX, 0)
  return { nodes: rawNodes.map((n) => ({ ...n, ...(pos.get(n.id) ?? { x: padX, y: padY }), width: nodeW, height: nodeH })), edges, canvasW: Math.max(620, totalW + padX * 2), canvasH: Math.max(320, padY * 2 + (maxDepth + 1) * nodeH + maxDepth * gapY + 24) }
}

export function OrchestrationCanvas({ agents, blueprints = [], squadRuns = [], activeGoal, workspaceName, activeModel, compact = false, selectedWorkerId = null, onSelectWorker, onInspectAgent }: OrchestrationCanvasProps) {
  const { t } = useTranslation()
  const { nodes, edges, canvasW, canvasH } = useMemo(() => buildTopologyGraph(agents, blueprints, squadRuns, activeGoal, workspaceName, activeModel, t), [agents, blueprints, squadRuns, activeGoal, workspaceName, activeModel, t])
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)
  const [zoom, setZoom] = useState(compact ? 0.68 : 0.85)
  const [pan, setPan] = useState({ x: 0, y: 36 })
  const viewportRef = useRef<HTMLDivElement | null>(null)
  const userAdjustedRef = useRef(false)
  const draggingRef = useRef<{ startX: number; startY: number; origX: number; origY: number } | null>(null)
  const effectiveSelectedId = selectedWorkerId ? `act:${selectedWorkerId}` : selectedNodeId
  const nodeMap = useMemo(() => new Map(nodes.map((n) => [n.id, n])), [nodes])

  const fitToViewport = useCallback((force = false) => {
    const el = viewportRef.current
    if (!el || (!force && userAdjustedRef.current) || el.clientWidth <= 40 || el.clientHeight <= 40) return
    const top = compact ? 40 : 48
    const nextZoom = Number(Math.max(0.42, Math.min(compact ? 0.86 : 0.96, Math.min(Math.max(180, el.clientWidth - 24) / canvasW, Math.max(140, el.clientHeight - top - 16) / canvasH))).toFixed(2))
    setZoom(nextZoom)
    setPan({ x: Math.round((el.clientWidth - canvasW * nextZoom) / 2), y: Math.max(top - 8, Math.min(top + 48, Math.round((el.clientHeight - canvasH * nextZoom) / 2))) })
  }, [canvasW, canvasH, compact])

  useEffect(() => {
    userAdjustedRef.current = false
    const frame = requestAnimationFrame(() => fitToViewport(true))
    const el = viewportRef.current
    if (!el || typeof ResizeObserver === "undefined") return () => cancelAnimationFrame(frame)
    const ro = new ResizeObserver(() => fitToViewport(false))
    ro.observe(el)
    return () => {
      cancelAnimationFrame(frame)
      ro.disconnect()
    }
  }, [fitToViewport])

  const stepZoom = (delta: number) => {
    userAdjustedRef.current = true
    setZoom((z) => Math.max(0.42, Math.min(1.5, Number((z + delta).toFixed(2)))))
  }
  const resetView = () => {
    userAdjustedRef.current = false
    fitToViewport(true)
  }
  const startPan = (e: React.MouseEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest("button, input, textarea")) return
    userAdjustedRef.current = true
    draggingRef.current = { startX: e.clientX, startY: e.clientY, origX: pan.x, origY: pan.y }
    const onMove = (ev: MouseEvent) => draggingRef.current && setPan({ x: draggingRef.current.origX + (ev.clientX - draggingRef.current.startX), y: draggingRef.current.origY + (ev.clientY - draggingRef.current.startY) })
    const onUp = () => {
      draggingRef.current = null
      window.removeEventListener("mousemove", onMove)
      window.removeEventListener("mouseup", onUp)
    }
    window.addEventListener("mousemove", onMove)
    window.addEventListener("mouseup", onUp)
  }
  const ctrlCls = "cursor-pointer rounded-lg p-1.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

  return (
    <div
      ref={viewportRef} data-testid="orchestration-canvas" onMouseDown={startPan}
      onWheel={(e) => {
        if (!e.ctrlKey && !e.metaKey) return
        e.preventDefault()
        stepZoom(e.deltaY < 0 ? 0.08 : -0.08)
      }}
      className="relative flex min-h-[260px] flex-1 cursor-grab select-none overflow-hidden bg-[var(--ai4j-surface-1)] active:cursor-grabbing"
      style={{ backgroundImage: "radial-gradient(circle, rgba(148,163,184,0.22) 1px, transparent 1px)", backgroundSize: "18px 18px" }}
    >
      <div className="pointer-events-none absolute top-3 left-3 z-10 flex max-w-[calc(100%-175px)] items-center gap-2 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1.5 text-[12px] text-[var(--ai4j-text-muted)] shadow-2xs backdrop-blur-sm">
        <span className="inline-flex shrink-0 items-center gap-1 font-medium text-[var(--ai4j-text-primary)]"><Activity className="h-3 w-3 text-[var(--ai4j-accent)]" /><span>{t("canvas.topology")}</span></span>
        <span className="h-3 w-px shrink-0 bg-[var(--ai4j-border-default)]" />
        <span className="shrink-0">{t("canvas.nodesCount", { count: nodes.length })}</span>
      </div>
      <div className="absolute top-3 right-3 z-10 inline-flex items-center gap-0.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0.5 text-[12px] shadow-2xs backdrop-blur-sm">
        <button type="button" onClick={() => stepZoom(-0.1)} title={t("overviewPanel.canvasZoomOut")} aria-label={t("overviewPanel.canvasZoomOut")} className={ctrlCls}><Minus className="h-3 w-3" /></button>
        <span className="min-w-[38px] text-center font-mono text-[12px] text-[var(--ai4j-text-muted)]">{zoom.toFixed(1)}x</span>
        <button type="button" onClick={() => stepZoom(0.1)} title={t("overviewPanel.canvasZoomIn")} aria-label={t("overviewPanel.canvasZoomIn")} className={ctrlCls}><Plus className="h-3 w-3" /></button>
        <button type="button" onClick={resetView} title={t("overviewPanel.canvasResetView")} aria-label={t("overviewPanel.canvasResetView")} className={ctrlCls}><Maximize2 className="h-3 w-3" /></button>
      </div>
      <div className="h-full w-full overflow-hidden">
        <div style={{ width: canvasW, height: canvasH, transform: `translate(${pan.x}px, ${pan.y}px) scale(${zoom})`, transformOrigin: "top left" }} className="relative transition-transform duration-75">
          <svg width={canvasW} height={canvasH} className="pointer-events-none absolute inset-0">
            {edges.map((edge) => {
              const from = nodeMap.get(edge.from)
              const to = nodeMap.get(edge.to)
              if (!from || !to) return null
              const [x1, y1, x2, y2] = [from.x + from.width / 2, from.y + from.height, to.x + to.width / 2, to.y]
              const midY = (y1 + y2) / 2
              return <path key={edge.id} d={`M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`} fill="none" strokeWidth={edge.animated ? 2 : 1.5} strokeDasharray={edge.animated ? "6 4" : undefined} className={cn(EDGE_STROKE[edge.tone], edge.animated && "animate-pulse")} />
            })}
          </svg>
          {nodes.map((node) => {
            const accent = NODE_ACCENT[node.kind]
            const [statusKey, statusCls] = STATUS_META[node.status]
            return (
              <button
                key={node.id} type="button" data-testid={node.activityId ? `canvas-worker-node-${node.activityId}` : `canvas-node-${node.id}`}
                onClick={() => {
                  setSelectedNodeId(node.id)
                  if (node.activityId && onSelectWorker) onSelectWorker(node.activityId)
                  else if ((node.kind === "blueprint" || node.kind === "member") && onInspectAgent) onInspectAgent(node.title)
                }}
                style={{ left: node.x, top: node.y, width: node.width, minHeight: node.height }}
                className={cn("absolute flex cursor-pointer flex-col justify-between rounded-2xl border bg-[var(--ai4j-surface-elevated)] px-3 py-2.5 text-left shadow-[var(--ai4j-shadow-sm)] transition-[box-shadow,border-color] duration-150 hover:shadow-[var(--ai4j-shadow-md)]", accent.ring, effectiveSelectedId === node.id && "border-[var(--ai4j-accent)] ring-2 ring-[var(--ai4j-accent)]/70")}
              >
                <div className="flex items-center justify-between gap-1.5">
                  <div className="flex min-w-0 items-center gap-1.5">{accent.icon}<span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{node.title}</span></div>
                  <span className={cn("inline-flex shrink-0 items-center gap-1 rounded-full px-1.5 py-0.5 text-[12px] font-medium", statusCls)}>{node.status === "running" && <Loader2 className="h-2.5 w-2.5 animate-spin" />}{t(statusKey)}</span>
                </div>
                <div className="mt-1 truncate text-[12px] text-[var(--ai4j-text-muted)]">{node.subtitle}</div>
                <div className="mt-1.5 flex items-center justify-between gap-1.5 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                  <span className="truncate">{node.runtimeLabel || accent.label}</span>
                  <span className="shrink-0">{node.stepCount ? t("overviewPanel.workerStepCount", { count: node.stepCount }) : ""}{node.fileCount ? ` ${t("overviewPanel.workerFileCount", { count: node.fileCount })}` : ""}{node.durationMs && node.durationMs > 0 ? ` ${formatDuration(node.durationMs)}` : ""}</span>
                </div>
              </button>
            )
          })}
        </div>
      </div>
    </div>
  )
}
