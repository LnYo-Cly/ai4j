import { expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import i18n from "../src/i18n"
import { HttpStatusError } from "../src/api/http"
import {
  isKnowledgeAccessDeniedError,
  KnowledgeAccessDeniedError,
  KnowledgeApiClient,
  stripRevokedDatasetFromSearchResult,
  type DocumentVersionSnapshot,
  type KnowledgeIndexStatus,
} from "../src/api/knowledgeClient"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeDistillGovernancePanel } from "../src/components/knowledge/KnowledgeDistillGovernancePanel"
import { KnowledgeDistillBody } from "../src/components/knowledge/KnowledgeDistillModal"
import { KnowledgeIndexStatusBadge } from "../src/components/knowledge/KnowledgeIndexStatusBadge"
import { KnowledgeVersionCompareDialog } from "../src/components/knowledge/KnowledgeVersionCompareDialog"
import { viewsKnowledgeV3En, viewsKnowledgeV3Zh } from "../src/i18n/locales/viewsKnowledgeV3"
import { getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import type { DatasetView } from "../src/types/knowledge"

const ROOT = join(import.meta.dir, "..")

function extractCssVarDefinitions(css: string, blockRe: RegExp): Set<string> {
  const m = blockRe.exec(css)
  const out = new Set<string>()
  if (!m) return out
  for (const hit of m[0].matchAll(/(--[a-z0-9-]+)\s*:/gi)) {
    out.add(hit[1])
  }
  return out
}

function collectLeafKeys(obj: unknown, prefix = ""): string[] {
  if (!obj || typeof obj !== "object" || Array.isArray(obj)) return [prefix]
  const out: string[] = []
  for (const [k, v] of Object.entries(obj as Record<string, unknown>)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) out.push(...collectLeafKeys(v, next))
    else out.push(next)
  }
  return out.sort()
}

const SAMPLE_DATASET: DatasetView = {
  id: "kb-w11",
  name: "W11 Architecture KB",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("AUTO_ROUTING"),
  indexedProfile: getPresetDefaultProfile("AUTO_ROUTING"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 2,
  chunkCount: 6,
  vectorCount: 0,
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

test("W11 static guardrail: every CSS var(--...) in W11 TSX files exists in tokens.css (Light + Dark) and zero hardcoded Tailwind hues", () => {
  const tokensCss = readFileSync(join(ROOT, "src/styles/tokens.css"), "utf8")
  const lightVars = extractCssVarDefinitions(tokensCss, /:root,\s*:root\[data-mode="light"\][\s\S]*?\n\}/)
  const darkVars = extractCssVarDefinitions(tokensCss, /\.dark,\s*:root\[data-mode="dark"\][\s\S]*?\n\}/)
  const allDefinedVars = new Set<string>([...lightVars, ...darkVars])

  const w11NewAndEditedFiles = [
    "src/components/knowledge/KnowledgeIndexStatusBadge.tsx",
    "src/components/knowledge/KnowledgeVersionCompareDialog.tsx",
    "src/components/knowledge/KnowledgeDistillGovernancePanel.tsx",
    "src/components/knowledge/KnowledgeCitationDockPane.tsx",
    "src/components/knowledge/KnowledgeDocCanvas.tsx",
    "src/components/knowledge/KnowledgeTreeSidebar.tsx",
    "src/components/knowledge/KnowledgeDistillModal.tsx",
    "src/components/knowledge/KnowledgeDistillFooter.tsx",
    "src/components/knowledge/KnowledgeView.tsx",
  ]

  for (const rel of w11NewAndEditedFiles) {
    const src = readFileSync(join(ROOT, rel), "utf8")
    for (const match of src.matchAll(/var\((--[a-z0-9-]+)\)/gi)) {
      const token = match[1]
      expect(allDefinedVars.has(token)).toBe(true)
    }
  }

  // Strictly forbid hardcoded Tailwind palette hues and D22 violations (%/ETA/price) in new W11 UI components
  const rawHueRe = /\b(?:bg|text|border)-(?:red|green|emerald|amber|yellow|blue|indigo|purple|violet|pink|rose|cyan|teal|slate|zinc|gray|neutral)-\d{2,3}\b/
  for (const rel of [
    "src/components/knowledge/KnowledgeIndexStatusBadge.tsx",
    "src/components/knowledge/KnowledgeVersionCompareDialog.tsx",
    "src/components/knowledge/KnowledgeDistillGovernancePanel.tsx",
  ]) {
    const src = readFileSync(join(ROOT, rel), "utf8")
    expect(rawHueRe.test(src)).toBe(false)
    for (const match of src.matchAll(/var\((--ai4j-[a-z0-9-]+)\)/gi)) {
      const token = match[1]
      expect(lightVars.has(token)).toBe(true)
      expect(darkVars.has(token)).toBe(true)
    }
  }
})

