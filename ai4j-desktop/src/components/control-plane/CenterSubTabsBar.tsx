import { useTranslation } from "react-i18next"
import { SegmentedControl } from "@/components/ui/segmented-control"

export type CenterSubTab = "ledger" | "members" | "fleet" | "dispatch" | "peers"

export interface CenterSubTabsBarProps {
  current: CenterSubTab
  adminOnly: boolean
  webHostedMode: boolean
  taskCount: number
  nodeCount: number
  onChange: (next: CenterSubTab) => void
}

/**
 * When a workspace is transparently bound to a Hub project, daily collaboration happens in the
 * existing Harness views; the Center panel narrows to admin (members/SSO) and node operations.
 */
export function CenterSubTabsBar({ current, adminOnly, webHostedMode, taskCount, nodeCount, onChange }: CenterSubTabsBarProps) {
  const { t } = useTranslation()
  const compactAdmin = adminOnly && !webHostedMode
  const effective: CenterSubTab = compactAdmin && current !== "members" && current !== "fleet" ? "members" : current
  const options = compactAdmin ? [
    { value: "members" as const, label: t("centerW08.members.tabLabel") },
    { value: "fleet" as const, label: t("center.tabs.fleet"), count: nodeCount },
  ] : [
    { value: "ledger" as const, label: t("center.tabs.ledger"), count: taskCount },
    { value: "members" as const, label: t("centerW08.members.tabLabel") },
    { value: "fleet" as const, label: t("center.tabs.fleet"), count: nodeCount },
    { value: "dispatch" as const, label: t("centerDispatch.tabLabel") },
    { value: "peers" as const, label: t("centerPeers.tabLabel") },
  ]
  return <SegmentedControl<CenterSubTab> value={effective} onValueChange={onChange} testIdPrefix="center-subtab" options={options} />
}
