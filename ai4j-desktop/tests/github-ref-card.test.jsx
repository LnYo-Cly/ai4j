import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { GitHubPreviewProvider, GitHubRefHoverCardBody } from "../src/components/ai/GitHubRefCard"
import { MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import {
  formatGitHubPillLabel,
  parseGitHubInternalHref,
  parseGitHubRefUrl,
  rewriteGitHubShorthands,
} from "../src/lib/githubRefs"

const WORKSPACE_REPO = { owner: "LnYo-Cly", repo: "ai4j", fullName: "LnYo-Cly/ai4j" }

test("parseGitHubRefUrl parses PR and Issue URLs and rejects non-GitHub links", () => {
  const pr = parseGitHubRefUrl("https://github.com/LnYo-Cly/ai4j/pull/372/files#diff-1")
  expect(pr).not.toBeNull()
  expect(pr?.owner).toBe("LnYo-Cly")
  expect(pr?.repo).toBe("ai4j")
  expect(pr?.kind).toBe("pull")
  expect(pr?.number).toBe(372)

  const issue = parseGitHubRefUrl("https://github.com/LnYo-Cly/ai4j/issues/370")
  expect(issue).not.toBeNull()
  expect(issue?.kind).toBe("issue")
  expect(issue?.number).toBe(370)

  expect(parseGitHubRefUrl("https://gitlab.com/org/repo/-/merge_requests/12")).toBeNull()
  expect(parseGitHubRefUrl("https://github.com/LnYo-Cly/ai4j/blob/main/README.md")).toBeNull()
})

test("rewriteGitHubShorthands transforms PR/Issue/cross-repo refs while preserving links and prose", () => {
  const prose =
    "already passed on PR #372; see Issue #370, fixes #369, (#371), 已合入PR #372的变更, and facebook/react#12345."
  const rewritten = rewriteGitHubShorthands(prose, WORKSPACE_REPO)
  expect(rewritten).toContain("PR [#372](ghref://LnYo-Cly/ai4j/pull/372);")
  expect(rewritten).toContain("Issue [#370](ghref://LnYo-Cly/ai4j/issue/370)")
  expect(rewritten).toContain("fixes [#369](ghref://LnYo-Cly/ai4j/auto/369)")
  expect(rewritten).toContain("([#371](ghref://LnYo-Cly/ai4j/auto/371))")
  expect(rewritten).toContain("已合入PR [#372](ghref://LnYo-Cly/ai4j/pull/372)的变更")
  expect(rewritten).toContain("[facebook/react#12345](ghref://facebook/react/auto/12345)")

  // Cross-repo shorthand works even without workspace defaultRepo
  const noDefault = rewriteGitHubShorthands("See LnYo-Cly/ai4j#372 and PR #372.", null)
  expect(noDefault).toContain("[LnYo-Cly/ai4j#372](ghref://LnYo-Cly/ai4j/auto/372)")
  expect(noDefault).toContain("and PR #372.")

  // Does not rewrite inside existing links, URLs, hex colors, or unrelated Step #1
  const untouched =
    "Step #1 uses #18181c and [PR #372](https://example.com/custom) plus https://github.com/LnYo-Cly/ai4j/pull/372"
  expect(rewriteGitHubShorthands(untouched, WORKSPACE_REPO)).toBe(untouched)

  const parsed = parseGitHubInternalHref("ghref://LnYo-Cly/ai4j/pull/372")
  expect(parsed?.url).toBe("https://github.com/LnYo-Cly/ai4j/pull/372")
  expect(formatGitHubPillLabel(parsed, "PR #372", WORKSPACE_REPO)).toBe("#372")
  expect(formatGitHubPillLabel(parsed, "Custom label", WORKSPACE_REPO)).toBe("Custom label")
})

test("MarkdownRenderer renders inline GitHub PR pills for URLs and shorthands, skipping code spans", () => {
  const md = [
    "Checks passed on PR #372 and [https://github.com/LnYo-Cly/ai4j/pull/371](https://github.com/LnYo-Cly/ai4j/pull/371).",
    "",
    "Inline code `PR #999` should stay plain code.",
    "",
    "```bash",
    "# PR #888 in code fence",
    "```",
  ].join("\n")

  const html = renderToStaticMarkup(
    <GitHubPreviewProvider client={null} defaultRepoOverride={WORKSPACE_REPO}>
      <MarkdownRenderer content={md} />
    </GitHubPreviewProvider>,
  )

  expect(html).toContain("ai4j-gh-pill")
  expect(html).toContain('href="https://github.com/LnYo-Cly/ai4j/pull/372"')
  expect(html).toContain("#372")
  expect(html).toContain('href="https://github.com/LnYo-Cly/ai4j/pull/371"')
  expect(html).toContain("#371")
  expect(html).not.toContain("pull/999")
  expect(html).not.toContain("pull/888")
})

test("GitHubRefHoverCardBody renders Open PR, Merged PR, Issue, Loading, and Fallback states", () => {
  const prRef = parseGitHubRefUrl("https://github.com/LnYo-Cly/ai4j/pull/372")

  const openHtml = renderToStaticMarkup(
    <GitHubRefHoverCardBody
      reference={prRef}
      loading={false}
      preview={{
        found: true,
        kind: "pull",
        owner: "LnYo-Cly",
        repo: "ai4j",
        fullName: "LnYo-Cly/ai4j",
        number: 372,
        url: "https://github.com/LnYo-Cly/ai4j/pull/372",
        state: "open",
        title: "Add native folder picker to Studio workspace modal",
        headRef: "task_61c42c97a13598bbc2f9275a71",
        baseRef: "main",
        author: "LnYo-Cly",
        bodyPreview:
          "Added native OS directory picking (macOS Finder / Windows Explorer / Linux GTK) to AI4J Studio Desktop ...",
      }}
    />,
  )
  expect(openHtml).toContain("LnYo-Cly/ai4j#372")
  expect(openHtml).toContain("Open")
  expect(openHtml).toContain("Add native folder picker to Studio workspace modal")
  expect(openHtml).toContain("Branch")
  expect(openHtml).toContain("task_61c42c97a13598bbc2f9275a71 → main")
  expect(openHtml).toContain("Author")
  expect(openHtml).toContain("@LnYo-Cly")
  expect(openHtml).toContain("Added native OS directory picking")

  const mergedHtml = renderToStaticMarkup(
    <GitHubRefHoverCardBody
      reference={prRef}
      loading={false}
      preview={{
        found: true,
        kind: "pull",
        owner: "LnYo-Cly",
        repo: "ai4j",
        fullName: "LnYo-Cly/ai4j",
        number: 372,
        url: "https://github.com/LnYo-Cly/ai4j/pull/372",
        state: "merged",
        title: "Merged PR",
        headRef: "feat/x",
        baseRef: "main",
        author: "LnYo-Cly",
      }}
    />,
  )
  expect(mergedHtml).toContain("Merged")

  const issueRef = parseGitHubRefUrl("https://github.com/LnYo-Cly/ai4j/issues/370")
  const issueHtml = renderToStaticMarkup(
    <GitHubRefHoverCardBody
      reference={issueRef}
      loading={false}
      preview={{
        found: true,
        kind: "issue",
        owner: "LnYo-Cly",
        repo: "ai4j",
        fullName: "LnYo-Cly/ai4j",
        number: 370,
        url: "https://github.com/LnYo-Cly/ai4j/issues/370",
        state: "closed",
        title: "IME placeholder overlap",
        author: "reporter",
        bodyPreview: "Chinese IME text overlaps placeholder.",
      }}
    />,
  )
  expect(issueHtml).toContain("Closed")
  expect(issueHtml).not.toContain("Branch")
  expect(issueHtml).toContain("@reporter")

  const loadingHtml = renderToStaticMarkup(
    <GitHubRefHoverCardBody reference={prRef} loading={true} preview={null} />,
  )
  expect(loadingHtml).toContain('aria-busy="true"')

  const fallbackHtml = renderToStaticMarkup(
    <GitHubRefHoverCardBody
      reference={prRef}
      loading={false}
      preview={{
        found: false,
        kind: "pull",
        owner: "LnYo-Cly",
        repo: "ai4j",
        fullName: "LnYo-Cly/ai4j",
        number: 372,
        url: "https://github.com/LnYo-Cly/ai4j/pull/372",
        error: "not_found",
      }}
    />,
  )
  expect(fallbackHtml).toContain("LnYo-Cly/ai4j#372")
  expect(fallbackHtml).toContain("未获取到详情")
})