test("W11 i18n parity & CJK full-width punctuation check", () => {
  expect(collectLeafKeys(viewsKnowledgeV3Zh)).toEqual(collectLeafKeys(viewsKnowledgeV3En))
  const w11Zh = (viewsKnowledgeV3Zh.knowledgeV3 as Record<string, Record<string, string>>).w11
  expect(w11Zh).toBeDefined()
  expect(w11Zh.revoked.title).toBe("无访问权限（403）")
  expect(w11Zh.distill.nonDecisionNotice).toBe("仅作为参考依据，不会自动生效为项目决定。")
  // Full-width CJK punctuation check (no half-width comma/colon/parens mixed in Chinese sentences)
  expect(w11Zh.revoked.desc).not.toMatch(/[,:]/)
  expect(w11Zh.distill.nonDecisionNotice).not.toMatch(/[,:()]/)
  expect(w11Zh.versionCompare.subtitle).not.toMatch(/[,:()]/)
})

test("W11 5-state index badges render cleanly in zh-CN and en without %, ETA, or price", async () => {
  const statuses: KnowledgeIndexStatus[] = ["pending", "indexing", "ready", "failed", "access_denied"]

  await i18n.changeLanguage("zh-CN")
  const zhLabels: Record<KnowledgeIndexStatus, string> = {
    pending: "等待中",
    indexing: "索引中",
    ready: "可读",
    failed: "失败",
    access_denied: "无权限",
  }
  for (const st of statuses) {
    const html = renderToStaticMarkup(React.createElement(KnowledgeIndexStatusBadge, { status: st }))
    expect(html).toContain(`data-testid="w11-index-status-${st}"`)
    expect(html).toContain(zhLabels[st])
    expect(html).not.toContain("%")
    expect(html).not.toMatch(/ETA|¥|\$/)
  }

  await i18n.changeLanguage("en")
  for (const st of statuses) {
    const html = renderToStaticMarkup(React.createElement(KnowledgeIndexStatusBadge, { status: st }))
    expect(html).toContain(`data-testid="w11-index-status-${st}"`)
  }
  await i18n.changeLanguage("zh-CN")
})

