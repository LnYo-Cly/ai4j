import { Link2, Trash2, Upload } from "lucide-react"
import React, { useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { chipCls, MODAL_SECTION_CLS, ModalField, ModalSwitchRow } from "@/components/modals/modalFormPrimitives"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"

export type CloudProvider = "gdrive" | "onedrive" | "dropbox" | "url"
export interface QueuedUploadFile { relativePath: string; size: number; file: File }
export const formatWorkspaceBytes = (bytes: number): string =>
  bytes < 1024 ? `${bytes} B` : bytes < 1024 * 1024 ? `${(bytes / 1024).toFixed(1)} KB` : `${(bytes / (1024 * 1024)).toFixed(2)} MB`

export interface WorkspaceCloudSourceFormProps {
  cloudProvider: CloudProvider; onCloudProviderChange: (p: CloudProvider) => void
  cloudUrl: string; onCloudUrlChange: (v: string) => void; cloudName: string; onCloudNameChange: (v: string) => void
}
const CLOUD_LABEL: Record<CloudProvider, string> = { gdrive: "createWorkspace.cloud.gdriveLabel", dropbox: "createWorkspace.cloud.dropboxLabel", onedrive: "createWorkspace.cloud.onedriveLabel", url: "createWorkspace.cloud.urlLabel" }

export const WorkspaceCloudSourceForm: React.FC<WorkspaceCloudSourceFormProps> = ({ cloudProvider, onCloudProviderChange, cloudUrl, onCloudUrlChange, cloudName, onCloudNameChange }) => {
  const { t } = useTranslation()
  const providers: ReadonlyArray<[CloudProvider, string]> = [["gdrive", "Google Drive"], ["onedrive", "OneDrive"], ["dropbox", "Dropbox"], ["url", t("createWorkspace.cloud.directUrlLabel")]]
  return (
    <div className={MODAL_SECTION_CLS}>
      <div className="flex flex-wrap gap-1.5">
        {providers.map(([id, label]) => <button key={id} type="button" onClick={() => onCloudProviderChange(id)} className={chipCls(cloudProvider === id, "flex items-center gap-1.5 text-[12px]")}><Link2 className="h-3 w-3" /><span>{label}</span></button>)}
      </div>
      <ModalField label={t(CLOUD_LABEL[cloudProvider])} hint={t(cloudProvider === "gdrive" ? "createWorkspace.cloud.gdriveHint" : "createWorkspace.cloud.genericHint")}>
        <Input autoFocus value={cloudUrl} onChange={(e) => onCloudUrlChange(e.target.value)} placeholder={cloudProvider === "gdrive" ? "https://drive.google.com/file/d/<FILE_ID>/view?usp=sharing" : "https://example.com/project-bundle.zip"} className="h-9 bg-[var(--ai4j-surface-0)] font-mono text-[12px]" />
      </ModalField>
      <ModalField label={t("createWorkspace.cloud.nameLabel")} mutedLabel>
        <Input value={cloudName} onChange={(e) => onCloudNameChange(e.target.value)} placeholder={t("createWorkspace.cloud.namePlaceholder")} className="h-8 bg-[var(--ai4j-surface-0)] text-[12px]" />
      </ModalField>
    </div>
  )
}

export interface WorkspaceUploadSourceFormProps {
  uploadFiles: QueuedUploadFile[]; uploadName: string; onUploadNameChange: (v: string) => void
  uploadExtractZip: boolean; onUploadExtractZipChange: (v: boolean) => void
  onQueueFiles: (files: FileList | null) => void; onClearFiles: () => void
}
const PICK_BTN_CLS = "rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-1.5 text-[12px] font-medium text-[var(--ai4j-text-primary)] shadow-2xs transition hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"

export const WorkspaceUploadSourceForm: React.FC<WorkspaceUploadSourceFormProps> = ({ uploadFiles, uploadName, onUploadNameChange, uploadExtractZip, onUploadExtractZipChange, onQueueFiles, onClearFiles }) => {
  const { t } = useTranslation()
  const [isDragging, setIsDragging] = useState(false)
  const fileInputRef = useRef<HTMLInputElement>(null)
  const folderInputRef = useRef<HTMLInputElement>(null)
  const totalBytes = uploadFiles.reduce((acc, f) => acc + f.size, 0)
  const handleFileChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    onQueueFiles(e.target.files)
    e.target.value = ""
  }

  return (
    <div className="space-y-3">
      <div
        onDragOver={(e) => {
          e.preventDefault()
          setIsDragging(true)
        }}
        onDragLeave={() => setIsDragging(false)}
        onDrop={(e) => {
          e.preventDefault()
          setIsDragging(false)
          onQueueFiles(e.dataTransfer.files)
        }}
        className={cn("flex flex-col items-center justify-center rounded-xl border-2 border-dashed px-4 py-6 text-center transition", isDragging ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]" : "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-1)] hover:border-[var(--ai4j-accent)]/60")}
      >
        <Upload className="mb-2 h-6 w-6 text-[var(--ai4j-accent)]" />
        <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("createWorkspace.upload.dropTitle")}</div>
        <div className="mt-1 text-[11.5px] text-[var(--ai4j-text-dim)]">{t("createWorkspace.upload.dropDescPrefix")}<code className="font-mono">~/.ai4j/workspaces/</code>{t("createWorkspace.upload.dropDescSuffix")}</div>
        <div className="mt-3 flex items-center gap-2">
          <button type="button" onClick={() => fileInputRef.current?.click()} className={PICK_BTN_CLS}>{t("createWorkspace.upload.pickFiles")}</button>
          <button type="button" onClick={() => folderInputRef.current?.click()} className={PICK_BTN_CLS}>{t("createWorkspace.upload.pickFolder")}</button>
        </div>
        <input ref={fileInputRef} type="file" multiple className="hidden" onChange={handleFileChange} />
        <input ref={folderInputRef} type="file" multiple {...({ webkitdirectory: "", directory: "" } as Record<string, string>)} className="hidden" onChange={handleFileChange} />
      </div>
      {uploadFiles.length > 0 && (
        <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-2.5">
          <div className="mb-1.5 flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
            <span>{t("createWorkspace.upload.selectedCount", { count: uploadFiles.length, size: formatWorkspaceBytes(totalBytes) })}</span>
            <button type="button" onClick={onClearFiles} className="flex items-center gap-1 text-[var(--ai4j-danger)] hover:underline cursor-pointer"><Trash2 className="h-3 w-3" />{t("createWorkspace.upload.clearAll")}</button>
          </div>
          <div className="max-h-[104px] space-y-1 overflow-y-auto pr-1">
            {uploadFiles.slice(0, 30).map((f) => (
              <div key={f.relativePath} className="flex items-center justify-between rounded-md bg-[var(--ai4j-surface-2)] px-2 py-1 text-[11.5px]">
                <span className="truncate font-mono text-[var(--ai4j-text-primary)]">{f.relativePath}</span>
                <span className="ml-2 shrink-0 text-[10.5px] text-[var(--ai4j-text-dim)]">{formatWorkspaceBytes(f.size)}</span>
              </div>
            ))}
            {uploadFiles.length > 30 && <div className="px-2 py-0.5 text-[11px] text-[var(--ai4j-text-dim)]">{t("createWorkspace.upload.moreFiles", { count: uploadFiles.length - 30 })}</div>}
          </div>
        </div>
      )}
      <div className="flex items-center justify-between gap-3">
        <div className="flex flex-1 items-center gap-2">
          <label className="shrink-0 text-[12px] text-[var(--ai4j-text-secondary)]">{t("createWorkspace.upload.nameLabel")}</label>
          <Input value={uploadName} onChange={(e) => onUploadNameChange(e.target.value)} placeholder={t("createWorkspace.upload.namePlaceholder")} className="h-8 flex-1 text-[12px]" />
        </div>
        <ModalSwitchRow checked={uploadExtractZip} onCheckedChange={onUploadExtractZipChange} label={t("createWorkspace.upload.extractZip")} className="shrink-0" />
      </div>
    </div>
  )
}
