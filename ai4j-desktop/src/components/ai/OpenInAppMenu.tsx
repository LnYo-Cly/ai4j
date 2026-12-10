import { Code2, ExternalLink, FolderOpen, Sparkles, Terminal } from "lucide-react"
import { useTranslation } from "react-i18next"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { cn } from "@/lib/utils"
import type { ExternalAppTarget } from "@/types"

const APP_ITEMS: Array<{ app: ExternalAppTarget; key: string; Icon: typeof Terminal; color: string }> = [
  { app: "idea", key: "chat.openInIdea", Icon: Terminal, color: "text-orange-500" },
  { app: "vscode", key: "chat.openInVscode", Icon: Code2, color: "text-blue-500" },
  { app: "cursor", key: "chat.openInCursor", Icon: Sparkles, color: "text-violet-500" },
  { app: "explorer", key: "chat.openInExplorer", Icon: FolderOpen, color: "text-amber-500" },
]

export function OpenInAppMenu({ path, line, onOpenInApp, compact = false, className, align = "end" }: {
  path: string
  line?: number
  onOpenInApp: (path: string, app: ExternalAppTarget, line?: number) => void
  compact?: boolean
  className?: string
  align?: "start" | "center" | "end"
}) {
  const { t } = useTranslation()
  const label = t("chat.openInExternalApp")
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          onClick={(e) => e.stopPropagation()}
          title={label}
          aria-label={label}
          className={cn(
            compact
              ? "inline-flex h-6 w-6 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              : "inline-flex items-center gap-1 rounded-md border border-zinc-200/90 bg-white px-1.5 py-0.5 text-[11px] font-medium text-zinc-600 transition-colors hover:bg-zinc-100 hover:text-zinc-900 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer",
            className,
          )}
        >
          <ExternalLink className="h-3 w-3 shrink-0" />
          {!compact && <span>{label}</span>}
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align={align} className="w-44" onClick={(e) => e.stopPropagation()}>
        <DropdownMenuLabel>{label}</DropdownMenuLabel>
        {APP_ITEMS.map(({ app, key, Icon, color }) => (
          <DropdownMenuItem key={app} onSelect={() => onOpenInApp(path, app, line)}>
            <Icon className={cn("h-3.5 w-3.5", color)} />
            <span>{t(key)}</span>
          </DropdownMenuItem>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
