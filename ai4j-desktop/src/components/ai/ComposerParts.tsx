import {
  Check,
  ChevronDown,
  Code2,
  Compass,
  KeyRound,
  Loader2,
  PanelRight,
  Paperclip,
  Plus,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Zap,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { AgentMode, ApprovalMode } from "@/types"

export { FileMentionPopup, SlashCommandPopup } from "@/components/ai/ComposerAutocompletePopups"
export { ComposerContextTray } from "@/components/ai/ComposerContextTray"

export interface SlashCmdItem {
  cmd: string
  desc: string
  source: "builtin" | "plugin" | "skill" | "mcp"
  category?: "session" | "workflow" | "tools" | "plugin" | "skill" | "mcp"
  skillPath?: string
}

export interface SelectedSkillChip {
  cmd: string
  name: string
  source: "skill" | "mcp"
  desc?: string
  path?: string
}

export interface MentionPopupItem {
  kind: "file" | "mcp"
  value: string
  label: string
  sub?: string
}

export function getModeIcon(mode: AgentMode) {
  switch (mode) {
    case "ptc":
      return <Code2 className="h-3.5 w-3.5 text-indigo-600 dark:text-indigo-400" />
    case "minimal":
      return <Zap className="h-3.5 w-3.5 text-amber-500" />
    case "creator":
      return <Sparkles className="h-3.5 w-3.5 text-violet-500" />
    default:
      return <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
  }
}

export function normalizeModeKey(mode: AgentMode): "standard" | "ptc" | "minimal" | "creator" {
  if (mode === "ptc" || mode === "minimal" || mode === "creator") return mode
  return "standard"
}

const CORE_MODES: Array<"standard"> = ["standard"]
const ADVANCED_MODES: Array<"ptc" | "minimal" | "creator"> = ["ptc", "minimal", "creator"]

/** Radix DropdownMenu Mode Switcher — zero outside-click conflicts, grouped Core + Specialized */
export function ModeDropdownButton({
  mode,
  switching = false,
  bordered = false,
  side = "top",
  onSelectMode,
}: {
  mode: AgentMode
  switching?: boolean
  bordered?: boolean
  side?: "top" | "bottom"
  onSelectMode: (mode: AgentMode) => void
}) {
  const { t } = useTranslation()
  const activeKey = normalizeModeKey(mode)

  const renderItem = (m: "standard" | "ptc" | "minimal" | "creator") => {
    const active = activeKey === m
    return (
      <DropdownMenuItem
        key={m}
        onSelect={() => onSelectMode(m)}
        className={cn(
          "items-start gap-2.5 px-2.5 py-2",
          active && "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)] focus:bg-[var(--ai4j-accent-soft)]",
        )}
      >
        <span className="mt-0.5 shrink-0">{getModeIcon(m)}</span>
        <span className="min-w-0 flex-1">
          <span className="flex items-center justify-between gap-2">
            <span className="text-[12.5px] font-medium">{t(`modes.${m}.label`)}</span>
            {active && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
          </span>
          <span className="mt-0.5 block text-[11px] leading-snug text-[var(--ai4j-text-dim)]">
            {t(`modes.${m}.desc`)}
          </span>
        </span>
      </DropdownMenuItem>
    )
  }

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          className={cn(
            "inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg text-[12px] transition-colors active:scale-[0.98] cursor-pointer",
            bordered
              ? "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)]"
              : "px-2 text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
          )}
        >
          {switching ? (
            <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />
          ) : (
            getModeIcon(activeKey)
          )}
          <span className="font-medium">{t(`modes.${activeKey}.label`)}</span>
          <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent side={side} align="start" className="w-[312px]">
        <DropdownMenuLabel>{t("modes.coreGroup")}</DropdownMenuLabel>
        {CORE_MODES.map(renderItem)}
        <DropdownMenuSeparator />
        <DropdownMenuLabel>{t("modes.advancedGroup")}</DropdownMenuLabel>
        {ADVANCED_MODES.map(renderItem)}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

/** Radix DropdownMenu 3-Tier Execution Permission Picker */
export function PermissionDropdownButton({
  approvalMode,
  onSelectApprovalMode,
}: {
  approvalMode: ApprovalMode
  onSelectApprovalMode: (next: ApprovalMode) => void
}) {
  const { t } = useTranslation()
  const iconFor = (id: ApprovalMode, cls = "h-3.5 w-3.5 text-[var(--ai4j-text-muted)]") => {
    if (id === "manual") return <ShieldCheck className={cls} />
    if (id === "auto") return <ShieldAlert className={cls} />
    return <Shield className={cls} />
  }

  return (
    <DropdownMenu>
      <Tip content={t("permissions.tooltip")}>
        <DropdownMenuTrigger asChild>
          <button
            type="button"
            className="inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2 text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-[0.98] cursor-pointer"
          >
            {iconFor(approvalMode)}
            <span>{t(`permissions.${approvalMode}.label`)}</span>
            <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
          </button>
        </DropdownMenuTrigger>
      </Tip>
      <DropdownMenuContent side="top" align="start" className="w-[248px]">
        <DropdownMenuLabel>{t("permissions.ariaLabel")}</DropdownMenuLabel>
        {(["manual", "safe", "auto"] as const).map((id) => {
          const selected = approvalMode === id
          return (
            <DropdownMenuItem
              key={id}
              onSelect={() => onSelectApprovalMode(id)}
              className={cn(
                "items-start gap-2.5 px-2.5 py-2",
                selected && "bg-[var(--ai4j-alpha-soft)] font-medium",
              )}
            >
              <span className="mt-0.5 shrink-0">{iconFor(id, "h-4 w-4 text-[var(--ai4j-text-muted)]")}</span>
              <span className="min-w-0 flex-1">
                <span className="flex items-center justify-between gap-2">
                  <span className="text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                    {t(`permissions.${id}.label`)}
                  </span>
                  {selected && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
                </span>
                <span className="mt-0.5 block text-[11px] leading-snug text-[var(--ai4j-text-dim)]">
                  {t(`permissions.${id}.desc`)}
                </span>
              </span>
            </DropdownMenuItem>
          )
        })}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

/** Radix DropdownMenu Composer `+` Quick Actions */
export function ComposerPlusMenu({
  planMode,
  onAttachClick,
  onTogglePlanMode,
  onOpenRightDock,
  onOpenSecretVault,
}: {
  planMode: boolean
  onAttachClick: () => void
  onTogglePlanMode: () => void
  onOpenRightDock: () => void
  onOpenSecretVault?: () => void
}) {
  const { t } = useTranslation()
  return (
    <DropdownMenu>
      <Tip content={t("composer.plusTooltip")}>
        <DropdownMenuTrigger asChild>
          <button
            type="button"
            data-testid="composer-plus-trigger"
            aria-label={t("composer.plusTooltip")}
            className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
          >
            <Plus className="h-4 w-4" />
          </button>
        </DropdownMenuTrigger>
      </Tip>
      <DropdownMenuContent side="top" align="start" className="w-56">
        <DropdownMenuItem onSelect={onAttachClick}>
          <Paperclip className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
          <span>{t("composer.attachFile")}</span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={onTogglePlanMode}>
          <Compass className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
          <span>{planMode ? t("composer.exitPlanMode") : t("composer.enterPlanMode")}</span>
        </DropdownMenuItem>
        {onOpenSecretVault && (
          <DropdownMenuItem data-testid="composer-open-secret-vault" onSelect={onOpenSecretVault}>
            <KeyRound className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
            <span>{t("iceberg.openSecretVault")}</span>
          </DropdownMenuItem>
        )}
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={onOpenRightDock}>
          <PanelRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
          <span>{t("composer.openRightDock")}</span>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
