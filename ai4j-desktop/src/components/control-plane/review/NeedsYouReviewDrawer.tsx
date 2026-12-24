import { useMemo } from "react"
import { ArtifactReviewClient } from "@/api/artifactReviewClient"
import { HarnessCenterClient } from "@/api/centerClient"
import type { ReviewDrawerTarget } from "@/hooks/useIcebergWorkbench"
import type { CenterControlReceipt } from "@/lib/centerControlReceipts"
import { loadCenterProfiles } from "@/lib/centerProfiles"
import { SubmissionReviewDrawer } from "./SubmissionReviewDrawer"

export interface NeedsYouReviewDrawerProps {
  target: ReviewDrawerTarget | null
  receipts: ReadonlyArray<CenterControlReceipt>
  onClose: () => void
  onRefresh?: () => Promise<void> | void
  onToast?: (msg: string) => void
}

export function NeedsYouReviewDrawer({ target, receipts, onClose, onRefresh, onToast }: NeedsYouReviewDrawerProps) {
  const profile = useMemo(() => {
    if (!target?.centerProfileId) return null
    return loadCenterProfiles().profiles.find((p) => p.id === target.centerProfileId) ?? null
  }, [target?.centerProfileId])
  const reviewClient = useMemo(() => {
    if (!profile) return null
    const center = new HarnessCenterClient({
      profileId: profile.id, baseUrl: profile.baseUrl, basePath: profile.basePath,
      accessToken: profile.accessToken, tenantId: profile.tenantId,
    })
    return ArtifactReviewClient.fromCenterClient(center)
  }, [profile?.id, profile?.baseUrl, profile?.basePath, profile?.accessToken, profile?.tenantId])
  if (!target) return null
  return (
    <SubmissionReviewDrawer
      open
      taskId={target.taskId}
      submissionId={target.submissionId}
      taskTitle={target.taskTitle}
      profileName={target.centerName || profile?.name || null}
      reviewClient={reviewClient}
      receipts={receipts}
      onClose={onClose}
      onRefresh={onRefresh}
      onToast={onToast}
    />
  )
}
