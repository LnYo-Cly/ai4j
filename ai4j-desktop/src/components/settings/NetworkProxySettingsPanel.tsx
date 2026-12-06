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
  if (status?.detectedSystemProxy) {
    return isEn
      ? `Following system proxy: ${status.detectedSystemProxy}`
      : `跟随系统代理: ${status.detectedSystemProxy}`
  }
  if (status) {
    return isEn
      ? "Following system proxy: none detected (direct)"
      : "跟随系统代理: 当前未检测到系统代理（直连）"
  }
  if (statusError) {
    return isEn
      ? "Following system proxy: detection failed (click refresh to retry)"
      : "跟随系统代理: 系统代理探测失败（点击刷新重试）"
  }
  if (connected && refreshing) {
    return isEn
      ? "Following system proxy: detecting..."
      : "跟随系统代理: 正在检测系统代理…"
  }
  return isEn
    ? "Following system proxy: waiting for daemon..."
    : "跟随系统代理: 等待检测系统代理…"
}

export function NetworkProxySettingsPanel({
  client,
  connected,
  settings,
  activeLocale,
  onUpdateSection,
  onToast,
}: NetworkProxySettingsPanelProps) {
  const isEn = activeLocale === "en"
  const config: NetworkProxyConfig = useMemo(
    () => normalizeNetworkProxyConfig(settings?.values?.network),
    [settings?.values?.network],
  )
  const [status, setStatus] = useState<NetworkProxyStatusSnapshot | null>(null)
  const [statusError, setStatusError] = useState<string | null>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [saving, setSaving] = useState(false)
  const [testingKey, setTestingKey] = useState<string | null>(null)
  const [testResult, setTestResult] = useState<NetworkProxyTestResult | null>(null)
  const [addingOpen, setAddingOpen] = useState(false)
  const [draftName, setDraftName] = useState("")
  const [draftProtocol, setDraftProtocol] = useState<"http" | "socks5">("http")
  const [draftAddress, setDraftAddress] = useState("127.0.0.1:7890")
  const [draftNoProxy, setDraftNoProxy] = useState(config.noProxy)

  useEffect(() => {
    setDraftNoProxy(config.noProxy)
  }, [config.noProxy])

  const loadStatus = useCallback(async () => {
    if (!connected) return
    setRefreshing(true)
    try {
      const snap = await fetchNetworkProxyStatus(client.getTarget().baseUrl, client.getAuthToken())
      setStatus(snap)
      setStatusError(null)
    } catch (err) {
      setStatusError(err instanceof Error ? err.message : String(err))
    } finally {
      setRefreshing(false)
    }
  }, [client, connected])

  useEffect(() => {
    void loadStatus()
  }, [loadStatus, settings?.revision])

  useEffect(() => {
    if (!connected || typeof window === "undefined") return
    const handleFocus = () => {
      void loadStatus()
    }
    window.addEventListener("focus", handleFocus)
    return () => window.removeEventListener("focus", handleFocus)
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
      const res = await testNetworkProxy(client.getTarget().baseUrl, payload, client.getAuthToken())
      setTestResult(res)
    } catch (err) {
      setTestResult({
        ok: false,
        message: err instanceof Error ? err.message : String(err),
      })
    } finally {
      setTestingKey(null)
      if (key === "global" || config.mode === "auto") {
        void loadStatus()
      }
    }
  }

  const handleAddProxy = async () => {
    const addr = draftAddress.trim()
    if (!addr) return
    const normalizedUrl = addr.includes("://") ? addr : `${draftProtocol}://${addr}`
    const name = draftName.trim() || normalizedUrl
    const entry: SavedProxyEntry = {
      id: `proxy-${Date.now().toString(36)}`,
      name,
      url: normalizedUrl,
    }
    const nextList = [...config.savedProxies, entry]
    const nextPatch: Partial<NetworkProxyConfig> = {
      savedProxies: nextList,
      ...(config.mode === "custom" && !config.customProxyId ? { customProxyId: entry.id } : {}),
    }
    await patchNetwork(nextPatch)
    setDraftName("")
    setDraftAddress("127.0.0.1:7890")
    setAddingOpen(false)
    onToast?.(isEn ? `Added proxy ${name}` : `已添加代理：${name}`)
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

  const systemProxyLabel = formatSystemProxyLabel({
    status,
    statusError,
    refreshing,
    connected,
    isEn,
  })

  const activeCustomProxyUrl =
    config.savedProxies.find((p) => p.id === config.customProxyId)?.url ||
    config.customProxyUrl ||
    config.savedProxies[0]?.url ||
    ""

  const renderCustomSelect = (
    selectedId: string,
    onChangeId: (nextId: string) => void,
    fallbackText?: string,
  ) => {
    if (config.savedProxies.length === 0) {
      return (
        <div className="mt-2 flex items-center gap-2 text-[11.5px] text-zinc-500 dark:text-zinc-400">
          <span>
            {fallbackText ||
              (isEn
                ? "Add a saved proxy below to select it here."
                : "请先在下方代理列表点击「添加代理」。")}
          </span>
        </div>
      )
    }
    const currentId = selectedId || config.savedProxies[0]?.id || ""
    return (
      <div className="mt-2 flex items-center gap-2">
        <select
          value={currentId}
          disabled={saving}
          onChange={(e) => onChangeId(e.target.value)}
          className="h-8 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 font-mono text-[12px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
        >
          {config.savedProxies.map((p) => (
            <option key={p.id} value={p.id}>
              {p.name === p.url ? p.url : `${p.name} (${p.url})`}
            </option>
          ))}
        </select>
      </div>
    )
  }

  return (
    <div className="mx-auto max-w-2xl space-y-5">
      <div>
        <h2 className="text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
          {isEn ? "Network & Proxy" : "网络与代理"}
        </h2>
        <p className="mt-0.5 text-[12px] text-zinc-400">
          {isEn
            ? "Automatically tracks OS proxy toggles and evicts stale connections on retry. Configure independent policies for plugins and updates."
            : "自动跟随系统代理变化，关闭/切换代理后重试将自动刷新网络环境与连接池；支持为插件下载与应用更新独立指定策略。"}
        </p>
      </div>

      {/* Primary Magpie-style Proxy Policy Card */}
      <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        {/* Global Proxy */}
        <div className="px-[var(--ai4j-panel-px)] py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="min-w-[180px] flex-1">
              <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-900 dark:text-zinc-100">
                {isEn ? "Proxy" : "代理"}
              </div>
              <div className="mt-0.5 flex items-center gap-1.5 text-[12px] text-zinc-500 dark:text-zinc-400">
                <span data-testid="network-proxy-system-status" className="font-mono text-[11.5px]">
                  {config.mode === "auto"
                    ? systemProxyLabel
                    : config.mode === "off"
                      ? isEn
                        ? "Direct connection (proxy disabled)"
                        : "已关闭代理（直连）"
                      : activeCustomProxyUrl
                        ? isEn
                          ? `Custom proxy: ${activeCustomProxyUrl}`
                          : `自定义代理: ${activeCustomProxyUrl}`
                        : isEn
                          ? "Custom proxy (not selected)"
                          : "自定义代理（未选择）"}
                </span>
                {config.mode === "auto" && (
                  <button
                    type="button"
                    data-testid="network-proxy-refresh-btn"
                    disabled={refreshing || !connected}
                    onClick={() => void loadStatus()}
                    title={isEn ? "Re-detect system proxy" : "重新探测系统代理"}
                    className="rounded p-0.5 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                  >
                    <RefreshCw className={cn("h-3 w-3", refreshing && "animate-spin")} />
                  </button>
                )}
              </div>
            </div>

            <div className="flex shrink-0 items-center gap-2.5">
              <button
                type="button"
                data-testid="network-proxy-test-btn"
                disabled={!connected || testingKey !== null}
                onClick={() =>
                  void runProxyTest("global", {
                    mode: config.mode,
                    proxyUrl: config.mode === "custom" ? activeCustomProxyUrl : undefined,
                  })
                }
                className="inline-flex h-7 items-center gap-1 rounded-lg px-2.5 text-[12px] font-medium text-zinc-600 transition-colors hover:bg-zinc-100 hover:text-zinc-900 disabled:opacity-45 dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
              >
                {testingKey === "global" && <Loader2 className="h-3 w-3 animate-spin" />}
                <span>{isEn ? "Test" : "测试"}</span>
              </button>
              <SegmentedControl<GlobalProxyMode>
                size="sm"
                disabled={saving}
                value={config.mode}
                onValueChange={(next) => void patchNetwork({ mode: next })}
                options={[
                  { value: "auto", label: isEn ? "Auto" : "自动" },
                  { value: "off", label: isEn ? "Off" : "关闭" },
                  { value: "custom", label: isEn ? "Custom" : "自定义" },
                ]}
              />
            </div>
          </div>
          {config.mode === "custom" &&
            renderCustomSelect(config.customProxyId, (id) => void patchNetwork({ customProxyId: id }))}

          {testResult && (
            <div
              data-testid="network-proxy-test-result"
              className={cn(
                "mt-2.5 flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[11.5px]",
                testResult.ok
                  ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/12 dark:text-emerald-300"
                  : "bg-rose-50 text-rose-700 dark:bg-rose-500/12 dark:text-rose-300",
              )}
            >
              {testResult.ok ? (
                <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />
              ) : (
                <XCircle className="h-3.5 w-3.5 shrink-0" />
              )}
              <span className="truncate font-mono">
                {testResult.message}
                {testResult.effectiveProxy ? ` · ${testResult.effectiveProxy}` : ""}
              </span>
            </div>
          )}
        </div>

        {/* Plugin Download Scope */}
        <div className="px-[var(--ai4j-panel-px)] py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-900 dark:text-zinc-100">
              {isEn ? "Plugin Downloads" : "插件下载"}
            </div>
            <SegmentedControl<ScopeProxyMode>
              size="sm"
              disabled={saving}
              value={config.pluginDownloadMode}
              onValueChange={(next) => void patchNetwork({ pluginDownloadMode: next })}
              options={[
                { value: "inherit", label: isEn ? "Same as above" : "同上" },
                { value: "direct", label: isEn ? "Direct" : "直连" },
                { value: "custom", label: isEn ? "Custom" : "自定义" },
              ]}
            />
          </div>
          {config.pluginDownloadMode === "custom" &&
            renderCustomSelect(config.pluginDownloadProxyId, (id) =>
              void patchNetwork({ pluginDownloadProxyId: id }),
            )}
        </div>

        {/* App Update Scope */}
        <div className="px-[var(--ai4j-panel-px)] py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-900 dark:text-zinc-100">
              {isEn ? "App Updates" : "应用更新"}
            </div>
            <SegmentedControl<ScopeProxyMode>
              size="sm"
              disabled={saving}
              value={config.appUpdateMode}
              onValueChange={(next) => void patchNetwork({ appUpdateMode: next })}
              options={[
                { value: "inherit", label: isEn ? "Same as above" : "同上" },
                { value: "direct", label: isEn ? "Direct" : "直连" },
                { value: "custom", label: isEn ? "Custom" : "自定义" },
              ]}
            />
          </div>
          {config.appUpdateMode === "custom" &&
            renderCustomSelect(config.appUpdateProxyId, (id) =>
              void patchNetwork({ appUpdateProxyId: id }),
            )}
        </div>

        {/* Bypass / NO_PROXY */}
        <div className="flex flex-wrap items-center justify-between gap-3 px-[var(--ai4j-panel-px)] py-3">
          <div className="min-w-[160px] flex-1">
            <div className="text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
              {isEn ? "Bypass Hosts (NO_PROXY)" : "直连白名单 (NO_PROXY)"}
            </div>
            <div className="text-[11px] text-zinc-400">
              {isEn
                ? "Comma-separated domains/IPs that always connect directly"
                : "逗号分隔，本地服务与内网地址始终直连"}
            </div>
          </div>
          <input
            type="text"
            value={draftNoProxy}
            onChange={(e) => setDraftNoProxy(e.target.value)}
            onBlur={() => {
              if (draftNoProxy !== config.noProxy) {
                void patchNetwork({ noProxy: draftNoProxy })
              }
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter") {
                e.preventDefault()
                e.currentTarget.blur()
              }
            }}
            className="h-8 w-60 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] focus:ring-[var(--ai4j-accent)]"
          />
        </div>
      </div>

      {/* Saved Custom Proxies Card (Magpie bottom section) */}
      <div className="space-y-2">
        <div className="px-1 text-[12px] font-medium text-zinc-500 dark:text-zinc-400">
          {isEn ? "Saved Proxies" : "代理"}
        </div>
        <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
          {config.savedProxies.map((entry) => (
            <div
              key={entry.id}
              className="flex flex-wrap items-center justify-between gap-3 px-[var(--ai4j-panel-px)] py-3"
            >
              <div className="min-w-0 flex-1">
                <div className="truncate text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                  {entry.name}
                </div>
                <div className="truncate font-mono text-[11.5px] text-zinc-400">{entry.url}</div>
              </div>
              <div className="flex shrink-0 items-center gap-1.5">
                <button
                  type="button"
                  disabled={!connected || testingKey !== null}
                  onClick={() => void runProxyTest(entry.id, { proxyUrl: entry.url })}
                  className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] text-zinc-600 hover:bg-zinc-100 hover:text-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  {testingKey === entry.id && <Loader2 className="h-3 w-3 animate-spin" />}
                  <span>{isEn ? "Test" : "测试"}</span>
                </button>
                <button
                  type="button"
                  disabled={saving}
                  onClick={() => void handleDeleteProxy(entry.id)}
                  title={isEn ? "Remove proxy" : "删除代理"}
                  className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-zinc-400 hover:bg-rose-50 hover:text-rose-600 dark:hover:bg-rose-500/12 dark:hover:text-rose-400 cursor-pointer"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                </button>
              </div>
            </div>
          ))}

          {addingOpen ? (
            <div className="space-y-2.5 px-[var(--ai4j-panel-px)] py-3.5">
              <div className="flex flex-wrap items-center gap-2">
                <select
                  value={draftProtocol}
                  onChange={(e) => setDraftProtocol(e.target.value as "http" | "socks5")}
                  className="h-8 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[12px] text-[var(--ai4j-text-primary)] outline-none"
                >
                  <option value="http">HTTP</option>
                  <option value="socks5">SOCKS5</option>
                </select>
                <input
                  type="text"
                  value={draftName}
                  onChange={(e) => setDraftName(e.target.value)}
                  placeholder={isEn ? "Label (e.g. Clash)" : "名称（如 Clash）"}
                  className="h-8 w-36 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] focus:ring-[var(--ai4j-accent)]"
                />
                <input
                  type="text"
                  value={draftAddress}
                  onChange={(e) => setDraftAddress(e.target.value)}
                  placeholder="127.0.0.1:7890"
                  className="h-8 min-w-[180px] flex-1 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 font-mono text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] focus:ring-[var(--ai4j-accent)]"
                />
              </div>
              <div className="flex items-center justify-end gap-2">
                <button
                  type="button"
                  onClick={() => setAddingOpen(false)}
                  className="h-7 rounded-lg px-2.5 text-[12px] text-zinc-500 hover:bg-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  {isEn ? "Cancel" : "取消"}
                </button>
                <button
                  type="button"
                  disabled={saving || !draftAddress.trim()}
                  onClick={() => void handleAddProxy()}
                  className="h-7 rounded-lg bg-zinc-900 px-3 text-[12px] font-medium text-white hover:bg-zinc-800 disabled:opacity-45 dark:bg-zinc-100 dark:text-zinc-900 dark:hover:bg-white cursor-pointer"
                >
                  {isEn ? "Save" : "保存"}
                </button>
              </div>
            </div>
          ) : (
            <div className="flex items-center justify-between px-[var(--ai4j-panel-px)] py-3">
              <span className="text-[12px] text-zinc-400">
                {config.savedProxies.length === 0
                  ? isEn
                    ? "No custom proxies saved yet"
                    : "暂未添加自定义代理"
                  : isEn
                    ? `${config.savedProxies.length} saved proxy(ies)`
                    : `已保存 ${config.savedProxies.length} 个代理`}
              </span>
              <button
                type="button"
                onClick={() => setAddingOpen(true)}
                className="inline-flex items-center gap-1 rounded-lg px-2.5 py-1 text-[12px] font-medium text-zinc-700 transition-colors hover:bg-zinc-100 hover:text-zinc-950 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <Plus className="h-3.5 w-3.5" />
                <span>{isEn ? "Add Proxy" : "添加代理"}</span>
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
