import { HelpCircle } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import type { HarnessRelation, HarnessTask } from "@/types"

export interface ArchiveCausalGraphProps {
  tasks: HarnessTask[]
  relations: HarnessRelation[]
  onInspectBlocker?: (ref: string) => void
}

interface GraphNode {
  id: string
  label: string
  status: string
  layer: number
  x: number
  y: number
}

function statusStroke(status: string): string {
  const s = status.toUpperCase()
  if (s === "DONE" || s === "COMPLETED") return "var(--ai4j-success-solid)"
  if (s === "BLOCKED" || s === "FAILED") return "var(--ai4j-danger-solid)"
  if (s === "ACTIVE" || s === "IN_PROGRESS" || s === "IN_REVIEW") return "var(--ai4j-accent)"
  return "var(--ai4j-border-strong)"
}

export function ArchiveCausalGraph({ tasks, relations, onInspectBlocker }: ArchiveCausalGraphProps) {
  const { t } = useTranslation()
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)

  const layout = useMemo(() => {
    const taskById = new Map(tasks.map((tk) => [tk.taskId, tk]))
    const idSet = new Set<string>()
    for (const rel of relations) {
      if (rel.fromId) idSet.add(rel.fromId)
      if (rel.toId) idSet.add(rel.toId)
    }
    if (idSet.size === 0) {
      for (const tk of tasks.slice(0, 12)) idSet.add(tk.taskId)
    }
    const ids = Array.from(idSet)
    const incoming = new Map<string, string[]>()
    for (const id of ids) incoming.set(id, [])
    for (const rel of relations) {
      if (rel.fromId && rel.toId && rel.fromId !== rel.toId && incoming.has(rel.toId)) {
        incoming.get(rel.toId)!.push(rel.fromId)
      }
    }

    // Compute deterministic topological layers (bounded to avoid cycles)
    const layerOf = new Map<string, number>()
    for (const id of ids) layerOf.set(id, 0)
    for (let pass = 0; pass < Math.min(ids.length, 8); pass++) {
      let changed = false
      for (const rel of relations) {
        if (!rel.fromId || !rel.toId || rel.fromId === rel.toId) continue
        const fromL = layerOf.get(rel.fromId) ?? 0
        const toL = layerOf.get(rel.toId) ?? 0
        if (toL <= fromL) {
          layerOf.set(rel.toId, Math.min(6, fromL + 1))
          changed = true
        }
      }
      if (!changed) break
    }

    const byLayer = new Map<number, string[]>()
    for (const id of ids) {
      const l = layerOf.get(id) ?? 0
      const arr = byLayer.get(l) ?? []
      arr.push(id)
      byLayer.set(l, arr)
    }

    const nodeW = 168
    const nodeH = 44
    const colGap = 224
    const rowGap = 68
    const nodes: GraphNode[] = []
    let maxCols = 1
    let maxRows = 1

    const sortedLayers = Array.from(byLayer.keys()).sort((a, b) => a - b)
    maxCols = Math.max(1, sortedLayers.length)
    for (let colIdx = 0; colIdx < sortedLayers.length; colIdx++) {
      const layerIds = byLayer.get(sortedLayers[colIdx]) ?? []
      maxRows = Math.max(maxRows, layerIds.length)
      for (let rowIdx = 0; rowIdx < layerIds.length; rowIdx++) {
        const id = layerIds[rowIdx]
        const tk = taskById.get(id)
        nodes.push({
          id,
          label: tk?.title || id,
          status: tk?.status || "NODE",
          layer: colIdx,
          x: 24 + colIdx * colGap,
          y: 28 + rowIdx * rowGap,
        })
      }
    }

    const nodeMap = new Map(nodes.map((n) => [n.id, n]))
    const width = Math.max(460, 48 + (maxCols - 1) * colGap + nodeW)
    const height = Math.max(150, 56 + (maxRows - 1) * rowGap + nodeH)
    return { nodes, nodeMap, nodeW, nodeH, width, height }
  }, [relations, tasks])

  if (layout.nodes.length === 0) {
    return (
      <div className="rounded-xl border border-dashed border-[var(--ai4j-border-subtle)] px-3 py-6 text-center text-xs text-[var(--ai4j-text-dim)]">
        {t("ade.causalGraphEmpty")}
      </div>
    )
  }

  const selected = layout.nodes.find((n) => n.id === selectedNodeId) ?? layout.nodes[0]
  const selectedEdges = relations.filter((r) => r.fromId === selected?.id || r.toId === selected?.id)

  return (
    <div data-testid="archive-causal-graph" className="space-y-3">
      <div className="overflow-x-auto rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-2">
        <svg
          data-testid="archive-causal-svg"
          viewBox={`0 0 ${layout.width} ${layout.height}`}
          className="h-auto w-full min-w-[440px]"
          role="img"
          aria-label={t("panes.archiveRelations")}
        >
          <defs>
            <marker id="ai4j-causal-arrow" markerWidth="8" markerHeight="6" refX="7" refY="3" orient="auto">
              <polygon points="0 0, 8 3, 0 6" fill="var(--ai4j-text-dim)" />
            </marker>
          </defs>

          {relations.map((rel, idx) => {
            const from = layout.nodeMap.get(rel.fromId)
            const to = layout.nodeMap.get(rel.toId)
            if (!from || !to) return null
            const x1 = from.x + layout.nodeW
            const y1 = from.y + layout.nodeH / 2
            const x2 = to.x
            const y2 = to.y + layout.nodeH / 2
            const midX = Math.round((x1 + x2) / 2)
            const midY = Math.round((y1 + y2) / 2)
            const highlighted = selected && (selected.id === rel.fromId || selected.id === rel.toId)
            return (
              <g key={rel.relationId || `${rel.fromId}-${rel.toId}-${idx}`}>
                <path
                  d={`M ${x1} ${y1} C ${midX} ${y1}, ${midX} ${y2}, ${x2} ${y2}`}
                  fill="none"
                  stroke={highlighted ? "var(--ai4j-accent)" : "var(--ai4j-border-strong)"}
                  strokeWidth={highlighted ? 1.8 : 1.2}
                  markerEnd="url(#ai4j-causal-arrow)"
                />
                {rel.type && (
                  <text
                    x={midX}
                    y={midY - 4}
                    textAnchor="middle"
                    fontSize={10}
                    fontFamily="monospace"
                    fill="var(--ai4j-text-dim)"
                  >
                    {rel.type}
                  </text>
                )}
              </g>
            )
          })}

          {layout.nodes.map((node) => {
            const isSel = selected?.id === node.id
            return (
              <g
                key={node.id}
                data-testid={`causal-node-${node.id}`}
                onClick={() => setSelectedNodeId(node.id)}
                className="cursor-pointer"
              >
                <rect
                  x={node.x}
                  y={node.y}
                  width={layout.nodeW}
                  height={layout.nodeH}
                  rx={10}
                  fill={isSel ? "var(--ai4j-accent-soft)" : "var(--ai4j-surface-1)"}
                  stroke={isSel ? "var(--ai4j-accent)" : "var(--ai4j-border-default)"}
                  strokeWidth={isSel ? 1.5 : 1}
                />
                <circle cx={node.x + 14} cy={node.y + layout.nodeH / 2} r={4} fill={statusStroke(node.status)} />
                <text
                  x={node.x + 26}
                  y={node.y + 19}
                  fontSize={11.5}
                  fontWeight={600}
                  fill="var(--ai4j-text-primary)"
                >
                  {node.label.slice(0, 18)}
                </text>
                <text
                  x={node.x + 26}
                  y={node.y + 34}
                  fontSize={10}
                  fontFamily="monospace"
                  fill="var(--ai4j-text-muted)"
                >
                  {node.status}
                </text>
              </g>
            )
          })}
        </svg>
      </div>

      {selected && (
        <div
          data-testid="causal-node-inspector"
          className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-xs"
        >
          <div className="min-w-0 space-y-0.5">
            <div className="flex items-center gap-2">
              <span className="font-semibold text-[var(--ai4j-text-primary)]">{selected.label}</span>
              <Badge variant="outline" className="font-mono">{selected.status}</Badge>
            </div>
            <div className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">
              {selected.id} · {selectedEdges.length} {t("panes.archiveGraphTab")}
            </div>
          </div>
          {onInspectBlocker && (
            <Button size="sm" variant="outline" onClick={() => onInspectBlocker(`task/${selected.id}`)}>
              <HelpCircle className="h-3.5 w-3.5" />
              <span>{t("ade.explainBlocker")}</span>
            </Button>
          )}
        </div>
      )}
    </div>
  )
}
