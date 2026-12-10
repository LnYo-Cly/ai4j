import { Activity, Bot, Cpu, Loader2, Maximize2, Minus, Plus, ShieldCheck, Sparkles, Users } from "lucide-react"
import type { TFunction } from "i18next"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { cn, formatDuration } from "@/lib/utils"
import type { ActiveGoal, AgentsSnapshot, HarnessBlueprint, HarnessSquadRun } from "@/types"

interface CanvasNode {
  id: string; parentId: string | null
  kind: "root" | "subagent" | "team" | "worker" | "reviewer" | "blueprint" | "squad" | "member"
  activityId?: string; title: string; subtitle: string; runtimeLabel?: string
  status: "running" | "completed" | "failed" | "ready"
  durationMs?: number; stepCount?: number; fileCount?: number
  x: number; y: number; width: number; height: number
}
interface CanvasEdge { id: string; from: string; to: string; animated: boolean; tone: "blue" | "emerald" | "violet" | "amber" | "neutral" }

export interface OrchestrationCanvasProps {
  agents: AgentsSnapshot | null; blueprints?: HarnessBlueprint[]; squadRuns?: HarnessSquadRun[]
  activeGoal?: ActiveGoal | null; workspaceName?: string; activeModel?: string; ledgerBackend?: string
  client?: DesktopDaemonClient; compact?: boolean; selectedWorkerId?: string | null
  onSelectWorker?: (workerId: string) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDiff?: boolean }) => void
  onInspectAgent?: (agentId: string) => void; onFollowUpAgent?: (prompt: string) => void
  onRefresh?: () => void; onToast?: (msg: string) => void
}

function normalizeStatus(raw: string | undefined): CanvasNode["status"] {
  const s = (raw || "").toLowerCase()
  if (s === "running" || s === "in_progress" || s === "active" || s === "pending") return "running"
  if (s === "failed" || s === "error" || s === "cancelled" || s === "rejected") return "failed"
  return s === "ready" || s === "idle" ? "ready" : "completed"
}

