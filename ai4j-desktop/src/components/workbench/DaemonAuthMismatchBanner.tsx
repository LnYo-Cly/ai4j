import { AlertTriangle, KeyRound, Loader2, RefreshCw } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { hasTauriIpc } from "@/api/hostLifecycleClient"
import { Button } from "@/components/ui/button"
import type { DaemonAuthMismatchInfo } from "@/hooks/useDaemonConnection"
import { getHostLifecycleCopy } from "@/i18n/hostLifecycleLocales"

export interface DaemonAuthMismatchBannerProps {
  authMismatch: DaemonAuthMismatchInfo | null
  isLocalTarget?: boolean
  onRecoverTokenHandshake: (manualToken?: string) => Promise<void>
}

export function DaemonAuthMismatchBanner({
  authMismatch,
  isLocalTarget = true,
  onRecoverTokenHandshake,
}: DaemonAuthMismatchBannerProps) {
  const { i18n } = useTranslation()
  const activeLocale = i18n.language?.toLowerCase().startsWith("en") ? "en" : "zh-CN"
  const copy = getHostLifecycleCopy(activeLocale)
  const [busy, setBusy] = useState(false)
  const [manualOpen, setManualOpen] = useState(false)
  const [manualToken, setManualToken] = useState("")

  if (!authMismatch) return null

  const canAutoHandshake = hasTauriIpc() && isLocalTarget
  const runRecover = async (token?: string) => {
    if (busy) return
    setBusy(true)
    try {
      await onRecoverTokenHandshake(token)
      setManualToken("")
      setManualOpen(false)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div
      role="alert"
      data-testid="daemon-auth-mismatch-banner"
      className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-xs text-[var(--ai4j-danger)] sm:px-5"
    >
      <div className="flex min-w-0 flex-1 items-center gap-2">
        <AlertTriangle className="h-4 w-4 shrink-0" />
        <span className="min-w-0 truncate font-medium">{copy.authMismatchTitle}</span>
      </div>

      <div className="flex shrink-0 flex-wrap items-center gap-1.5">
        {manualOpen || !canAutoHandshake ? (
          <form
            className="flex items-center gap-1.5"
            onSubmit={(e) => {
              e.preventDefault()
              if (manualToken.trim()) void runRecover(manualToken.trim())
            }}
          >
            <input
              type="password"
              data-testid="daemon-auth-manual-token-input"
              value={manualToken}
              onChange={(e) => setManualToken(e.target.value)}
              placeholder={activeLocale === "en" ? "Bearer token" : "输入访问令牌"}
              className="h-7 w-44 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-surface-0)] px-2 font-mono text-xs text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
            />
            <Button
              type="submit"
              size="sm"
              variant="outline"
              data-testid="daemon-auth-rehandshake-btn"
              disabled={busy || !manualToken.trim()}
            >
              {busy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <KeyRound className="h-3.5 w-3.5" />}
              <span>{copy.authMismatchAction}</span>
            </Button>
          </form>
        ) : (
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-testid="daemon-auth-rehandshake-btn"
            disabled={busy}
            onClick={() => void runRecover()}
          >
            {busy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}
            <span>{copy.authMismatchAction}</span>
          </Button>
        )}
        {canAutoHandshake && (
          <button
            type="button"
            onClick={() => setManualOpen((v) => !v)}
            className="cursor-pointer rounded-md px-1.5 py-1 text-xs underline-offset-2 hover:underline"
          >
            {manualOpen
              ? (activeLocale === "en" ? "Auto" : "自动同步")
              : (activeLocale === "en" ? "Manual token" : "手动令牌")}
          </button>
        )}
      </div>
    </div>
  )
}
