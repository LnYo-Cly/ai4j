import { ChevronDown, ChevronUp, KeyRound, Laptop, Network, Plus, RefreshCw, Server } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  createNativeHaClient,
  type FleetViewModel,
  type NativeHaClient,
  type NativeRuntimeInstanceRecord,
} from "@/api/nativeHaClient"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import { FleetOnboardingPanel, type OnboardingTab } from "./FleetOnboardingPanel"

export interface FleetTopologyPaneProps {
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  scope?: string
  hideTitle?: boolean
  initialFleet?: (FleetViewModel & { centerUrl?: string | null }) | null
  initialInstances?: NativeRuntimeInstanceRecord[]
  onToast?: (msg: string) => void
}

interface NormalizedRuntimeNode {
  id: string
  label: string
  subtitle: string
  status: string
  active: number
  max: number
  kind: string
  model?: string | null
  nodeId?: string | null
  permissionMode?: string | null
  isolationMode?: string | null
  tags: string[]
}

export function buildFleetEdgeJoinCommand(opts: {
  centerUrl?: string | null
  token?: string | null
  nodeId?: string | null
}): string {
  const rawUrl = (opts.centerUrl || "").trim().replace(/\/+$/, "")
  const center =
    rawUrl && /^https?:\/\//i.test(rawUrl)
      ? rawUrl
      : typeof window !== "undefined" && window.location?.origin && /^https?:\/\//i.test(window.location.origin)
        ? window.location.origin
        : "http://127.0.0.1:18080"
  const token = (opts.token || "").trim() || "<FLEET_TOKEN>"
  const rawNodeId = (opts.nodeId || "").trim().replace(/[^a-zA-Z0-9._-]+/g, "-")
  const nodeId = rawNodeId || "edge-node-1"
  return `ai4j-cli serve --fleet-center ${center} --fleet-token ${token} --fleet-node-id ${nodeId}`
}

export function isDistributedFleetMode(opts: {
  fleet?: (FleetViewModel & { centerUrl?: string | null }) | null
  instances?: NativeRuntimeInstanceRecord[]
  isRemoteTarget?: boolean
}): boolean {
  const { fleet, instances = [], isRemoteTarget = false } = opts
  if (isRemoteTarget) return true
  if (fleet?.centerUrl?.trim()) return true
  if ((fleet?.totalNodes ?? 0) > 1 || (fleet?.activeNodes ?? 0) > 1 || (fleet?.pendingApprovalNodes ?? 0) > 0) {
    return true
  }
  const remoteNodeIds = new Set<string>()
  for (const inst of instances) {
    const nid = (inst.nodeId || "").trim().toLowerCase()
    if (nid && nid !== "local" && nid !== "localhost") remoteNodeIds.add(nid)
  }
  for (const w of fleet?.workers ?? []) {
    const nid = (w.nodeId || "").trim().toLowerCase()
    if (nid && nid !== "local" && nid !== "localhost") remoteNodeIds.add(nid)
  }
  return remoteNodeIds.size > 0
}

function truncateSvgLabel(raw: string, maxChars: number): string {
  const text = raw.trim()
  if (text.length <= maxChars) return text
  return `${text.slice(0, Math.max(1, maxChars - 1)).replace(/[\s\-_·]+$/, "")}…`
}

function statusDotFill(status?: string | null): string {
  const s = (status || "").toUpperCase()
  if (s === "READY" || s === "ONLINE" || s === "ACTIVE") return "var(--ai4j-success-solid)"
  if (s === "BUSY" || s === "DRAINING") return "var(--ai4j-warning-solid)"
  return "var(--ai4j-text-dim)"
}

function statusDotClass(status?: string | null): string {
  const s = (status || "").toUpperCase()
  if (s === "READY" || s === "ONLINE" || s === "ACTIVE") return "bg-[var(--ai4j-success-solid)]"
  if (s === "BUSY" || s === "DRAINING") return "bg-[var(--ai4j-warning-solid)]"
  return "bg-[var(--ai4j-text-dim)]"
}

