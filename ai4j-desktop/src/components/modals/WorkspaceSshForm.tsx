import { AlertCircle, CheckCircle2, Eye, EyeOff, KeyRound, Lock, Server } from "lucide-react"
import React from "react"
import { useTranslation } from "react-i18next"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { SshPresetsResult, SshTestResult } from "@/types"

export interface WorkspaceSshFormProps {
  sshPresets: SshPresetsResult | null
  sshName: string
  onSshNameChange: (v: string) => void
  sshHost: string
  onSshHostChange: (v: string) => void
  sshPort: string
  onSshPortChange: (v: string) => void
  sshUser: string
  onSshUserChange: (v: string) => void
  sshRemotePath: string
  onSshRemotePathChange: (v: string) => void
  sshAuthType: "key" | "password" | "agent"
  onSshAuthTypeChange: (v: "key" | "password" | "agent") => void
  sshIdentityFile: string
  onSshIdentityFileChange: (v: string) => void
  sshPassword: string
  onSshPasswordChange: (v: string) => void
  sshShowPassword: boolean
  onToggleShowPassword: () => void
  sshSavePassword: boolean
  onSshSavePasswordChange: (v: boolean) => void
  sshTestResult: SshTestResult | null
  onSelectPresetHost: (h: {
    alias: string
    host: string
    port?: number
    username?: string
    identityFile?: string
  }) => void
}

