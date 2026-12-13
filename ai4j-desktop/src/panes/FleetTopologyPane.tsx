import { Check, Copy, Cpu, KeyRound, Loader2, Network, Plus, RefreshCw, Server } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  createNativeHaClient,
  type FleetViewModel,
  type NativeHaClient,
  type NativeRuntimeInstanceRecord,
  type ReceiptFacets,
} from "@/api/nativeHaClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { cn } from "@/lib/utils"

export interface FleetTopologyPaneProps {
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  scope?: string
  hideTitle?: boolean
  initialFleet?: FleetViewModel | null
  initialInstances?: NativeRuntimeInstanceRecord[]
  onToast?: (msg: string) => void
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

function statusDotFill(status?: string | null): string {
  const s = (status || "").toUpperCase()
  if (s === "READY" || s === "ONLINE" || s === "ACTIVE") return "var(--ai4j-success-solid)"
  if (s === "BUSY" || s === "DRAINING") return "var(--ai4j-warning-solid)"
  return "var(--ai4j-text-dim)"
}

function FacetChipRow({ facets }: { facets?: ReceiptFacets | null }) {
  const { t } = useTranslation()
  if (!facets) return null
  const items: Array<[string, boolean]> = [
    [t("ade.facetAccepted"), facets.accepted],
    [t("ade.facetDurable"), facets.durable],
    [t("ade.facetProjected"), facets.projected],
    [t("ade.facetVerified"), facets.centerConfirmed],
  ]
  return (
    <div data-testid="fleet-receipt-facets" className="flex flex-wrap items-center gap-1">
      {items.map(([label, ok]) => (
        <span
          key={label}
          className={cn(
            "rounded-md px-1.5 py-0.5 font-mono text-xs",
            ok ? "bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-dim)]",
          )}
        >
          {label}
        </span>
      ))}
    </div>
  )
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

  const [fleet, setFleet] = useState<FleetViewModel | null>(initialFleet)
  const [instances, setInstances] = useState<NativeRuntimeInstanceRecord[]>(initialInstances ?? [])
  const [selectedId, setSelectedId] = useState<string | null>(initialInstances?.[0]?.instanceId ?? null)
  const [loading, setLoading] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [joinCommand, setJoinCommand] = useState<string | null>(null)
  const [copied, setCopied] = useState(false)

  const [form, setForm] = useState({
    displayName: "",
    runtimeKind: "acp" as "acp" | "ai4j-sdk" | "a2a",
    model: "",
    endpointUrl: "",
  })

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

  const realNodes = useMemo(() => {
    const map = new Map<string, { id: string; label: string; subtitle: string; status: string; active: number; max: number; kind: string; permissionMode?: string | null; isolationMode?: string | null; tags: string[] }>()
    for (const inst of instances) {
      map.set(inst.instanceId, {
        id: inst.instanceId,
        label: inst.displayName || inst.instanceId,
        subtitle: [inst.runtimeKind, inst.model].filter(Boolean).join(" · ") || inst.nodeId || "local",
        status: inst.status || "READY",
        active: inst.activeExecutions ?? 0,
        max: inst.maxConcurrentExecutions ?? 1,
        kind: inst.runtimeKind || "runtime",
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
          permissionMode: w.permissionMode,
          isolationMode: w.isolationMode,
          tags: w.tags ?? [],
        })
      }
    }
    return Array.from(map.values())
  }, [fleet?.workers, instances])

  const selectedNode = realNodes.find((n) => n.id === selectedId) ?? realNodes[0] ?? null

  const handleRegisterInstance = async () => {
    if (!ha || !form.displayName.trim() || submitting) return
    setSubmitting(true)
    setError(null)
    try {
      const res = await ha.registerRuntimeInstance({
        displayName: form.displayName.trim(),
        runtimeKind: form.runtimeKind,
        model: form.model.trim() || undefined,
        endpointUrl: form.endpointUrl.trim() || undefined,
        scopeKey: scope,
      })
      setInstances((prev) => [...prev.filter((i) => i.instanceId !== res.instance.instanceId), res.instance])
      setSelectedId(res.instance.instanceId)
      setForm((f) => ({ ...f, displayName: "", model: "", endpointUrl: "" }))
      onToast?.(t("ade.fleetRegisteredToast"))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setSubmitting(false)
    }
  }

