import { afterEach, describe, expect, test } from "bun:test"
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { createHighlighterCore } from "shiki/core"
import { createJavaScriptRegexEngine } from "shiki/engine/javascript"
import githubDark from "@shikijs/themes/github-dark"
import { containsMathDelimiters, loadMathPlugins, MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import { CURATED_PIERRE_LANGS, inferPierreLang } from "../src/components/ai/PierreCodeViewer"
import i18n, { ensureLocaleLoaded } from "../src/i18n"
import { enLocaleBundle } from "../src/i18n/enLocaleBundle"
import { zhLocaleBundle } from "../src/i18n/zhLocaleBundle"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const DIST_ROOT = resolve(DESKTOP_ROOT, "dist")
const ASSETS_DIR = resolve(DIST_ROOT, "assets")
const readDesktopFile = (rel: string) => readFileSync(resolve(DESKTOP_ROOT, rel), "utf8")

function collectDistFiles(dir: string, out: string[] = []): string[] {
  if (!existsSync(dir)) return out
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = resolve(dir, entry.name)
    if (entry.isDirectory()) collectDistFiles(full, out)
    else out.push(full)
  }
  return out
}

describe("Desktop bundle diet: curated Shiki, lazy KaTeX, and lazy inactive locale", () => {
  afterEach(async () => {
    await i18n.changeLanguage("zh-CN")
  })

  test("PierreCodeViewer resolves curated languages/aliases and falls back unknown grammars to plain text", () => {
    const expectedMappings: ReadonlyArray<readonly [fileName: string | undefined, explicit: string | undefined, expected: string]> = [
      ["src/App.tsx", undefined, "tsx"],
      ["src/index.ts", undefined, "typescript"],
      ["script.mjs", undefined, "javascript"],
      ["Main.java", undefined, "java"],
      ["train.py", undefined, "python"],
      ["lib.rs", undefined, "rust"],
      ["main.go", undefined, "go"],
      ["config.yml", undefined, "yaml"],
      ["Cargo.toml", undefined, "toml"],
      ["README.md", undefined, "markdown"],
      ["query.sql", undefined, "sql"],
      ["deploy.sh", undefined, "bash"],
      ["install.ps1", undefined, "powershell"],
      ["Dockerfile", undefined, "docker"],
      ["Dockerfile.prod", undefined, "docker"],
      ["application.properties", undefined, "properties"],
      ["changes.patch", undefined, "diff"],
      ["Program.cs", undefined, "csharp"],
      ["schema.gql", undefined, "graphql"],
      ["build.cmd", undefined, "bat"],
      [undefined, "shellscript", "shellscript"],
      [undefined, "cpp", "cpp"],
      [undefined, "kotlin", "kotlin"],
      [undefined, "swift", "swift"],
      [undefined, "ruby", "ruby"],
      [undefined, "php", "php"],
      [undefined, "xml", "xml"],
      [undefined, "ini", "ini"],
    ]
    for (const [fileName, explicit, expected] of expectedMappings) {
      expect(inferPierreLang(fileName, explicit)).toBe(expected)
      expect(CURATED_PIERRE_LANGS.has(expected)).toBe(true)
    }

    // Obscure / stripped grammars and unknown extensions must fall back cleanly to "text"
    for (const [fileName, explicit] of [
      ["init.el", undefined],
      ["notebook.wl", undefined],
      ["classical.wy", undefined],
      ["recipe.zs", undefined],
      ["main.zig", undefined],
      [undefined, "emacs-lisp"],
      [undefined, "wolfram"],
      [undefined, "wenyan"],
      [undefined, "zenscript"],
      [undefined, "vue-vine"],
      [undefined, "unknown-language-xyz"],
    ] as const) {
      expect(inferPierreLang(fileName, explicit)).toBe("text")
    }
  })

  test("Shiki plain-text fallback grammar renders stripped languages without throwing in shiki-js", async () => {
    const highlighter = await createHighlighterCore({
      themes: [githubDark],
      langs: [],
      engine: createJavaScriptRegexEngine(),
    })
    try {
      for (const stripped of ["emacs-lisp", "wolfram", "wenyan", "zenscript", "vue-vine"]) {
        highlighter.loadLanguageSync([
          { name: stripped, scopeName: `text.${stripped}`, patterns: [], repository: {} },
        ])
        const tokenized = highlighter.codeToTokens("(+ 1 2)\nplain fallback line", {
          lang: stripped,
          theme: "github-dark",
        })
        expect(tokenized.tokens.length).toBe(2)
        expect(tokenized.tokens[0]?.map((t) => t.content).join("")).toBe("(+ 1 2)")
      }
    } finally {
      highlighter.dispose()
    }
  })

  test("MarkdownRenderer detects math delimiters accurately and avoids static KaTeX imports", async () => {
    const mdSrc = readDesktopFile("src/components/ai/MarkdownRenderer.tsx")
    expect(mdSrc).not.toMatch(/^\s*import\s+.*from\s+["']remark-math["']/m)
    expect(mdSrc).not.toMatch(/^\s*import\s+.*from\s+["']rehype-katex["']/m)
    expect(mdSrc).not.toMatch(/^\s*import\s+.*from\s+["']katex\//m)
    expect(mdSrc).toContain('import("remark-math")')
    expect(mdSrc).toContain('import("rehype-katex")')
    expect(mdSrc).toContain('import("katex/dist/katex.min.css")')

    // Positive math delimiter detection
    expect(containsMathDelimiters("Inline $E=mc^2$ formula")).toBe(true)
    expect(containsMathDelimiters("$$\n\\sum_{i=1}^n i\n$$")).toBe(true)
    expect(containsMathDelimiters("Inline \\(a^2 + b^2 = c^2\\) form")).toBe(true)
    expect(containsMathDelimiters("Display \\[\\int_0^1 x\\,dx\\] form")).toBe(true)

    // Negative cases: plain prose, single currency sign, escaped dollars, code spans/fences
    expect(containsMathDelimiters("Plain markdown with **bold** and [link](https://example.com).")).toBe(false)
    expect(containsMathDelimiters("Single currency amount $100 should not trigger math.")).toBe(false)
    expect(containsMathDelimiters("Escaped \\$10 and \\$20 stay plain prose.")).toBe(false)
    expect(containsMathDelimiters("Shell vars `$HOME` and `$PATH` inside code spans.")).toBe(false)
    expect(containsMathDelimiters("```bash\necho $FOO $BAR\n```")).toBe(false)

    // Plain markdown renders without KaTeX markup
    const plainHtml = renderToStaticMarkup(<MarkdownRenderer content={"# Heading\n\nHello **world**."} />)
    expect(plainHtml).toContain("<strong>world</strong>")
    expect(plainHtml).not.toContain("katex")

    // Math markdown renders full KaTeX markup and async loader resolves cleanly
    const loaded = await loadMathPlugins()
    expect(typeof loaded.remarkMath).toBe("function")
    expect(typeof loaded.rehypeKatex).toBe("function")
    const mathHtml = renderToStaticMarkup(<MarkdownRenderer content={"Energy $E=mc^2$."} />)
    expect(mathHtml).toContain("katex")
  })

  test("i18n lazily loads en locale on demand while keeping zh-CN synchronous and race-safe", async () => {
    const i18nSrc = readDesktopFile("src/i18n/index.ts")
    expect(i18nSrc).not.toMatch(/^\s*import\s+.*from\s+["']\.\/enLocaleBundle["']/m)
    expect(i18nSrc).not.toMatch(/^\s*import\s+.*from\s+["']\.\/locales\/en["']/m)
    expect(i18nSrc).toContain('import("./enLocaleBundle")')

    // Top-level namespace parity between split zh and en bundles (including merged palette)
    expect(Object.keys(zhLocaleBundle).sort()).toEqual(Object.keys(enLocaleBundle).sort())
    expect(Object.keys((zhLocaleBundle.palette as Record<string, unknown>) || {}).sort()).toEqual(
      Object.keys((enLocaleBundle.palette as Record<string, unknown>) || {}).sort(),
    )

    // Default zh-CN works synchronously
    expect(i18n.language).toBe("zh-CN")
    expect(i18n.t("sidebar.newSession")).toBe("新会话")

    // Switching to en lazily attaches the full en bundle before resolving
    await ensureLocaleLoaded("en")
    await i18n.changeLanguage("en")
    expect(i18n.hasResourceBundle("en", "translation")).toBe(true)
    expect(i18n.language).toBe("en")
    expect(i18n.t("sidebar.newSession")).toBe("New Session")
    expect(i18n.t("sidebar.pluginsAndSkills")).toBe("Plugins & Skills")

    // Rapid switch race safety: latest requested locale always wins
    const pEn = i18n.changeLanguage("en")
    const pZh = i18n.changeLanguage("zh-CN")
    await Promise.all([pEn, pZh])
    expect(i18n.language).toBe("zh-CN")
    expect(i18n.t("sidebar.newSession")).toBe("新会话")
  })

  test("Production dist build enforces Shiki diet, lazy KaTeX JS/CSS, WOFF2-only fonts, and slim entry bundle", () => {
    if (!existsSync(ASSETS_DIR) || !existsSync(resolve(DIST_ROOT, "index.html"))) {
      return
    }
    const assets = readdirSync(ASSETS_DIR)
    const allDistFiles = collectDistFiles(DIST_ROOT)
    const totalDistBytes = allDistFiles.reduce((acc, f) => acc + statSync(f).size, 0)

    // File count and total dist size are dramatically reduced from 583 files / 16.85 MB
    expect(assets.length).toBeLessThan(210)
    expect(totalDistBytes).toBeLessThan(10 * 1024 * 1024)

    // Obscure Shiki grammars and unused themes must be pruned completely
    for (const forbiddenPrefix of [
      "emacs-lisp-",
      "wolfram-",
      "wenyan-",
      "zenscript-",
      "vue-vine-",
      "angular-ts-",
      "typst-",
      "asciidoc-",
      "fortran-",
      "cobol-",
      "abap-",
      "catppuccin-",
      "dracula-",
      "tokyo-night-",
      "monokai-",
      "nord-",
    ]) {
      expect(
        assets.some((f) => f.startsWith(forbiddenPrefix)),
        `Forbidden bloated chunk should be pruned: ${forbiddenPrefix}`,
      ).toBe(false)
    }

    // Unused Highlights (was 582 KB) and Oniguruma WASM (was 212 KB) backends must be stubbed tiny (< 10 KB)
    for (const stubFile of assets.filter((f) => /^(?:highlights-|.*wasm.*\.js$)/.test(f))) {
      expect(statSync(resolve(ASSETS_DIR, stubFile)).size).toBeLessThan(10 * 1024)
    }

    // Core curated grammars and Studio's light/dark themes must remain bundled
    for (const requiredPrefix of [
      "javascript-",
      "typescript-",
      "tsx-",
      "java-",
      "python-",
      "rust-",
      "go-",
      "json-",
      "yaml-",
      "shellscript-",
      "sql-",
      "docker-",
      "diff-",
      "github-light-",
      "github-dark-",
    ]) {
      expect(
        assets.some((f) => f.startsWith(requiredPrefix) && f.endsWith(".js")),
        `Required curated chunk missing: ${requiredPrefix}`,
      ).toBe(true)
    }

    // MarkdownRenderer chunk must not statically import vendor-katex
    const mdChunk = assets.find((f) => /^MarkdownRenderer-[^.]+\.js$/.test(f))
    expect(mdChunk).toBeTruthy()
    const mdCode = readFileSync(resolve(ASSETS_DIR, mdChunk!), "utf8")
    expect(mdCode).not.toMatch(/from\s*["'][^"']*vendor-katex/)
    expect(mdCode).toContain("vendor-katex")

    // KaTeX CSS must be split out of entry CSS and keep only WOFF2 fonts (zero legacy .woff/.ttf)
    const entryCss = assets.find((f) => /^index-[^.]+\.css$/.test(f))
    const katexCss = assets.find((f) => /^vendor-katex-[^.]+\.css$/.test(f))
    expect(entryCss).toBeTruthy()
    expect(katexCss).toBeTruthy()
    expect(readFileSync(resolve(ASSETS_DIR, entryCss!), "utf8")).not.toContain("KaTeX_Main")
    expect(assets.some((f) => f.endsWith(".woff") || f.endsWith(".ttf"))).toBe(false)
    expect(assets.some((f) => f.endsWith(".woff2"))).toBe(true)

    // Synchronous entry JS must exclude English locale strings and sit well under First-Paint budget
    const indexHtml = readFileSync(resolve(DIST_ROOT, "index.html"), "utf8")
    const entryMatch = indexHtml.match(/assets\/(index-[^"']+\.js)/)
    expect(entryMatch).toBeTruthy()
    const entryPath = resolve(ASSETS_DIR, entryMatch![1])
    expect(statSync(entryPath).size).toBeLessThan(260 * 1024)
    const entryCode = readFileSync(entryPath, "utf8")
    expect(entryCode).not.toContain("Plugins & Skills")
    expect(entryCode).not.toContain("New Session")

    // Lazy enLocaleBundle chunk must exist and contain English copy
    const enChunk = assets.find((f) => /^enLocaleBundle-[^.]+\.js$/.test(f))
    expect(enChunk).toBeTruthy()
    const enCode = readFileSync(resolve(ASSETS_DIR, enChunk!), "utf8")
    expect(enCode).toContain("Plugins & Skills")
    expect(enCode).toContain("New Session")
  })
})
