import { Check, Copy, KeyRound, Loader2, Plus, Terminal } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { NativeHaClient, NativeRuntimeInstanceRecord } from "@/api/nativeHaClient"
import { AgentCliIcon, type AgentCliKind } from "@/components/control-plane/AgentCliIcon"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"

export type OnboardingTab = "command" | "manual"
type RuntimeProtocol = "acp" | "ai4j-sdk" | "a2a"

const ACP_QUICK_PRESETS: ReadonlyArray<{ id: string; kind: AgentCliKind; displayName: string; model: string }> = [
  { id: "claude", kind: "claude", displayName: "Claude Code", model: "claude-sonnet-4-5" },
  { id: "codex", kind: "codex", displayName: "Codex", model: "o3" },
  { id: "gemini", kind: "gemini", displayName: "Gemini CLI", model: "gemini-2.5-pro" },
]

export interface FleetOnboardingPanelProps {
  tab: OnboardingTab
  onTabChange: (tab: OnboardingTab) => void
  client?: DesktopDaemonClient
  ha: NativeHaClient | null
  scope?: string
  buildJoinCommand: (opts: { centerUrl?: string | null; token?: string | null; nodeId?: string | null }) => string
  onRegistered: (instance: NativeRuntimeInstanceRecord) => void
  onError: (msg: string | null) => void
  onToast?: (msg: string) => void
}