  const handleGenerateJoinCommand = async () => {
    if (!client || submitting) return
    setSubmitting(true)
    setError(null)
    try {
      const remote = await client.getRemoteStatus?.().catch(() => null)
      const centerUrl = remote?.publicUrl || remote?.lanUrls?.[0] || client.getTarget?.().baseUrl
      const token = client.getAuthToken?.()?.trim() || ""
      setJoinCommand(buildFleetEdgeJoinCommand({ centerUrl, token, nodeId: form.displayName }))
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setSubmitting(false)
    }
  }

  const copyJoinCommand = () => {
    if (!joinCommand) return
    void navigator.clipboard?.writeText(joinCommand)
    setCopied(true)
    onToast?.(t("ade.fleetCopiedToast"))
    window.setTimeout(() => setCopied(false), 1800)
  }

  const svgWidth = 480
  const rowStep = 70
  const svgHeight = Math.max(164, realNodes.length * rowStep + 40)
  const hubX = 82
  const hubY = Math.round(svgHeight / 2)
  const hubRight = hubX + 70
  const nodeX = 216
  const nodeW = 252

  return (
    <div data-testid="fleet-topology-pane" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className={cn("flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4", hideTitle ? "py-1.5" : "py-2.5")}>
        <div className="flex min-w-0 items-center gap-2">
          {!hideTitle && (
            <>
              <Network className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              <h2 className="truncate text-[14px] font-semibold">{t("ade.fleetTopologyTitle")}</h2>
            </>
          )}
          <FacetChipRow facets={fleet?.receiptFacets} />
        </div>
        <Button size="icon-sm" variant="ghost" disabled={!ha || loading} onClick={() => void refresh()} aria-label={t("common.refresh")}>
          <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
        </Button>
      </header>

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4 text-xs">
        {error && (
          <div role="alert" className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[var(--ai4j-danger)]">
            {error}
          </div>
        )}

        <section className="grid grid-cols-3 gap-3">
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="text-[var(--ai4j-text-muted)]">{t("ade.fleetNodesCount")}</div>
            <div className="mt-1 font-mono text-[18px] font-semibold tabular-nums">
              {fleet?.activeNodes ?? 0}/{fleet?.totalNodes ?? 0}
            </div>
          </div>
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="text-[var(--ai4j-text-muted)]">{t("ade.fleetInstancesCount")}</div>
            <div data-testid="fleet-instance-count" className="mt-1 font-mono text-[18px] font-semibold tabular-nums">
              {realNodes.length}
            </div>
          </div>
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="text-[var(--ai4j-text-muted)]">{t("ade.fleetSlotsCount")}</div>
            <div className="mt-1 font-mono text-[18px] font-semibold tabular-nums">
              {fleet?.usedCapacitySlots ?? realNodes.reduce((s, n) => s + n.active, 0)}/
              {fleet?.totalCapacitySlots ?? realNodes.reduce((s, n) => s + n.max, 0)}
            </div>
          </div>
        </section>

        <section className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3">
          {realNodes.length === 0 ? (
            <div data-testid="fleet-topology-empty" className="flex flex-col items-center justify-center gap-1.5 py-10 text-center text-[var(--ai4j-text-muted)]">
              <Server className="h-5 w-5 opacity-60" />
              <span>{t("ade.fleetNoInstances")}</span>
            </div>
          ) : (
            <div>
              <svg
                data-testid="fleet-topology-svg"
                viewBox={`0 0 ${svgWidth} ${svgHeight}`}
                className="block h-auto w-full"
                role="img"
                aria-label={t("ade.fleetTopologyTitle")}
              >
                {realNodes.map((node, idx) => {
                  const ny = 42 + idx * rowStep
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
                  <rect
                    x={hubX - 70}
                    y={hubY - 25}
                    width={140}
                    height={50}
                    rx={12}
                    fill="var(--ai4j-surface-1)"
                    stroke="var(--ai4j-border-strong)"
                    strokeWidth={1.25}
                  />
                  <circle cx={hubX - 52} cy={hubY} r={4.5} fill="var(--ai4j-success-solid)" />
                  <text x={hubX - 38} y={hubY - 3} fontSize={12} fontWeight={600} fill="var(--ai4j-text-primary)">
                    {t("ade.fleetHubLabel")}
                  </text>
                  <text x={hubX - 38} y={hubY + 13} fontSize={11} fontFamily="monospace" fill="var(--ai4j-text-muted)">
                    {t("ade.fleetHubActiveCount", { count: realNodes.length })}
                  </text>
                </g>

                {realNodes.map((node, idx) => {
                  const ny = 42 + idx * rowStep
                  const isSel = selectedNode?.id === node.id
                  return (
                    <g
                      key={node.id}
                      data-testid={`fleet-node-${node.id}`}
                      onClick={() => setSelectedId(node.id)}
                      className="cursor-pointer"
                    >
                      <rect
                        x={nodeX}
                        y={ny - 25}
                        width={nodeW}
                        height={50}
                        rx={12}
                        fill={isSel ? "var(--ai4j-accent-soft)" : "var(--ai4j-surface-1)"}
                        stroke={isSel ? "var(--ai4j-accent)" : "var(--ai4j-border-default)"}
                        strokeWidth={isSel ? 1.5 : 1}
                      />
                      <circle cx={nodeX + 16} cy={ny} r={4.5} fill={statusDotFill(node.status)} />
                      <text x={nodeX + 28} y={ny - 4} fontSize={12} fontWeight={600} fill="var(--ai4j-text-primary)">
                        {node.label.slice(0, 22)}
                      </text>
                      <text x={nodeX + 28} y={ny + 13} fontSize={11} fontFamily="monospace" fill="var(--ai4j-text-muted)">
                        {node.subtitle.slice(0, 22)}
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
                <Cpu className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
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

        <section data-testid="fleet-pairing-section" className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="text-[13px] font-semibold">{t("ade.fleetPairingTitle")}</span>
            {client && (
              <Button size="sm" variant="outline" data-testid="fleet-generate-pair-btn" disabled={submitting} onClick={() => void handleGenerateJoinCommand()}>
                <KeyRound className="h-3.5 w-3.5" />
                <span>{t("ade.fleetCreatePairToken")}</span>
              </Button>
            )}
          </div>

          {joinCommand && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]/60 px-3 py-2 font-mono">
              <code data-testid="fleet-join-command" className="min-w-0 flex-1 truncate text-[var(--ai4j-accent-text)]">{joinCommand}</code>
              <Button size="sm" variant="ghost" data-testid="fleet-copy-join-cmd-btn" onClick={copyJoinCommand}>
                {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                <span>{t("ade.fleetCopyJoinCmd")}</span>
              </Button>
            </div>
          )}

          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <Input
              data-testid="fleet-register-name-input"
              value={form.displayName}
              onChange={(e) => setForm((f) => ({ ...f, displayName: e.target.value }))}
              placeholder={t("ade.fleetRegisterName")}
              className="h-8 text-xs"
            />
            <SegmentedControl<"acp" | "ai4j-sdk" | "a2a">
              size="sm"
              value={form.runtimeKind}
              onValueChange={(runtimeKind) => setForm((f) => ({ ...f, runtimeKind }))}
              options={[
                { value: "acp", label: "ACP" },
                { value: "ai4j-sdk", label: "SDK" },
                { value: "a2a", label: "A2A" },
              ]}
            />
            <Input
              value={form.model}
              onChange={(e) => setForm((f) => ({ ...f, model: e.target.value }))}
              placeholder={t("ade.fleetRegisterModel")}
              className="h-8 font-mono text-xs"
            />
            <Input
              value={form.endpointUrl}
              onChange={(e) => setForm((f) => ({ ...f, endpointUrl: e.target.value }))}
              placeholder={t("ade.fleetRegisterEndpoint")}
              className="h-8 font-mono text-xs"
            />
          </div>

          <div className="flex justify-end">
            <Button
              size="sm"
              variant="primary"
              data-testid="fleet-register-submit-btn"
              disabled={!ha || !form.displayName.trim() || submitting}
              onClick={() => void handleRegisterInstance()}
            >
              {submitting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Plus className="h-3.5 w-3.5" />}
              <span>{t("ade.fleetRegisterSubmit")}</span>
            </Button>
          </div>
        </section>
      </div>
    </div>
  )
}
