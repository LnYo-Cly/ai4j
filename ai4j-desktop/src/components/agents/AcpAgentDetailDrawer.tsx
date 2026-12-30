import { Activity, AlertTriangle, Check, Copy, KeyRound, Loader2, Pencil, Plus, RefreshCw, Settings2, Terminal, Trash2 } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { formatInstanceDisplayName, getEnabledInstanceModels, isIsolatedAccount, type AgentPlatformGroup } from "@/lib/acpCatalogModel"
import { diagnoseAcpProbeError } from "@/lib/acpDiagnostics"
import { cn } from "@/lib/utils"
import type { RuntimeInstanceItem } from "@/runtimeTypes"
import { AcpInstanceEditorForm, type AcpInstanceFormValues } from "./AcpInstanceEditorForm"
import { AcpModelAllowlistPicker } from "./AcpModelAllowlistPicker"

interface AcpAgentDetailDrawerProps {
  open: boolean
  platform: AgentPlatformGroup | null
  customMode: boolean
  activeRuntimeId: string
  activeRuntimeModel?: string | null
  activeBuiltinModel?: string | null
  busyKey: string | null
  scanning?: boolean
  onClose: () => void
  onRescan?: () => Promise<void>
  onSaveInstance: (platform: AgentPlatformGroup | null, values: AcpInstanceFormValues) => Promise<void>
  onQuickCreate: (platform: AgentPlatformGroup, opts: { activateChat?: boolean; enableWorker?: boolean }) => Promise<void>
  onActivateChat: (runtimeId: string, model?: string | null) => Promise<void>
  onToggleWorker: (instance: RuntimeInstanceItem, enabled: boolean) => Promise<void>
  onDiscoverModels?: (instance: RuntimeInstanceItem) => Promise<void>
  onSelectInstanceModel?: (instance: RuntimeInstanceItem, model: string) => Promise<void>
  onUpdateInstanceModels?: (instance: RuntimeInstanceItem, models: string[], primaryModel: string) => Promise<void>
  onProbeInstance: (instance: RuntimeInstanceItem, model?: string | null) => Promise<void>
  onRemoveInstance: (instance: RuntimeInstanceItem) => Promise<void>
  onOpenModels?: () => void
}

