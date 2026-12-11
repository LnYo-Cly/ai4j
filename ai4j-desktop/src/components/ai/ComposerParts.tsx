import { BookOpen, Check, ChevronDown, Code2, Compass, KeyRound, Loader2, PanelRight, Paperclip, Plus, Shield, ShieldAlert, ShieldCheck, Sparkles, Zap } from "lucide-react"
import { type ReactNode, useRef } from "react"
import { useTranslation } from "react-i18next"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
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

type NormalizedMode = "standard" | "ptc" | "minimal" | "creator"
const MODE_ICONS: Record<NormalizedMode, { Icon: typeof ShieldCheck; cls: string }> = {
  ptc: { Icon: Code2, cls: "text-indigo-600 dark:text-indigo-400" },
  minimal: { Icon: Zap, cls: "text-amber-500" },
  creator: { Icon: Sparkles, cls: "text-violet-500" },
  standard: { Icon: ShieldCheck, cls: "text-[var(--ai4j-accent)]" },
}
const PERM_ICONS: Record<ApprovalMode, typeof Shield> = { manual: ShieldCheck, safe: Shield, auto: ShieldAlert }
const TRIGGER_BASE = "inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg text-[12px] transition-colors active:scale-[0.98] cursor-pointer"
const TRIGGER_GHOST = "px-2 text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

export function normalizeModeKey(mode: AgentMode): NormalizedMode {
  return mode === "ptc" || mode === "minimal" || mode === "creator" ? mode : "standard"
}

export function getModeIcon(mode: AgentMode) {
  const { Icon, cls } = MODE_ICONS[normalizeModeKey(mode)]
  return <Icon className={cn("h-3.5 w-3.5", cls)} />
}

