import { Loader2, Play, Radio, Settings2, ShieldCheck, Square } from "lucide-react"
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
    void onStart({
      port: Number.isFinite(parsed) && parsed >= 0 ? parsed : 0,
      name: cfg.name.trim() || undefined,
      token: cfg.token.trim() || undefined,
      authMode: cfg.token.trim() ? "bearer" : "none",
      a2uiEnabled: true,
    })
  }

  const fields = [
    ["name", "a2a-inbound-name-input", t("a2aInbound.nameLabel"), status?.name || "ai4j-studio", undefined],
    ["port", "a2a-inbound-port-input", t("a2aInbound.portLabel"), "0", undefined],
    ["token", "a2a-inbound-token-input", t("a2aInbound.tokenLabel"), t("a2aInbound.tokenPlaceholder"), "password"],
  ] as const

  return (
    <div
      data-testid="a2a-inbound-card"
      className="mt-2.5 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3.5 py-2.5"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 flex-wrap items-center gap-2 text-[12px]">
          <Radio className={running ? "h-3.5 w-3.5 text-[var(--ai4j-success)]" : "h-3.5 w-3.5 text-[var(--ai4j-text-muted)]"} />
          <span className="font-semibold text-[var(--ai4j-text-primary)]">{t("a2aInbound.title")}</span>
          <Badge variant={running ? "emerald" : "outline"} data-testid="a2a-inbound-status">
            {running ? t("a2aInbound.running") : t("a2aInbound.stopped")}
          </Badge>
          <Badge variant="outline" className="font-mono text-[12px]">{status?.protocol || "a2a/1.0"}</Badge>
          <Badge variant="outline" data-testid="a2a-inbound-loopback-badge" className="font-mono text-[12px]">
            <ShieldCheck className="h-3 w-3 text-[var(--ai4j-text-muted)]" />
            <span>{t("a2aInbound.loopbackOnly")}</span>
          </Badge>
          {running && (
            <>
              <Badge variant="blue" className="font-mono text-[12px]">
                {t("a2aInbound.authLabel")}：{status?.authMode || "none"}
              </Badge>
              <span className="font-mono tabular-nums text-[12px] text-[var(--ai4j-text-muted)]">
                {t("a2aInbound.requests", { count: status?.requestCount ?? 0 })}
              </span>
            </>
          )}
        </div>
        <div className="flex items-center gap-1.5">
          {!running && (
            <Button size="sm" variant="ghost" data-testid="a2a-inbound-config-toggle" onClick={() => setConfigOpen((v) => !v)}>
              <Settings2 className="h-3.5 w-3.5" />
              <span>{configOpen ? t("a2aInbound.hideConfig") : t("a2aInbound.configure")}</span>
            </Button>
          )}
          <Button
            size="sm"
            variant="outline"
            disabled={busy}
            data-testid={running ? "a2a-inbound-stop-btn" : "a2a-inbound-start-btn"}
            onClick={running ? () => void onStop() : handleStart}
          >
            {busy ? (
              <Loader2 className={`h-3.5 w-3.5 animate-spin ${running ? "text-[var(--ai4j-danger)]" : "text-[var(--ai4j-success)]"}`} />
            ) : running ? (
              <Square className="h-3 w-3 text-[var(--ai4j-danger)]" />
            ) : (
              <Play className="h-3 w-3 text-[var(--ai4j-success)]" />
            )}
            <span>{running ? (busy ? t("a2aInbound.stopping") : t("a2aInbound.stop")) : (busy ? t("a2aInbound.starting") : t("a2aInbound.start"))}</span>
          </Button>
        </div>
      </div>

      {running && cardUrl ? (
        <div className="mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2">
          <div className="flex min-w-0 items-center gap-2 text-[12px]">
            <span className="shrink-0 text-[var(--ai4j-text-dim)]">{t("a2aInbound.cardUrl")}：</span>
            <code
              data-testid="a2a-inbound-card-url"
              className="truncate rounded-[var(--ai4j-radius-xs)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-primary)]"
            >
              {cardUrl}
            </code>
            <CopyButton text={cardUrl} title={t("common.copy")} className="shrink-0 p-1" />
          </div>
          {skills.length > 0 && (
            <div className="flex flex-wrap items-center gap-1">
              {skills.slice(0, 4).map((s, idx) => (
                <span
                  key={s.id || s.name || idx}
                  title={s.description || s.name}
                  className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-accent-text)]"
                >
                  {s.name || s.id}
                </span>
              ))}
            </div>
          )}
        </div>
      ) : (
        <div className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">{t("a2aInbound.subtitle")}</div>
      )}

      {!running && configOpen && (
        <div className="mt-2.5 grid grid-cols-1 gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5 sm:grid-cols-3">
          {fields.map(([key, testId, label, placeholder, type]) => (
            <div key={key}>
              <div className="mb-1 text-[12px] text-[var(--ai4j-text-dim)]">{label}</div>
              <Input
                data-testid={testId}
                type={type}
                value={cfg[key]}
                onChange={(e) => setCfg((p) => ({ ...p, [key]: e.target.value }))}
                placeholder={placeholder}
              />
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
