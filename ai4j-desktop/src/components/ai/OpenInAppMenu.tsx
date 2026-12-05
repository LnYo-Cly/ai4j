import { Code2, ExternalLink, FolderOpen, Sparkles, Terminal } from "lucide-react"
import { useTranslation } from "react-i18next"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { cn } from "@/lib/utils"
import type { ExternalAppTarget } from "@/types"

interface OpenInAppMenuProps {
  path: string
  line?: number
  onOpenInApp: (path: string, app: ExternalAppTarget, line?: number) => void
  compact?: boolean
  className?: string
  align?: "start" | "center" | "end"
}

export function OpenInAppMenu({
  path,
  line,
  onOpenInApp,
  compact = false,
  className,
  align = "end",
}: OpenInAppMenuProps) {
  const { t } = useTranslation()

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          onClick={(e) => e.stopPropagation()}
          title={t("chat.openInExternalApp")}
          aria-label={t("chat.openInExternalApp")}
          className={cn(
            compact
              ? "inline-flex h-6 w-6 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              : "inline-flex items-center gap-1 rounded-md border border-zinc-200/90 bg-white px-1.5 py-0.5 text-[11px] font-medium text-zinc-600 transition-colors hover:bg-zinc-100 hover:text-zinc-900 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer",
            className,
          )}
        >
          <ExternalLink className="h-3 w-3 shrink-0" />
          {!compact && <span>{t("chat.openInExternalApp")}</span>}
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align={align} className="w-44" onClick={(e) => e.stopPropagation()}>
        <DropdownMenuLabel>{t("chat.openInExternalApp")}</DropdownMenuLabel>
        <DropdownMenuItem onSelect={() => onOpenInApp(path, "idea", line)}>
          <Terminal className="h-3.5 w-3.5 text-orange-500" />
          <span>{t("chat.openInIdea")}</span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => onOpenInApp(path, "vscode", line)}>
          <Code2 className="h-3.5 w-3.5 text-blue-500" />
          <span>{t("chat.openInVscode")}</span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => onOpenInApp(path, "cursor", line)}>
          <Sparkles className="h-3.5 w-3.5 text-violet-500" />
          <span>{t("chat.openInCursor")}</span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => onOpenInApp(path, "explorer", line)}>
          <FolderOpen className="h-3.5 w-3.5 text-amber-500" />
          <span>{t("chat.openInExplorer")}</span>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
