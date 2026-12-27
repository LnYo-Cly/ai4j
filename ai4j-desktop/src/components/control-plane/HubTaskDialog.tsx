import { useId, useRef, useState, type FormEvent } from "react"
import { useTranslation } from "react-i18next"
import { generateIdempotencyKey } from "@/api/centerClient"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import type { ProjectBindingEntry } from "@/lib/centerIsolation"
import { createBoundHubTask } from "@/lib/transparentHubLedger"
import { CompactModal } from "./controlPlanePrimitives"

const errorKeys: Record<string, string> = {
  HUB_PROFILE_MISSING: "harness.work.hubProfileMissing",
  HUB_AUTH_REQUIRED: "harness.work.hubAuthRequired",
  HUB_BINDING_MISMATCH: "harness.work.hubBindingMismatch",
  HUB_TASK_UNCONFIRMED: "harness.work.hubTaskUnconfirmed",
}

export function HubTaskDialog({ binding, onClose, onCreated }: {
  binding: ProjectBindingEntry
  onClose: () => void
  onCreated: (taskId: string) => void
}) {
  const { t } = useTranslation()
  const formId = useId()
  const [title, setTitle] = useState("")
  const [goal, setGoal] = useState("")
  const [pending, setPending] = useState(false)
  const [errorKey, setErrorKey] = useState("")
  const lastRequest = useRef<Parameters<typeof createBoundHubTask>[1] | null>(null)
  const disabled = pending || !title.trim() || !goal.trim()

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (disabled) return
    const previous = lastRequest.current
    const request = previous && previous.title === title.trim() && previous.goal === goal.trim()
      ? previous
      : { title: title.trim(), goal: goal.trim(), idempotencyKey: generateIdempotencyKey("task") }
    lastRequest.current = request
    setErrorKey("")
    setPending(true)
    let task
    try {
      task = await createBoundHubTask(binding, request)
    } catch (error) {
      const code = error instanceof Error ? error.message : String(error)
      setErrorKey(errorKeys[code] ?? "harness.work.hubTaskFailed")
      setPending(false)
      return
    }
    onCreated(task.taskId)
  }

  return (
    <CompactModal open onOpenChange={(open) => { if (!open && !pending) onClose() }}
      title={t("harness.work.newTask")} testId="hub-task-dialog"
      description={[binding.centerName || binding.centerId, binding.projectId].join(" / ")}
      footer={<>
        <Button type="button" size="sm" variant="ghost" disabled={pending} onClick={onClose}>{t("common.cancel")}</Button>
        <Button type="submit" form={formId} size="sm" variant="primary" disabled={disabled} data-testid="hub-task-submit">
          {t(pending ? "harness.work.hubTaskPending" : "harness.work.hubTaskSubmit")}
        </Button>
      </>}
    >
      <form id={formId} onSubmit={submit} className="space-y-3 text-[13px]" onChange={() => setErrorKey("")}>
        <label className="grid gap-1.5">
          {t("harness.work.hubTaskTitle")}
          <Input required disabled={pending} value={title} onChange={(e) => setTitle(e.target.value)} data-testid="hub-task-title" />
        </label>
        <label className="grid gap-1.5">
          {t("harness.work.hubTaskGoal")}
          <textarea required rows={4} disabled={pending} value={goal} onChange={(e) => setGoal(e.target.value)} data-testid="hub-task-goal"
            className="w-full resize-y rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 focus:border-[var(--ai4j-accent)] focus:outline-none" />
        </label>
        {errorKey && <p role="alert" className="text-[var(--ai4j-danger)]">{t(errorKey)}</p>}
      </form>
    </CompactModal>
  )
}
