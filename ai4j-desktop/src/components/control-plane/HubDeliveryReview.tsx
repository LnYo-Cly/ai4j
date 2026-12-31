import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterClient } from "@/api/centerClient"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

type Detail = Awaited<ReturnType<HarnessCenterClient["deliveryDetail"]>>

export function HubDeliveryReview({ client, taskId, submissionId, refresh }: {
  client: HarnessCenterClient; taskId: string; submissionId: string; refresh: () => Promise<unknown>
}) {
  const { t } = useTranslation()
  const [detail, setDetail] = useState<Detail>()
  const [check, setCheck] = useState("")
  const [note, setNote] = useState("")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [receipt, setReceipt] = useState("")
  useEffect(() => {
    let active = true
    client.deliveryDetail(submissionId).then(result => {
      if (active) setDetail(result)
    }).catch(err => { if (active) setError(String(err)) })
    return () => { active = false }
  }, [client, submissionId])

  async function run(action: () => Promise<unknown>, message: string) {
    setError("")
    setReceipt("")
    setBusy(true)
    try {
      await action()
      setReceipt(message)
      await refresh()
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(false)
    }
  }
  const digest = detail?.submissionDigest
  return <div className="mt-2 space-y-2">
    {detail?.isCurrentSubmission && detail.taskId === taskId && digest && <>
      <p className="text-sm">{detail.completionClaim}</p>
      <Input data-testid="delivery-check" value={check} onChange={e => setCheck(e.target.value)}
        placeholder={t("harness.work.checkId")} />
      <Input data-testid="delivery-review-note" value={note} onChange={e => setNote(e.target.value)}
        placeholder={t("harness.work.reviewNotePlaceholder")} />
      <div className="flex flex-wrap gap-2">
        <Button size="sm" variant="outline" disabled={busy || !note.trim()} data-testid="delivery-review"
          onClick={() => run(() => client.reviewSubmission(submissionId, { verdict: "APPROVED", findingsSummary: note.trim(), submissionDigest: digest }), t("harness.work.reviewRecorded"))}>
          {t("harness.work.reviewApprove")}
        </Button>
        <Button size="sm" variant="outline" disabled={busy || !note.trim() || !check.trim()} data-testid="delivery-accept"
          onClick={() => run(() => client.recordAcceptance(submissionId, digest, check.trim(), note.trim()), t("harness.work.acceptRecorded"))}>
          {t("harness.work.acceptCheck")}
        </Button>
        <Button size="sm" variant="outline" disabled={busy} data-testid="delivery-consent"
          onClick={() => run(() => client.grantReviewConsent(submissionId, { approved: true, submissionDigest: digest }), t("harness.work.consentRecorded"))}>
          {t("harness.work.consentSign")}
        </Button>
        <Button size="sm" variant="primary" disabled={busy} data-testid="delivery-complete"
          onClick={() => run(() => client.completeTask(taskId, { submissionId }), t("harness.work.taskCompleted"))}>
          {t("harness.work.finishTask")}
        </Button>
      </div>
    </>}
    {error && <div role="alert">{error}</div>}
    {receipt && <div role="status" data-testid="delivery-receipt">{receipt}</div>}
  </div>
}
