import { CheckCircle2, Loader2, Plus, RefreshCw, Trash2, XCircle } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import {
  fetchNetworkProxyStatus,
  normalizeNetworkProxyConfig,
  testNetworkProxy,
  type GlobalProxyMode,
  type NetworkProxyConfig,
  type NetworkProxyStatusSnapshot,
  type NetworkProxyTestResult,
  type SavedProxyEntry,
  type ScopeProxyMode,
} from "@/api/networkProxyApi"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { AppLocale } from "@/i18n"
import { cn } from "@/lib/utils"
import type { SettingsSnapshot } from "@/types"

interface NetworkProxySettingsPanelProps {
  client: DesktopDaemonClient
  connected: boolean
  settings: SettingsSnapshot | null
  activeLocale: AppLocale
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onToast?: (message: string) => void
}

export function formatSystemProxyLabel(args: {
  status: NetworkProxyStatusSnapshot | null
  statusError: string | null
  refreshing: boolean
  connected: boolean
  isEn: boolean
}): string {
  const { status, statusError, refreshing, connected, isEn } = args
  if (status?.detectedSystemProxy) return isEn ? `Following system proxy: ${status.detectedSystemProxy}` : `跟随系统代理: ${status.detectedSystemProxy}`
  if (status) return isEn ? "Following system proxy: none detected (direct)" : "跟随系统代理: 当前未检测到系统代理（直连）"
  if (statusError) return isEn ? "Following system proxy: detection failed (click refresh to retry)" : "跟随系统代理: 系统代理探测失败（点击刷新重试）"
  if (connected && refreshing) return isEn ? "Following system proxy: detecting..." : "跟随系统代理: 正在检测系统代理…"
  return isEn ? "Following system proxy: waiting for daemon..." : "跟随系统代理: 等待检测系统代理…"
}

const CARD_CLS = "divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
const INPUT_CLS = "h-8 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] focus:ring-[var(--ai4j-accent)]"

