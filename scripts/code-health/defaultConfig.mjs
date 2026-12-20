/**
 * Built-in ai4j-sdk default rules for check-code-health.mjs.
 *
 * Kept behavior-equivalent to the original hardcoded guard so that running the
 * script without a code-health.config.json stays 100% compatible. The repository
 * root code-health.config.json mirrors this object; checkCodeHealth.test.mjs
 * asserts both stay in sync.
 */
export const DEFAULT_CONFIG = {
  version: 1,
  root: ".",
  baselinePath: "scripts/code-health-baseline.json",
  limits: {
    ts: 600,
    java: 800,
  },
  scanTargets: [
    {
      id: "desktop-tui-ts",
      extensions: [".ts", ".tsx"],
      includePrefixes: ["ai4j-desktop/src/", "ai4j-tui/src/"],
      excludeSuffixes: [".d.ts"],
    },
    {
      id: "java-main",
      extensions: [".java"],
      includePathSegments: ["/src/main/java/"],
    },
  ],
  skipDirs: {
    root: [".harness", ".worktrees", "harness", "docs-site", "ai4j-flowgram-webapp-demo", "archify"],
    anyDepth: [".git", "node_modules", "target", "dist", "build", "runtime", ".docusaurus"],
  },
  filenameHygieneTargets: ["ai4j*/src/", "ai4j-desktop/tests/", "e2e/", "scripts/"],
  filenameHygienePatterns: [
    "(^|[-_.])(?:[wW]\\d{1,2}[a-zA-Z]?|[wW]ave\\d+|[pP][0-3]|[mM][1-4]|[tT]\\d{2}|[pP]hase\\d+|[sS]print\\d+)(?=$|[-_.A-Z])",
    "(?<=[a-z0-9])(?:W\\d{1,2}[a-zA-Z]?|Wave\\d+|P[0-3]|M[1-4]|T\\d{2}|Phase\\d+|Sprint\\d+)(?=$|[-_.A-Z])",
  ],
  layerRules: [
    {
      id: "desktop-layering",
      description: "Pure lib/api/a2ui modules must not import UI components or App.",
      from: ["ai4j-desktop/src/lib/", "ai4j-desktop/src/api/", "ai4j-desktop/src/a2ui/"],
      forbidImports: ["@/components/", "@/App", "../components/", "../App"],
      message: "Layering violation: pure `lib/`, `api/`, or `a2ui/` module must not import UI components ({target}).",
      hint: "Move shared logic into src/lib or invert the dependency so pure modules never import @/components or @/App.",
    },
  ],
  moduleBoundaries: [
    {
      id: "ai4j-harness",
      description:
        "Harness kernel stays domain-neutral and never depends on CLI, Desktop, or do-anything domain packages.",
      roots: ["ai4j-harness/src/main/java/", "ai4j-harness/src/test/java/"],
      extensions: [".java"],
      publicPaths: [],
      internalPaths: [],
      forbidImports: [
        "io.github.lnyocly.ai4j.cli.",
        "io.github.lnyocly.ai4j.desktop.",
        "io.github.lnyocly.ai4j.da.",
        "io.github.lnyocly.ai4j.harness.da.",
        "io.github.lnyocly.doanything.",
        "com.lnyocly.doanything.",
        "/doanything/i",
      ],
      hint: "Keep ai4j-harness domain-neutral; move CLI/desktop/DA integration into ai4j-cli or ai4j-desktop (AGENTS.md Hard Rule 7).",
    },
    {
      id: "ai4j-extension-api",
      description: "The public extension contract must not depend on the harness runtime.",
      roots: ["ai4j-extension-api/src/main/java/", "ai4j-extension-api/src/test/java/"],
      extensions: [".java"],
      publicPaths: [],
      internalPaths: [],
      forbidImports: ["io.github.lnyocly.ai4j.harness."],
      hint: "ai4j-extension-api is a standalone public contract; depend on it from harness, never the reverse (AGENTS.md Hard Rule 7).",
    },
  ],
  ratchets: [
    {
      id: "get-store-calls",
      kind: "per-file-count",
      baselineSection: "getStoreCalls",
      pattern: "\\.getStore\\s*\\(\\s*\\)",
      targets: {
        extensions: [".java"],
        includePathSegments: ["/src/main/java/"],
      },
      messages: {
        new: "New/unlisted file calls `.getStore()` ({count}x). Direct store access is banned; route through typed command/query APIs.",
        grow: "Direct `.getStore()` calls grew from {allowed} -> {count} (+{delta}). Ratchet rule forbids adding `.getStore()` calls.",
        shrink: "Reduced `.getStore()` calls from {allowed} -> {count} (-{delta})! Run `--update-baseline` to lock in the lower ceiling.",
        eliminated: "Eliminated all `.getStore()` calls! Run `--update-baseline` to remove it from the legacy list.",
      },
      hint: "Route store access through typed command/query APIs.",
    },
    {
      id: "desktop-text-12px",
      kind: "total-count",
      baselineKey: "desktopText12Count",
      reportFile: "ai4j-desktop/src/",
      tipThreshold: 10,
      pattern: "text-\\[12px\\]",
      targets: {
        extensions: [".ts", ".tsx"],
        includePrefixes: ["ai4j-desktop/src/"],
        excludeSuffixes: [".d.ts"],
      },
      messages: {
        grow: "Total `text-[12px]` count grew from {allowed} -> {count} (+{delta}). Ratchet rule forbids increasing `text-[12px]` density.",
        shrink: "Total `text-[12px]` count shrank from {allowed} -> {count} (-{delta})! Run `--update-baseline` to lock in the lower ceiling.",
      },
      hint: "Use the standard typography scale instead of raw text-[12px] density.",
    },
  ],
  contentRules: [
    {
      id: "desktop-no-console-log",
      description: "Production desktop UI code must not spam console.log.",
      targets: {
        extensions: [".ts", ".tsx"],
        includePrefixes: ["ai4j-desktop/src/"],
        excludeSuffixes: [".d.ts"],
      },
      pattern: "\\bconsole\\.log\\s*\\(",
      message: "Avoid `console.log()` in production UI code; use toast/UI telemetry or `console.warn/error`.",
      hint: "Remove console.log or route diagnostics through UI telemetry / console.warn/error.",
    },
  ],
  secretPatterns: [
    {
      id: "openai-anthropic-key",
      name: "OpenAI/Anthropic-like key",
      pattern: "\\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{24,}\\b",
    },
    {
      id: "google-api-key",
      name: "Google API key",
      pattern: "\\bAIza[0-9A-Za-z_-]{30,}\\b",
    },
    {
      id: "github-pat",
      name: "GitHub PAT",
      pattern: "\\b(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{30,}\\b",
    },
    {
      id: "slack-token",
      name: "Slack token",
      pattern: "\\bxox[baprs]-[A-Za-z0-9-]{20,}\\b",
    },
  ],
  localPathPatterns: [
    {
      id: "windows-developer-home",
      name: "Windows developer home path",
      pattern: "[A-Za-z]:\\\\Users\\\\[^\\\\/\\s\"']+\\\\",
    },
    {
      id: "hardcoded-repo-path",
      name: "Hardcoded local repo path",
      pattern: "[A-Za-z]:\\\\My_Project\\\\",
    },
  ],
  importAliases: [{ prefix: "@/", target: "ai4j-desktop/src/" }],
  javaSourceRoots: [],
}
