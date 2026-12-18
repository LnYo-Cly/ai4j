import { afterEach, describe, expect, mock, test } from "bun:test"
import React, { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { AsyncDecisionList } from "../src/components/workbench/AsyncDecisionList"
import { ProposalApprovalCard, proposalSenderLabel } from "../src/components/workbench/ProposalApprovalCard"
import i18n from "../src/i18n"
import { extractResidentCeoProposalInboxItems, isHighPriorityNeedsYouItem } from "../src/lib/icebergInbox"
import { RESIDENT_CEO_PROPOSAL_CODE, type ResidentCeoProposal } from "../src/lib/residentCeoTypes"
import type { SurfaceOverlapAdvisory } from "../src/types/surfaceOverlap"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
  if (i18n.language !== defaultLang) await i18n.changeLanguage(defaultLang)
})

function getReactProps(node: FakeNode): Record<string, unknown> {
  const key = Object.keys(node).find((k) => k.startsWith("__reactProps$"))
  return key ? ((node as unknown as Record<string, unknown>)[key] as Record<string, unknown>) : {}
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  await act(async () => {
    const props = getReactProps(node!)
    if (typeof props.onClick === "function") {
      ;(props.onClick as (ev: unknown) => void)({ preventDefault() {}, stopPropagation() {}, target: node, currentTarget: node })
    } else {
      node!.click()
    }
  })
}

async function changeNode(node: FakeNode | null, value: string) {
  expect(node).not.toBeNull()
  await act(async () => {
    ;(getReactProps(node!).onChange as (ev: { target: { value: string } }) => void)({ target: { value } })
  })
}

const OVERLAP: SurfaceOverlapAdvisory = {
  taskId: "T-204",
  title: "Fix retry idempotency",
  status: "IN_REVIEW",
  nodeId: "local",
  targetTaskId: "T-211",
  targetTitle: "Currency export",
  targetStatus: "ACTIVE",
  targetNodeId: "edge-2",
  paths: ["payment-core/src/main/java/com/acme/pay/RetryIdempotencyGuard.java"],
  confidence: "high",
  source: "submit_bundle",
}

const PROPOSAL: ResidentCeoProposal = {
  proposalId: "proposal-1",
  workspacePath: "/ws/orders",
  senderId: "human:bob",
  senderDisplayName: "Bob Reviewer",
  senderRole: "teammate",
  title: "Delegate retry idempotency fix to edge-2",
  intent: "Please delegate the retry guard change to a worker on edge-2.",
  riskTier: "TIER_1",
  status: "OPEN",
  createdAtEpochMs: 1_700_000_000_000,
  overlaps: [OVERLAP],
  overlapsTruncated: false,
}

