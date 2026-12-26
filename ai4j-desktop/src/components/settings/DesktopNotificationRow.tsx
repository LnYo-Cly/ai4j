import { Bell } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { SettingsRow } from "@/components/settings/settingsPrimitives"
import { Switch } from "@/components/ui/switch"
import { getTauriInvoke } from "@/lib/tauriBridge"

function browserBlocked() {
  return typeof Notification !== "undefined" && Notification.permission === "denied"
}

export function DesktopNotificationRow({ enabled, onToggle }: { enabled: boolean; onToggle: (enabled: boolean) => void }) {
  const { t } = useTranslation()
  const [blocked, setBlocked] = useState(browserBlocked)
  useEffect(() => {
    const refresh = () => setBlocked(browserBlocked())
    refresh()
    window.addEventListener("focus", refresh)
    let permission: PermissionStatus | undefined
    let disposed = false
    void window.navigator.permissions?.query({ name: "notifications" }).then((status) => {
      if (disposed) return
      permission = status
      status.addEventListener("change", refresh)
      refresh()
    }).catch(() => {})
    return () => {
      disposed = true
      permission?.removeEventListener("change", refresh)
      window.removeEventListener("focus", refresh)
    }
  }, [enabled])
  const title = t("settings.desktopNotifications")
  return <SettingsRow testId="desktop-notification-row" icon={<Bell className="size-3.5 text-[var(--ai4j-text-muted)]" />} title={title}
    description={blocked ? t(getTauriInvoke() ? "settings.browserFallbackDenied" : "settings.desktopNotificationsDenied") : undefined}
    control={blocked && !getTauriInvoke()
      ? <span role="status" className="text-xs text-[var(--ai4j-warning)]">{t("settings.notificationBlocked")}</span>
      : <Switch aria-label={title} checked={enabled} onCheckedChange={onToggle} />} />
}