export function NetworkProxySettingsPanel({
  client,
  connected,
  settings,
  activeLocale,
  onUpdateSection,
  onToast,
}: NetworkProxySettingsPanelProps) {
  const isEn = activeLocale === "en"
  const L = (en: string, zh: string) => (isEn ? en : zh)
  const config: NetworkProxyConfig = useMemo(() => normalizeNetworkProxyConfig(settings?.values?.network), [settings?.values?.network])
  const [status, setStatus] = useState<NetworkProxyStatusSnapshot | null>(null)
  const [statusError, setStatusError] = useState<string | null>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [saving, setSaving] = useState(false)
  const [testingKey, setTestingKey] = useState<string | null>(null)
  const [testResult, setTestResult] = useState<NetworkProxyTestResult | null>(null)
  const [addingOpen, setAddingOpen] = useState(false)
  const [draft, setDraft] = useState<{ name: string; protocol: "http" | "socks5"; address: string }>({ name: "", protocol: "http", address: "127.0.0.1:7890" })
  const [draftNoProxy, setDraftNoProxy] = useState(config.noProxy)

  useEffect(() => { setDraftNoProxy(config.noProxy) }, [config.noProxy])

  const loadStatus = useCallback(async () => {
    if (!connected) return
    setRefreshing(true)
    try {
      setStatus(await fetchNetworkProxyStatus(client.getTarget().baseUrl, client.getAuthToken()))
      setStatusError(null)
    } catch (err) {
      setStatusError(err instanceof Error ? err.message : String(err))
    } finally {
      setRefreshing(false)
    }
  }, [client, connected])

  useEffect(() => { void loadStatus() }, [loadStatus, settings?.revision])
  useEffect(() => {
    if (!connected || typeof window === "undefined") return
    const onFocus = () => { void loadStatus() }
    window.addEventListener("focus", onFocus)
    return () => window.removeEventListener("focus", onFocus)
  }, [connected, loadStatus])

  const patchNetwork = async (patch: Partial<NetworkProxyConfig>) => {
    setSaving(true)
    try {
      await onUpdateSection("network", patch as Record<string, unknown>)
      void loadStatus()
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  const runProxyTest = async (key: string, payload: { mode?: string; proxyUrl?: string }) => {
    if (!connected) return
    setTestingKey(key)
    setTestResult(null)
    try {
      setTestResult(await testNetworkProxy(client.getTarget().baseUrl, payload, client.getAuthToken()))
    } catch (err) {
      setTestResult({ ok: false, message: err instanceof Error ? err.message : String(err) })
    } finally {
      setTestingKey(null)
      if (key === "global" || config.mode === "auto") void loadStatus()
    }
  }

  const handleAddProxy = async () => {
    const addr = draft.address.trim()
    if (!addr) return
    const normalizedUrl = addr.includes("://") ? addr : `${draft.protocol}://${addr}`
    const name = draft.name.trim() || normalizedUrl
    const entry: SavedProxyEntry = { id: `proxy-${Date.now().toString(36)}`, name, url: normalizedUrl }
    await patchNetwork({
      savedProxies: [...config.savedProxies, entry],
      ...(config.mode === "custom" && !config.customProxyId ? { customProxyId: entry.id } : {}),
    })
    setDraft({ name: "", protocol: "http", address: "127.0.0.1:7890" })
    setAddingOpen(false)
    onToast?.(L(`Added proxy ${name}`, `已添加代理：${name}`))
  }

  const handleDeleteProxy = async (id: string) => {
    const nextList = config.savedProxies.filter((p) => p.id !== id)
    const fallbackId = nextList[0]?.id ?? ""
    await patchNetwork({
      savedProxies: nextList,
      ...(config.customProxyId === id ? { customProxyId: fallbackId } : {}),
      ...(config.pluginDownloadProxyId === id ? { pluginDownloadProxyId: fallbackId } : {}),
      ...(config.appUpdateProxyId === id ? { appUpdateProxyId: fallbackId } : {}),
    })
  }

  const systemProxyLabel = formatSystemProxyLabel({ status, statusError, refreshing, connected, isEn })
  const activeCustomProxyUrl = config.savedProxies.find((p) => p.id === config.customProxyId)?.url || config.customProxyUrl || config.savedProxies[0]?.url || ""
  const scopeOptions = [
    { value: "inherit" as const, label: L("Same as above", "同上") },
    { value: "direct" as const, label: L("Direct", "直连") },
    { value: "custom" as const, label: L("Custom", "自定义") },
  ]

  const renderCustomSelect = (selectedId: string, onChangeId: (id: string) => void) =>
    config.savedProxies.length === 0 ? (
      <div className="mt-2 text-[11.5px] text-[var(--ai4j-text-muted)]">{L("Add a saved proxy below to select it here.", "请先在下方代理列表点击「添加代理」。")}</div>
    ) : (
      <div className="mt-2">
        <select value={selectedId || config.savedProxies[0]?.id || ""} disabled={saving} onChange={(e) => onChangeId(e.target.value)} className={cn(INPUT_CLS, "font-mono")}>
          {config.savedProxies.map((p) => (
            <option key={p.id} value={p.id}>{p.name === p.url ? p.url : `${p.name} (${p.url})`}</option>
          ))}
        </select>
      </div>
    )

  const scopes: Array<{ label: string; mode: ScopeProxyMode; proxyId: string; modeKey: "pluginDownloadMode" | "appUpdateMode"; proxyKey: "pluginDownloadProxyId" | "appUpdateProxyId" }> = [
    { label: L("Plugin Downloads", "插件下载"), mode: config.pluginDownloadMode, proxyId: config.pluginDownloadProxyId, modeKey: "pluginDownloadMode", proxyKey: "pluginDownloadProxyId" },
    { label: L("App Updates", "应用更新"), mode: config.appUpdateMode, proxyId: config.appUpdateProxyId, modeKey: "appUpdateMode", proxyKey: "appUpdateProxyId" },
  ]

  return (
    <div className="mx-auto max-w-2xl space-y-5">
      <div>
        <h2 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{L("Network & Proxy", "网络与代理")}</h2>
        <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-dim)]">
          {L("Automatically tracks OS proxy toggles and evicts stale connections on retry. Configure independent policies for plugins and updates.", "自动跟随系统代理变化，关闭/切换代理后重试将自动刷新网络环境与连接池；支持为插件下载与应用更新独立指定策略。")}
        </p>
      </div>

      <div className={CARD_CLS}>
        <div className="px-[var(--ai4j-panel-px)] py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="min-w-[180px] flex-1">
              <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{L("Proxy", "代理")}</div>
              <div className="mt-0.5 flex items-center gap-1.5 text-[12px] text-[var(--ai4j-text-muted)]">
                <span data-testid="network-proxy-system-status" className="font-mono text-[11.5px]">
                  {config.mode === "auto"
                    ? systemProxyLabel
                    : config.mode === "off"
                      ? L("Direct connection (proxy disabled)", "已关闭代理（直连）")
                      : activeCustomProxyUrl
                        ? L(`Custom proxy: ${activeCustomProxyUrl}`, `自定义代理: ${activeCustomProxyUrl}`)
                        : L("Custom proxy (not selected)", "自定义代理（未选择）")}
                </span>
                {config.mode === "auto" && (
                  <button type="button" data-testid="network-proxy-refresh-btn" disabled={refreshing || !connected} onClick={() => void loadStatus()} title={L("Re-detect system proxy", "重新探测系统代理")} className="rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
                    <RefreshCw className={cn("h-3 w-3", refreshing && "animate-spin")} />
                  </button>
                )}
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-2.5">
              <button type="button" data-testid="network-proxy-test-btn" disabled={!connected || testingKey !== null} onClick={() => void runProxyTest("global", { mode: config.mode, proxyUrl: config.mode === "custom" ? activeCustomProxyUrl : undefined })} className="inline-flex h-7 items-center gap-1 rounded-lg px-2.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-45 cursor-pointer">
                {testingKey === "global" && <Loader2 className="h-3 w-3 animate-spin" />}
                <span>{L("Test", "测试")}</span>
              </button>
              <SegmentedControl<GlobalProxyMode> size="sm" disabled={saving} value={config.mode} onValueChange={(mode) => void patchNetwork({ mode })} options={[{ value: "auto", label: L("Auto", "自动") }, { value: "off", label: L("Off", "关闭") }, { value: "custom", label: L("Custom", "自定义") }]} />
            </div>
          </div>
          {config.mode === "custom" && renderCustomSelect(config.customProxyId, (customProxyId) => void patchNetwork({ customProxyId }))}
          {testResult && (
            <div data-testid="network-proxy-test-result" className={cn("mt-2.5 flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[11.5px]", testResult.ok ? "bg-emerald-500/10 text-emerald-700 dark:text-emerald-300" : "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]")}>
              {testResult.ok ? <CheckCircle2 className="h-3.5 w-3.5 shrink-0" /> : <XCircle className="h-3.5 w-3.5 shrink-0" />}
              <span className="truncate font-mono">{testResult.message}{testResult.effectiveProxy ? ` · ${testResult.effectiveProxy}` : ""}</span>
            </div>
          )}
        </div>

        {scopes.map((sc) => (
          <div key={sc.modeKey} className="px-[var(--ai4j-panel-px)] py-3.5">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{sc.label}</div>
              <SegmentedControl<ScopeProxyMode> size="sm" disabled={saving} value={sc.mode} onValueChange={(next) => void patchNetwork({ [sc.modeKey]: next })} options={scopeOptions} />
            </div>
            {sc.mode === "custom" && renderCustomSelect(sc.proxyId, (id) => void patchNetwork({ [sc.proxyKey]: id }))}
          </div>
        ))}

        <div className="flex flex-wrap items-center justify-between gap-3 px-[var(--ai4j-panel-px)] py-3">
          <div className="min-w-[160px] flex-1">
            <div className="text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">{L("Bypass Hosts (NO_PROXY)", "直连白名单 (NO_PROXY)")}</div>
            <div className="text-[11px] text-[var(--ai4j-text-dim)]">{L("Comma-separated domains/IPs that always connect directly", "逗号分隔，本地服务与内网地址始终直连")}</div>
          </div>
          <input
            type="text"
            value={draftNoProxy}
            onChange={(e) => setDraftNoProxy(e.target.value)}
            onBlur={() => { if (draftNoProxy !== config.noProxy) void patchNetwork({ noProxy: draftNoProxy }) }}
            onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); e.currentTarget.blur() } }}
            className={cn(INPUT_CLS, "w-60 font-mono text-[11.5px]")}
          />
        </div>
      </div>

      <div className="space-y-2">
        <div className="px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">{L("Saved Proxies", "代理")}</div>
        <div className={CARD_CLS}>
          {config.savedProxies.map((entry) => (
            <div key={entry.id} className="flex flex-wrap items-center justify-between gap-3 px-[var(--ai4j-panel-px)] py-3">
              <div className="min-w-0 flex-1">
                <div className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{entry.name}</div>
                <div className="truncate font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{entry.url}</div>
              </div>
              <div className="flex shrink-0 items-center gap-1.5">
                <button type="button" disabled={!connected || testingKey !== null} onClick={() => void runProxyTest(entry.id, { proxyUrl: entry.url })} className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer">
                  {testingKey === entry.id && <Loader2 className="h-3 w-3 animate-spin" />}
                  <span>{L("Test", "测试")}</span>
                </button>
                <button type="button" disabled={saving} onClick={() => void handleDeleteProxy(entry.id)} title={L("Remove proxy", "删除代理")} className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] cursor-pointer">
                  <Trash2 className="h-3.5 w-3.5" />
                </button>
              </div>
            </div>
          ))}

          {addingOpen ? (
            <div className="space-y-2.5 px-[var(--ai4j-panel-px)] py-3.5">
              <div className="flex flex-wrap items-center gap-2">
                <select value={draft.protocol} onChange={(e) => setDraft((p) => ({ ...p, protocol: e.target.value as "http" | "socks5" }))} className={INPUT_CLS}>
                  <option value="http">HTTP</option>
                  <option value="socks5">SOCKS5</option>
                </select>
                <input type="text" value={draft.name} onChange={(e) => setDraft((p) => ({ ...p, name: e.target.value }))} placeholder={L("Label (e.g. Clash)", "名称（如 Clash）")} className={cn(INPUT_CLS, "w-36")} />
                <input type="text" value={draft.address} onChange={(e) => setDraft((p) => ({ ...p, address: e.target.value }))} placeholder="127.0.0.1:7890" className={cn(INPUT_CLS, "min-w-[180px] flex-1 font-mono")} />
              </div>
              <div className="flex items-center justify-end gap-2">
                <button type="button" onClick={() => setAddingOpen(false)} className="h-7 rounded-lg px-2.5 text-[12px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer">{L("Cancel", "取消")}</button>
                <button type="button" disabled={saving || !draft.address.trim()} onClick={() => void handleAddProxy()} className="h-7 rounded-lg bg-[var(--ai4j-accent)] px-3 text-[12px] font-medium text-[var(--ai4j-accent-fg)] disabled:opacity-45 cursor-pointer">{L("Save", "保存")}</button>
              </div>
            </div>
          ) : (
            <div className="flex items-center justify-between px-[var(--ai4j-panel-px)] py-3">
              <span className="text-[12px] text-[var(--ai4j-text-dim)]">
                {config.savedProxies.length === 0 ? L("No custom proxies saved yet", "暂未添加自定义代理") : L(`${config.savedProxies.length} saved proxy(ies)`, `已保存 ${config.savedProxies.length} 个代理`)}
              </span>
              <button type="button" onClick={() => setAddingOpen(true)} className="inline-flex items-center gap-1 rounded-lg px-2.5 py-1 text-[12px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
                <Plus className="h-3.5 w-3.5" />
                <span>{L("Add Proxy", "添加代理")}</span>
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