describe("Tier 1 proposal approval card", () => {
  test("extractResidentCeoProposalInboxItems only merges pending proposals as high-priority Needs You items", () => {
    const items = extractResidentCeoProposalInboxItems({
      proposals: [
        PROPOSAL,
        { ...PROPOSAL, proposalId: "proposal-done", status: "APPROVED" },
        { ...PROPOSAL, proposalId: "proposal-rejected", status: "REJECTED" },
      ],
      workspacePath: "/ws/orders",
      workspaceName: "orders",
    })
    expect(items).toHaveLength(1)
    expect(items[0]).toMatchObject({
      id: "resident-ceo::proposal::proposal-1",
      category: "approval",
      source: "local",
      code: RESIDENT_CEO_PROPOSAL_CODE,
      title: PROPOSAL.title,
      workspacePath: "/ws/orders",
      workspaceName: "orders",
    })
    expect(items[0].proposal?.proposalId).toBe("proposal-1")
    expect(isHighPriorityNeedsYouItem(items[0])).toBe(true)
  })

  test("renders readable sender identity, risk tier, advisory-only marker and compact overlap strip", async () => {
    await i18n.changeLanguage("en")
    expect(proposalSenderLabel({ senderId: "human:bob", senderDisplayName: "Bob Reviewer" })).toBe("Bob Reviewer")
    expect(proposalSenderLabel({ senderId: "human:bob", senderDisplayName: null })).toBe("bob")

    const advisoryHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ProposalApprovalCard proposal={PROPOSAL} policy="advisory-only" onApprove={() => {}} onReject={() => {}} onAutoTrustSender={() => {}} />
      </I18nextProvider>,
    )
    expect(advisoryHtml).toContain("proposal-approval-card-proposal-1")
    expect(advisoryHtml).toContain("Bob Reviewer")
    expect(advisoryHtml).toContain("Risk tier: TIER_1")
    expect(advisoryHtml).toContain("proposal-advisory-badge-proposal-1")
    expect(advisoryHtml).toContain("Read-only advisory")
    expect(advisoryHtml).toContain("Advisory-only mode: approval still requires manual dispatch.")
    expect(advisoryHtml).toContain("proposal-overlap-strip-proposal-1")
    expect(advisoryHtml).toContain("RetryIdempotencyGuard.java")
    expect(advisoryHtml).toContain("Approve &amp; Dispatch")
    expect(advisoryHtml).toContain("Reject with reason")
    expect(advisoryHtml).toContain("Auto-trust sender")

    const gatedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ProposalApprovalCard proposal={{ ...PROPOSAL, overlaps: [] }} policy="approval-gated" onApprove={() => {}} onReject={() => {}} />
      </I18nextProvider>,
    )
    expect(gatedHtml).not.toContain("proposal-advisory-badge-proposal-1")
    expect(gatedHtml).not.toContain("proposal-overlap-strip-proposal-1")
    expect(gatedHtml).not.toContain("Auto-trust sender")
  })

  test("approves with inline targetNodeId/agentId override, requires a non-empty reject reason, and supports auto-trust", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const approved: Array<{ targetNodeId?: string; agentId?: string }> = []
    const rejected: string[] = []
    let autoTrusted = 0
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <ProposalApprovalCard
            proposal={PROPOSAL}
            policy="advisory-only"
            onApprove={(input) => { approved.push(input) }}
            onReject={(reason) => { rejected.push(reason) }}
            onAutoTrustSender={() => { autoTrusted += 1 }}
          />
        </I18nextProvider>,
      )
    })

    const rejectBtn = container.querySelector('[data-testid="proposal-reject-proposal-1"]')
    expect(Boolean(getReactProps(rejectBtn!).disabled)).toBe(true)
    await clickNode(rejectBtn)
    expect(rejected).toEqual([])

    await changeNode(container.querySelector('[data-testid="proposal-reject-reason-proposal-1"]'), "   ")
    expect(Boolean(getReactProps(container.querySelector('[data-testid="proposal-reject-proposal-1"]')!).disabled)).toBe(true)

    await changeNode(container.querySelector('[data-testid="proposal-reject-reason-proposal-1"]'), "Overlaps with T-211")
    expect(Boolean(getReactProps(container.querySelector('[data-testid="proposal-reject-proposal-1"]')!).disabled)).toBe(false)
    await clickNode(container.querySelector('[data-testid="proposal-reject-proposal-1"]'))
    expect(rejected).toEqual(["Overlaps with T-211"])

    await clickNode(container.querySelector('[data-testid="proposal-override-toggle-proposal-1"]'))
    expect(container.querySelector('[data-testid="proposal-target-node-proposal-1"]')).not.toBeNull()
    await changeNode(container.querySelector('[data-testid="proposal-target-node-proposal-1"]'), "edge-9")
    await changeNode(container.querySelector('[data-testid="proposal-agent-id-proposal-1"]'), "agent-42")
    await clickNode(container.querySelector('[data-testid="proposal-approve-proposal-1"]'))
    expect(approved).toEqual([{ targetNodeId: "edge-9", agentId: "agent-42" }])

    await clickNode(container.querySelector('[data-testid="proposal-auto-trust-proposal-1"]'))
    expect(autoTrusted).toBe(1)
  })

  test("AsyncDecisionList renders resident CEO proposals through ProposalApprovalCard inside Needs You", async () => {
    await i18n.changeLanguage("en")
    const items = extractResidentCeoProposalInboxItems({ proposals: [PROPOSAL], workspacePath: "/ws/orders", workspaceName: "orders" })
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AsyncDecisionList
          items={items}
          activeWorkspacePath="/ws/orders"
          defaultScope="workspace"
          residentCeoPolicy="advisory-only"
          onApproveItem={() => {}}
          onRejectItem={() => {}}
          onAnswerEscalation={() => {}}
          onResolveDecision={() => {}}
          onApproveProposal={() => {}}
          onRejectProposal={() => {}}
          onAutoTrustSender={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain("proposal-approval-card-proposal-1")
    expect(html).not.toContain("decision-item-resident-ceo::proposal::proposal-1")
    expect(html).toContain("proposal-advisory-badge-proposal-1")
  })
})
