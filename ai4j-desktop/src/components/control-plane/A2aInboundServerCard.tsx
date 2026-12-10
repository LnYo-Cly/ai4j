import { Loader2, Play, Radio, Settings2, Square } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { StartInboundA2aRequest } from "@/api/a2aClient"
import { CopyButton } from "@/components/control-plane/controlPlanePrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import type { InboundA2aServerStatus } from "@/types"

interface A2aInboundServerCardProps {
  status?: InboundA2aServerStatus | null
  busyAction: string | null
  onStart: (input: StartInboundA2aRequest) => Promise<void>
  onStop: () => Promise<void>
}

export function A2aInboundServerCard({ status, busyAction, onStart, onStop }: A2aInboundServerCardProps) {
  const { t } = useTranslation()
  const [configOpen, setConfigOpen] = useState(false)
  const [cfg, setCfg] = useState({ name: "", port: "0", token: "" })
  const running = Boolean(status?.running)
  const busy = busyAction === (running ? "a2a-server-stop" : "a2a-server-start")
  const cardUrl = status?.agentCardUrl || ""
  const skills = status?.skills ?? []

  const handleStart = () => {
    const parsed = Number.parseInt(cfg.port.trim() || "0", 10)
    void onStart({ port: Number.isFinite(parsed) && parsed >= 0 ? parsed : 0, name: cfg.name.trim() || undefined, token: cfg.token.trim() || undefined, authMode: cfg.token.trim() ? "bearer" : "none", a2uiEnabled: true })
  }

  const fields = [
    ["name", "a2a-inbound-name-input", t("a2aInbound.nameLabel"), status?.name || "ai4j-studio", undefined],
    ["port", "a2a-inbound-port-input", t("a2aInbound.portLabel"), "0", undefined],
    ["token", "a2a-inbound-token-input", t("a2aInbound.tokenLabel"), t("a2aInbound.tokenPlaceholder"), "password"],
  ] as const

  return (
    <div data-testid="a2a-inbound-card" className="mt-2.5 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] px-3.5 py-2.5 dark:border-zinc-800 dark:bg-zinc-900/50">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 flex-wrap items-center gap-2 text-[12px]">
          <Radio className={running ? "h-3.5 w-3.5 text-emerald-500" : "h-3.5 w-3.5 text-zinc-400"} />
          <span className="font-semibold text-zinc-900 dark:text-zinc-100">{t("a2aInbound.title")}</span>
          <Badge variant={running ? "emerald" : "outline"} data-testid="a2a-inbound-status">{running ? t("a2aInbound.running") : t("a2aInbound.stopped")}</Badge>
          <Badge variant="outline" className="font-mono text-[10.5px]">{status?.protocol || "a2a/1.0"}</Badge>
          {running && (
            <>
              <Badge variant="blue" className="font-mono text-[10.5px]">{t("a2aInbound.authLabel")}: {status?.authMode || "none"}</Badge>
              <span className="font-mono text-[11px] text-zinc-500">{t("a2aInbound.requests", { count: status?.requestCount ?? 0 })}</span>
            </>
          )}
        </div>
        <div className="flex items-center gap-1.5">
          {!running && (
            <Button size="sm" variant="ghost" data-testid="a2a-inbound-config-toggle" onClick={() => setConfigOpen((v) => !v)}>
              <Settings2 className="h-3.5 w-3.5" /><span>{configOpen ? t("a2aInbound.hideConfig") : t("a2aInbound.configure")}</span>
            </Button>
          )}
          <Button size="sm" variant="outline" disabled={busy} data-testid={running ? "a2a-inbound-stop-btn" : "a2a-inbound-start-btn"} onClick={running ? () => void onStop() : handleStart}>
            {busy ? <Loader2 className={`h-3.5 w-3.5 animate-spin ${running ? "text-rose-500" : "text-emerald-500"}`} /> : running ? <Square className="h-3 w-3 text-rose-500" /> : <Play className="h-3 w-3 text-emerald-500" />}
            <span>{running ? (busy ? t("a2aInbound.stopping") : t("a2aInbound.stop")) : (busy ? t("a2aInbound.starting") : t("a2aInbound.start"))}</span>
          </Button>
        </div>
      </div>
      {running && cardUrl ? (
        <div className="mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-zinc-200/70 pt-2 dark:border-zinc-800/70">
          <div className="flex min-w-0 items-center gap-2 text-[11.5px]">
            <span className="shrink-0 text-zinc-400">{t("a2aInbound.cardUrl")}:</span>
            <code data-testid="a2a-inbound-card-url" className="truncate rounded bg-white px-2 py-0.5 font-mono text-[11px] text-zinc-800 ring-1 ring-zinc-200/80 dark:bg-zinc-950 dark:text-zinc-200 dark:ring-zinc-800">{cardUrl}</code>
            <CopyButton text={cardUrl} title={t("common.copy")} className="shrink-0 p-1" />
          </div>
          {skills.length > 0 && (
            <div className="flex flex-wrap items-center gap-1">
              {skills.slice(0, 4).map((s, idx) => <span key={s.id || s.name || idx} title={s.description || s.name} className="rounded-md border border-blue-200/80 bg-blue-50/50 px-1.5 py-0.5 font-mono text-[10.5px] text-blue-700 dark:border-blue-900/60 dark:bg-blue-500/10 dark:text-blue-300">{s.name || s.id}</span>)}
            </div>
          )}
        </div>
      ) : <div className="mt-1 text-[11.5px] text-zinc-500 dark:text-zinc-400">{t("a2aInbound.subtitle")}</div>}
      {!running && configOpen && (
        <div className="mt-2.5 grid grid-cols-1 gap-2 border-t border-zinc-200/70 pt-2.5 sm:grid-cols-3 dark:border-zinc-800/70">
          {fields.map(([key, testId, label, placeholder, type]) => (
            <div key={key}><div className="mb-1 text-[11px] text-zinc-400">{label}</div><Input data-testid={testId} type={type} value={cfg[key]} onChange={(e) => setCfg((p) => ({ ...p, [key]: e.target.value }))} placeholder={placeholder} /></div>
          ))}
        </div>
      )}
    </div>
  )
}
