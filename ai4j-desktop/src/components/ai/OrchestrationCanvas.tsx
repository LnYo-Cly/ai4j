import {
  Activity,
  Bot,
  Check,
  CheckCircle2,
  Copy,
  Cpu,
  FileDiff,
  Loader2,
  Maximize2,
  MessageSquare,
  Minus,
  PanelRightClose,
  PanelRightOpen,
  Plus,
  Send,
  ShieldCheck,
  Sparkles,
  Users,
  X,
  XCircle,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import type {
  ActiveGoal,
  AgentActivityItem,
  AgentsSnapshot,
  HarnessBlueprint,
  HarnessSquadRun,
} from "@/types"

interface CanvasNode {
  id: string
  parentId: string | null
  kind: "ceo" | "subagent" | "team" | "worker" | "reviewer" | "blueprint" | "squad" | "member"
  title: string
  subtitle: string
  runtimeLabel?: string
  status: "running" | "completed" | "failed" | "ready"
  durationMs?: number
  startedAtMs?: number
  taskId?: string | null
  executionId?: string | null
  steps?: Array<{ kind: string; name?: string; status?: string; summary?: string; ts?: number }>
  changedFiles?: string[]
  outputText?: string
  error?: string | null
  capabilities?: string[]
  members?: string[]
  leaderId?: string
  turnBudget?: string
  followUpPrompt?: string
  // Layout coordinates
  x: number
  y: number
  width: number
  height: number
}

interface CanvasEdge {
  id: string
  from: string
  to: string
  animated: boolean
  tone: "blue" | "emerald" | "violet" | "amber" | "zinc"
}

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
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; preferDiff?: boolean },
  ) => void
  onInspectAgent?: (agentId: string) => void
  onFollowUpAgent?: (prompt: string) => void
  onRefresh?: () => void
  onToast?: (msg: string) => void
}

function normalizeStatus(raw: string | undefined): "running" | "completed" | "failed" | "ready" {
  const s = (raw || "").toLowerCase()
  if (s === "running" || s === "in_progress" || s === "active" || s === "pending") return "running"
  if (s === "failed" || s === "error" || s === "cancelled" || s === "rejected") return "failed"
  if (s === "ready" || s === "idle") return "ready"
  return "completed"
}

