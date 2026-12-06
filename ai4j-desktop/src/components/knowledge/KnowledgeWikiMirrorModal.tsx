import { CheckCircle2, FolderSync, Loader2, ShieldCheck } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { KnowledgeRemoteFolderBrowser } from "@/components/knowledge/KnowledgeRemoteFolderBrowser"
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
import { canUseNativeFolderPicker, pickNativeFolder } from "@/lib/nativeDialog"
import type { DatasetView } from "@/types/knowledge"
import type { WikiMirrorSyncResponse } from "@/types/knowledgeV3"

export interface KnowledgeWikiMirrorModalProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  dataset: DatasetView
  kbClient: KnowledgeApiClient
  kbV3Client: KnowledgeV3ApiClient
  isLocalTarget: boolean
  onSynced: (res: WikiMirrorSyncResponse) => Promise<void>
  onRefreshDatasets: () => Promise<void>
  onToast: (msg: string) => void
}

export function KnowledgeWikiMirrorModal({
  open,
  onOpenChange,
  dataset,
  kbClient,
  kbV3Client,
  isLocalTarget,
  onSynced,
  onRefreshDatasets,
  onToast,
}: KnowledgeWikiMirrorModalProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [mirrorDir, setMirrorDir] = useState(dataset.wikiMirrorDir || "")
  const [autoCompile, setAutoCompile] = useState(Boolean(dataset.autoCompileWikiOnSync))
  const [saving, setSaving] = useState(false)
  const [syncing, setSyncing] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [result, setResult] = useState<WikiMirrorSyncResponse | null>(null)
  const [browserOpen, setBrowserOpen] = useState(false)
  const canPickNative = canUseNativeFolderPicker({ isLocalTarget })
  const canBrowseDaemon = typeof kbClient.browseDirectory === "function"
  const latestMirrorDefaultsRef = useRef({
    wikiMirrorDir: dataset.wikiMirrorDir || "",
    autoCompileWikiOnSync: Boolean(dataset.autoCompileWikiOnSync),
  })
  latestMirrorDefaultsRef.current = {
    wikiMirrorDir: dataset.wikiMirrorDir || "",
    autoCompileWikiOnSync: Boolean(dataset.autoCompileWikiOnSync),
  }

  useEffect(() => {
    if (open) {
      setMirrorDir(latestMirrorDefaultsRef.current.wikiMirrorDir)
      setAutoCompile(latestMirrorDefaultsRef.current.autoCompileWikiOnSync)
      setErrorMsg(null)
      setResult(null)
      setBrowserOpen(false)
    }
  }, [open, dataset.id])

  const handleBrowse = async () => {
    if (canPickNative) {
      try {
        const picked = await pickNativeFolder({ title: t("knowledgeV3.mirror.title") })
        if (picked) {
          setMirrorDir(picked)
          setErrorMsg(null)
          return
        }
      } catch {
        // fallback to daemon directory browser
      }
    }
    if (canBrowseDaemon) {
      setBrowserOpen((v) => !v)
    }
  }

  const handleSaveSettingsOnly = async () => {
    if (saving || syncing) return
    setSaving(true)
    setErrorMsg(null)
    try {
      await kbClient.updateDataset(dataset.id, {
        wikiMirrorDir: mirrorDir.trim(),
        autoCompileWikiOnSync: autoCompile,
      })
      await onRefreshDatasets()
      onToast(t("knowledgeV3.mirror.savedToast"))
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  const handleSyncNow = async () => {
    const cleanDir = mirrorDir.trim()
    if (!cleanDir || syncing || saving) return
    setSyncing(true)
    setErrorMsg(null)
    setResult(null)
    try {
      if (Boolean(dataset.autoCompileWikiOnSync) !== autoCompile) {
        await kbClient.updateDataset(dataset.id, {
          autoCompileWikiOnSync: autoCompile,
        })
      }
      const res = await kbV3Client.syncWikiMirror(dataset.id, { wikiMirrorDir: cleanDir })
      setResult(res)
      await onRefreshDatasets()
      await onSynced(res)
      onToast(
        t("knowledgeV3.mirror.syncedToast", {
          pulled: res.pulledHumanEdits.length,
          pushed: res.pushedPages.length,
        }),
      )
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSyncing(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-lg" data-testid="kb-wiki-mirror-modal">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <FolderSync className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV3.mirror.title")}</span>
          </DialogTitle>
          <DialogDescription>{t("knowledgeV3.mirror.subtitle")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 space-y-3.5">
          <div>
            <label className="mb-1 block text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledgeV3.mirror.dirLabel")}
            </label>
            <div className="flex items-center gap-2">
              <Input
                value={mirrorDir}
                onChange={(e) => {
                  setMirrorDir(e.target.value)
                  setErrorMsg(null)
                }}
                {...ime.compositionProps}
                placeholder={t("knowledgeV3.mirror.dirPlaceholder")}
                className="font-mono text-[12px]"
                data-testid="kb-wiki-mirror-dir-input"
              />
              {(canPickNative || canBrowseDaemon) && (
                <Button
                  variant="secondary"
                  size="sm"
                  data-testid="kb-wiki-mirror-browse-btn"
                  onClick={() => void handleBrowse()}
                >
                  {t("knowledgeV3.mirror.browseBtn")}
                </Button>
              )}
            </div>
            {browserOpen && canBrowseDaemon && (
              <div className="mt-2">
                <KnowledgeRemoteFolderBrowser
                  initialPath={mirrorDir}
                  browseDirectory={(p) => kbClient.browseDirectory(p)}
                  onSelectPath={(picked) => {
                    setMirrorDir(picked)
                    setErrorMsg(null)
                  }}
                  onClose={() => setBrowserOpen(false)}
                />
              </div>
            )}
          </div>

          <label className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
            <span>{t("knowledgeV3.mirror.autoCompileLabel")}</span>
            <Switch checked={autoCompile} onCheckedChange={setAutoCompile} />
          </label>

          <div className="flex items-start gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
            <ShieldCheck className="mt-0.5 h-4 w-4 shrink-0 text-[var(--ai4j-success)]" />
            <span>{t("knowledgeV3.mirror.sentinelNotice")}</span>
          </div>

          {errorMsg && (
            <div
              role="alert"
              data-testid="kb-wiki-mirror-error"
              className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
            >
              {errorMsg}
            </div>
          )}

          {result && (
            <div
              data-testid="kb-wiki-mirror-result"
              className="rounded-xl border border-[var(--ai4j-success)] bg-[var(--ai4j-surface-1)] p-3 space-y-1.5 text-[12px]"
            >
              <div className="flex items-center gap-1.5 font-semibold text-[var(--ai4j-success)]">
                <CheckCircle2 className="h-4 w-4 shrink-0" />
                <span>{t("knowledgeV3.mirror.resultTitle", { rev: result.wikiRevision })}</span>
              </div>
              <div className="flex flex-wrap gap-3 text-[11.5px] text-[var(--ai4j-text-secondary)]">
                <span>
                  {t("knowledgeV3.mirror.resultPulled", { count: result.pulledHumanEdits.length })}
                </span>
                <span>
                  {t("knowledgeV3.mirror.resultPushed", { count: result.pushedPages.length })}
                </span>
              </div>
              {result.sentinelPath && (
                <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV3.mirror.resultSentinel", { path: result.sentinelPath })}
                </div>
              )}
            </div>
          )}
        </div>

        <DialogFooter className="mt-5 flex flex-wrap items-center justify-between gap-2">
          <Button
            variant="ghost"
            size="sm"
            disabled={saving || syncing}
            onClick={() => void handleSaveSettingsOnly()}
          >
            {saving && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{t("knowledgeV3.mirror.saveSettingsBtn")}</span>
          </Button>
          <div className="flex items-center gap-2">
            <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
              {t("common.close")}
            </Button>
            <Button
              variant="primary"
              size="sm"
              data-testid="kb-wiki-mirror-sync-submit"
              disabled={!mirrorDir.trim() || syncing || saving}
              onClick={() => void handleSyncNow()}
            >
              {syncing ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <FolderSync className="h-3.5 w-3.5" />
              )}
              <span>
                {syncing ? t("knowledgeV3.mirror.syncingBtn") : t("knowledgeV3.mirror.syncBtn")}
              </span>
            </Button>
          </div>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
