import { AlertTriangle, BookOpen, CheckCircle2, FolderGit2, GitBranch, GitCommitHorizontal, Loader2, ShieldAlert } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  createNativeHaClient,
  type ContinuationPacketRecord,
  type DossierSlotRecord,
  type NativeHaClient,
} from "@/api/nativeHaClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"

export interface PeerHandoffAndDossierSectionProps {
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  scope?: string
  initialPackets?: ContinuationPacketRecord[]
  initialDossierSlots?: DossierSlotRecord[]
  initialTakeoverTarget?: ContinuationPacketRecord | null
  initialTakeoverError?: string | null
  onToast?: (msg: string) => void
  onChanged?: () => void
}

function shortSha(sha?: string | null): string {
  const clean = (sha || "").trim()
  if (!clean) return "—"
  return clean.length > 10 ? clean.slice(0, 10) : clean
}

function normalizePacketStatus(status?: string | null): string {
  return (status || "").trim().toUpperCase()
}

export function canAcceptPeerHandoff(packet: Pick<ContinuationPacketRecord, "status">): boolean {
  return normalizePacketStatus(packet.status) === "HANDOFF_PENDING"
}

export function canForceTakeoverPeer(packet: Pick<ContinuationPacketRecord, "status">): boolean {
  const status = normalizePacketStatus(packet.status)
  return status !== "" && status !== "SUPERSEDED" && status !== "REVOKED"
}