function buildTopologyGraph(
  agents: AgentsSnapshot | null,
  blueprints: HarnessBlueprint[],
  squadRuns: HarnessSquadRun[],
  activeGoal: ActiveGoal | null | undefined,
  workspaceName: string | undefined,
  activeModel: string | undefined,
  ledgerBackend: string | undefined,
): { nodes: CanvasNode[]; edges: CanvasEdge[]; canvasW: number; canvasH: number } {
  const activities = agents?.activities ?? []
  const rawNodes: Omit<CanvasNode, "x" | "y" | "width" | "height">[] = []
  const edges: CanvasEdge[] = []

  const runningCount =
    (agents?.subagentRunning ?? 0) + (agents?.teamRunning ?? 0) + (agents?.workerRunning ?? 0)

  rawNodes.push({
    id: "ceo-root",
    parentId: null,
    kind: "ceo",
    title: "主会话",
    subtitle: activeGoal?.title || `${workspaceName || "工作区"} 主控编排`,
    runtimeLabel: activeModel || (ledgerBackend === "ha-cli" ? "HA CLI" : "ai4j-sdk"),
    status: runningCount > 0 ? "running" : "ready",
    outputText: activeGoal?.details || undefined,
    followUpPrompt: "",
  })

  // 1. Live runtime activities (SubAgent / Team / Worker / Reviewer)
  for (const act of activities.slice(0, 18)) {
    const st = normalizeStatus(act.status)
    const isReviewer = (act.label || "").toLowerCase().includes("reviewer")
    const kind: CanvasNode["kind"] =
      act.category === "team"
        ? "team"
        : act.category === "subagent"
          ? "subagent"
          : isReviewer
            ? "reviewer"
            : "worker"
    const nodeId = `act:${act.id}`
    const refId = (act as AgentActivityItem & { refId?: string }).refId ?? null
    rawNodes.push({
      id: nodeId,
      parentId: "ceo-root",
      kind,
      title: act.label || act.id,
      subtitle: act.summary || (act.taskId ? `task:${act.taskId}` : act.category),
      runtimeLabel: act.runtimeType || "ai4j-sdk",
      status: st,
      durationMs: act.durationMs,
      startedAtMs: act.startedAtEpochMs,
      taskId: act.taskId,
      executionId: refId,
      steps: act.steps,
      changedFiles: act.changedFiles,
      outputText: act.outputPreview || act.liveOutput,
      error: act.error,
      members: act.members,
      followUpPrompt: `请跟进 ${act.category}「${act.label}」(${act.taskId ? `task:${act.taskId}` : act.id}) 的执行结果与产物，说明下一步建议。`,
    })
    edges.push({
      id: `e:ceo->${nodeId}`,
      from: "ceo-root",
      to: nodeId,
      animated: st === "running",
      tone:
        kind === "team"
          ? "blue"
          : kind === "subagent"
            ? "violet"
            : kind === "reviewer"
              ? "amber"
              : "emerald",
    })

    if (act.category === "team" && act.members && act.members.length > 0) {
      for (const m of act.members.slice(0, 6)) {
        const memId = `act-mem:${act.id}:${m}`
        rawNodes.push({
          id: memId,
          parentId: nodeId,
          kind: "member",
          title: m,
          subtitle: `Team 成员 · ${act.label}`,
          runtimeLabel: act.runtimeType || "ai4j-sdk",
          status: st,
          followUpPrompt: `请说明小队成员 ${m} 在「${act.label}」中的具体产出。`,
        })
        edges.push({
          id: `e:${nodeId}->${memId}`,
          from: nodeId,
          to: memId,
          animated: st === "running",
          tone: "blue",
        })
      }
    }
  }

  // 2. Declared Squads & Agents (from HA CLI or Harness Blueprints)
  const memberReferenced = new Set<string>()
  for (const sq of squadRuns.slice(0, 8)) {
    const sqId = `squad:${sq.squadRunId}`
    const st = normalizeStatus(sq.status)
    rawNodes.push({
      id: sqId,
      parentId: "ceo-root",
      kind: "squad",
      title: sq.objective || sq.squadRunId,
      subtitle: `Squad · Leader: ${sq.leaderId}`,
      runtimeLabel: typeof sq.leaderTurnBudget === "number" ? `${sq.leaderTurnsUsed ?? 0}/${sq.leaderTurnBudget} 轮` : "Squad",
      status: st,
      leaderId: sq.leaderId,
      members: sq.memberIds,
      turnBudget:
        typeof sq.leaderTurnBudget === "number"
          ? `${sq.leaderTurnsUsed ?? 0}/${sq.leaderTurnBudget}`
          : undefined,
      outputText: sq.synthesisReport || undefined,
      followUpPrompt: `请使用编队「${sq.squadRunId}」（${sq.objective}）协作推进当前任务，并在结束后汇总交付报告。`,
    })
    edges.push({
      id: `e:ceo->${sqId}`,
      from: "ceo-root",
      to: sqId,
      animated: st === "running",
      tone: "blue",
    })

    const squadRoster = [sq.leaderId, ...(sq.memberIds ?? [])].filter(Boolean)
    const uniqueRoster = Array.from(new Set(squadRoster))
    for (const memberName of uniqueRoster.slice(0, 6)) {
      memberReferenced.add(memberName)
      const bp = blueprints.find((b) => b.name === memberName || b.blueprintId === memberName)
      const memId = `sq-mem:${sq.squadRunId}:${memberName}`
      rawNodes.push({
        id: memId,
        parentId: sqId,
        kind: "member",
        title: memberName,
        subtitle:
          memberName === sq.leaderId
            ? `负责人${bp?.description ? ` · ${bp.description}` : ""}`
            : bp?.description || "编队成员",
        runtimeLabel:
          (bp?.capabilities?.find((c) => c.startsWith("runtime:")) || "").replace(/^runtime:/i, "") ||
          bp?.model ||
          "agent",
        status: st,
        capabilities: bp?.capabilities,
        followUpPrompt: `请派发智能体「${memberName}」协助检查当前工作区的待处理任务。`,
      })
      edges.push({
        id: `e:${sqId}->${memId}`,
        from: sqId,
        to: memId,
        animated: st === "running",
        tone: "blue",
      })
    }
  }

  // Standalone blueprints not already rendered inside a Squad
  for (const bp of blueprints.slice(0, 10)) {
    if (memberReferenced.has(bp.name)) continue
    const bpId = `bp:${bp.name}`
    rawNodes.push({
      id: bpId,
      parentId: "ceo-root",
      kind: "blueprint",
      title: bp.name,
      subtitle: bp.description || `Agent v${bp.version}`,
      runtimeLabel:
        (bp.capabilities?.find((c) => c.startsWith("runtime:")) || "").replace(/^runtime:/i, "") ||
        bp.model ||
        `v${bp.version}`,
      status: "ready",
      capabilities: bp.capabilities,
      followUpPrompt: `请使用已声明的智能体「${bp.name}」执行当前任务并沉淀验证证据。`,
    })
    edges.push({
      id: `e:ceo->${bpId}`,
      from: "ceo-root",
      to: bpId,
      animated: false,
      tone: "zinc",
    })
  }

  // 3. Deterministic tidy hierarchical top-down layout
  const nodeW = 184
  const nodeH = 72
  const gapX = 16
  const gapY = 56
  const padX = 20
  const padY = 24

  const childrenMap = new Map<string, string[]>()
  for (const n of rawNodes) {
    if (n.parentId) {
      const list = childrenMap.get(n.parentId) ?? []
      list.push(n.id)
      childrenMap.set(n.parentId, list)
    }
  }

  const subtreeW = new Map<string, number>()
  const computeWidth = (id: string): number => {
    const kids = childrenMap.get(id) ?? []
    if (kids.length === 0) {
      subtreeW.set(id, nodeW)
      return nodeW
    }
    let sum = 0
    for (let i = 0; i < kids.length; i++) {
      if (i > 0) sum += gapX
      sum += computeWidth(kids[i])
    }
    const w = Math.max(nodeW, sum)
    subtreeW.set(id, w)
    return w
  }
  const totalW = computeWidth("ceo-root")

  const posMap = new Map<string, { x: number; y: number }>()
  let maxDepth = 0
  const assignPos = (id: string, leftX: number, depth: number) => {
    maxDepth = Math.max(maxDepth, depth)
    const w = subtreeW.get(id) ?? nodeW
    const x = leftX + (w - nodeW) / 2
    const y = padY + depth * (nodeH + gapY)
    posMap.set(id, { x, y })

    const kids = childrenMap.get(id) ?? []
    if (kids.length === 0) return
    let kidsTotal = 0
    for (let i = 0; i < kids.length; i++) {
      if (i > 0) kidsTotal += gapX
      kidsTotal += subtreeW.get(kids[i]) ?? nodeW
    }
    let cursor = leftX + Math.max(0, (w - kidsTotal) / 2)
    for (const kid of kids) {
      const kw = subtreeW.get(kid) ?? nodeW
      assignPos(kid, cursor, depth + 1)
      cursor += kw + gapX
    }
  }
  assignPos("ceo-root", padX, 0)

  const laidOut: CanvasNode[] = rawNodes.map((n) => {
    const pos = posMap.get(n.id) ?? { x: padX, y: padY }
    return { ...n, x: pos.x, y: pos.y, width: nodeW, height: nodeH }
  })

  const canvasW = Math.max(620, totalW + padX * 2)
  const canvasH = Math.max(320, padY * 2 + (maxDepth + 1) * nodeH + maxDepth * gapY + 24)

  return { nodes: laidOut, edges, canvasW, canvasH }
}