export function AcpAgentDetailDrawer({
  open,
  platform,
  customMode,
  activeBuiltinModel,
  busyKey,
  scanning = false,
  onClose,
  onRescan,
  onSaveInstance,
  onQuickCreate,
  onToggleWorker,
  onDiscoverModels,
  onSelectInstanceModel,
  onUpdateInstanceModels,
  onProbeInstance,
  onRemoveInstance,
  onOpenModels,
}: AcpAgentDetailDrawerProps) {
  const { t } = useTranslation()
  const [editorState, setEditorState] = useState<{ open: boolean; editing: RuntimeInstanceItem | null; isolation?: "shared" | "isolated" }>({ open: false, editing: null })
  const [confirmRemove, setConfirmRemove] = useState<RuntimeInstanceItem | null>(null)
  const [copiedCmd, setCopiedCmd] = useState<string | null>(null)

  useEffect(() => {
    setCopiedCmd(null)
    if (!open) {
      setEditorState({ open: false, editing: null })
      setConfirmRemove(null)
    } else if (customMode) {
      setEditorState({ open: true, editing: null })
    } else {
      setEditorState({ open: false, editing: null })
    }
  }, [open, customMode, platform?.id])

  const isBuiltin = Boolean(platform?.builtin)
  const instances = platform?.instances ?? []
  const showAddProfile = !isBuiltin && !customMode && !editorState.open && instances.length > 0
  const statusDotCls = isBuiltin || instances.length > 0
    ? "bg-[var(--ai4j-success-solid)]"
    : platform?.cliOnly
      ? "bg-[var(--ai4j-warning-solid)]"
      : null

  const copyCommand = async (cmd: string) => {
    try {
      await navigator.clipboard.writeText(cmd)
      setCopiedCmd(cmd)
      window.setTimeout(() => setCopiedCmd((cur) => (cur === cmd ? null : cur)), 1800)
    } catch {
      // Clipboard may be unavailable in restricted contexts
    }
  }

  return (
    <>
      <Dialog open={open} onOpenChange={(next) => { if (!next) onClose() }}>
        <DialogContent data-testid="acp-agent-detail-dialog" className="max-w-xl gap-0 overflow-hidden p-0">
          <DialogHeader className="flex-row items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] py-4 pr-12 pl-5">
            <div className="flex min-w-0 items-center gap-3">
              <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
                <AgentCliIcon
                  icon={platform?.icon || "acp"}
                  clientKind={platform?.kind}
                  id={platform?.id}
                  name={platform?.name}
                  muted={Boolean(platform && !platform.installed && !platform.builtin)}
                  className="h-5 w-5"
                />
              </span>
              <div className="min-w-0">
                <DialogTitle className="flex items-center gap-2 text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
                  <span className="truncate">{customMode ? t("agentsView.customAgentTitle") : (platform?.name || "Agent")}</span>
                  {platform?.version && <span className="font-mono text-xs font-normal text-[var(--ai4j-text-dim)]">v{platform.version}</span>}
                  {!customMode && statusDotCls && <span className={cn("h-2 w-2 shrink-0 rounded-full", statusDotCls)} />}
                </DialogTitle>
                <DialogDescription className="sr-only">{platform?.name || t("agentsView.customAgentTitle")}</DialogDescription>
                {platform?.executablePath && (
                  <Tip content={platform.executablePath}>
                    <div className="mt-0.5 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">{platform.executablePath}</div>
                  </Tip>
                )}
              </div>
            </div>
            {showAddProfile && (
              <Button size="sm" variant="outline" data-testid="acp-add-instance-btn" onClick={() => setEditorState({ open: true, editing: null })}>
                <Plus className="h-3.5 w-3.5" />
                <span>{t("agentsView.addInstance")}</span>
              </Button>
            )}
          </DialogHeader>

          {editorState.open ? (
            <AcpInstanceEditorForm
              platform={customMode ? null : platform}
              editing={editorState.editing}
              initialIsolationMode={editorState.isolation}
              busy={busyKey === "save-instance"}
              onCancel={() => {
                if (customMode) onClose()
                else setEditorState({ open: false, editing: null })
              }}
              onSubmit={async (values) => {
                await onSaveInstance(customMode ? null : platform, values)
                if (customMode) onClose()
                else setEditorState({ open: false, editing: null })
              }}
            />
          ) : (
            <div className="max-h-[70vh] space-y-3 overflow-y-auto px-5 py-4">
              {isBuiltin && platform ? (
                <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
                  <div className="min-w-0 space-y-1">
                    <div className="flex items-center gap-2">
                      <span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{platform.name}</span>
                      <Badge variant="outline">{t("agentsView.builtinTag")}</Badge>
                    </div>
                    {activeBuiltinModel && (
                      <div className="font-mono text-xs text-[var(--ai4j-text-muted)]">{activeBuiltinModel}</div>
                    )}
                  </div>
                  <div className="flex items-center gap-2">
                    {onOpenModels && (
                      <Button size="sm" variant="outline" onClick={() => { onClose(); onOpenModels() }}>
                        <Settings2 className="h-3.5 w-3.5" />
                        <span>{t("harness.runtime.configModelsKey")}</span>
                      </Button>
                    )}
                    <Badge variant="emerald" data-testid="acp-active-chat-badge" className="gap-1 px-2.5 py-1">
                      <Check className="h-3 w-3" />
                      <span>{t("agentsView.usingForChat")}</span>
                    </Badge>
                  </div>
                </div>
              ) : platform ? (
                instances.length === 0 ? (
                  platform.cliOnly ? (
                    <div data-testid="acp-bridge-required-card" className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
                      <div className="flex items-start gap-2.5">
                        <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-[var(--ai4j-warning)]" />
                        <div className="min-w-0 flex-1 space-y-2.5">
                          <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                            {t("agentsView.bridgeRequiredTitle", {
                              cli: platform.cliCommand || platform.name,
                              acp: platform.defaultCommand,
                            })}
                          </div>
                          {platform.bridgeInstallHint && (
                            <div className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2">
                              <code className="min-w-0 flex-1 truncate font-mono text-xs text-[var(--ai4j-text-primary)]">
                                {platform.bridgeInstallHint}
                              </code>
                              <Button
                                size="sm"
                                variant="ghost"
                                data-testid="acp-copy-bridge-cmd-btn"
                                onClick={() => void copyCommand(platform.bridgeInstallHint!)}
                                className="h-7 shrink-0 px-2 text-xs"
                              >
                                {copiedCmd === platform.bridgeInstallHint ? <Check className="h-3.5 w-3.5 text-[var(--ai4j-success)]" /> : <Copy className="h-3.5 w-3.5" />}
                                <span>{t(copiedCmd === platform.bridgeInstallHint ? "agentsView.copiedCommand" : "agentsView.copyCommand")}</span>
                              </Button>
                            </div>
                          )}
                        </div>
                      </div>
                      <div className="flex flex-wrap items-center justify-end gap-2 pt-1">
                        <Button size="sm" variant="outline" data-testid="acp-custom-path-btn" onClick={() => setEditorState({ open: true, editing: null })}>
                          <span>{t("agentsView.installHintAction")}</span>
                        </Button>
                        {onRescan && (
                          <Button size="sm" variant="default" data-testid="acp-drawer-rescan-btn" disabled={scanning} onClick={() => void onRescan()}>
                            <RefreshCw className={cn("h-3.5 w-3.5", scanning && "animate-spin")} />
                            <span>{t("agentsView.rescan")}</span>
                          </Button>
                        )}
                      </div>
                    </div>
                  ) : platform.installed ? (
                    <div className="space-y-2.5">
                      <div data-testid="acp-zero-instance-card" className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
                        <div className="min-w-0 space-y-1">
                          <div className="font-mono text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                            {[platform.defaultCommand, ...platform.defaultArgs].filter(Boolean).join(" ")}
                          </div>
                          {platform.executablePath && (
                            <div className="truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">{platform.executablePath}</div>
                          )}
                        </div>
                        <div className="flex shrink-0 flex-wrap items-center gap-2">
                          <Button
                            size="sm"
                            variant="primary"
                            data-testid="acp-quick-worker-btn"
                            disabled={busyKey === `quick-${platform.id}`}
                            onClick={() => void onQuickCreate(platform, { enableWorker: true })}
                          >
                            {t("agentsView.enableBtn")}
                          </Button>
                        </div>
                      </div>
                      <div className="flex justify-end">
                        <button
                          type="button"
                          data-testid="acp-configure-custom-btn"
                          onClick={() => setEditorState({ open: true, editing: null })}
                          className="cursor-pointer text-xs text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)]"
                        >
                          {t("agentsView.configureCustomOptions")}
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div data-testid="acp-zero-instance-card" className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
                      <div className="min-w-0 space-y-1">
                        <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                          {t("agentsView.installHintTitle", { cmd: platform.cliCommand || platform.defaultCommand })}
                        </div>
                        <div className="font-mono text-xs text-[var(--ai4j-text-dim)]">
                          {[platform.defaultCommand, ...platform.defaultArgs].filter(Boolean).join(" ")}
                        </div>
                      </div>
                      <div className="flex shrink-0 flex-wrap items-center gap-2">
                        {onRescan && (
                          <Button size="sm" variant="ghost" disabled={scanning} onClick={() => void onRescan()}>
                            <RefreshCw className={cn("h-3.5 w-3.5", scanning && "animate-spin")} />
                            <span>{t("agentsView.rescan")}</span>
                          </Button>
                        )}
                        <Button size="sm" variant="outline" data-testid="acp-custom-path-btn" onClick={() => setEditorState({ open: true, editing: null })}>
                          <Plus className="h-3.5 w-3.5" />
                          <span>{t("agentsView.installHintAction")}</span>
                        </Button>
                      </div>
                    </div>
                  )
                ) : (
                  <div className="space-y-2.5">
                    {instances.map((inst) => {
                      const enabledModels = getEnabledInstanceModels(inst)
                      const selectedModel = (inst.model || enabledModels[0] || inst.currentModelId || "").trim()
                      const displayName = formatInstanceDisplayName(inst, platform.name)
                      const isolated = isIsolatedAccount(inst)
                      const workerOn = inst.enabled !== false
                      const discovering = busyKey === `discover-${inst.id}`
                      const probing = busyKey === `probe-${inst.id}`
                      const rowBusy = busyKey === inst.id || discovering || probing
                      const healthy = inst.health === "ready" || inst.health === "online"
                      const diagnosis = !healthy ? diagnoseAcpProbeError(inst.probeMessage, platform, inst) : null
                      const diagTitle = diagnosis
                        ? diagnosis.kind === "auth"
                          ? t(diagnosis.isIsolated ? "agentsView.authRequiredIsolatedTitle" : "agentsView.authRequiredTitle")
                          : diagnosis.kind === "model"
                            ? t("agentsView.modelErrorTitle")
                            : diagnosis.kind === "timeout"
                              ? t("agentsView.timeoutErrorTitle")
                              : t("agentsView.genericErrorTitle")
                        : null
                      const diagHint = diagnosis
                        ? diagnosis.kind === "auth"
                          ? t(diagnosis.isIsolated ? "agentsView.authStepIsolatedHint" : "agentsView.authStepLocalHint")
                          : diagnosis.kind === "model"
                            ? t("agentsView.modelErrorHint")
                            : diagnosis.kind === "timeout"
                              ? t("agentsView.timeoutErrorHint")
                              : null
                        : null

                      return (
                        <div
                          key={inst.id}
                          data-testid={`acp-instance-card-${inst.id}`}
                          className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3.5"
                        >
                          <div className="flex flex-wrap items-center justify-between gap-2">
                            <div className="flex min-w-0 flex-1 items-center gap-1.5">
                              <span className={cn("h-2 w-2 shrink-0 rounded-full", healthy ? "bg-[var(--ai4j-success-solid)]" : "bg-[var(--ai4j-warning-solid)]")} />
                              <Tip content={inst.name}>
                                <span className="min-w-0 truncate text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{displayName}</span>
                              </Tip>
                              <Badge variant="outline" className="shrink-0 text-[11px]">
                                {isolated ? t("agentsView.accountIsolated") : t("agentsView.accountLocal")}
                              </Badge>
                              {inst.permissionMode && <Badge variant="outline" className="hidden shrink-0 font-mono text-[11px] sm:inline-flex">{inst.permissionMode}</Badge>}
                            </div>
                            <div className="flex shrink-0 items-center gap-1">
                              <Tip content={t("agentsView.workerRoleTip")}>
                                <label className="mr-1.5 inline-flex cursor-pointer items-center gap-1.5 text-xs text-[var(--ai4j-text-muted)]">
                                  <span>{t("agentsView.workerRole")}</span>
                                  <Switch
                                    data-testid={`acp-worker-switch-${inst.id}`}
                                    checked={workerOn}
                                    disabled={rowBusy}
                                    onCheckedChange={(checked) => void onToggleWorker(inst, checked)}
                                  />
                                </label>
                              </Tip>
                              <Tip content={t("agentsView.testConnectionTip")}>
                                <Button
                                  size="icon-sm"
                                  variant="ghost"
                                  data-testid={`acp-probe-btn-${inst.id}`}
                                  aria-label={t("agentsView.testConnection")}
                                  disabled={rowBusy}
                                  onClick={() => void onProbeInstance(inst, selectedModel || null)}
                                >
                                  {probing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Activity className="h-3.5 w-3.5" />}
                                </Button>
                              </Tip>
                              <Tip content={t("agentsView.editInstance")}>
                                <Button size="icon-sm" variant="ghost" aria-label={t("agentsView.editInstance")} disabled={rowBusy} onClick={() => setEditorState({ open: true, editing: inst })}>
                                  <Pencil className="h-3.5 w-3.5" />
                                </Button>
                              </Tip>
                              <Tip content={t("computePool.removeAccount")}>
                                <Button size="icon-sm" variant="ghost" aria-label={t("computePool.removeAccount")} disabled={rowBusy} onClick={() => setConfirmRemove(inst)}>
                                  <Trash2 className="h-3.5 w-3.5 text-[var(--ai4j-danger)]" />
                                </Button>
                              </Tip>
                            </div>
                          </div>

                          <AcpModelAllowlistPicker
                            instance={inst}
                            busy={rowBusy}
                            discovering={discovering}
                            onDiscoverModels={onDiscoverModels}
                            onUpdateModels={async (target, nextModels, nextPrimary) => {
                              if (onUpdateInstanceModels) {
                                await onUpdateInstanceModels(target, nextModels, nextPrimary)
                              } else if (onSelectInstanceModel && nextPrimary) {
                                await onSelectInstanceModel(target, nextPrimary)
                              }
                            }}
                          />

                          {healthy && inst.probeMessage && (
                            <div
                              data-testid={`acp-probe-msg-${inst.id}`}
                              className="truncate font-mono text-[11px] text-[var(--ai4j-success)]"
                            >
                              {inst.probeMessage}
                            </div>
                          )}

                          {diagnosis && (
                            <div
                              data-testid={`acp-probe-guidance-${inst.id}`}
                              className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3"
                            >
                              <div className="flex items-start gap-2">
                                <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" />
                                <div className="min-w-0 flex-1 space-y-1">
                                  <div className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">{diagTitle}</div>
                                  {diagHint && <div className="text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">{diagHint}</div>}
                                </div>
                              </div>

                              {diagnosis.loginCommand && (
                                <div className="flex items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5">
                                  <span className="flex min-w-0 flex-1 items-center gap-1.5 font-mono text-[11px] text-[var(--ai4j-text-primary)]">
                                    <Terminal className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                                    <code className="truncate">{diagnosis.loginCommand}</code>
                                  </span>
                                  <Button
                                    size="sm"
                                    variant="ghost"
                                    data-testid={`acp-copy-login-cmd-${inst.id}`}
                                    onClick={() => void copyCommand(diagnosis.loginCommand!)}
                                    className="h-6 shrink-0 px-2 text-[11px]"
                                  >
                                    {copiedCmd === diagnosis.loginCommand ? <Check className="h-3 w-3 text-[var(--ai4j-success)]" /> : <Copy className="h-3 w-3" />}
                                    <span>{t(copiedCmd === diagnosis.loginCommand ? "agentsView.copiedCommand" : "agentsView.copyCommand")}</span>
                                  </Button>
                                </div>
                              )}

                              <div className="flex flex-wrap items-center justify-between gap-2">
                                <span
                                  data-testid={`acp-probe-msg-${inst.id}`}
                                  className="min-w-0 flex-1 break-all font-mono text-[10px] text-[var(--ai4j-text-dim)]"
                                >
                                  {diagnosis.rawMessage}
                                </span>
                                <div className="flex shrink-0 items-center gap-1.5">
                                  {diagnosis.kind === "auth" && (
                                    diagnosis.isIsolated ? (
                                      <Button
                                        size="sm"
                                        variant="outline"
                                        data-testid={`acp-edit-creds-${inst.id}`}
                                        disabled={rowBusy}
                                        onClick={() => setEditorState({ open: true, editing: inst })}
                                        className="h-7 px-2.5 text-[11px]"
                                      >
                                        <KeyRound className="h-3 w-3" />
                                        <span>{t("agentsView.editCredentialsBtn")}</span>
                                      </Button>
                                    ) : (
                                      <Button
                                        size="sm"
                                        variant="outline"
                                        data-testid={`acp-add-isolated-from-auth-${inst.id}`}
                                        disabled={rowBusy}
                                        onClick={() => setEditorState({ open: true, editing: null, isolation: "isolated" })}
                                        className="h-7 px-2.5 text-[11px]"
                                      >
                                        <Plus className="h-3 w-3" />
                                        <span>{t("agentsView.addRelayInstance")}</span>
                                      </Button>
                                    )
                                  )}
                                  <Button
                                    size="sm"
                                    variant="default"
                                    data-testid={`acp-retest-btn-${inst.id}`}
                                    disabled={rowBusy}
                                    onClick={() => void onProbeInstance(inst, selectedModel || null)}
                                    className="h-7 px-2.5 text-[11px]"
                                  >
                                    {probing ? <Loader2 className="h-3 w-3 animate-spin" /> : <Activity className="h-3 w-3" />}
                                    <span>{t("agentsView.retestBtn")}</span>
                                  </Button>
                                </div>
                              </div>
                            </div>
                          )}
                        </div>
                      )
                    })}
                  </div>
                )
              ) : null}
            </div>
          )}
        </DialogContent>
      </Dialog>

      <Dialog open={confirmRemove !== null} onOpenChange={(next) => { if (!next) setConfirmRemove(null) }}>
        <DialogContent data-testid="acp-remove-confirm-dialog" className="max-w-sm">
          <DialogHeader>
            <DialogTitle>{t("agentsView.deleteConfirmTitle")}</DialogTitle>
            <DialogDescription>{t("agentsView.deleteConfirmDesc", { name: confirmRemove?.name || "" })}</DialogDescription>
          </DialogHeader>
          <DialogFooter className="mt-3">
            <Button size="sm" variant="ghost" onClick={() => setConfirmRemove(null)}>{t("common.cancel")}</Button>
            <Button
              size="sm"
              variant="destructive"
              data-testid="acp-remove-confirm-btn"
              onClick={async () => {
                if (!confirmRemove) return
                const target = confirmRemove
                setConfirmRemove(null)
                await onRemoveInstance(target)
              }}
            >
              {t("common.confirmRemove")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}
