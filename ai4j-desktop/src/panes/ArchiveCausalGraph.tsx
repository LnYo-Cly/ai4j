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

const SVG_SANS_FONT = "var(--ai4j-font-sans, var(--font-sans, system-ui, sans-serif))"
const SVG_MONO_FONT = "var(--ai4j-font-mono, var(--font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace))"

function charDisplayUnits(ch: string): number {
  const code = ch.charCodeAt(0)
  if (code > 0x2e7f) return 1.8
  if (code >= 0x41 && code <= 0x5a) return 1.15
  return 1
}

function truncateSvgLabel(raw: string, maxUnits: number): string {
  const text = raw.trim()
  let total = 0
  for (const ch of text) total += charDisplayUnits(ch)
  if (total <= maxUnits) return text
  const budget = Math.max(1, maxUnits - 1.1)
  let used = 0
  let out = ""
  for (const ch of text) {
    const w = charDisplayUnits(ch)
    if (used + w > budget) break
    out += ch
    used += w
  }
  return `${out.replace(/[\s\-_·]+$/, "") || text.slice(0, 1)}…`
}

function computeEdgePillWidth(label: string, maxWidth: number): number {
  let monoCols = 0
  for (const ch of label) {
    monoCols += ch.charCodeAt(0) > 0x2e7f ? 2 : 1
  }
  return Math.max(48, Math.min(maxWidth, Math.round(monoCols * 6.2 + 16)))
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

    const nodeW = 200
    const nodeH = 48
    const edgeGap = 132
    const colGap = nodeW + edgeGap
    const rowGap = 72
    const nodes: GraphNode[] = []

    const sortedLayers = Array.from(byLayer.keys()).sort((a, b) => a - b)
    const maxCols = Math.max(1, sortedLayers.length)
    let maxRows = 1
    for (const layerKey of sortedLayers) {
      maxRows = Math.max(maxRows, (byLayer.get(layerKey) ?? []).length)
    }

    const contentW = (maxCols - 1) * colGap + nodeW
    const width = Math.max(640, contentW + 48)
    const offsetX = Math.round((width - contentW) / 2)
    const contentH = (maxRows - 1) * rowGap + nodeH
    const height = Math.max(120, contentH + 56)

    for (let colIdx = 0; colIdx < sortedLayers.length; colIdx++) {
      const layerIds = byLayer.get(sortedLayers[colIdx]) ?? []
      const colH = (Math.max(1, layerIds.length) - 1) * rowGap + nodeH
      const colOffsetY = Math.round((height - colH) / 2)
      for (let rowIdx = 0; rowIdx < layerIds.length; rowIdx++) {
        const id = layerIds[rowIdx]
        const tk = taskById.get(id)
        nodes.push({
          id,
          label: tk?.title || id,
          status: tk?.status || "NODE",
          layer: colIdx,
          x: offsetX + colIdx * colGap,
          y: colOffsetY + rowIdx * rowGap,
        })
      }
    }

    const nodeMap = new Map(nodes.map((n) => [n.id, n]))
    return { nodes, nodeMap, nodeW, nodeH, edgeGap, width, height }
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
  const renderedEdges = relations
    .map((rel, idx) => {
      const from = layout.nodeMap.get(rel.fromId)
      const to = layout.nodeMap.get(rel.toId)
      if (!from || !to) return null
      const x1 = from.x + layout.nodeW
      const y1 = from.y + layout.nodeH / 2
      const x2 = to.x - 1
      const y2 = to.y + layout.nodeH / 2
      const midX = Math.round((x1 + x2) / 2)
      const midY = Math.round((y1 + y2) / 2)
      const highlighted = Boolean(selected && (selected.id === rel.fromId || selected.id === rel.toId))
      return {
        key: rel.relationId || `${rel.fromId}-${rel.toId}-${idx}`,
        type: rel.type,
        x1,
        y1,
        x2,
        y2,
        midX,
        midY,
        highlighted,
      }
    })
    .filter((edge): edge is NonNullable<typeof edge> => edge !== null)

  return (
    <div data-testid="archive-causal-graph" className="space-y-3">
      <div className="overflow-x-auto rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3">
        <svg
          data-testid="archive-causal-svg"
          viewBox={`0 0 ${layout.width} ${layout.height}`}
          className="mx-auto block h-auto w-full max-w-[680px]"
          style={layout.width > 680 ? { maxWidth: `${layout.width}px` } : undefined}
          fontFamily={SVG_SANS_FONT}
          role="img"
          aria-label={t("panes.archiveRelations")}
        >
          <defs>
            <marker id="ai4j-causal-arrow" markerWidth="8" markerHeight="6" refX="8" refY="3" orient="auto">
              <polygon points="0 0, 8 3, 0 6" fill="var(--ai4j-text-dim)" />
            </marker>
            <marker id="ai4j-causal-arrow-active" markerWidth="8" markerHeight="6" refX="8" refY="3" orient="auto">
              <polygon points="0 0, 8 3, 0 6" fill="var(--ai4j-accent)" />
            </marker>
          </defs>

          {renderedEdges.map((edge) => (
            <path
              key={`path-${edge.key}`}
              d={`M ${edge.x1} ${edge.y1} C ${edge.midX} ${edge.y1}, ${edge.midX} ${edge.y2}, ${edge.x2} ${edge.y2}`}
              fill="none"
              stroke={edge.highlighted ? "var(--ai4j-accent)" : "var(--ai4j-border-strong)"}
              strokeWidth={edge.highlighted ? 1.75 : 1.25}
              markerEnd={edge.highlighted ? "url(#ai4j-causal-arrow-active)" : "url(#ai4j-causal-arrow)"}
            />
          ))}

          {renderedEdges.map((edge) => {
            if (!edge.type) return null
            const labelText = truncateSvgLabel(edge.type, 16)
            const pillW = computeEdgePillWidth(labelText, layout.edgeGap - 16)
            const pillH = 18
            const isHorizontal = Math.abs(edge.y1 - edge.y2) < 1
            const labelCy = isHorizontal ? edge.midY - 16 : edge.midY
            return (
              <g key={`label-${edge.key}`} data-testid={`causal-edge-label-${edge.key}`}>
                <rect
                  x={edge.midX - pillW / 2}
                  y={labelCy - pillH / 2}
                  width={pillW}
                  height={pillH}
                  rx={9}
                  fill={edge.highlighted ? "var(--ai4j-accent-soft)" : "var(--ai4j-surface-2)"}
                  stroke={edge.highlighted ? "var(--ai4j-accent-border)" : "var(--ai4j-border-default)"}
                  strokeWidth={1}
                />
                <text
                  x={edge.midX}
                  y={labelCy}
                  textAnchor="middle"
                  dominantBaseline="central"
                  fontSize={9.5}
                  fontWeight={500}
                  letterSpacing="0.02em"
                  className="font-mono"
                  fontFamily={SVG_MONO_FONT}
                  fill={edge.highlighted ? "var(--ai4j-accent-text)" : "var(--ai4j-text-muted)"}
                >
                  {labelText}
                </text>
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
                <title>{node.label}</title>
                <rect
                  x={node.x}
                  y={node.y}
                  width={layout.nodeW}
                  height={layout.nodeH}
                  rx={12}
                  fill={isSel ? "var(--ai4j-accent-soft)" : "var(--ai4j-surface-1)"}
                  stroke={isSel ? "var(--ai4j-accent)" : "var(--ai4j-border-default)"}
                  strokeWidth={isSel ? 1.5 : 1}
                />
                <circle cx={node.x + 16} cy={node.y + layout.nodeH / 2} r={4} fill={statusStroke(node.status)} />
                <text
                  x={node.x + 28}
                  y={node.y + 20}
                  fontSize={12}
                  fontWeight={600}
                  fontFamily={SVG_SANS_FONT}
                  fill="var(--ai4j-text-primary)"
                >
                  {truncateSvgLabel(node.label, 20)}
                </text>
                <text
                  x={node.x + 28}
                  y={node.y + 36}
                  fontSize={10.5}
                  className="font-mono"
                  fontFamily={SVG_MONO_FONT}
                  fill="var(--ai4j-text-muted)"
                >
                  {truncateSvgLabel(node.status, 22)}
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