export const WorkspaceSshForm: React.FC<WorkspaceSshFormProps> = ({
  sshPresets,
  sshName,
  onSshNameChange,
  sshHost,
  onSshHostChange,
  sshPort,
  onSshPortChange,
  sshUser,
  onSshUserChange,
  sshRemotePath,
  onSshRemotePathChange,
  sshAuthType,
  onSshAuthTypeChange,
  sshIdentityFile,
  onSshIdentityFileChange,
  sshPassword,
  onSshPasswordChange,
  sshShowPassword,
  onToggleShowPassword,
  sshSavePassword,
  onSshSavePasswordChange,
  sshTestResult,
  onSelectPresetHost,
}) => {
  const { t } = useTranslation()

  return (
    <div className="space-y-4">
      {(sshPresets?.hosts?.length ?? 0) > 0 && (
        <div>
          <div className="mb-1.5 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
            {t("createWorkspace.ssh.presetsHintPrefix")}
            <code className="font-mono">~/.ssh/config</code>
            {t("createWorkspace.ssh.presetsHintSuffix")}
          </div>
          <div className="flex flex-wrap gap-1.5">
            {(sshPresets?.hosts ?? []).map((h) => (
              <button
                key={h.alias}
                type="button"
                onClick={() => onSelectPresetHost(h)}
                className="flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[12px] text-[var(--ai4j-text-primary)] transition hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
              >
                <Server className="h-3 w-3 text-emerald-500" />
                <span className="font-medium">{h.alias}</span>
                <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                  {h.username ? `${h.username}@` : ""}
                  {h.host}
                </span>
              </button>
            ))}
          </div>
        </div>
      )}

      <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
        <div className="grid grid-cols-[1fr_110px] gap-3">
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("createWorkspace.ssh.hostLabel")}{" "}
              <span className="text-[var(--ai4j-danger)]">*</span>
            </label>
            <Input
              autoFocus
              value={sshHost}
              onChange={(e) => onSshHostChange(e.target.value)}
              placeholder={t("createWorkspace.ssh.hostPlaceholder")}
              className="h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]"
            />
          </div>
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("createWorkspace.ssh.portLabel")}
            </label>
            <Input
              value={sshPort}
              onChange={(e) => onSshPortChange(e.target.value)}
              placeholder="22"
              className="h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]"
            />
          </div>
        </div>

        <div className="grid grid-cols-2 gap-3">
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("createWorkspace.ssh.userLabel")}{" "}
              <span className="text-[var(--ai4j-danger)]">*</span>
            </label>
            <Input
              value={sshUser}
              onChange={(e) => onSshUserChange(e.target.value)}
              placeholder={t("createWorkspace.ssh.userPlaceholder")}
              className="h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]"
            />
          </div>
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("createWorkspace.ssh.remotePathLabel")}
            </label>
            <Input
              value={sshRemotePath}
              onChange={(e) => onSshRemotePathChange(e.target.value)}
              placeholder="/home/ubuntu/workspace"
              className="h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]"
            />
          </div>
        </div>

        <div className="grid grid-cols-2 gap-3">
          <div>
            <label className="mb-1 block text-[12px] text-[var(--ai4j-text-secondary)]">
              {t("createWorkspace.ssh.nameLabel")}
            </label>
            <Input
              value={sshName}
              onChange={(e) => onSshNameChange(e.target.value)}
              placeholder={t("createWorkspace.ssh.namePlaceholder")}
              className="h-8.5 bg-[var(--ai4j-surface-0)] text-[12px]"
            />
          </div>
          <div>
            <label className="mb-1 block text-[12px] text-[var(--ai4j-text-secondary)]">
              {t("createWorkspace.ssh.authLabel")}
            </label>
            <SegmentedControl<"key" | "password" | "agent">
              fullWidth
              size="sm"
              value={sshAuthType}
              onValueChange={onSshAuthTypeChange}
              options={[
                { value: "key", label: t("createWorkspace.ssh.authKey") },
                { value: "password", label: t("createWorkspace.ssh.authPassword") },
                { value: "agent", label: t("createWorkspace.ssh.authAgent") },
              ]}
            />
          </div>
        </div>

        {sshAuthType === "password" && (
          <div className="space-y-2">
            <div>
              <label className="mb-1 flex items-center gap-1.5 text-[12px] font-medium text-[var(--ai4j-text-primary)]">
                <Lock className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>
                  {t("createWorkspace.ssh.passwordLabel")}{" "}
                  <span className="text-[var(--ai4j-danger)]">*</span>
                </span>
              </label>
              <div className="relative">
                <Input
                  type={sshShowPassword ? "text" : "password"}
                  value={sshPassword}
                  onChange={(e) => onSshPasswordChange(e.target.value)}
                  placeholder={t("createWorkspace.ssh.passwordPlaceholder")}
                  autoComplete="new-password"
                  className="h-8.5 bg-[var(--ai4j-surface-0)] pr-9 font-mono text-[12px]"
                />
                <Tip
                  content={
                    sshShowPassword
                      ? t("createWorkspace.ssh.hidePassword")
                      : t("createWorkspace.ssh.showPassword")
                  }
                >
                  <button
                    type="button"
                    onClick={onToggleShowPassword}
                    className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-1 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    {sshShowPassword ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                  </button>
                </Tip>
              </div>
            </div>
            <div className="flex items-center gap-2 text-[11.5px] text-[var(--ai4j-text-muted)]">
              <Switch size="sm" checked={sshSavePassword} onCheckedChange={onSshSavePasswordChange} />
              <span>{t("createWorkspace.ssh.savePasswordHint")}</span>
            </div>
          </div>
        )}

        {sshAuthType === "key" && (
          <div>
            <label className="mb-1 flex items-center gap-1.5 text-[12px] text-[var(--ai4j-text-secondary)]">
              <KeyRound className="h-3.5 w-3.5" />
              <span>{t("createWorkspace.ssh.identityLabel")}</span>
            </label>
            <Input
              value={sshIdentityFile}
              onChange={(e) => onSshIdentityFileChange(e.target.value)}
              placeholder={t("createWorkspace.ssh.identityPlaceholder")}
              className="h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12px]"
            />
            {(sshPresets?.identityFiles?.length ?? 0) > 0 && (
              <div className="mt-1.5 flex flex-wrap gap-1">
                {(sshPresets?.identityFiles ?? []).map((k) => {
                  const base = k.split(/[\\/]/).pop() || k
                  return (
                    <button
                      key={k}
                      type="button"
                      onClick={() => onSshIdentityFileChange(k)}
                      className={cn(
                        "rounded-md border px-2 py-0.5 font-mono text-[10.5px] transition cursor-pointer",
                        sshIdentityFile === k
                          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                          : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      {base}
                    </button>
                  )
                })}
              </div>
            )}
          </div>
        )}

        {sshTestResult && (
          <div
            className={cn(
              "flex items-start gap-2 rounded-lg border px-3 py-2 text-[12px]",
              sshTestResult.ok
                ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                : "border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300",
            )}
          >
            {sshTestResult.ok ? (
              <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" />
            ) : (
              <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
            )}
            <div className="min-w-0 flex-1">
              <div className="font-medium">
                {sshTestResult.message} ({sshTestResult.latencyMs} ms)
              </div>
              {sshTestResult.remoteOs && (
                <div className="mt-0.5 font-mono text-[11px] opacity-85">{sshTestResult.remoteOs}</div>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
