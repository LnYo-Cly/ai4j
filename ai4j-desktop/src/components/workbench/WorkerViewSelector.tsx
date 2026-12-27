import { useTranslation } from "react-i18next"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { WorkerPaneViewMode } from "./WorkerDetailPane"

export function WorkerViewSelector({ value, onChange, count }: {
  value: WorkerPaneViewMode
  onChange: (mode: WorkerPaneViewMode) => void
  count: number
}) {
  const { t } = useTranslation()
  return (
    <SegmentedControl<WorkerPaneViewMode>
      size="xs"
      value={value}
      onValueChange={onChange}
      options={[
        { value: "detail", label: t("overviewPanel.workerViewDetail") },
        { value: "list", label: t("overviewPanel.workerViewList"), count },
        { value: "canvas", label: t("overviewPanel.workerViewCanvas") },
        { value: "channel", label: t("overviewPanel.workerViewChannel") },
      ]}
    />
  )
}
