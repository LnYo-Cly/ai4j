import { AlertTriangle, Globe, Loader2, Lock, RefreshCw } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import { cn } from "@/lib/utils"
import type { CreateDatasetInput, KnowledgeProgressEvent } from "@/types/knowledge"

export function ConnectRemoteModal({
  open,
  onOpenChange,
  onSubmit,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  onSubmit: (input: CreateDatasetInput) => Promise<void>
}) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [name, setName] = useState("")
  const [endpointUrl, setEndpointUrl] = useState("")
  const [remoteDataset, setRemoteDataset] = useState("")
  const [authEnvVar, setAuthEnvVar] = useState("")
  const [bearerToken, setBearerToken] = useState("")
  const [readOnly, setReadOnly] = useState(true)
  const [submitting, setSubmitting] = useState(false)

  useEffect(() => {
    if (open) {
      setName("")
      setEndpointUrl("")
      setRemoteDataset("")
      setAuthEnvVar("")
      setBearerToken("")
      setReadOnly(true)
    }
  }, [open])

  const handleConfirm = async () => {
    if (!name.trim() || !endpointUrl.trim() || submitting) return
    setSubmitting(true)
    try {
      await onSubmit({
        name: name.trim(),
        scope: "REMOTE",
        sourceType: "REMOTE",
        readOnly,
        remote: {
          endpointUrl: endpointUrl.trim(),
          remoteDataset: remoteDataset.trim() || undefined,
          authEnvVar: authEnvVar.trim() || undefined,
          readOnly,
        },
        remoteBearerToken: bearerToken.trim() || undefined,
      })
      onOpenChange(false)
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <Globe className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledge.modals.remoteTitle")}</span>
          </DialogTitle>
        </DialogHeader>

        <div className="mt-3 space-y-3">
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.nameLabel")}
            </label>
            <Input
              autoFocus
              value={name}
              onChange={(e) => setName(e.target.value)}
              {...ime.compositionProps}
              placeholder={t("knowledge.modals.namePlaceholder")}
            />
          </div>
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.remoteEndpointLabel")}
            </label>
            <Input
              value={endpointUrl}
              onChange={(e) => setEndpointUrl(e.target.value)}
              {...ime.compositionProps}
              placeholder={t("knowledge.modals.remoteEndpointPlaceholder")}
              className="font-mono text-[12px]"
            />
          </div>
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledge.modals.remoteDatasetLabel")}
            </label>
            <Input
              value={remoteDataset}
              onChange={(e) => setRemoteDataset(e.target.value)}
              {...ime.compositionProps}
              placeholder={t("knowledge.modals.remoteDatasetPlaceholder")}
              className="font-mono text-[12px]"
            />
          </div>
          <div className="grid grid-cols-2 gap-2.5">
            <div>
              <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
                {t("knowledge.modals.remoteAuthEnvLabel")}
              </label>
              <Input
                value={authEnvVar}
                onChange={(e) => setAuthEnvVar(e.target.value)}
                {...ime.compositionProps}
                placeholder={t("knowledge.modals.remoteAuthEnvPlaceholder")}
                className="font-mono text-[12px]"
              />
            </div>
            <div>
              <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
                {t("knowledge.modals.remoteBearerLabel")}
              </label>
              <Input
                type="password"
                value={bearerToken}
                onChange={(e) => setBearerToken(e.target.value)}
                {...ime.compositionProps}
                placeholder={t("knowledge.modals.remoteBearerPlaceholder")}
                className="font-mono text-[12px]"
              />
            </div>
          </div>

          <label className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
            <span className="inline-flex items-center gap-1.5">
              <Lock className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
              {t("knowledge.modals.remoteReadOnlyLabel")}
            </span>
            <Switch checked={readOnly} onCheckedChange={setReadOnly} />
          </label>
        </div>

        <DialogFooter className="mt-5">
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={!name.trim() || !endpointUrl.trim() || submitting}
            onClick={() => void handleConfirm()}
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{t("common.confirm")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function ConfirmDeleteDialog({
  open,
  title,
  description,
  busy,
  onOpenChange,
  onConfirm,
}: {
  open: boolean
  title: string
  description: string
  busy?: boolean
  onOpenChange: (open: boolean) => void
  onConfirm: () => Promise<void>
}) {
  const { t } = useTranslation()
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2 text-[var(--ai4j-danger)]">
            <AlertTriangle className="h-4 w-4" />
            <span>{title}</span>
          </DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        <DialogFooter className="mt-5">
          <Button variant="ghost" size="sm" disabled={busy} onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button variant="destructive" size="sm" disabled={busy} onClick={() => void onConfirm()}>
            {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{t("common.delete")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function ConfirmReindexDialog({
  open,
  documentCount,
  running,
  progress,
  onOpenChange,
  onConfirm,
  onCancelStream,
}: {
  open: boolean
  documentCount: number
  running: boolean
  progress: KnowledgeProgressEvent | null
  onOpenChange: (open: boolean) => void
  onConfirm: () => Promise<void>
  onCancelStream: () => void
}) {
  const { t } = useTranslation()
  const pct =
    progress && progress.total > 0
      ? Math.min(100, Math.round((progress.current / progress.total) * 100))
      : running
        ? 15
        : 0

  return (
    <Dialog open={open} onOpenChange={(next) => !running && onOpenChange(next)}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <RefreshCw className={cn("h-4 w-4 text-[var(--ai4j-warning)]", running && "animate-spin")} />
            <span>{t("knowledge.modals.reindexTitle")}</span>
          </DialogTitle>
          <DialogDescription>
            {t("knowledge.modals.reindexDesc", { count: documentCount })}
          </DialogDescription>
        </DialogHeader>

        {running && (
          <div className="mt-4 space-y-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
              <span>
                {t("knowledge.modals.reindexProgress", {
                  current: progress?.current ?? 0,
                  total: progress?.total ?? documentCount,
                  stage: progress?.stage || "preparing",
                })}
              </span>
              <span className="font-mono">{pct}%</span>
            </div>
            <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ai4j-surface-3)]">
              <div
                className="h-full rounded-full bg-[var(--ai4j-accent)] transition-all duration-200"
                style={{ width: `${pct}%` }}
              />
            </div>
            {progress?.currentItem && (
              <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                {progress.currentItem}
              </div>
            )}
          </div>
        )}

        <DialogFooter className="mt-5">
          {running ? (
            <Button variant="destructive" size="sm" onClick={onCancelStream}>
              {t("knowledge.actions.cancelReindex")}
            </Button>
          ) : (
            <>
              <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
                {t("common.cancel")}
              </Button>
              <Button variant="primary" size="sm" onClick={() => void onConfirm()}>
                {t("knowledge.actions.confirmReindex")}
              </Button>
            </>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
