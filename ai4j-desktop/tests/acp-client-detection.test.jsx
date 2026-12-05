import { expect, test } from "bun:test"
import { TooltipProvider } from "@radix-ui/react-tooltip"
import { renderToStaticMarkup } from "react-dom/server"
import { AcpClientDetectionBar } from "../src/components/control-plane/AcpClientDetectionBar"
import { AgentCliIcon, resolveAgentCliKind } from "../src/components/control-plane/AgentCliIcon"

test("resolveAgentCliKind maps agent CLIs, HA runtimes, and commands to distinct brand icons", () => {
  expect(resolveAgentCliKind({ command: "codex-acp" })).toBe("codex")
  expect(resolveAgentCliKind({ clientKind: "claude" })).toBe("claude")
  expect(resolveAgentCliKind({ command: "dsh" })).toBe("deepseek")
  expect(resolveAgentCliKind({ runtimeType: "ha:agy" })).toBe("agy")
  expect(resolveAgentCliKind({ id: "sdk-default", runtimeType: "ai4j-sdk" })).toBe("ai4j")
  expect(resolveAgentCliKind({ runtimeType: "a2a" })).toBe("a2a")

  const codexSvg = renderToStaticMarkup(<AgentCliIcon clientKind="codex" />)
  const mutedCodexSvg = renderToStaticMarkup(<AgentCliIcon clientKind="codex" muted />)
  expect(codexSvg).toContain("text-[#10A37F]")
  expect(mutedCodexSvg).toContain("opacity-45 grayscale")
})

test("AcpClientDetectionBar renders per-agent icons, existence status, and local versions", () => {
  const html = renderToStaticMarkup(
    <TooltipProvider>
      <AcpClientDetectionBar
        presets={[
          {
            id: "codex-acp",
            name: "Codex CLI",
            clientKind: "codex",
            icon: "codex",
            command: "codex-acp",
            cliCommand: "codex",
            detectedCommand: "codex",
            args: [],
            installed: true,
            cliInstalled: true,
            acpAvailable: false,
            detectionStatus: "cli-only",
            version: "0.164.0",
          },
          {
            id: "opencode-acp",
            name: "OpenCode",
            clientKind: "opencode",
            icon: "opencode",
            command: "opencode",
            args: ["acp"],
            installed: true,
            acpAvailable: true,
            detectionStatus: "ready",
            version: "1.19.0",
          },
          {
            id: "gemini-acp",
            name: "Gemini CLI",
            clientKind: "gemini",
            icon: "gemini",
            command: "gemini",
            args: ["--experimental-acp"],
            installed: false,
            acpAvailable: false,
            detectionStatus: "missing",
          },
        ]}
        detectedInstallations={[]}
        isScanning={false}
        onRescan={() => {}}
        onSelectPreset={() => {}}
      />
    </TooltipProvider>,
  )

  expect(html).toContain("2/3")
  expect(html).toContain("Codex CLI")
  expect(html).toContain("v0.164.0")
  expect(html).toContain("text-[#10A37F]")
  expect(html).toContain("OpenCode")
  expect(html).toContain("v1.19.0")
  expect(html).toContain("Gemini CLI")
  expect(html).toContain("opacity-45 grayscale")
})
