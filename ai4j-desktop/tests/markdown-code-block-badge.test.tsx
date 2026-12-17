import { describe, expect, test } from "bun:test"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import { MarkdownCodeBlock } from "../src/components/ai/markdown/MarkdownRichBlocks"
import i18n from "../src/i18n"
import { modernUiEn, modernUiZh } from "../src/i18n/locales/viewsModernUi"

const FIVE_LINE_CODE = [
  "const a = 1",
  "const b = 2",
  "const c = a + b",
  "const d = c * 2",
  "console.info(d)",
].join("\n")

const TWENTY_SEVEN_LINE_CODE = Array.from({ length: 27 }, (_, idx) => `const line${idx + 1} = ${idx + 1}`).join("\n")

describe("MarkdownCodeBlock line-count badge", () => {
  test("renders unambiguous localized line counts (5 行 / 27 行 in zh-CN, 5 lines / 27 lines in en) without lowercase 5l/27l ambiguity", async () => {
    const prevLang = i18n.language
    try {
      await i18n.changeLanguage("zh-CN")
      const zhFiveHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <MarkdownCodeBlock className="language-TypeScript">{FIVE_LINE_CODE}</MarkdownCodeBlock>
        </I18nextProvider>,
      )
      expect(zhFiveHtml).toContain('data-testid="code-block-lang"')
      expect(zhFiveHtml).toContain('data-testid="code-block-line-count"')
      expect(zhFiveHtml).toContain(">5 行<")
      expect(zhFiveHtml).not.toMatch(/\b5[lL]\b/)

      // Verify `lowercase` is strictly scoped to the language span, never on the line-count badge or its parent wrapper
      const langTag = /<span[^>]*data-testid="code-block-lang"[^>]*>/.exec(zhFiveHtml)?.[0] ?? ""
      const countTag = /<span[^>]*data-testid="code-block-line-count"[^>]*>/.exec(zhFiveHtml)?.[0] ?? ""
      const parentBeforeLang = zhFiveHtml.slice(Math.max(0, zhFiveHtml.indexOf('data-testid="code-block-lang"') - 260), zhFiveHtml.indexOf('data-testid="code-block-lang"'))
      expect(langTag).toContain("lowercase")
      expect(countTag).toContain("normal-case")
      expect(countTag).not.toContain("lowercase")
      expect(parentBeforeLang).not.toContain("lowercase")

      const zhTwentySevenHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <MarkdownRenderer content={`\`\`\`\n${TWENTY_SEVEN_LINE_CODE}\n\`\`\``} />
        </I18nextProvider>,
      )
      expect(zhTwentySevenHtml).toContain(">code<")
      expect(zhTwentySevenHtml).toContain(">27 行<")
      expect(zhTwentySevenHtml).not.toMatch(/\b27[lL]\b/)

      await i18n.changeLanguage("en")
      const enFiveHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <MarkdownCodeBlock className="language-ts">{FIVE_LINE_CODE}</MarkdownCodeBlock>
        </I18nextProvider>,
      )
      expect(enFiveHtml).toContain(">5 lines<")
      expect(enFiveHtml).not.toMatch(/\b5[lL]\b/)
      expect(/[\u4e00-\u9fff]/.test(enFiveHtml)).toBe(false)

      const enTwentySevenHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <MarkdownCodeBlock>{TWENTY_SEVEN_LINE_CODE}</MarkdownCodeBlock>
        </I18nextProvider>,
      )
      expect(enTwentySevenHtml).toContain(">27 lines<")
      expect(enTwentySevenHtml).not.toMatch(/\b27[lL]\b/)
      expect(/[\u4e00-\u9fff]/.test(enTwentySevenHtml)).toBe(false)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("omits line-count badge for single-line fenced blocks and localizes streaming mermaid header", async () => {
    const prevLang = i18n.language
    try {
      await i18n.changeLanguage("zh-CN")
      const singleLineHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <MarkdownCodeBlock className="language-bash">echo hello</MarkdownCodeBlock>
        </I18nextProvider>,
      )
      expect(singleLineHtml).not.toContain('data-testid="code-block-line-count"')

      const mermaidStreamHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <MarkdownCodeBlock className="language-mermaid" unterminatedFenceLang="mermaid">
            {"flowchart LR\n  A --> B\n  B --> C"}
          </MarkdownCodeBlock>
        </I18nextProvider>,
      )
      expect(mermaidStreamHtml).toContain(">mermaid<")
      expect(mermaidStreamHtml).toContain(">3 行<")
      expect(mermaidStreamHtml).not.toMatch(/\b3[lL]\b/)

      expect(modernUiZh.chatModern.codeLineCount).toBe("{{count}} 行")
      expect(modernUiEn.chatModern.codeLineCount).toBe("{{count}} lines")
      expect(Object.keys(modernUiZh.sessionTodo).sort()).toEqual(Object.keys(modernUiEn.sessionTodo).sort())
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