export function FleetOnboardingPanel({
  tab,
  onTabChange,
  client,
  ha,
  scope,
  buildJoinCommand,
  onRegistered,
  onError,
  onToast,
}: FleetOnboardingPanelProps) {
  const { t } = useTranslation()
  const [submitting, setSubmitting] = useState(false)
  const [joinNodeId, setJoinNodeId] = useState("")
  const [joinCommand, setJoinCommand] = useState<string | null>(null)
  const [copied, setCopied] = useState(false)
  const [form, setForm] = useState({
    displayName: "",
    runtimeKind: "acp" as RuntimeProtocol,
    model: "",
    endpointUrl: "",
  })

  const handleGenerateJoinCommand = async () => {
    if (!client || submitting) return
    setSubmitting(true)
    onError(null)
    try {
      const remote = await client.getRemoteStatus?.().catch(() => null)
      const centerUrl = remote?.publicUrl || remote?.lanUrls?.[0] || client.getTarget?.().baseUrl
      const token = client.getAuthToken?.()?.trim() || ""
      setJoinCommand(buildJoinCommand({ centerUrl, token, nodeId: joinNodeId || form.displayName }))
    } catch (err) {
      onError(err instanceof Error ? err.message : String(err))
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

  const handleRegisterInstance = async () => {
    if (!ha || !form.displayName.trim() || submitting) return
    if (form.runtimeKind === "a2a" && !form.endpointUrl.trim()) return
    setSubmitting(true)
    onError(null)
    try {
      const res = await ha.registerRuntimeInstance({
        displayName: form.displayName.trim(),
        runtimeKind: form.runtimeKind,
        model: form.model.trim() || undefined,
        endpointUrl: form.runtimeKind === "acp" ? undefined : (form.endpointUrl.trim() || undefined),
        scopeKey: scope,
      })
      setForm((f) => ({ ...f, displayName: "", model: "", endpointUrl: "" }))
      onRegistered(res.instance)
      onToast?.(t("ade.fleetRegisteredToast"))
    } catch (err) {
      onError(err instanceof Error ? err.message : String(err))
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <section data-testid="fleet-pairing-section" className="space-y-3 rounded-xl border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-surface-elevated)] p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="text-[13px] font-semibold">{t("ade.fleetOnboardTitle")}</span>
        <SegmentedControl<OnboardingTab>
          size="sm"
          className="w-fit"
          value={tab}
          onValueChange={onTabChange}
          options={[
            { value: "command", label: t("ade.fleetOnboardTabCommand"), icon: Terminal, testId: "fleet-onboard-tab-command" },
            { value: "manual", label: t("ade.fleetOnboardTabManual"), icon: Plus, testId: "fleet-onboard-tab-manual" },
          ]}
        />
      </div>

      {tab === "command" ? (
        <div className="space-y-2.5">
          <p className="text-xs text-[var(--ai4j-text-muted)]">{t("ade.fleetOnboardCommandHint")}</p>
          <div className="flex flex-wrap items-center gap-2">
            <Input
              data-testid="fleet-join-node-input"
              value={joinNodeId}
              onChange={(e) => setJoinNodeId(e.target.value)}
              placeholder={t("ade.fleetOnboardNodeIdPlaceholder")}
              className="h-8 min-w-[200px] flex-1 font-mono text-xs"
            />
            <Button
              size="sm"
              variant="primary"
              data-testid="fleet-generate-pair-btn"
              disabled={!client || submitting}
              onClick={() => void handleGenerateJoinCommand()}
            >
              {submitting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <KeyRound className="h-3.5 w-3.5" />}
              <span>{t("ade.fleetCreatePairToken")}</span>
            </Button>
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
        </div>
      ) : (
        <div className="space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <SegmentedControl<RuntimeProtocol>
              size="sm"
              className="w-fit justify-self-start"
              value={form.runtimeKind}
              onValueChange={(runtimeKind) => setForm((f) => ({ ...f, runtimeKind }))}
              options={[
                { value: "acp", label: "ACP", testId: "fleet-protocol-acp" },
                { value: "ai4j-sdk", label: "SDK", testId: "fleet-protocol-sdk" },
                { value: "a2a", label: "A2A", testId: "fleet-protocol-a2a" },
              ]}
            />

            {form.runtimeKind === "acp" && (
              <div data-testid="fleet-acp-presets" className="flex flex-wrap items-center gap-1.5">
                <span className="text-xs text-[var(--ai4j-text-dim)]">{t("ade.fleetOnboardPresetsLabel")}</span>
                {ACP_QUICK_PRESETS.map((preset) => (
                  <button
                    key={preset.id}
                    type="button"
                    data-testid={`fleet-preset-${preset.id}`}
                    onClick={() => setForm((f) => ({ ...f, runtimeKind: "acp", displayName: preset.displayName, model: preset.model, endpointUrl: "" }))}
                    className="inline-flex h-7 cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-xs font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)]"
                  >
                    <AgentCliIcon kind={preset.kind} className="h-3.5 w-3.5 shrink-0" />
                    <span>{preset.displayName}</span>
                  </button>
                ))}
              </div>
            )}
          </div>

          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <Input
              data-testid="fleet-register-name-input"
              value={form.displayName}
              onChange={(e) => setForm((f) => ({ ...f, displayName: e.target.value }))}
              placeholder={t("ade.fleetRegisterName")}
              className="h-8 text-xs"
            />
            {form.runtimeKind === "a2a" ? (
              <Input
                data-testid="fleet-register-endpoint-input"
                value={form.endpointUrl}
                onChange={(e) => setForm((f) => ({ ...f, endpointUrl: e.target.value }))}
                placeholder={t("ade.fleetRegisterEndpointRequired")}
                className="h-8 font-mono text-xs"
              />
            ) : (
              <Input
                data-testid="fleet-register-model-input"
                value={form.model}
                onChange={(e) => setForm((f) => ({ ...f, model: e.target.value }))}
                placeholder={t("ade.fleetRegisterModel")}
                className="h-8 font-mono text-xs"
              />
            )}
            {form.runtimeKind === "ai4j-sdk" && (
              <Input
                data-testid="fleet-register-endpoint-input"
                value={form.endpointUrl}
                onChange={(e) => setForm((f) => ({ ...f, endpointUrl: e.target.value }))}
                placeholder={t("ade.fleetRegisterEndpoint")}
                className="h-8 font-mono text-xs sm:col-span-2"
              />
            )}
            {form.runtimeKind === "a2a" && (
              <Input
                data-testid="fleet-register-model-input"
                value={form.model}
                onChange={(e) => setForm((f) => ({ ...f, model: e.target.value }))}
                placeholder={t("ade.fleetRegisterModel")}
                className="h-8 font-mono text-xs sm:col-span-2"
              />
            )}
          </div>

          <div className="flex justify-end">
            <Button
              size="sm"
              variant="primary"
              data-testid="fleet-register-submit-btn"
              disabled={!ha || !form.displayName.trim() || (form.runtimeKind === "a2a" && !form.endpointUrl.trim()) || submitting}
              onClick={() => void handleRegisterInstance()}
            >
              {submitting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Plus className="h-3.5 w-3.5" />}
              <span>{t("ade.fleetRegisterSubmit")}</span>
            </Button>
          </div>
        </div>
      )}
    </section>
  )
}