function PickerOption({ icon, label, desc, active, activeCls, labelCls, onSelect }: { icon: ReactNode; label: string; desc: string; active: boolean; activeCls: string; labelCls?: string; onSelect: () => void }) {
  return (
    <DropdownMenuItem onSelect={onSelect} className={cn("items-start gap-2.5 px-2.5 py-2", active && activeCls)}>
      <span className="mt-0.5 shrink-0">{icon}</span>
      <span className="min-w-0 flex-1">
        <span className="flex items-center justify-between gap-2">
          <span className={cn("text-[12.5px] font-medium", labelCls)}>{label}</span>
          {active && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
        </span>
        <span className="mt-0.5 block text-[11px] leading-snug text-[var(--ai4j-text-dim)]">{desc}</span>
      </span>
    </DropdownMenuItem>
  )
}

export function ModeDropdownButton({ mode, switching = false, bordered = false, side = "top", onSelectMode }: { mode: AgentMode; switching?: boolean; bordered?: boolean; side?: "top" | "bottom"; onSelectMode: (mode: AgentMode) => void }) {
  const { t } = useTranslation()
  const activeKey = normalizeModeKey(mode)
  const renderItem = (m: NormalizedMode) => (
    <PickerOption key={m} icon={getModeIcon(m)} label={t(`modes.${m}.label`)} desc={t(`modes.${m}.desc`)} active={activeKey === m} activeCls="bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)] focus:bg-[var(--ai4j-accent-soft)]" onSelect={() => onSelectMode(m)} />
  )
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button type="button" className={cn(TRIGGER_BASE, bordered ? "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)]" : TRIGGER_GHOST)}>
          {switching ? <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" /> : getModeIcon(activeKey)}
          <span className="font-medium">{t(`modes.${activeKey}.label`)}</span>
          <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent side={side} align="start" className="w-[312px]">
        <DropdownMenuLabel>{t("modes.coreGroup")}</DropdownMenuLabel>
        {renderItem("standard")}
        <DropdownMenuSeparator />
        <DropdownMenuLabel>{t("modes.advancedGroup")}</DropdownMenuLabel>
        {(["ptc", "minimal", "creator"] as const).map(renderItem)}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

export function PermissionDropdownButton({ approvalMode, onSelectApprovalMode }: { approvalMode: ApprovalMode; onSelectApprovalMode: (next: ApprovalMode) => void }) {
  const { t } = useTranslation()
  const TriggerIcon = PERM_ICONS[approvalMode]
  return (
    <DropdownMenu>
      <Tip content={t("permissions.tooltip")}>
        <DropdownMenuTrigger asChild>
          <button type="button" className={cn(TRIGGER_BASE, TRIGGER_GHOST)}>
            <TriggerIcon className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span>{t(`permissions.${approvalMode}.label`)}</span>
            <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
          </button>
        </DropdownMenuTrigger>
      </Tip>
      <DropdownMenuContent side="top" align="start" className="w-[248px]">
        <DropdownMenuLabel>{t("permissions.ariaLabel")}</DropdownMenuLabel>
        {(["manual", "safe", "auto"] as const).map((id) => {
          const Icon = PERM_ICONS[id]
          return <PickerOption key={id} icon={<Icon className="h-4 w-4 text-[var(--ai4j-text-muted)]" />} label={t(`permissions.${id}.label`)} desc={t(`permissions.${id}.desc`)} active={approvalMode === id} activeCls="bg-[var(--ai4j-alpha-soft)] font-medium" labelCls="text-[var(--ai4j-text-primary)]" onSelect={() => onSelectApprovalMode(id)} />
        })}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

export function ComposerPlusMenu({ planMode, onAttachClick, onTogglePlanMode, onOpenRightDock, onOpenSecretVault, onOpenKnowledgeMount, mountedKnowledgeCount = 0, knowledgeDisabled = false }: { planMode: boolean; onAttachClick: () => void; onTogglePlanMode: () => void; onOpenRightDock: () => void; onOpenSecretVault?: () => void; onOpenKnowledgeMount?: () => void; mountedKnowledgeCount?: number; knowledgeDisabled?: boolean }) {
  const { t } = useTranslation()
  const skipCloseFocusRef = useRef(false)
  return (
    <DropdownMenu>
      <Tip content={t("composer.plusTooltip")}>
        <DropdownMenuTrigger asChild>
          <button type="button" data-testid="composer-plus-trigger" aria-label={t("composer.plusTooltip")} className="relative flex h-7 w-7 shrink-0 items-center justify-center rounded-full text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer">
            <Plus className="h-4 w-4" />
            {mountedKnowledgeCount > 0 && <span data-testid="composer-plus-kb-dot" aria-hidden="true" className="absolute top-0.5 right-0.5 h-1.5 w-1.5 rounded-full bg-[var(--ai4j-accent)]" />}
          </button>
        </DropdownMenuTrigger>
      </Tip>
      <DropdownMenuContent
        side="top"
        align="start"
        className="w-56"
        onCloseAutoFocus={(e) => {
          if (skipCloseFocusRef.current) {
            e.preventDefault()
            skipCloseFocusRef.current = false
          }
        }}
      >
        <DropdownMenuItem onSelect={onAttachClick}><Paperclip className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("composer.attachFile")}</span></DropdownMenuItem>
        {onOpenKnowledgeMount && (
          <DropdownMenuItem
            data-testid="composer-open-knowledge-mount"
            disabled={knowledgeDisabled}
            onSelect={() => {
              skipCloseFocusRef.current = true
              onOpenKnowledgeMount()
            }}
          >
            <BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            <span className="flex-1">{t("knowledge.chat.mountButtonLabel")}</span>
            {mountedKnowledgeCount > 0 && <span className="rounded-full bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-mono text-[10px] font-medium text-[var(--ai4j-accent)]">{mountedKnowledgeCount}</span>}
          </DropdownMenuItem>
        )}
        <DropdownMenuItem onSelect={onTogglePlanMode}><Compass className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{planMode ? t("composer.exitPlanMode") : t("composer.enterPlanMode")}</span></DropdownMenuItem>
        {onOpenSecretVault && <DropdownMenuItem data-testid="composer-open-secret-vault" onSelect={onOpenSecretVault}><KeyRound className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" /><span>{t("iceberg.openSecretVault")}</span></DropdownMenuItem>}
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={onOpenRightDock}><PanelRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("composer.openRightDock")}</span></DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