function nodeAccent(kind: CanvasNode["kind"]) {
  switch (kind) {
    case "ceo":
      return {
        ring: "border-zinc-900/20 dark:border-white/[0.14]",
        badge: "bg-zinc-900 text-white dark:bg-white/[0.12] dark:text-zinc-100 dark:ring-1 dark:ring-white/[0.12]",
        label: "CEO",
        icon: <Sparkles className="h-3.5 w-3.5" />,
      }
    case "team":
    case "squad":
      return {
        ring: "border-blue-300/80 dark:border-blue-800/80",
        badge: "bg-blue-50 text-blue-700 dark:bg-blue-500/16 dark:text-blue-300",
        label: kind === "squad" ? "Squad" : "Team",
        icon: <Users className="h-3.5 w-3.5 text-blue-500" />,
      }
    case "worker":
      return {
        ring: "border-emerald-300/80 dark:border-emerald-800/80",
        badge: "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300",
        label: "Worker",
        icon: <Cpu className="h-3.5 w-3.5 text-emerald-500" />,
      }
    case "reviewer":
      return {
        ring: "border-amber-300/80 dark:border-amber-800/80",
        badge: "bg-amber-50 text-amber-700 dark:bg-amber-500/16 dark:text-amber-300",
        label: "Reviewer",
        icon: <ShieldCheck className="h-3.5 w-3.5 text-amber-500" />,
      }
    case "subagent":
      return {
        ring: "border-violet-300/80 dark:border-violet-800/80",
        badge: "bg-violet-50 text-violet-700 dark:bg-violet-500/16 dark:text-violet-300",
        label: "SubAgent",
        icon: <Bot className="h-3.5 w-3.5 text-violet-500" />,
      }
    default:
      return {
        ring: "border-zinc-200/90 dark:border-zinc-700/80",
        badge: "bg-zinc-100 text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300",
        label: kind === "member" ? "Agent" : "Blueprint",
        icon: <Bot className="h-3.5 w-3.5 text-zinc-500" />,
      }
  }
}

