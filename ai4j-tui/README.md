# `@ai4j/tui` — OpenCode-Grade Terminal UI for `ai4j-sdk`

Standalone modern TUI built with **OpenTUI (`@opentui/core` + `@opentui/solid`)**, connected to `ai4j-cli`'s shared single-JVM multi-workspace daemon (`ai4j-cli serve`).

## Architecture (OpenCode + Shared JVM Daemon)

- **1 Shared JVM across N windows & projects**: The first window auto-starts `ai4j-cli serve --port 0` and writes discovery metadata to `~/.ai4j/daemon.json`. Subsequent terminal windows in any project directory attach to the same JVM in <20ms with isolated per-workspace sessions.
- **Zero-config onboarding**: On first launch (when no model provider is configured yet), a centered **Connect Model Provider** modal opens automatically. Pick a preset (OpenAI, DeepSeek, Zhipu GLM, Anthropic Claude, Google Gemini, DashScope, MiniMax, Kimi, Ollama Local, or Custom OpenAI-compatible), enter your API key (optional for Ollama), and save directly to `~/.ai4j/providers.json`.
- **Proxy-proof loopback**: Loopback requests bypass system HTTP proxies so local VPN/proxy settings never interfere.
- **Future Web/Mobile ready**: The same `ai4j-cli serve` HTTP REST + SSE daemon exposes `/workspaces`, `/config`, `/session/*`, and `/event`.

## Quick Start

```powershell
# 1. Build ai4j-cli fat JAR once (from repo root)
mvn -pl ai4j-cli -DskipTests package

# 2. Launch AI4J TUI in any project directory
cd G:\My_Project\java\ai4j-sdk\ai4j-tui
bun run dev -- --workspace G:\path\to\your-project
```

### Launch Modes

- **Default (Shared JVM Daemon)**: `bun run dev`
- **Attach to existing/remote daemon**: `bun run dev -- --attach http://127.0.0.1:4096 --token <token>`
- **Isolated STDIO NDJSON bridge**: `bun run dev -- --stdio`
- **Offline visual demo**: `bun run demo`

### Shortcuts

| Key | Action |
|---|---|
| `Enter` / `Shift+Enter` | Send prompt / Insert newline |
| `Ctrl+K` (or `/connect`) | Connect or switch model provider |
| `Ctrl+P` (or `/commands`) | Open centered Command Palette |
| `Ctrl+T` (or `/theme`) | Cycle themes (`OpenCode Dark`, `Claude Warm`, `Catppuccin Mocha`, `Tokyo Night`) |
| `Tab` (or `/mode`) | Toggle `BUILD` / `PLAN` mode |
| `Ctrl+B` (or `/sidebar`) | Toggle responsive right sidebar |
| `Ctrl+D` (or `/diff`) | Toggle native `<diff>` between `unified` and `split` |
| `Esc` | Close modal or abort active streaming turn |
| `Ctrl+C` | Exit TUI (shared JVM stays warm; run `/stop-daemon` to stop it) |