function buildTopologyGraph(
  agents: AgentsSnapshot | null, blueprints: HarnessBlueprint[], squadRuns: HarnessSquadRun[],
  activeGoal: ActiveGoal | null | undefined, workspaceName: string | undefined, activeModel: string | undefined, t: TFunction,
) {
  const rawNodes: Omit<CanvasNode, "x" | "y" | "width" | "height">[] = []
  const edges: CanvasEdge[] = []
  const runningCount = (agents?.subagentRunning ?? 0) + (agents?.teamRunning ?? 0) + (agents?.workerRunning ?? 0)

  rawNodes.push({
    id: "session-root", parentId: null, kind: "root",
    title: t("overviewPanel.mainSessionNode"),
    subtitle: activeGoal?.title || t("overviewPanel.mainSessionSub", { workspace: workspaceName || "AI4J" }),
    runtimeLabel: activeModel || "ai4j-sdk", status: runningCount > 0 ? "running" : "ready",
  })

  for (const act of (agents?.activities ?? []).slice(0, 18)) {
    const st = normalizeStatus(act.status)
    const kind: CanvasNode["kind"] = act.category === "team" ? "team" : act.category === "subagent" ? "subagent" : (act.label || "").toLowerCase().includes("reviewer") ? "reviewer" : "worker"
    const nodeId = `act:${act.id}`
    rawNodes.push({
      id: nodeId, parentId: "session-root", kind, activityId: act.id, title: act.label || act.id,
      subtitle: act.summary || (act.taskId ? `task:${act.taskId}` : act.category),
      runtimeLabel: act.model || act.runtimeInstanceId || act.runtimeType || "ai4j-sdk",
      status: st, durationMs: act.durationMs, stepCount: act.steps?.length ?? 0, fileCount: act.changedFiles?.length ?? 0,
    })
    edges.push({ id: `e:root->${nodeId}`, from: "session-root", to: nodeId, animated: st === "running", tone: kind === "team" ? "blue" : kind === "subagent" ? "violet" : kind === "reviewer" ? "amber" : "emerald" })
    if (act.category === "team" && act.members?.length) {
      for (const m of act.members.slice(0, 6)) {
        const memId = `act-mem:${act.id}:${m}`
        rawNodes.push({ id: memId, parentId: nodeId, kind: "member", activityId: act.id, title: m, subtitle: `${t("overviewPanel.canvasSquadMember")} · ${act.label}`, runtimeLabel: act.runtimeType || "ai4j-sdk", status: st })
        edges.push({ id: `e:${nodeId}->${memId}`, from: nodeId, to: memId, animated: st === "running", tone: "blue" })
      }
    }
  }

  const memberReferenced = new Set<string>()
  for (const sq of squadRuns.slice(0, 8)) {
    const sqId = `squad:${sq.squadRunId}`, st = normalizeStatus(sq.status)
    rawNodes.push({
      id: sqId, parentId: "session-root", kind: "squad", title: sq.objective || sq.squadRunId,
      subtitle: `${t("overviewPanel.canvasLeaderPrefix")}: ${sq.leaderId}`,
      runtimeLabel: typeof sq.leaderTurnBudget === "number" ? `${sq.leaderTurnsUsed ?? 0}/${sq.leaderTurnBudget}` : "Squad", status: st,
    })
    edges.push({ id: `e:root->${sqId}`, from: "session-root", to: sqId, animated: st === "running", tone: "blue" })
    for (const memberName of Array.from(new Set([sq.leaderId, ...(sq.memberIds ?? [])].filter(Boolean))).slice(0, 6)) {
      memberReferenced.add(memberName)
      const bp = blueprints.find((b) => b.name === memberName || b.blueprintId === memberName)
      const memId = `sq-mem:${sq.squadRunId}:${memberName}`
      rawNodes.push({
        id: memId, parentId: sqId, kind: "member", title: memberName,
        subtitle: memberName === sq.leaderId ? `${t("overviewPanel.canvasLeaderPrefix")}${bp?.description ? ` · ${bp.description}` : ""}` : bp?.description || t("overviewPanel.canvasSquadMember"),
        runtimeLabel: (bp?.capabilities?.find((c) => c.startsWith("runtime:")) || "").replace(/^runtime:/i, "") || bp?.model || "agent", status: st,
      })
      edges.push({ id: `e:${sqId}->${memId}`, from: sqId, to: memId, animated: st === "running", tone: "blue" })
    }
  }

  for (const bp of blueprints.slice(0, 10)) {
    if (memberReferenced.has(bp.name)) continue
    const bpId = `bp:${bp.name}`
    rawNodes.push({
      id: bpId, parentId: "session-root", kind: "blueprint", title: bp.name, subtitle: bp.description || `Agent v${bp.version}`,
      runtimeLabel: (bp.capabilities?.find((c) => c.startsWith("runtime:")) || "").replace(/^runtime:/i, "") || bp.model || `v${bp.version}`, status: "ready",
    })
    edges.push({ id: `e:root->${bpId}`, from: "session-root", to: bpId, animated: false, tone: "neutral" })
  }

  const nodeW = 184, nodeH = 72, gapX = 16, gapY = 56, padX = 20, padY = 24
  const childrenMap = new Map<string, string[]>()
  for (const n of rawNodes) if (n.parentId) (childrenMap.get(n.parentId) ?? childrenMap.set(n.parentId, []).get(n.parentId)!).push(n.id)

  const subtreeW = new Map<string, number>()
  const computeWidth = (id: string): number => {
    const kids = childrenMap.get(id) ?? []
    if (!kids.length) { subtreeW.set(id, nodeW); return nodeW }
    const w = Math.max(nodeW, kids.reduce((acc, k, idx) => acc + (idx > 0 ? gapX : 0) + computeWidth(k), 0))
    subtreeW.set(id, w); return w
  }
  const totalW = computeWidth("session-root")

  const posMap = new Map<string, { x: number; y: number }>()
  let maxDepth = 0
  const assignPos = (id: string, leftX: number, depth: number) => {
    maxDepth = Math.max(maxDepth, depth)
    const w = subtreeW.get(id) ?? nodeW
    posMap.set(id, { x: leftX + (w - nodeW) / 2, y: padY + depth * (nodeH + gapY) })
    const kids = childrenMap.get(id) ?? []
    if (!kids.length) return
    const kidsTotal = kids.reduce((acc, k, idx) => acc + (idx > 0 ? gapX : 0) + (subtreeW.get(k) ?? nodeW), 0)
    let cursor = leftX + Math.max(0, (w - kidsTotal) / 2)
    for (const kid of kids) { assignPos(kid, cursor, depth + 1); cursor += (subtreeW.get(kid) ?? nodeW) + gapX }
  }
  assignPos("session-root", padX, 0)

  const nodes: CanvasNode[] = rawNodes.map((n) => ({ ...n, ...(posMap.get(n.id) ?? { x: padX, y: padY }), width: nodeW, height: nodeH }))
  return { nodes, edges, canvasW: Math.max(620, totalW + padX * 2), canvasH: Math.max(320, padY * 2 + (maxDepth + 1) * nodeH + maxDepth * gapY + 24) }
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

const EDGE_STROKE: Record<CanvasEdge["tone"], string> = {
  blue: "stroke-blue-400/80 dark:stroke-blue-500/70",
  emerald: "stroke-emerald-400/80 dark:stroke-emerald-500/70",
  violet: "stroke-violet-400/80 dark:stroke-violet-500/70",
  amber: "stroke-amber-400/80 dark:stroke-amber-500/70",
  neutral: "stroke-[var(--ai4j-border-strong)]",
}

export function OrchestrationCanvas({
  agents, blueprints = [], squadRuns = [], activeGoal, workspaceName, activeModel,
  compact = false, selectedWorkerId = null, onSelectWorker, onInspectAgent,
}: OrchestrationCanvasProps) {
  const { t } = useTranslation()
  const { nodes, edges, canvasW, canvasH } = useMemo(
    () => buildTopologyGraph(agents, blueprints, squadRuns, activeGoal, workspaceName, activeModel, t),
    [agents, blueprints, squadRuns, activeGoal, workspaceName, activeModel, t],
  )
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
    if (!el || (!force && userAdjustedRef.current)) return
    const vw = el.clientWidth, vh = el.clientHeight
    if (vw <= 40 || vh <= 40) return
    const topReserve = compact ? 40 : 48
    const rawScale = Math.min(Math.max(180, vw - 24) / canvasW, Math.max(140, vh - topReserve - 16) / canvasH)
    const nextZoom = Number(Math.max(0.42, Math.min(compact ? 0.86 : 0.96, rawScale)).toFixed(2))
    setZoom(nextZoom)
    setPan({ x: Math.round((vw - canvasW * nextZoom) / 2), y: Math.max(topReserve - 8, Math.min(topReserve + 48, Math.round((vh - canvasH * nextZoom) / 2))) })
  }, [canvasW, canvasH, compact])

  useEffect(() => {
    userAdjustedRef.current = false
    const frame = requestAnimationFrame(() => fitToViewport(true))
    const el = viewportRef.current
    if (!el || typeof ResizeObserver === "undefined") return () => cancelAnimationFrame(frame)
    const ro = new ResizeObserver(() => fitToViewport(false))
    ro.observe(el)
    return () => { cancelAnimationFrame(frame); ro.disconnect() }
  }, [fitToViewport])

  const startPan = (e: React.MouseEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest("button, input, textarea")) return
    userAdjustedRef.current = true
    draggingRef.current = { startX: e.clientX, startY: e.clientY, origX: pan.x, origY: pan.y }
    const onMove = (ev: MouseEvent) => { if (draggingRef.current) setPan({ x: draggingRef.current.origX + (ev.clientX - draggingRef.current.startX), y: draggingRef.current.origY + (ev.clientY - draggingRef.current.startY) }) }
    const onUp = () => { draggingRef.current = null; window.removeEventListener("mousemove", onMove); window.removeEventListener("mouseup", onUp) }
    window.addEventListener("mousemove", onMove); window.addEventListener("mouseup", onUp)
  }

  return (
    <div
      ref={viewportRef} data-testid="orchestration-canvas" onMouseDown={startPan}
      onWheel={(e) => { if (!e.ctrlKey && !e.metaKey) return; e.preventDefault(); userAdjustedRef.current = true; setZoom((z) => Math.max(0.42, Math.min(1.5, Number((z + (e.deltaY < 0 ? 0.08 : -0.08)).toFixed(2))))) }}
      className="relative flex min-h-[260px] flex-1 cursor-grab select-none overflow-hidden bg-[var(--ai4j-surface-1)] active:cursor-grabbing"
      style={{ backgroundImage: "radial-gradient(circle, rgba(148,163,184,0.22) 1px, transparent 1px)", backgroundSize: "18px 18px" }}
    >
      <div className="pointer-events-none absolute top-3 left-3 z-10 flex max-w-[calc(100%-175px)] items-center gap-2 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1.5 text-[11px] text-[var(--ai4j-text-muted)] shadow-2xs backdrop-blur-sm">
        <span className="inline-flex shrink-0 items-center gap-1 font-medium text-[var(--ai4j-text-primary)]"><Activity className="h-3 w-3 text-[var(--ai4j-accent)]" /><span>{t("canvas.topology")}</span></span>
        <span className="h-3 w-px shrink-0 bg-[var(--ai4j-border-default)]" />
        <span className="shrink-0">{t("canvas.nodesCount", { count: nodes.length })}</span>
      </div>

      <div className="absolute top-3 right-3 z-10 inline-flex items-center gap-0.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0.5 text-[11px] shadow-2xs backdrop-blur-sm">
        <button type="button" onClick={() => { userAdjustedRef.current = true; setZoom((z) => Math.max(0.42, Number((z - 0.1).toFixed(2)))) }} title={t("overviewPanel.canvasZoomOut")} aria-label={t("overviewPanel.canvasZoomOut")} className="cursor-pointer rounded-lg p-1.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><Minus className="h-3 w-3" /></button>
        <span className="min-w-[38px] text-center font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">{zoom.toFixed(1)}x</span>
        <button type="button" onClick={() => { userAdjustedRef.current = true; setZoom((z) => Math.min(1.5, Number((z + 0.1).toFixed(2)))) }} title={t("overviewPanel.canvasZoomIn")} aria-label={t("overviewPanel.canvasZoomIn")} className="cursor-pointer rounded-lg p-1.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><Plus className="h-3 w-3" /></button>
        <button type="button" onClick={() => { userAdjustedRef.current = false; fitToViewport(true) }} title={t("overviewPanel.canvasResetView")} aria-label={t("overviewPanel.canvasResetView")} className="cursor-pointer rounded-lg p-1.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><Maximize2 className="h-3 w-3" /></button>
      </div>

      <div className="h-full w-full overflow-hidden">
        <div style={{ width: canvasW, height: canvasH, transform: `translate(${pan.x}px, ${pan.y}px) scale(${zoom})`, transformOrigin: "top left" }} className="relative transition-transform duration-75">
          <svg width={canvasW} height={canvasH} className="pointer-events-none absolute inset-0">
            {edges.map((edge) => {
              const from = nodeMap.get(edge.from), to = nodeMap.get(edge.to)
              if (!from || !to) return null
              const x1 = from.x + from.width / 2, y1 = from.y + from.height, x2 = to.x + to.width / 2, y2 = to.y, midY = (y1 + y2) / 2
              return <path key={edge.id} d={`M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`} fill="none" strokeWidth={edge.animated ? 2 : 1.5} strokeDasharray={edge.animated ? "6 4" : undefined} className={cn(EDGE_STROKE[edge.tone], edge.animated && "animate-pulse")} />
            })}
          </svg>

          {nodes.map((node) => {
            const accent = NODE_ACCENT[node.kind]
            const statusText = node.status === "running" ? t("common.running") : node.status === "failed" ? t("common.failed") : node.status === "completed" ? t("common.completed") : t("common.ready")
            return (
              <button
                key={node.id} type="button" data-testid={node.activityId ? `canvas-worker-node-${node.activityId}` : `canvas-node-${node.id}`}
                onClick={() => { setSelectedNodeId(node.id); if (node.activityId && onSelectWorker) onSelectWorker(node.activityId); else if ((node.kind === "blueprint" || node.kind === "member") && onInspectAgent) onInspectAgent(node.title) }}
                style={{ left: node.x, top: node.y, width: node.width, minHeight: node.height }}
                className={cn("absolute flex cursor-pointer flex-col justify-between rounded-2xl border bg-[var(--ai4j-surface-elevated)] px-3 py-2.5 text-left shadow-[var(--ai4j-shadow-sm)] transition-all hover:-translate-y-0.5 hover:shadow-[var(--ai4j-shadow-md)]", accent.ring, effectiveSelectedId === node.id && "border-[var(--ai4j-accent)] ring-2 ring-[var(--ai4j-accent)]/70")}
              >
                <div className="flex items-center justify-between gap-1.5">
                  <div className="flex min-w-0 items-center gap-1.5">{accent.icon}<span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{node.title}</span></div>
                  <span className={cn("inline-flex shrink-0 items-center gap-1 rounded-full px-1.5 py-0.5 text-[9.5px] font-medium", node.status === "running" ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : node.status === "failed" ? "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]" : node.status === "completed" ? "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-dim)]")}>
                    {node.status === "running" && <Loader2 className="h-2.5 w-2.5 animate-spin" />}{statusText}
                  </span>
                </div>
                <div className="mt-1 truncate text-[11px] text-[var(--ai4j-text-muted)]">{node.subtitle}</div>
                <div className="mt-1.5 flex items-center justify-between gap-1.5 font-mono text-[10px] text-[var(--ai4j-text-dim)]">
                  <span className="truncate">{node.runtimeLabel || accent.label}</span>
                  <span className="shrink-0">
                    {node.stepCount ? t("overviewPanel.workerStepCount", { count: node.stepCount }) : ""}
                    {node.fileCount ? ` · ${t("overviewPanel.workerFileCount", { count: node.fileCount })}` : ""}
                    {node.durationMs && node.durationMs > 0 ? ` · ${formatDuration(node.durationMs)}` : ""}
                  </span>
                </div>
              </button>
            )
          })}
        </div>
      </div>
    </div>
  )
}
