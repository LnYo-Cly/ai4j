import { ArrowUp, Check, Folder, HardDrive, Loader2 } from "lucide-react"
import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import type { FsBrowseResult } from "@/types"

export interface KnowledgeRemoteFolderBrowserProps {
  initialPath?: string
  browseDirectory: (path?: string) => Promise<FsBrowseResult>
  onSelectPath: (path: string) => void
  onClose: () => void
}

export function KnowledgeRemoteFolderBrowser({
  initialPath,
  browseDirectory,
  onSelectPath,
  onClose,
}: KnowledgeRemoteFolderBrowserProps) {
  const { t } = useTranslation()
  const [data, setData] = useState<FsBrowseResult | null>(null)
  const [loading, setLoading] = useState(true)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  const loadDir = useCallback(
    async (target?: string) => {
      setLoading(true)
      setErrorMsg(null)
      try {
        const res = await browseDirectory(target?.trim() || undefined)
        setData(res)
      } catch (err) {
        setErrorMsg(err instanceof Error ? err.message : String(err))
      } finally {
        setLoading(false)
      }
    },
    [browseDirectory],
  )

  useEffect(() => {
    void loadDir(initialPath)
  }, [initialPath, loadDir])

  return (
    <div
      data-testid="kb-remote-folder-browser"
      className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5 space-y-2"
    >
      <div className="flex items-center justify-between gap-2">
        <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledge.modals.folderBrowserTitle")}
        </span>
        <div className="flex items-center gap-1">
          <Button
            variant="ghost"
            size="sm"
            disabled={!data?.parentPath || loading}
            aria-label={t("knowledge.modals.folderBrowserUp")}
            title={t("knowledge.modals.folderBrowserUp")}
            onClick={() => data?.parentPath && void loadDir(data.parentPath)}
          >
            <ArrowUp className="h-3.5 w-3.5" />
          </Button>
          <Button variant="ghost" size="sm" onClick={onClose}>
            {t("common.close")}
          </Button>
        </div>
      </div>

      {data?.currentPath && (
        <div
          data-testid="kb-folder-browser-current"
          className="truncate rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 font-mono text-[11px] text-[var(--ai4j-text-secondary)]"
        >
          {data.currentPath}
        </div>
      )}

      {((data?.shortcuts?.length ?? 0) > 0 || (data?.roots?.length ?? 0) > 0) && (
        <div className="flex flex-wrap gap-1">
          {(data?.shortcuts || []).map((sc) => (
            <button
              key={sc.path}
              type="button"
              onClick={() => void loadDir(sc.path)}
              className="inline-flex items-center gap-1 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 text-[10.5px] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-accent)] cursor-pointer"
            >
              <Folder className="h-3 w-3" />
              <span>{sc.label}</span>
            </button>
          ))}
          {(data?.roots || []).map((root) => (
            <button
              key={root}
              type="button"
              onClick={() => void loadDir(root)}
              className="inline-flex items-center gap-1 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-accent)] cursor-pointer"
            >
              <HardDrive className="h-3 w-3" />
              <span>{root}</span>
            </button>
          ))}
        </div>
      )}

      {errorMsg && (
        <div
          role="alert"
          className="rounded-lg border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[11px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      <div className="max-h-40 overflow-y-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-1 space-y-0.5">
        {loading ? (
          <div className="flex items-center justify-center gap-1.5 py-6 text-[11.5px] text-[var(--ai4j-text-muted)]">
            <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />
            <span>{t("common.loading")}</span>
          </div>
        ) : (data?.directories?.length ?? 0) === 0 ? (
          <div className="py-5 text-center text-[11.5px] text-[var(--ai4j-text-muted)]">
            {t("knowledge.modals.folderBrowserEmpty")}
          </div>
        ) : (
          (data?.directories || []).map((dir) => (
            <button
              key={dir.path}
              type="button"
              data-testid={`kb-folder-entry-${dir.name}`}
              onClick={() => void loadDir(dir.path)}
              className="flex w-full items-center gap-2 rounded-md px-2 py-1 text-left text-[12px] text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
            >
              <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="truncate">{dir.name}</span>
            </button>
          ))
        )}
      </div>

      <div className="flex justify-end">
        <Button
          variant="primary"
          size="sm"
          data-testid="kb-folder-browser-select-btn"
          disabled={!data?.currentPath || loading}
          onClick={() => {
            if (data?.currentPath) {
              onSelectPath(data.currentPath)
              onClose()
            }
          }}
        >
          <Check className="h-3.5 w-3.5" />
          <span>{t("knowledge.modals.folderBrowserSelect")}</span>
        </Button>
      </div>
    </div>
  )
}