export function PeerHandoffAndDossierSection({
  client,
  haClient: injectedHaClient,
  scope,
  initialPackets,
  initialDossierSlots,
  initialTakeoverTarget = null,
  initialTakeoverError = null,
  onToast,
  onChanged,
}: PeerHandoffAndDossierSectionProps) {
  const { t } = useTranslation()
  const ha = useMemo(() => injectedHaClient ?? (client ? createNativeHaClient(client) : null), [client, injectedHaClient])

  const [packets, setPackets] = useState<ContinuationPacketRecord[]>(initialPackets ?? [])
  const [dossierSlots, setDossierSlots] = useState<DossierSlotRecord[]>(initialDossierSlots ?? [])
  const [busyId, setBusyId] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [takeoverTarget, setTakeoverTarget] = useState<ContinuationPacketRecord | null>(initialTakeoverTarget)
  const [takeoverReason, setTakeoverReason] = useState("")
  const [takeoverConfirmed, setTakeoverConfirmed] = useState(false)
  const [takeoverError, setTakeoverError] = useState<string | null>(initialTakeoverError)

  const refresh = useCallback(async () => {
    if (!ha) return
    try {
      const [pkts, dos] = await Promise.all([
        ha.listPeerPackets({ scope }),
        ha.getDossier({ scope, limit: 6 }),
      ])
      setPackets(pkts)
      setDossierSlots(dos.slots)
    } catch {
      // Graceful fallback when running against mock servers
    }
  }, [ha, scope])

  useEffect(() => {
    if (!ha || initialPackets !== undefined || initialDossierSlots !== undefined) return
    void refresh()
  }, [ha, initialPackets, initialDossierSlots, refresh])

  const actionablePackets = useMemo(
    () =>
      packets.filter((p) => {
        const status = normalizePacketStatus(p.status)
        return status !== "SUPERSEDED" && status !== "REVOKED"
      }),
    [packets],
  )

  if (actionablePackets.length === 0 && dossierSlots.length === 0) {
    return null
  }

  const handleAcceptHandoff = async (pkt: ContinuationPacketRecord) => {
    if (!ha || busyId || !canAcceptPeerHandoff(pkt)) return
    setBusyId(pkt.packetId)
    setError(null)
    try {
      const res = await ha.acceptPeerHandoff({
        packetId: pkt.packetId,
        expectedStewardshipEpoch: pkt.stewardshipEpoch,
        materializeWorktree: pkt.materializeWorktree ?? undefined,
      })
      setPackets((prev) => prev.map((it) => (it.packetId === pkt.packetId ? res.packet : it)))
      onToast?.(t("ade.peerAcceptedToast"))
      onChanged?.()
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyId(null)
    }
  }

  const handleConfirmTakeover = async () => {
    if (!ha || !takeoverTarget || !takeoverConfirmed || !takeoverReason.trim() || busyId) return
    const target = takeoverTarget
    setBusyId(target.packetId)
    setTakeoverError(null)
    try {
      const res = await ha.forceTakeoverPeer({
        executionId: target.executionId,
        expectedStewardshipEpoch: target.stewardshipEpoch,
        humanConfirmed: true,
        reason: takeoverReason.trim(),
      })
      setPackets((prev) => prev.map((it) => (it.packetId === target.packetId ? res.packet : it)))
      setTakeoverTarget(null)
      setTakeoverReason("")
      setTakeoverConfirmed(false)
      setTakeoverError(null)
      onToast?.(t("ade.peerTakeoverDoneToast"))
      onChanged?.()
    } catch (err) {
      setTakeoverError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyId(null)
    }
  }

  return (
    <div data-testid="peer-handoff-dossier-section" className="space-y-3 border-b border-[var(--ai4j-border-subtle)] px-3 py-3 text-xs">
      {error && (
        <div role="alert" className="rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[var(--ai4j-danger)]">
          {error}
        </div>
      )}

      {dossierSlots.length > 0 && (
        <section className="space-y-2">
          <div className="flex items-center gap-1.5 font-medium text-[var(--ai4j-text-muted)]">
            <BookOpen className="h-3.5 w-3.5" />
            <span>{t("ade.peerDossierSection")}</span>
            <span className="font-mono tabular-nums">{dossierSlots.length}</span>
          </div>
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            {dossierSlots.map((slot) => (
              <article
                key={slot.slotId}
                data-testid={`dossier-briefing-card-${slot.slotId}`}
                className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3"
              >
                <div className="flex items-center justify-between gap-2">
                  <span className="truncate font-semibold text-[var(--ai4j-text-primary)]">{slot.title}</span>
                  <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                    {t("ade.dossierWatermark")} #{slot.watermark}
                  </span>
                </div>
                <p className="mt-1.5 line-clamp-3 leading-relaxed text-[var(--ai4j-text-secondary)]">{slot.contentMarkdown}</p>
              </article>
            ))}
          </div>
        </section>
      )}

      {actionablePackets.length > 0 && (
        <section className="space-y-2">
          <div className="flex items-center gap-1.5 font-medium text-[var(--ai4j-text-muted)]">
            <GitBranch className="h-3.5 w-3.5" />
            <span>{t("ade.peerHandoffSection")}</span>
            <span className="font-mono tabular-nums">{actionablePackets.length}</span>
          </div>
          <div className="space-y-2">
            {actionablePackets.map((pkt) => {
              const normalizedStatus = normalizePacketStatus(pkt.status)
              const canAccept = canAcceptPeerHandoff(pkt)
              const canTakeover = canForceTakeoverPeer(pkt)
              const worktreePath = pkt.materializeWorktree?.targetWorktreePath
              const isBusy = busyId === pkt.packetId
              return (
                <article
                  key={pkt.packetId}
                  data-testid={`peer-handoff-card-${pkt.packetId}`}
                  className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3"
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Badge variant={normalizedStatus === "ACCEPTED" || normalizedStatus === "TAKEN_OVER" ? "emerald" : "amber"}>
                        {pkt.status}
                      </Badge>
                      <span className="font-mono font-medium text-[var(--ai4j-text-primary)]">{pkt.packetId}</span>
                      <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                        {t("ade.peerEpochLabel")} {pkt.stewardshipEpoch}
                      </span>
                    </div>
                    {(canAccept || canTakeover) && (
                      <div className="flex shrink-0 items-center gap-1.5">
                        {canAccept && (
                          <Button
                            size="sm"
                            variant="primary"
                            data-testid={`peer-accept-${pkt.packetId}`}
                            disabled={!ha || isBusy}
                            onClick={() => void handleAcceptHandoff(pkt)}
                          >
                            {isBusy ? <Loader2 className="h-3 w-3 animate-spin" /> : <CheckCircle2 className="h-3 w-3" />}
                            <span>{t("ade.peerAcceptBtn")}</span>
                          </Button>
                        )}
                        {canTakeover && (
                          <Button
                            size="sm"
                            variant="destructive"
                            data-testid={`peer-takeover-${pkt.packetId}`}
                            disabled={!ha || isBusy}
                            onClick={() => {
                              setTakeoverTarget(pkt)
                              setTakeoverReason("")
                              setTakeoverConfirmed(false)
                              setTakeoverError(null)
                            }}
                          >
                            <ShieldAlert className="h-3 w-3" />
                            <span>{t("ade.peerTakeoverBtn")}</span>
                          </Button>
                        )}
                      </div>
                    )}
                  </div>

                  {pkt.summary && (
                    <p className="mt-1.5 text-[13px] text-[var(--ai4j-text-secondary)]">{pkt.summary}</p>
                  )}

                  <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 font-mono text-[var(--ai4j-text-dim)]">
                    {pkt.branchName && (
                      <span className="inline-flex items-center gap-1">
                        <GitBranch className="h-3 w-3" />
                        <span>{pkt.branchName}</span>
                      </span>
                    )}
                    {pkt.wipCommitSha && (
                      <span className="inline-flex items-center gap-1 tabular-nums">
                        <GitCommitHorizontal className="h-3 w-3" />
                        <span>{shortSha(pkt.wipCommitSha)}</span>
                      </span>
                    )}
                    {worktreePath && (
                      <span className="inline-flex max-w-[260px] items-center gap-1 truncate" title={worktreePath}>
                        <FolderGit2 className="h-3 w-3 shrink-0" />
                        <span className="truncate">{worktreePath}</span>
                      </span>
                    )}
                  </div>
                </article>
              )
            })}
          </div>
        </section>
      )}

      <Dialog
        open={takeoverTarget !== null}
        onOpenChange={(open) => {
          if (!open) {
            setTakeoverTarget(null)
            setTakeoverError(null)
          }
        }}
      >
        <DialogContent data-testid="peer-takeover-dialog" className="max-w-md rounded-2xl">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2 text-[15px]">
              <AlertTriangle className="h-4 w-4 text-[var(--ai4j-danger)]" />
              <span>{t("ade.peerTakeoverTitle")}</span>
            </DialogTitle>
            <DialogDescription className="text-xs leading-relaxed text-[var(--ai4j-text-secondary)]">
              {t("ade.peerTakeoverDesc")}
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-3 py-1">
            {takeoverError && (
              <div
                role="alert"
                data-testid="peer-takeover-error"
                className="rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-xs text-[var(--ai4j-danger)]"
              >
                {takeoverError}
              </div>
            )}
            <Input
              data-testid="peer-takeover-reason-input"
              value={takeoverReason}
              onChange={(e) => setTakeoverReason(e.target.value)}
              placeholder={t("ade.peerTakeoverReasonPlaceholder")}
              className="h-8 text-xs"
            />
            <label className="flex cursor-pointer items-start gap-2 text-xs text-[var(--ai4j-text-primary)]">
              <input
                type="checkbox"
                data-testid="peer-takeover-confirm-checkbox"
                checked={takeoverConfirmed}
                onChange={(e) => setTakeoverConfirmed(e.target.checked)}
                className="mt-0.5 h-3.5 w-3.5 accent-[var(--ai4j-danger-solid)]"
              />
              <span>{t("ade.peerTakeoverConfirmCheck")}</span>
            </label>
          </div>
          <DialogFooter>
            <Button size="sm" variant="ghost" onClick={() => setTakeoverTarget(null)}>
              {t("common.cancel")}
            </Button>
            <Button
              size="sm"
              variant="destructive"
              data-testid="peer-takeover-confirm-btn"
              disabled={!takeoverConfirmed || !takeoverReason.trim() || busyId !== null}
              onClick={() => void handleConfirmTakeover()}
            >
              {busyId && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{t("ade.peerTakeoverConfirmBtn")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
