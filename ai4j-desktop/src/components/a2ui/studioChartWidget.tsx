import { useState } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { type A2uiChartModel, normalizeChartModel } from "@/lib/a2uiDataHelpers"

const SERIES_COLOR_VARS = [
  "var(--ai4j-accent)",
  "var(--ai4j-success)",
  "var(--ai4j-warning)",
  "var(--ai4j-skill)",
  "var(--ai4j-danger)",
]

function resolveSeriesColor(tone: string | undefined, idx: number): string {
  switch ((tone || "").trim().toLowerCase()) {
    case "accent":
    case "info":
      return "var(--ai4j-accent)"
    case "success":
    case "positive":
    case "ok":
      return "var(--ai4j-success)"
    case "warning":
    case "warn":
      return "var(--ai4j-warning)"
    case "danger":
    case "error":
    case "negative":
      return "var(--ai4j-danger)"
    case "skill":
    case "purple":
      return "var(--ai4j-skill)"
    default:
      return SERIES_COLOR_VARS[idx % SERIES_COLOR_VARS.length]
  }
}

function formatTickValue(val: number, unit: string): string {
  const rounded = Math.abs(val) >= 100 || Math.abs(val - Math.round(val)) < 0.05
    ? String(Math.round(val))
    : val.toFixed(1)
  return unit ? `${rounded}${unit}` : rounded
}

function computeDomain(model: A2uiChartModel): { min: number; max: number } {
  let min = model.chartType === "bar" ? 0 : Number.POSITIVE_INFINITY
  let max = Number.NEGATIVE_INFINITY
  for (const s of model.series) {
    for (const v of s.data) {
      if (v < min) min = v
      if (v > max) max = v
    }
  }
  if (model.referenceLine) {
    if (model.referenceLine.value < min) min = model.referenceLine.value
    if (model.referenceLine.value > max) max = model.referenceLine.value
  }
  if (!Number.isFinite(min) || !Number.isFinite(max)) return { min: 0, max: 1 }
  if (model.chartType === "bar") {
    min = Math.min(0, min)
    max = Math.max(0, max)
  }
  if (Math.abs(max - min) < 1e-6) {
    return { min: min === 0 ? 0 : min * 0.9, max: max === 0 ? 1 : max * 1.1 }
  }
  const pad = (max - min) * 0.1
  return {
    min: model.chartType === "bar" && min >= 0 ? 0 : min - pad,
    max: max + pad,
  }
}