function edgeStroke(tone: CanvasEdge["tone"]) {
  switch (tone) {
    case "blue":
      return "stroke-blue-400/80 dark:stroke-blue-500/70"
    case "emerald":
      return "stroke-emerald-400/80 dark:stroke-emerald-500/70"
    case "violet":
      return "stroke-violet-400/80 dark:stroke-violet-500/70"
    case "amber":
      return "stroke-amber-400/80 dark:stroke-amber-500/70"
    default:
      return "stroke-zinc-300 dark:stroke-zinc-700"
  }
}

export function OrchestrationCanvas({
  agents,
  blueprints = [],
  squadRuns = [],
  activeGoal,
  workspaceName,
  activeModel,
  ledgerBackend,
  client,
  compact = false,
  onOpenFile,
  onInspectAgent,
  onFollowUpAgent,
  onToast,
}: OrchestrationCanvasProps) {
  const { t } = useTranslation()
  const { nodes, edges, canvasW, canvasH } = useMemo(
    () =>
      buildTopologyGraph(
        agents,
        blueprints,
        squadRuns,
        activeGoal,
        workspaceName,
        activeModel,
        ledgerBackend,
      ),
    [agents, blueprints, squadRuns, activeGoal, workspaceName, activeModel, ledgerBackend],
  )

  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)
  const [inspectorOpen, setInspectorOpen] = useState(true)
  const [zoom, setZoom] = useState(compact ? 0.68 : 0.85)
  const [pan, setPan] = useState({ x: 0, y: 36 })
  const [copied, setCopied] = useState(false)
  const [steerInput, setSteerInput] = useState("")
  const [steering, setSteering] = useState(false)
  const viewportRef = useRef<HTMLDivElement | null>(null)
  const userAdjustedRef = useRef(false)
  const draggingRef = useRef<{ startX: number; startY: number; origX: number; origY: number } | null>(null)

  const selectedNode = useMemo(() => {
    if (selectedNodeId) {
      const hit = nodes.find((n) => n.id === selectedNodeId)
      if (hit) return hit
    }
    return nodes.length > 1 ? nodes[1] : nodes[0]
  }, [nodes, selectedNodeId])

  const nodeMap = useMemo(() => {
    const m = new Map<string, CanvasNode>()
    for (const n of nodes) m.set(n.id, n)
    return m
  }, [nodes])

  const fitToViewport = useCallback(
    (force = false) => {
      const el = viewportRef.current
      if (!el) return
      if (!force && userAdjustedRef.current) return
      const vw = el.clientWidth
      const vh = el.clientHeight
      if (vw <= 40 || vh <= 40) return
      const topReserve = compact ? 40 : 48
      const availW = Math.max(180, vw - 24)
      const availH = Math.max(140, vh - topReserve - 16)
      const rawScale = Math.min(availW / canvasW, availH / canvasH)
      const nextZoom = Number(
        Math.max(0.42, Math.min(compact ? 0.86 : 0.96, rawScale)).toFixed(2),
      )
      const scaledW = canvasW * nextZoom
      const scaledH = canvasH * nextZoom
      const offsetX = Math.round((vw - scaledW) / 2)
      const offsetY = Math.max(
        topReserve - 8,
        Math.min(topReserve + 48, Math.round((vh - scaledH) / 2)),
      )
      setZoom(nextZoom)
      setPan({ x: offsetX, y: offsetY })
    },
    [canvasW, canvasH, compact],
  )

  useEffect(() => {
    userAdjustedRef.current = false
    const frame = requestAnimationFrame(() => fitToViewport(true))
    const el = viewportRef.current
    if (!el || typeof ResizeObserver === "undefined") {
      return () => cancelAnimationFrame(frame)
    }
    const ro = new ResizeObserver(() => {
      fitToViewport(false)
    })
    ro.observe(el)
    return () => {
      cancelAnimationFrame(frame)
      ro.disconnect()
    }
  }, [fitToViewport])

  const handleResetView = useCallback(() => {
    userAdjustedRef.current = false
    fitToViewport(true)
  }, [fitToViewport])

  const startPan = (e: React.MouseEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest("button, input, textarea")) return
    userAdjustedRef.current = true
    draggingRef.current = { startX: e.clientX, startY: e.clientY, origX: pan.x, origY: pan.y }
    const onMove = (ev: MouseEvent) => {
      if (!draggingRef.current) return
      setPan({
        x: draggingRef.current.origX + (ev.clientX - draggingRef.current.startX),
        y: draggingRef.current.origY + (ev.clientY - draggingRef.current.startY),
      })
    }
    const onUp = () => {
      draggingRef.current = null
      window.removeEventListener("mousemove", onMove)
      window.removeEventListener("mouseup", onUp)
    }
    window.addEventListener("mousemove", onMove)
    window.addEventListener("mouseup", onUp)
  }

  const handleSendSteer = async () => {
    if (!client || !selectedNode?.executionId || !steerInput.trim() || steering) return
    setSteering(true)
    try {
      await client.steerExecution(selectedNode.executionId, steerInput.trim())
      setSteerInput("")
      onToast?.("已向运行中的执行节点注入纠偏指令 (Steer)")
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setSteering(false)
    }
  }

  return (
    <div className={cn("flex min-h-0 flex-1 overflow-hidden", compact ? "flex-col" : "flex-row")}>
      {/* Interactive Topology Canvas */}
      <div
        ref={viewportRef}
        onMouseDown={startPan}
        onWheel={(e) => {
          if (!e.ctrlKey && !e.metaKey) return
          e.preventDefault()
          userAdjustedRef.current = true
          const delta = e.deltaY < 0 ? 0.08 : -0.08
          setZoom((z) => Math.max(0.42, Math.min(1.5, Number((z + delta).toFixed(2)))))
        }}
        className={cn(
          "relative min-h-0 flex-1 overflow-hidden select-none bg-[#FAFAFB] dark:bg-[#0B0B0D] cursor-grab active:cursor-grabbing",
          compact ? "min-h-[260px] border-b border-zinc-200/80 dark:border-zinc-800" : "",
        )}
        style={{
          backgroundImage:
            "radial-gradient(circle, rgba(148,163,184,0.22) 1px, transparent 1px)",
          backgroundSize: "18px 18px",
        }}
      >
        {/* Top-left Status Legend */}
        <div className="pointer-events-none absolute top-3 left-3 z-10 flex max-w-[calc(100%-175px)] items-center gap-2 overflow-hidden rounded-xl border border-zinc-200/80 bg-white/92 px-2.5 py-1.5 text-[11px] text-zinc-500 shadow-2xs backdrop-blur-sm dark:border-zinc-800 dark:bg-zinc-900/90 dark:text-zinc-400">
          <span className="inline-flex shrink-0 items-center gap-1 font-medium text-zinc-700 dark:text-zinc-200">
            <Activity className="h-3 w-3 text-blue-500" />
            <span>{t("canvas.topology")}</span>
          </span>
          <span className="h-3 w-px shrink-0 bg-zinc-200 dark:bg-zinc-700" />
          <span className="shrink-0">{t("canvas.nodesCount", { count: nodes.length })}</span>
        </div>

        {/* Top-right Zoom Controls */}
        <div className="absolute top-3 right-3 z-10 inline-flex items-center gap-0.5 rounded-xl border border-zinc-200/85 bg-white/95 p-0.5 text-[11px] shadow-2xs backdrop-blur-sm dark:border-zinc-800 dark:bg-zinc-900/95">
          <button
            type="button"
            onClick={() => {
              userAdjustedRef.current = true
              setZoom((z) => Math.max(0.42, Number((z - 0.1).toFixed(2))))
            }}
            title="缩小画布"
            className="rounded-lg p-1.5 text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            <Minus className="h-3 w-3" />
          </button>
          <span className="min-w-[38px] text-center font-mono text-[10.5px] text-zinc-500">
            {Math.round(zoom * 100)}%
          </span>
          <button
            type="button"
            onClick={() => {
              userAdjustedRef.current = true
              setZoom((z) => Math.min(1.5, Number((z + 0.1).toFixed(2))))
            }}
            title="放大画布"
            className="rounded-lg p-1.5 text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            <Plus className="h-3 w-3" />
          </button>
          <button
            type="button"
            onClick={handleResetView}
            title="自适应居中视图"
            className="rounded-lg p-1.5 text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            <Maximize2 className="h-3 w-3" />
          </button>
          {!compact && (
            <button
              type="button"
              onClick={() => {
                setInspectorOpen((v) => !v)
                userAdjustedRef.current = false
                requestAnimationFrame(() => fitToViewport(true))
              }}
              title={inspectorOpen ? "收起右侧节点检视器" : "展开右侧节点检视器"}
              className="rounded-lg p-1.5 text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
            >
              {inspectorOpen ? (
                <PanelRightClose className="h-3 w-3" />
              ) : (
                <PanelRightOpen className="h-3 w-3" />
              )}
            </button>
          )}
        </div>

        {/* Transformed Graph Stage */}
        <div className="h-full w-full overflow-hidden">
          <div
            style={{
              width: canvasW,
              height: canvasH,
              transform: `translate(${pan.x}px, ${pan.y}px) scale(${zoom})`,
              transformOrigin: "top left",
            }}
            className="relative transition-transform duration-75"
          >
            {/* Smooth Cubic Bezier Edges */}
            <svg
              width={canvasW}
              height={canvasH}
              className="pointer-events-none absolute inset-0"
            >
              {edges.map((edge) => {
                const from = nodeMap.get(edge.from)
                const to = nodeMap.get(edge.to)
                if (!from || !to) return null
                const x1 = from.x + from.width / 2
                const y1 = from.y + from.height
                const x2 = to.x + to.width / 2
                const y2 = to.y
                const midY = (y1 + y2) / 2
                const d = `M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`
                return (
                  <path
                    key={edge.id}
                    d={d}
                    fill="none"
                    strokeWidth={edge.animated ? 2 : 1.5}
                    strokeDasharray={edge.animated ? "6 4" : undefined}
                    className={cn(edgeStroke(edge.tone), edge.animated && "animate-pulse")}
                  />
                )
              })}
            </svg>

            {/* Interactive Node Cards */}
            {nodes.map((node) => {
              const accent = nodeAccent(node.kind)
              const isSelected = selectedNode?.id === node.id
              const stepCount = node.steps?.length ?? 0
              const fileCount = node.changedFiles?.length ?? 0
              return (
                <button
                  key={node.id}
                  type="button"
                  onClick={() => {
                    setSelectedNodeId(node.id)
                    if (!compact && !inspectorOpen) setInspectorOpen(true)
                  }}
                  style={{
                    left: node.x,
                    top: node.y,
                    width: node.width,
                    minHeight: node.height,
                  }}
                  className={cn(
                    "absolute flex flex-col justify-between rounded-2xl border bg-white/98 px-3 py-2.5 text-left shadow-[0_2px_10px_rgba(15,23,42,0.05)] transition-all hover:-translate-y-0.5 hover:shadow-md dark:bg-[#161619]/98 dark:shadow-none cursor-pointer",
                    accent.ring,
                    isSelected && "ring-2 ring-blue-500/80 border-blue-500 dark:border-blue-400",
                  )}
                >
                  <div className="flex items-center justify-between gap-1.5">
                    <div className="flex min-w-0 items-center gap-1.5">
                      {accent.icon}
                      <span className="truncate text-[12px] font-semibold text-zinc-900 dark:text-zinc-100">
                        {node.title}
                      </span>
                    </div>
                    <span
                      className={cn(
                        "inline-flex shrink-0 items-center gap-1 rounded-full px-1.5 py-0.5 text-[9.5px] font-medium",
                        node.status === "running"
                          ? "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-300"
                          : node.status === "failed"
                            ? "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-300"
                            : node.status === "completed"
                              ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300"
                              : "bg-zinc-100 text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400",
                      )}
                    >
                      {node.status === "running" && (
                        <Loader2 className="h-2.5 w-2.5 animate-spin" />
                      )}
                      {node.status === "running"
                        ? "运行中"
                        : node.status === "failed"
                          ? "失败"
                          : node.status === "completed"
                            ? "完成"
                            : "就绪"}
                    </span>
                  </div>

                  <div className="mt-1 truncate text-[11px] text-zinc-500 dark:text-zinc-400">
                    {node.subtitle}
                  </div>

                  <div className="mt-1.5 flex items-center justify-between gap-1.5 font-mono text-[10px] text-zinc-400">
                    <span className="truncate">{node.runtimeLabel || accent.label}</span>
                    <span className="shrink-0">
                      {stepCount > 0 ? `${stepCount} 步` : ""}
                      {fileCount > 0 ? ` · ${fileCount} 文件` : ""}
                      {node.durationMs && node.durationMs > 0 ? ` · ${formatDuration(node.durationMs)}` : ""}
                    </span>
                  </div>
                </button>
              )
            })}
          </div>
        </div>
      </div>

      {/* Embedded Live Node Execution Inspector (Zero External Window Needed!) */}
      {selectedNode && (compact || inspectorOpen) && (
        <div
          className={cn(
            "flex min-h-0 min-w-0 flex-col overflow-hidden bg-white dark:bg-zinc-950",
            compact
              ? "max-h-[48%] shrink-0"
              : "w-[320px] max-w-[34%] shrink-0 border-l border-zinc-200/80 dark:border-zinc-800",
          )}
        >
          {/* Inspector Header */}
          <div className="flex shrink-0 items-start justify-between gap-2 border-b border-zinc-100 px-4 py-3 dark:border-zinc-800/80">
            <div className="min-w-0">
              <div className="flex items-center gap-1.5">
                {nodeAccent(selectedNode.kind).icon}
                <h3 className="truncate text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                  {selectedNode.title}
                </h3>
                <Badge
                  variant={
                    selectedNode.status === "running"
                      ? "blue"
                      : selectedNode.status === "failed"
                        ? "rose"
                        : selectedNode.status === "completed"
                          ? "emerald"
                          : "default"
                  }
                >
                  {selectedNode.status === "running"
                    ? "运行中"
                    : selectedNode.status === "failed"
                      ? "失败"
                      : selectedNode.status === "completed"
                        ? "已完成"
                        : "就绪"}
                </Badge>
              </div>
              <div className="mt-1 flex flex-wrap items-center gap-x-2 gap-y-0.5 font-mono text-[10.5px] text-zinc-400">
                {selectedNode.runtimeLabel && <span>{selectedNode.runtimeLabel}</span>}
                {selectedNode.taskId && <span>task:{selectedNode.taskId}</span>}
                {selectedNode.durationMs && selectedNode.durationMs > 0 && (
                  <span>{formatDuration(selectedNode.durationMs)}</span>
                )}
                {selectedNode.startedAtMs && <span>{formatRelativeTime(selectedNode.startedAtMs)}</span>}
              </div>
            </div>
            {compact && selectedNodeId && (
              <button
                type="button"
                onClick={() => setSelectedNodeId(null)}
                className="rounded p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>

          {/* Inspector Scroll Body */}
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-4 py-3.5 text-[12.5px]">
            <p className="leading-relaxed text-zinc-600 dark:text-zinc-300">
              {selectedNode.subtitle}
            </p>

            {/* Declared Capabilities / Squad Members */}
            {selectedNode.capabilities && selectedNode.capabilities.length > 0 && (
              <div className="flex flex-wrap gap-1">
                {selectedNode.capabilities.map((cap) => (
                  <span
                    key={cap}
                    className="rounded-md bg-zinc-100 px-2 py-0.5 font-mono text-[10.5px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300"
                  >
                    {cap}
                  </span>
                ))}
              </div>
            )}

            {selectedNode.members && selectedNode.members.length > 0 && (
              <div className="space-y-1">
                <div className="text-[11px] font-medium text-zinc-400">编队成员</div>
                <div className="flex flex-wrap gap-1.5">
                  {selectedNode.leaderId && (
                    <Badge variant="blue">Leader: {selectedNode.leaderId}</Badge>
                  )}
                  {selectedNode.members.map((m) => (
                    <Badge key={m} variant="outline">
                      {m}
                    </Badge>
                  ))}
                </div>
              </div>
            )}

            {/* Live Tool Execution Timeline */}
            {selectedNode.steps && selectedNode.steps.length > 0 && (
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-[11px] font-medium text-zinc-400">
                  <span>实时执行步进 ({selectedNode.steps.length})</span>
                </div>
                <div className="space-y-1 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-2 dark:border-zinc-800 dark:bg-zinc-900/50">
                  {selectedNode.steps.map((st, idx) => (
                    <div
                      key={`${selectedNode.id}-step-${idx}`}
                      className="flex items-start gap-2 rounded-lg px-2 py-1 text-[11.5px]"
                    >
                      {st.status === "running" ? (
                        <Loader2 className="mt-0.5 h-3 w-3 shrink-0 animate-spin text-blue-500" />
                      ) : (
                        <CheckCircle2 className="mt-0.5 h-3 w-3 shrink-0 text-emerald-500" />
                      )}
                      <div className="min-w-0 flex-1">
                        <span className="font-mono font-medium text-zinc-800 dark:text-zinc-200">
                          {st.name || st.kind}
                        </span>
                        {st.summary && (
                          <div className="truncate font-mono text-[10.5px] text-zinc-400">
                            {st.summary}
                          </div>
                        )}
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* Clickable Changed Files -> Open Directly in @pierre/diffs */}
            {selectedNode.changedFiles && selectedNode.changedFiles.length > 0 && (
              <div className="space-y-1.5">
                <div className="flex items-center gap-1 text-[11px] font-medium text-zinc-400">
                  <FileDiff className="h-3 w-3" />
                  <span>本节点改动文件（点击直看 Diff）</span>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {selectedNode.changedFiles.map((fp) => (
                    <button
                      key={fp}
                      type="button"
                      onClick={() => onOpenFile?.(fp, { preferDiff: true })}
                      className="inline-flex items-center gap-1.5 rounded-lg border border-blue-200/80 bg-blue-50/70 px-2 py-1 font-mono text-[11px] text-blue-700 transition-colors hover:bg-blue-100/80 dark:border-blue-900/70 dark:bg-blue-500/12 dark:text-blue-300 cursor-pointer"
                    >
                      <WorkspaceFileIcon fileName={fp} className="h-3.5 w-3.5 shrink-0" />
                      <span className="max-w-[220px] truncate">{fp}</span>
                    </button>
                  ))}
                </div>
              </div>
            )}

            {/* Error Banner */}
            {selectedNode.error && (
              <div className="flex items-start gap-2 rounded-xl border border-rose-200/80 bg-rose-50/60 px-3 py-2 text-[12px] text-rose-700 dark:border-rose-900/60 dark:bg-rose-500/12 dark:text-rose-300">
                <XCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                <span className="leading-relaxed break-words">{selectedNode.error}</span>
              </div>
            )}

            {/* Live Output / Final Synthesis Prose */}
            {selectedNode.outputText ? (
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-[11px] font-medium text-zinc-400">
                  <span>执行过程与产出摘要</span>
                  <button
                    type="button"
                    onClick={() => {
                      void navigator.clipboard?.writeText(selectedNode.outputText || "")
                      setCopied(true)
                      window.setTimeout(() => setCopied(false), 1500)
                    }}
                    className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10.5px] text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
                    <span>{copied ? "已复制" : "复制"}</span>
                  </button>
                </div>
                <div className="rounded-xl border border-zinc-200/70 bg-[#FAFAFB] px-3 py-2.5 text-[12.5px] dark:border-zinc-800 dark:bg-zinc-900/40">
                  <MarkdownRenderer content={selectedNode.outputText} onOpenFile={onOpenFile} />
                </div>
              </div>
            ) : (
              selectedNode.kind !== "ceo" && (
                <div className="rounded-xl border border-dashed border-zinc-200/80 px-3 py-4 text-center text-[11.5px] text-zinc-400 dark:border-zinc-800">
                  {selectedNode.status === "running"
                    ? "正在执行中，工具步进与产物将实时更新…"
                    : "尚未执行，派发后可在此查看运行步进与产物。"}
                </div>
              )
            )}
          </div>

          {/* Inspector Footer: Live Steer + Inspect Config + Follow-up in Main Chat */}
          <div className="shrink-0 space-y-2 border-t border-zinc-100 px-4 py-2.5 dark:border-zinc-800/80">
            {selectedNode.status === "running" && selectedNode.executionId && client && (
              <div className="flex items-center gap-1.5">
                <input
                  type="text"
                  value={steerInput}
                  onChange={(e) => setSteerInput(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && steerInput.trim()) {
                      e.preventDefault()
                      void handleSendSteer()
                    }
                  }}
                  placeholder="发送在线纠偏指令…"
                  className="min-w-0 flex-1 rounded-lg border border-zinc-200/90 bg-[#FAFAFB] px-2.5 py-1.5 text-[11.5px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:bg-white focus:outline-none dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
                />
                <Button
                  size="sm"
                  variant="outline"
                  disabled={!steerInput.trim() || steering}
                  onClick={() => void handleSendSteer()}
                >
                  <Send className="h-3 w-3" />
                  <span>纠偏</span>
                </Button>
              </div>
            )}
            <div className="flex items-center gap-1.5">
              {onInspectAgent &&
                (selectedNode.kind === "blueprint" || selectedNode.kind === "member") && (
                  <Button
                    size="sm"
                    variant="outline"
                    className="shrink-0"
                    onClick={() => onInspectAgent(selectedNode.title)}
                  >
                    <Bot className="h-3.5 w-3.5 text-violet-500" />
                    <span>{t("canvas.inspectConfig")}</span>
                  </Button>
                )}
              {onFollowUpAgent && (
                <Button
                  size="sm"
                  variant="outline"
                  className="min-w-0 flex-1"
                  onClick={() => onFollowUpAgent(selectedNode.followUpPrompt || "")}
                >
                  <MessageSquare className="h-3.5 w-3.5" />
                  <span className="truncate">
                    {selectedNode.kind === "blueprint" || selectedNode.kind === "squad" || selectedNode.kind === "member"
                      ? t("canvas.dispatchNode")
                      : t("canvas.followUpChat")}
                  </span>
                </Button>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