export function FleetTopologyPane({
  client,
  haClient: injectedHaClient,
  scope,
  hideTitle = false,
  initialFleet = null,
  initialInstances,
  onToast,
}: FleetTopologyPaneProps) {
  const { t } = useTranslation()
  const ha = useMemo(() => injectedHaClient ?? (client ? createNativeHaClient(client) : null), [client, injectedHaClient])

  const [fleet, setFleet] = useState<(FleetViewModel & { centerUrl?: string | null }) | null>(initialFleet)
  const [instances, setInstances] = useState<NativeRuntimeInstanceRecord[]>(initialInstances ?? [])
  const [selectedId, setSelectedId] = useState<string | null>(initialInstances?.[0]?.instanceId ?? null)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [onboardingOpen, setOnboardingOpen] = useState(false)
  const [onboardTab, setOnboardTab] = useState<OnboardingTab>("command")

  const refresh = useCallback(async () => {
    if (!ha) return
    setLoading(true)
    setError(null)
    try {
      const [fl, inst] = await Promise.all([ha.getProjectedFleet(scope), ha.listRuntimeInstances({ scope })])
      setFleet(fl)
      setInstances(inst)
      setSelectedId((prev) => (prev && inst.some((i) => i.instanceId === prev) ? prev : inst[0]?.instanceId ?? null))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setLoading(false)
    }
  }, [ha, scope])

  useEffect(() => {
    if (!ha || initialFleet !== null || initialInstances !== undefined) return
    void refresh()
  }, [ha, initialFleet, initialInstances, refresh])

  const realNodes = useMemo<NormalizedRuntimeNode[]>(() => {
    const map = new Map<string, NormalizedRuntimeNode>()
    for (const inst of instances) {
      map.set(inst.instanceId, {
        id: inst.instanceId,
        label: inst.displayName || inst.instanceId,
        subtitle: [inst.runtimeKind, inst.model].filter(Boolean).join(" · ") || inst.nodeId || "local",
        status: inst.status || "READY",
        active: inst.activeExecutions ?? 0,
        max: inst.maxConcurrentExecutions ?? 1,
        kind: inst.runtimeKind || "runtime",
        model: inst.model,
        nodeId: inst.nodeId,
        permissionMode: inst.permissionMode,
        isolationMode: inst.isolationMode,
        tags: inst.tags ?? [],
      })
    }
    for (const w of fleet?.workers ?? []) {
      const key = w.instanceId || w.workerId
      if (!map.has(key)) {
        map.set(key, {
          id: key,
          label: w.displayName || w.workerId,
          subtitle: [w.runtimeKind, w.model].filter(Boolean).join(" · ") || w.nodeId || "worker",
          status: w.status || "READY",
          active: w.activeExecutions ?? 0,
          max: w.maxConcurrentExecutions ?? 1,
          kind: w.runtimeKind || "worker",
          model: w.model,
          nodeId: w.nodeId,
          permissionMode: w.permissionMode,
          isolationMode: w.isolationMode,
          tags: w.tags ?? [],
        })
      }
    }
    return Array.from(map.values())
  }, [fleet?.workers, instances])

  const isRemoteTarget = client?.getTarget?.().isLocal === false
  const distributed = useMemo(
    () => isDistributedFleetMode({ fleet, instances, isRemoteTarget }),
    [fleet, instances, isRemoteTarget],
  )
  const selectedNode = realNodes.find((n) => n.id === selectedId) ?? realNodes[0] ?? null
  const usedSlots = fleet?.usedCapacitySlots ?? realNodes.reduce((s, n) => s + n.active, 0)
  const totalSlots = fleet?.totalCapacitySlots ?? realNodes.reduce((s, n) => s + n.max, 0)

  const openOnboarding = (tab: OnboardingTab = "command") => {
    setOnboardTab(tab)
    setOnboardingOpen(true)
  }

  const svgWidth = 640
  const rowStep = 64
  const svgHeight = Math.max(156, realNodes.length * rowStep + 36)
  const hubW = 160
  const hubX = 16
  const hubY = Math.round(svgHeight / 2)
  const hubRight = hubX + hubW
  const nodeX = 274
  const nodeW = 350

  return (
    <div data-testid="fleet-topology-pane" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className="flex h-11 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4">
        <div className="flex min-w-0 items-center gap-2">
          {!hideTitle && (
            <>
              {distributed ? (
                <Network className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              ) : (
                <Laptop className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              )}
              <h2 className="truncate text-[14px] font-semibold">
                {t(distributed ? "ade.fleetTopologyTitle" : "ade.fleetLocalTitle")}
              </h2>
            </>
          )}
          <Badge variant={distributed ? "blue" : "outline"} className="shrink-0">
            {t(distributed ? "ade.fleetDistributedModeBadge" : "ade.fleetLocalModeBadge")}
          </Badge>
          {hideTitle && (
            <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
              {t("ade.fleetHubActiveCount", { count: realNodes.length })}
            </span>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          <Button
            size="sm"
            variant={onboardingOpen ? "secondary" : "outline"}
            data-testid="fleet-toggle-onboarding-btn"
            aria-expanded={onboardingOpen}
            onClick={() => setOnboardingOpen((prev) => !prev)}
          >
            <Plus className="h-3.5 w-3.5" />
            <span>{t("ade.fleetConnectNodeBtn")}</span>
            {onboardingOpen ? <ChevronUp className="h-3.5 w-3.5 opacity-70" /> : <ChevronDown className="h-3.5 w-3.5 opacity-70" />}
          </Button>
          <Button size="icon-sm" variant="ghost" disabled={!ha || loading} onClick={() => void refresh()} aria-label={t("common.refresh")}>
            <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
          </Button>
        </div>
      </header>

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4 text-xs">
        {error && (
          <div role="alert" className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[var(--ai4j-danger)]">
            {error}
          </div>
        )}

        {onboardingOpen && (
          <FleetOnboardingPanel
            tab={onboardTab}
            onTabChange={setOnboardTab}
            client={client}
            ha={ha}
            scope={scope}
            buildJoinCommand={buildFleetEdgeJoinCommand}
            onRegistered={(inst) => {
              setInstances((prev) => [...prev.filter((i) => i.instanceId !== inst.instanceId), inst])
              setSelectedId(inst.instanceId)
              setOnboardingOpen(false)
            }}
            onError={setError}
            onToast={onToast}
          />
        )}

        {!distributed ? (
          <div data-testid="fleet-local-mode" className="space-y-3">
            <section className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-2.5">
                <div className="flex items-center gap-2 text-[13px] font-semibold">
                  <Laptop className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
                  <span>{t("ade.fleetLocalTitle")}</span>
                  <span data-testid="fleet-instance-count" className="font-mono text-xs font-normal tabular-nums text-[var(--ai4j-text-muted)]">
                    {realNodes.length}
                  </span>
                </div>
                <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                  {t("ade.fleetSlotsUsage", { active: usedSlots, max: totalSlots })}
                </span>
              </div>

              {realNodes.length === 0 ? (
                <div data-testid="fleet-topology-empty" className="flex flex-col items-center justify-center gap-2.5 px-4 py-8 text-center text-[var(--ai4j-text-muted)]">
                  <Server className="h-5 w-5 opacity-60" />
                  <span>{t("ade.fleetNoInstances")}</span>
                  <Button size="sm" variant="outline" onClick={() => openOnboarding("manual")}>
                    <Plus className="h-3.5 w-3.5" />
                    <span>{t("ade.fleetRegisterSubmit")}</span>
                  </Button>
                </div>
              ) : (
                <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                  {realNodes.map((node) => (
                    <div
                      key={node.id}
                      data-testid={`fleet-local-instance-${node.id}`}
                      className="flex items-center justify-between gap-3 px-4 py-2.5"
                    >
                      <div className="flex min-w-0 items-center gap-3">
                        <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
                          <AgentCliIcon
                            runtimeType={node.kind}
                            name={node.label}
                            id={node.id}
                            clientKind={node.model}
                            className="h-4 w-4"
                          />
                        </span>
                        <div className="min-w-0">
                          <div className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{node.label}</div>
                          <div className="truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{node.subtitle}</div>
                        </div>
                      </div>
                      <div className="flex shrink-0 items-center gap-2">
                        {node.permissionMode && <Badge variant="outline" className="hidden font-mono sm:inline-flex">{node.permissionMode}</Badge>}
                        <span className="inline-flex items-center gap-1.5 rounded-md bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-xs text-[var(--ai4j-text-secondary)]">
                          <span className={cn("h-1.5 w-1.5 rounded-full", statusDotClass(node.status))} />
                          <span>{node.status}</span>
                        </span>
                        <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                          {t("ade.fleetSlotsUsage", { active: node.active, max: node.max })}
                        </span>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </section>

            <section className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]/50 px-4 py-3">
              <div className="flex min-w-0 items-center gap-2 text-xs text-[var(--ai4j-text-muted)]">
                <Network className="h-4 w-4 shrink-0" />
                <span>{t("ade.fleetLocalHint")}</span>
              </div>
              <Button size="sm" variant="outline" data-testid="fleet-local-connect-cta" onClick={() => openOnboarding("command")}>
                <KeyRound className="h-3.5 w-3.5" />
                <span>{t("ade.fleetConnectCta")}</span>
              </Button>
            </section>
          </div>
        ) : (
          <div data-testid="fleet-distributed-mode" className="space-y-4">
            <section className="flex flex-wrap items-center gap-x-4 gap-y-1.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5 text-xs text-[var(--ai4j-text-muted)]">
              <span className="inline-flex items-center gap-1.5">
                <span>{t("ade.fleetNodesCount")}</span>
                <span className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
                  {fleet?.activeNodes ?? 0}/{fleet?.totalNodes ?? 0}
                </span>
              </span>
              <span aria-hidden="true" className="text-[var(--ai4j-border-strong)]">·</span>
              <span className="inline-flex items-center gap-1.5">
                <span>{t("ade.fleetInstancesCount")}</span>
                <span data-testid="fleet-instance-count" className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
                  {realNodes.length}
                </span>
              </span>
              <span aria-hidden="true" className="text-[var(--ai4j-border-strong)]">·</span>
              <span className="inline-flex items-center gap-1.5">
                <span>{t("ade.fleetSlotsCount")}</span>
                <span className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">
                  {usedSlots}/{totalSlots}
                </span>
              </span>
            </section>

            <section className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
              {realNodes.length === 0 ? (
                <div data-testid="fleet-topology-empty" className="flex flex-col items-center justify-center gap-1.5 py-10 text-center text-[var(--ai4j-text-muted)]">
                  <Server className="h-5 w-5 opacity-60" />
                  <span>{t("ade.fleetNoInstances")}</span>
                </div>
              ) : (
                <div className="overflow-x-auto">
                  <svg
                    data-testid="fleet-topology-svg"
                    viewBox={`0 0 ${svgWidth} ${svgHeight}`}
                    className="mx-auto block h-auto w-full max-w-[680px]"
                    role="img"
                    aria-label={t("ade.fleetTopologyTitle")}
                  >
                    {realNodes.map((node, idx) => {
                      const ny = 40 + idx * rowStep
                      const midX = Math.round((hubRight + nodeX) / 2)
                      return (
                        <path
                          key={`edge-${node.id}`}
                          d={`M ${hubRight} ${hubY} C ${midX} ${hubY}, ${midX} ${ny}, ${nodeX} ${ny}`}
                          fill="none"
                          stroke={selectedNode?.id === node.id ? "var(--ai4j-accent)" : "var(--ai4j-border-strong)"}
                          strokeWidth={selectedNode?.id === node.id ? 2 : 1.25}
                        />
                      )
                    })}

                    <g data-testid="fleet-hub-node">
                      <rect x={hubX} y={hubY - 24} width={hubW} height={48} rx={12} fill="var(--ai4j-surface-1)" stroke="var(--ai4j-border-strong)" strokeWidth={1.25} />
                      <circle cx={hubX + 18} cy={hubY} r={4} fill="var(--ai4j-success-solid)" />
                      <text x={hubX + 30} y={hubY - 3} fontSize={12} fontWeight={600} fill="var(--ai4j-text-primary)">
                        {truncateSvgLabel(t("ade.fleetHubLabel"), 16)}
                      </text>
                      <text x={hubX + 30} y={hubY + 13} fontSize={11} fontFamily="monospace" fill="var(--ai4j-text-muted)">
                        {t("ade.fleetHubActiveCount", { count: realNodes.length })}
                      </text>
                    </g>

                    {realNodes.map((node, idx) => {
                      const ny = 40 + idx * rowStep
                      const isSel = selectedNode?.id === node.id
                      return (
                        <g key={node.id} data-testid={`fleet-node-${node.id}`} onClick={() => setSelectedId(node.id)} className="cursor-pointer">
                          <rect
                            x={nodeX}
                            y={ny - 24}
                            width={nodeW}
                            height={48}
                            rx={12}
                            fill={isSel ? "var(--ai4j-accent-soft)" : "var(--ai4j-surface-1)"}
                            stroke={isSel ? "var(--ai4j-accent)" : "var(--ai4j-border-default)"}
                            strokeWidth={isSel ? 1.5 : 1}
                          />
                          <circle cx={nodeX + 16} cy={ny} r={4} fill={statusDotFill(node.status)} />
                          <text x={nodeX + 28} y={ny - 3} fontSize={12} fontWeight={600} fill="var(--ai4j-text-primary)">
                            {truncateSvgLabel(node.label, 30)}
                          </text>
                          <text x={nodeX + 28} y={ny + 13} fontSize={11} fontFamily="monospace" fill="var(--ai4j-text-muted)">
                            {truncateSvgLabel(node.subtitle, 34)}
                          </text>
                          <text x={nodeX + nodeW - 14} y={ny + 4} textAnchor="end" fontSize={11} fontFamily="monospace" fill="var(--ai4j-text-secondary)">
                            {node.active}/{node.max}
                          </text>
                        </g>
                      )
                    })}
                  </svg>
                </div>
              )}

              {selectedNode && (
                <div data-testid="fleet-selected-inspector" className="mt-3 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
                  <div className="flex flex-wrap items-center gap-2">
                    <AgentCliIcon
                      runtimeType={selectedNode.kind}
                      name={selectedNode.label}
                      id={selectedNode.id}
                      clientKind={selectedNode.model}
                      className="h-4 w-4 shrink-0"
                    />
                    <span className="font-semibold">{selectedNode.label}</span>
                    <Badge variant="outline" className="font-mono">{selectedNode.status}</Badge>
                    {selectedNode.permissionMode && <Badge variant="outline" className="font-mono">{selectedNode.permissionMode}</Badge>}
                    {selectedNode.isolationMode && <Badge variant="outline" className="font-mono">{selectedNode.isolationMode}</Badge>}
                  </div>
                  <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                    {t("ade.fleetSlotsUsage", { active: selectedNode.active, max: selectedNode.max })}
                  </span>
                </div>
              )}
            </section>
          </div>
        )}
      </div>
    </div>
  )
}