function SparklineChart({ model }: { model: A2uiChartModel }) {
  const [hoverIdx, setHoverIdx] = useState<number | null>(null)
  const s = model.series[0]
  const width = 260
  const height = model.height ?? 56
  const padX = 6
  const padY = 8
  const { min, max } = computeDomain(model)
  const span = Math.max(1e-6, max - min)
  const pts = s.data.map((val, idx) => {
    const x =
      s.data.length <= 1
        ? width / 2
        : padX + (idx / (s.data.length - 1)) * (width - padX * 2)
    const y = padY + (1 - (val - min) / span) * (height - padY * 2)
    return { x, y, val, label: model.labels[idx] ?? `#${idx + 1}` }
  })
  const color = resolveSeriesColor(s.tone, 0)
  const linePath = pts.map((p, i) => `${i === 0 ? "M" : "L"}${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" ")
  const areaPath =
    pts.length > 1
      ? `${linePath} L${pts[pts.length - 1].x.toFixed(1)},${(height - padY).toFixed(1)} L${pts[0].x.toFixed(1)},${(height - padY).toFixed(1)} Z`
      : ""
  const activePt = hoverIdx !== null ? pts[hoverIdx] : pts[pts.length - 1]

  return (
    <div data-a2ui-chart="sparkline" className="w-full min-w-0">
      <div className="mb-1 flex items-baseline justify-between gap-2">
        <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-muted)]">
          {model.title || s.name}
        </span>
        {activePt && (
          <span className="font-mono text-[12px] font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
            {hoverIdx !== null ? `${activePt.label}: ` : ""}
            {formatTickValue(activePt.val, model.yUnit)}
          </span>
        )}
      </div>
      <svg
        viewBox={`0 0 ${width} ${height}`}
        className="h-14 w-full overflow-visible"
        role="img"
        aria-label={model.title || "Sparkline chart"}
        onMouseLeave={() => setHoverIdx(null)}
      >
        {areaPath && <path d={areaPath} fill={color} fillOpacity={0.12} />}
        <path d={linePath} fill="none" stroke={color} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />
        {pts.map((p, idx) => (
          <g key={idx} onMouseEnter={() => setHoverIdx(idx)}>
            <circle cx={p.x} cy={p.y} r={hoverIdx === idx ? 4 : 2.2} fill={color} />
            <circle cx={p.x} cy={p.y} r={10} fill="transparent" className="cursor-pointer" />
          </g>
        ))}
      </svg>
    </div>
  )
}

function CartesianChart({ model }: { model: A2uiChartModel }) {
  const [hoverIdx, setHoverIdx] = useState<number | null>(null)
  const width = 560
  const height = model.height ?? 210
  const padLeft = 46
  const padRight = 16
  const padTop = 14
  const padBottom = 28
  const plotW = width - padLeft - padRight
  const plotH = height - padTop - padBottom
  const { min, max } = computeDomain(model)
  const span = Math.max(1e-6, max - min)
  const count = model.labels.length

  const mapY = (val: number) => padTop + (1 - (val - min) / span) * plotH
  const ticks = [0, 0.333, 0.666, 1].map((t) => min + t * span)

  const xCenter = (idx: number) => {
    if (model.chartType === "bar") {
      const slot = plotW / Math.max(1, count)
      return padLeft + slot * (idx + 0.5)
    }
    if (count <= 1) return padLeft + plotW / 2
    return padLeft + (idx / (count - 1)) * plotW
  }

  const slotW = plotW / Math.max(1, count)
  const groupW = Math.min(slotW * 0.72, 68)
  const barW = Math.max(6, (groupW - Math.max(0, model.series.length - 1) * 3) / Math.max(1, model.series.length))
  const baselineY = mapY(Math.max(min, Math.min(max, 0)))

  const refY = model.referenceLine ? mapY(model.referenceLine.value) : null
  const labelStride = count > 8 ? Math.ceil(count / 6) : 1

  return (
    <div data-a2ui-chart={model.chartType} className="w-full min-w-0 space-y-1.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        {model.title && (
          <div className="text-[12px] font-medium tracking-[-0.005em] text-[var(--ai4j-text-primary)]">
            {model.title}
          </div>
        )}
        <div className="flex flex-wrap items-center gap-3 text-[12px] text-[var(--ai4j-text-muted)]">
          {model.series.length > 1 &&
            model.series.map((s, sIdx) => (
              <span key={`${s.name}-${sIdx}`} className="inline-flex items-center gap-1.5">
                <span
                  className="h-2 w-2 shrink-0 rounded-full"
                  style={{ backgroundColor: resolveSeriesColor(s.tone, sIdx) }}
                />
                <span>{s.name}</span>
              </span>
            ))}
          {hoverIdx !== null && (
            <span
              data-a2ui-chart-tooltip="true"
              className="rounded-md bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-primary)]"
            >
              {model.labels[hoverIdx]}:{" "}
              {model.series
                .map((s) =>
                  model.series.length > 1
                    ? `${s.name} ${formatTickValue(s.data[hoverIdx] ?? 0, model.yUnit)}`
                    : formatTickValue(s.data[hoverIdx] ?? 0, model.yUnit),
                )
                .join(" / ")}
            </span>
          )}
        </div>
      </div>

      <div className="w-full overflow-x-auto">
        <svg
          viewBox={`0 0 ${width} ${height}`}
          className="h-auto w-full min-w-[320px] select-none"
          role="img"
          aria-label={model.title || `${model.chartType} chart`}
          onMouseLeave={() => setHoverIdx(null)}
        >
          {/* Horizontal gridlines + Y ticks */}
          {ticks.map((tick, tIdx) => {
            const y = mapY(tick)
            return (
              <g key={tIdx}>
                <line
                  x1={padLeft}
                  y1={y}
                  x2={width - padRight}
                  y2={y}
                  stroke="var(--ai4j-border-subtle)"
                  strokeWidth={1}
                />
                <text
                  x={padLeft - 8}
                  y={y + 3.5}
                  textAnchor="end"
                  fill="var(--ai4j-text-dim)"
                  fontSize="10"
                  fontFamily="var(--ai4j-font-mono)"
                >
                  {formatTickValue(tick, model.yUnit)}
                </text>
              </g>
            )
          })}

          {/* Reference threshold line */}
          {model.referenceLine && refY !== null && (
            <g data-a2ui-chart-ref="true">
              <line
                x1={padLeft}
                y1={refY}
                x2={width - padRight}
                y2={refY}
                stroke={resolveSeriesColor(model.referenceLine.tone || "warning", 2)}
                strokeWidth={1.25}
                strokeDasharray="4 3"
              />
              {model.referenceLine.label && (
                <text
                  x={width - padRight - 2}
                  y={Math.max(padTop + 9, refY - 4)}
                  textAnchor="end"
                  fill={resolveSeriesColor(model.referenceLine.tone || "warning", 2)}
                  fontSize="10"
                  fontWeight="600"
                  fontFamily="var(--ai4j-font-mono)"
                >
                  {model.referenceLine.label}
                </text>
              )}
            </g>
          )}

          {/* Hover vertical guide */}
          {hoverIdx !== null && (
            <line
              x1={xCenter(hoverIdx)}
              y1={padTop}
              x2={xCenter(hoverIdx)}
              y2={padTop + plotH}
              stroke="var(--ai4j-border-default)"
              strokeWidth={1}
              strokeDasharray="2 2"
            />
          )}

          {/* Bar series */}
          {model.chartType === "bar" &&
            model.labels.map((_, idx) => {
              const cx = xCenter(idx)
              const startX = cx - groupW / 2
              return (
                <g key={`bars-${idx}`}>
                  {model.series.map((s, sIdx) => {
                    const val = s.data[idx] ?? 0
                    const yVal = mapY(val)
                    const yTop = Math.min(yVal, baselineY)
                    const h = Math.max(2, Math.abs(baselineY - yVal))
                    const x = startX + sIdx * (barW + 3)
                    return (
                      <rect
                        key={`b-${idx}-${sIdx}`}
                        x={x}
                        y={yTop}
                        width={barW}
                        height={h}
                        rx={3}
                        fill={resolveSeriesColor(s.tone, sIdx)}
                        fillOpacity={hoverIdx === null || hoverIdx === idx ? 0.88 : 0.45}
                      />
                    )
                  })}
                </g>
              )
            })}

          {/* Line / Area series */}
          {(model.chartType === "line" || model.chartType === "area") &&
            model.series.map((s, sIdx) => {
              const color = resolveSeriesColor(s.tone, sIdx)
              const pts = s.data.map((val, idx) => ({
                x: xCenter(idx),
                y: mapY(val),
              }))
              const linePath = pts
                .map((p, idx) => `${idx === 0 ? "M" : "L"}${p.x.toFixed(1)},${p.y.toFixed(1)}`)
                .join(" ")
              const areaPath =
                model.chartType === "area" && pts.length > 1
                  ? `${linePath} L${pts[pts.length - 1].x.toFixed(1)},${(padTop + plotH).toFixed(1)} L${pts[0].x.toFixed(1)},${(padTop + plotH).toFixed(1)} Z`
                  : ""
              return (
                <g key={`line-${sIdx}`}>
                  {areaPath && <path d={areaPath} fill={color} fillOpacity={0.14} />}
                  <path
                    d={linePath}
                    fill="none"
                    stroke={color}
                    strokeWidth={2}
                    strokeLinecap="round"
                    strokeLinejoin="round"
                  />
                  {pts.map((p, idx) => (
                    <circle
                      key={`pt-${sIdx}-${idx}`}
                      cx={p.x}
                      cy={p.y}
                      r={hoverIdx === idx ? 4.5 : 2.8}
                      fill="var(--ai4j-surface-elevated)"
                      stroke={color}
                      strokeWidth={2}
                    />
                  ))}
                </g>
              )
            })}

          {/* X-axis labels */}
          {model.labels.map((label, idx) => {
            if (idx % labelStride !== 0 && idx !== count - 1) return null
            return (
              <text
                key={`xl-${idx}`}
                x={xCenter(idx)}
                y={height - 7}
                textAnchor="middle"
                fill={hoverIdx === idx ? "var(--ai4j-text-primary)" : "var(--ai4j-text-muted)"}
                fontSize="10.5"
                fontFamily="var(--ai4j-font-sans)"
              >
                {label.length > 14 ? `${label.slice(0, 13)}…` : label}
              </text>
            )
          })}

          {/* Transparent interactive hover columns */}
          {model.labels.map((_, idx) => {
            const x = padLeft + idx * slotW
            return (
              <rect
                key={`hit-${idx}`}
                x={x}
                y={padTop}
                width={slotW}
                height={plotH}
                fill="transparent"
                className="cursor-pointer"
                onMouseEnter={() => setHoverIdx(idx)}
              />
            )
          })}
        </svg>
      </div>
    </div>
  )
}

export function StudioChartWidget({
  comp,
  ctx,
}: {
  comp: A2uiComponent
  ctx: A2uiRenderContext
}) {
  const model = normalizeChartModel(comp, ctx.surface.dataModel)
  if (!model) return null
  return model.chartType === "sparkline" ? (
    <SparklineChart model={model} />
  ) : (
    <CartesianChart model={model} />
  )
}
