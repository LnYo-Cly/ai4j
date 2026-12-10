import { Eye, EyeOff, KeyRound, Lock, Server } from "lucide-react"
import React from "react"
import { useTranslation } from "react-i18next"
import { chipCls, MODAL_SECTION_CLS, ModalAlert, ModalField, ModalSwitchRow } from "@/components/modals/modalFormPrimitives"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import type { SshPresetsResult, SshTestResult } from "@/types"

export interface WorkspaceSshFormProps {
  sshPresets: SshPresetsResult | null; sshName: string; onSshNameChange: (v: string) => void
  sshHost: string; onSshHostChange: (v: string) => void; sshPort: string; onSshPortChange: (v: string) => void
  sshUser: string; onSshUserChange: (v: string) => void; sshRemotePath: string; onSshRemotePathChange: (v: string) => void
  sshAuthType: "key" | "password" | "agent"; onSshAuthTypeChange: (v: "key" | "password" | "agent") => void
  sshIdentityFile: string; onSshIdentityFileChange: (v: string) => void; sshPassword: string; onSshPasswordChange: (v: string) => void
  sshShowPassword: boolean; onToggleShowPassword: () => void; sshSavePassword: boolean; onSshSavePasswordChange: (v: boolean) => void
  sshTestResult: SshTestResult | null; onSelectPresetHost: (h: { alias: string; host: string; port?: number; username?: string; identityFile?: string }) => void
}
const SSH_MONO = "h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12.5px]"