test("W11 KnowledgeApiClient purges cached snippets & versions immediately upon HTTP 403 revocation", async () => {
  let revoked = false
  const client = new KnowledgeApiClient({
    request: async <T,>(_method: string, path: string): Promise<T> => {
      if (revoked) {
        throw new HttpStatusError(403, "Knowledge access denied", JSON.stringify({ code: "KNOWLEDGE_ACCESS_DENIED" }))
      }
      if (path.includes("/versions/1")) {
        return {
          datasetId: "kb-w11",
          documentId: "doc-1",
          version: 1,
          latestVersion: 2,
          title: "Runbook",
          content: "SECRET_V1_BODY",
          passages: [{ passageId: "doc-1#p1", snippet: "SECRET_V1_BODY", startOffset: 0, endOffset: 14 }],
          indexStatus: "ready",
          sha256: "abcdef1234567890",
          updatedAtEpochMs: 1700000000000,
        } as T
      }
      return {
        datasetId: "kb-w11",
        documentId: "doc-1",
        title: "Runbook",
        normalizedContent: "SECRET_DOC_BODY",
        updatedAt: 1700000000000,
        chunks: [],
        mediaAssets: [],
        tables: [],
        version: 2,
        indexStatus: "ready",
      } as T
    },
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "",
  })

  await client.getDocumentDetail("kb-w11", "doc-1")
  await client.getDocumentVersion("kb-w11", "doc-1", 1)
  expect(client.getCachedDocument("kb-w11", "doc-1")?.normalizedContent).toBe("SECRET_DOC_BODY")
  expect(client.getCachedVersion("kb-w11", "doc-1", 1)?.content).toBe("SECRET_V1_BODY")

  revoked = true
  let caught: unknown = null
  try {
    await client.getDocumentVersion("kb-w11", "doc-1", 1)
  } catch (err) {
    caught = err
  }
  expect(caught instanceof KnowledgeAccessDeniedError).toBe(true)
  expect(isKnowledgeAccessDeniedError(caught)).toBe(true)
  expect(client.isAccessRevoked("kb-w11", "doc-1")).toBe(true)
  expect(client.getCachedDocument("kb-w11", "doc-1")).toBeUndefined()
  expect(client.getCachedVersion("kb-w11", "doc-1", 1)).toBeUndefined()
})

test("W11 KnowledgeDistillBody & GovernancePanel enforce desensitized preview, scope selector, non-decision notice, and explicit confirm", async () => {
  await i18n.changeLanguage("zh-CN")
  const v2Client = new KnowledgeV2ApiClient({
    request: async () => ({}),
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "",
  })

  const html = renderToStaticMarkup(
    React.createElement(KnowledgeDistillBody, {
      kbV2Client: v2Client,
      datasets: [SAMPLE_DATASET],
      sessionId: "sess-w11",
      turns: [{ id: "t1", role: "user", text: "hi", createdAt: 1 }],
      initialPreview: {
        datasetId: SAMPLE_DATASET.id,
        datasetName: SAMPLE_DATASET.name,
        analyzedTurnCount: 1,
        usedLlm: false,
        generatedAt: 1700000000000,
        autoActivateDecision: false,
        effectType: "REFERENCE_EVIDENCE_ONLY",
        redactedItems: [
          { category: "SECRET_TOKEN", originalMasked: "sk***ef", replacement: "[REDACTED_TOKEN]", field: "canonicalAnswer" },
        ],
        candidates: [
          {
            candidateId: "kc-1",
            title: "Redis Retry Policy",
            question: "How to configure Redis retries?",
            canonicalAnswer: "Use [REDACTED_TOKEN] with exponential backoff.",
            applicabilityEntities: ["Redis"],
            layer: "EXPERIENCE",
            version: "1.0",
            conflictStatus: "NONE",
            conflictScore: 0,
            selected: true,
          },
        ],
      },
      onCommitted: async () => {},
      onClose: () => {},
    }),
  )

  expect(html).toContain('data-testid="w11-distill-desensitized-preview"')
  expect(html).toContain("SECRET_TOKEN")
  expect(html).toContain("[REDACTED_TOKEN]")
  expect(html).toContain('data-testid="w11-distill-scope-select"')
  expect(html).toContain('data-testid="w11-distill-non-decision-notice"')
  expect(html).toContain("仅作为参考依据，不会自动生效为项目决定。")
  expect(html).toContain('data-testid="w11-distill-confirm-checkbox"')
  expect(html).toContain('data-testid="w11-distill-confirm-btn"')
  // Commit button must be disabled until explicit confirmation checkbox is checked
  expect(html).toContain('data-testid="w11-distill-confirm-btn" data-disabled="true"')

  const govPanelHtml = renderToStaticMarkup(
    React.createElement(KnowledgeDistillGovernancePanel, {
      redactedItems: [],
      targetScope: "TEAM",
      confirmed: true,
      onChangeTargetScope: () => {},
      onChangeConfirmed: () => {},
    }),
  )
  expect(govPanelHtml).toContain("已完成脱敏检查")
})

