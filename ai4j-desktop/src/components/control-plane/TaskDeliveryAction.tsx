import { useId, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { CompactModal } from "./controlPlanePrimitives"

type Action =
  | { kind: "create"; requireScope?: boolean; onConfirm: (title: string, goal: string, scope: string) => Promise<void> }
  | { kind: "bind"; onConfirm: (nodeId: string, principalId: string) => Promise<void> }
  | { kind: "start"; onConfirm: () => Promise<void> }
  | { kind: "submit"; onConfirm: (location: string, claim: string) => Promise<void> }

export function TaskDeliveryAction({ action, disabled }: { action: Action; disabled: boolean }) {
  const { t } = useTranslation()
  const formId = useId()
  const [open, setOpen] = useState(false)
  const [scope, setScope] = useState("")
  const [first, setFirst] = useState("")
  const [second, setSecond] = useState("")
  const [pending, setPending] = useState(false)
  const [error, setError] = useState("")
  const label = t({
    create: "harness.work.newTask", start: "harness.work.startTask",
    submit: "harness.work.submitDelivery", bind: "harness.work.bindEdge",
  }[action.kind])
  const prefix = "delivery-" + action.kind
  async function confirm() {
    if (disabled || pending) return
    setPending(true)
    setError("")
    try {
      await action.onConfirm(first.trim(), second.trim(), scope.trim())
      setOpen(false)
      setFirst("")
      setSecond("")
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setPending(false)
    }
  }
  return <>
    <Button size="sm" variant="outline" data-testid={prefix} disabled={disabled || pending}
      onClick={() => { setError(""); if (action.kind === "start") void confirm(); else setOpen(true) }}>{label}</Button>
    {action.kind === "start" && error && <span role="alert">{error}</span>}
    {open && <CompactModal open title={label} onOpenChange={value => { if (!pending) setOpen(value) }}
      footer={<Button type="submit" form={formId} size="sm" variant="primary" data-testid={prefix + "-confirm"}
        disabled={disabled || pending || (action.kind === "create" && action.requireScope && !scope.trim()) || !first.trim() || !second.trim()}>{label}</Button>}>
      <form id={formId} className="space-y-3" onSubmit={event => { event.preventDefault(); if (first.trim() && second.trim()) void confirm() }}>
        {action.kind === "create" && action.requireScope && <label className="block">{t("center.ledger.scopePlaceholder")}
          <Input required data-testid="delivery-create-scope" disabled={pending} value={scope} onChange={event => setScope(event.target.value)} />
        </label>}
        <label className="block">{t(action.kind === "create" ? "harness.work.hubTaskTitle" : action.kind === "bind" ? "harness.work.edgeId" : "harness.work.evidenceLocation")}
          <Input required data-testid={prefix + "-source"} disabled={pending} value={first} onChange={event => setFirst(event.target.value)} />
        </label>
        <label className="block">{t(action.kind === "create" ? "harness.work.hubTaskGoal" : action.kind === "bind" ? "harness.work.ownerPrincipal" : "harness.work.completionClaim")}
          <textarea required data-testid={prefix + "-summary"} disabled={pending} rows={3} className="block w-full rounded border bg-transparent p-2"
            value={second} onChange={event => setSecond(event.target.value)} />
        </label>
        {error && <div role="alert">{error}</div>}
      </form>
    </CompactModal>}
  </>
}