export const WorkspaceSshForm: React.FC<WorkspaceSshFormProps> = ({
  sshPresets, sshName, onSshNameChange, sshHost, onSshHostChange, sshPort, onSshPortChange,
  sshUser, onSshUserChange, sshRemotePath, onSshRemotePathChange, sshAuthType, onSshAuthTypeChange,
  sshIdentityFile, onSshIdentityFileChange, sshPassword, onSshPasswordChange, sshShowPassword,
  onToggleShowPassword, sshSavePassword, onSshSavePasswordChange, sshTestResult, onSelectPresetHost,
}) => {
  const { t } = useTranslation()
  return (
    <div className="space-y-4">
      {(sshPresets?.hosts?.length ?? 0) > 0 && (
        <div>
          <div className="mb-1.5 text-[11px] font-medium text-[var(--ai4j-text-dim)]">{t("createWorkspace.ssh.presetsHintPrefix")}<code className="font-mono">~/.ssh/config</code>{t("createWorkspace.ssh.presetsHintSuffix")}</div>
          <div className="flex flex-wrap gap-1.5">
            {(sshPresets?.hosts ?? []).map((h) => (
              <button key={h.alias} type="button" onClick={() => onSelectPresetHost(h)} className="flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[12px] text-[var(--ai4j-text-primary)] transition hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer">
                <Server className="h-3 w-3 text-emerald-500" /><span className="font-medium">{h.alias}</span>
                <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{h.username ? `${h.username}@` : ""}{h.host}</span>
              </button>
            ))}
          </div>
        </div>
      )}
      <div className={MODAL_SECTION_CLS}>
        <div className="grid grid-cols-[1fr_110px] gap-3">
          <ModalField label={t("createWorkspace.ssh.hostLabel")} required><Input autoFocus value={sshHost} onChange={(e) => onSshHostChange(e.target.value)} placeholder={t("createWorkspace.ssh.hostPlaceholder")} className={SSH_MONO} /></ModalField>
          <ModalField label={t("createWorkspace.ssh.portLabel")}><Input value={sshPort} onChange={(e) => onSshPortChange(e.target.value)} placeholder="22" className={SSH_MONO} /></ModalField>
        </div>
        <div className="grid grid-cols-2 gap-3">
          <ModalField label={t("createWorkspace.ssh.userLabel")} required><Input value={sshUser} onChange={(e) => onSshUserChange(e.target.value)} placeholder={t("createWorkspace.ssh.userPlaceholder")} className={SSH_MONO} /></ModalField>
          <ModalField label={t("createWorkspace.ssh.remotePathLabel")}><Input value={sshRemotePath} onChange={(e) => onSshRemotePathChange(e.target.value)} placeholder="/home/ubuntu/workspace" className={SSH_MONO} /></ModalField>
        </div>
        <div className="grid grid-cols-2 gap-3">
          <ModalField label={t("createWorkspace.ssh.nameLabel")} mutedLabel><Input value={sshName} onChange={(e) => onSshNameChange(e.target.value)} placeholder={t("createWorkspace.ssh.namePlaceholder")} className="h-8.5 bg-[var(--ai4j-surface-0)] text-[12px]" /></ModalField>
          <ModalField label={t("createWorkspace.ssh.authLabel")} mutedLabel>
            <SegmentedControl<"key" | "password" | "agent"> fullWidth size="sm" value={sshAuthType} onValueChange={onSshAuthTypeChange}
              options={[{ value: "key", label: t("createWorkspace.ssh.authKey") }, { value: "password", label: t("createWorkspace.ssh.authPassword") }, { value: "agent", label: t("createWorkspace.ssh.authAgent") }]} />
          </ModalField>
        </div>
        {sshAuthType === "password" && (
          <div className="space-y-2">
            <ModalField label={<><Lock className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("createWorkspace.ssh.passwordLabel")}</span></>} required>
              <div className="relative">
                <Input type={sshShowPassword ? "text" : "password"} value={sshPassword} onChange={(e) => onSshPasswordChange(e.target.value)} placeholder={t("createWorkspace.ssh.passwordPlaceholder")} autoComplete="new-password" className="h-8.5 bg-[var(--ai4j-surface-0)] pr-9 font-mono text-[12px]" />
                <Tip content={t(sshShowPassword ? "createWorkspace.ssh.hidePassword" : "createWorkspace.ssh.showPassword")}>
                  <button type="button" onClick={onToggleShowPassword} className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-1 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
                    {sshShowPassword ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                  </button>
                </Tip>
              </div>
            </ModalField>
            <ModalSwitchRow checked={sshSavePassword} onCheckedChange={onSshSavePasswordChange} label={t("createWorkspace.ssh.savePasswordHint")} className="text-[11.5px] text-[var(--ai4j-text-muted)]" />
          </div>
        )}
        {sshAuthType === "key" && (
          <ModalField label={<><KeyRound className="h-3.5 w-3.5" /><span>{t("createWorkspace.ssh.identityLabel")}</span></>} mutedLabel>
            <Input value={sshIdentityFile} onChange={(e) => onSshIdentityFileChange(e.target.value)} placeholder={t("createWorkspace.ssh.identityPlaceholder")} className="h-8.5 bg-[var(--ai4j-surface-0)] font-mono text-[12px]" />
            {(sshPresets?.identityFiles?.length ?? 0) > 0 && (
              <div className="mt-1.5 flex flex-wrap gap-1">
                {(sshPresets?.identityFiles ?? []).map((k) => <button key={k} type="button" onClick={() => onSshIdentityFileChange(k)} className={chipCls(sshIdentityFile === k, "rounded-md px-2 py-0.5 font-mono text-[10.5px]")}>{k.split(/[\\/]/).pop() || k}</button>)}
              </div>
            )}
          </ModalField>
        )}
        {sshTestResult && (
          <ModalAlert tone={sshTestResult.ok ? "success" : "error"} className="rounded-lg">
            <div className="font-medium">{sshTestResult.message} ({sshTestResult.latencyMs} ms)</div>
            {sshTestResult.remoteOs && <div className="mt-0.5 font-mono text-[11px] opacity-85">{sshTestResult.remoteOs}</div>}
          </ModalAlert>
        )}
      </div>
    </div>
  )
}