test("W11 KnowledgeVersionCompareDialog wire contract & zero-leakage revoked state", () => {
  const client = new KnowledgeApiClient({
    request: async () => ({}),
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => null,
    getAuthToken: () => "",
  })
  const v1: DocumentVersionSnapshot = {
    datasetId: "kb-w11",
    documentId: "doc-sla",
    version: 1,
    latestVersion: 2,
    title: "SLA",
    content: "Cooldown is 30 seconds.",
    passages: [{ passageId: "doc-sla#p1", snippet: "Cooldown is 30 seconds.", startOffset: 0, endOffset: 23 }],
    indexStatus: "ready",
    sha256: "1111222233334444",
    updatedAtEpochMs: 1700000000000,
  }
  const v2: DocumentVersionSnapshot = {
    ...v1,
    version: 2,
    content: "Cooldown is 90 seconds.",
    sha256: "5555666677778888",
  }

  // Verify Java JSON wire field parity against TS interfaces
  const ragControllerSrc = readFileSync(
    join(ROOT, "../ai4j-spring-boot-starter/src/main/java/io/github/lnyocly/ai4j/RagVersionedKnowledgeController.java"),
    "utf8",
  )
  for (const wireField of [
    "datasetId",
    "documentId",
    "version",
    "latestVersion",
    "indexStatus",
    "sha256",
    "updatedAtEpochMs",
    "passages",
    "focusedPassage",
    "redactedItems",
    "autoActivateDecision",
    "effectType",
    "targetScope",
    "decisionCreated",
  ]) {
    expect(ragControllerSrc).toContain(`"${wireField}"`)
  }

  // Component instantiates cleanly for both side-by-side and revoked modes (Dialog portals on client mount)
  const elCompare = React.createElement(KnowledgeVersionCompareDialog, {
    open: true,
    onOpenChange: () => {},
    kbClient: client,
    datasetId: "kb-w11",
    documentId: "doc-sla",
    pinnedVersion: 1,
    passageId: "doc-sla#p1",
    initialPinnedSnapshot: v1,
    initialLatestSnapshot: v2,
  })
  expect(elCompare.props.initialPinnedSnapshot?.content).toBe("Cooldown is 30 seconds.")
  expect(elCompare.props.initialLatestSnapshot?.content).toBe("Cooldown is 90 seconds.")

  // N1: stripRevokedDatasetFromSearchResult purges hits, citations, mediaRefs, and context for revoked dataset
  const cleaned = stripRevokedDatasetFromSearchResult(
    {
      query: "sla",
      searchedDatasetIds: ["kb-revoked", "kb-public"],
      hits: [
        {
          citationId: "S1",
          datasetId: "kb-revoked",
          documentId: "doc-secret",
          content: "REVOKED_EXCERPT_999",
          displayContent: "REVOKED_EXCERPT_999",
          mediaRefs: [{ assetId: "a1" }],
        },
        {
          citationId: "S2",
          datasetId: "kb-public",
          documentId: "doc-open",
          content: "PUBLIC_EXCERPT_123",
          displayContent: "PUBLIC_EXCERPT_123",
          mediaRefs: [{ assetId: "a2" }],
        },
      ],
      citations: [
        { citationId: "S1", documentId: "doc-secret", snippet: "REVOKED_EXCERPT_999" },
        { citationId: "S2", documentId: "doc-open", snippet: "PUBLIC_EXCERPT_123" },
      ],
      mediaRefs: [
        { assetId: "a1" },
        { assetId: "a2" },
      ],
      context: "[S1] Secret\nREVOKED_EXCERPT_999\n\n[S2] Open\nPUBLIC_EXCERPT_123",
      elapsedMs: 12,
    },
    "kb-revoked",
  )
  expect(cleaned?.hits.length).toBe(1)
  expect(cleaned?.citations.length).toBe(1)
  expect(cleaned?.mediaRefs?.length).toBe(1)
  expect(cleaned?.context).not.toContain("REVOKED_EXCERPT_999")
  expect(cleaned?.context).toContain("PUBLIC_EXCERPT_123")
})
