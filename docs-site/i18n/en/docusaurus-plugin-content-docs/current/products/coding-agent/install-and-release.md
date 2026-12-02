---
title: "Install and Release"
description: "Complete installation and distribution matrix covering AI4J Studio Desktop installers, npm CLI (@lnyocly/ai4j), Homebrew Tap, zero-dependency shell installers, manual fat-jar builds, and Maven Central releases."
tags: [how-to]
---

# Install and Release

AI4J separates distribution cleanly across two audiences:

- **End-user Desktop & Terminal Developers (AI4J Studio / CLI / TUI)**: Ready-to-install native desktop installers, the global npm CLI, Homebrew Tap, and zero-dependency shell installers with no manual Maven or JDK setup required.
- **Java Application Integrators (SDK / Starter / Plugins)**: Standard Java 8+ artifacts on Maven Central (`ai4j`, `ai4j-spring-boot-starter`, `ai4j-agent`, `ai4j-coding`, `ai4j-cli`, `ai4j-bom`).

---

## 1. AI4J Studio Desktop (Recommended, Zero JDK Setup)

Download the native installer for your OS from [GitHub Releases (`studio-v*`)](https://github.com/LnYo-Cly/ai4j/releases). The desktop app is built on **Tauri v2** with an embedded slim **JRE 25** runtime — install and launch without installing Java separately:

| Platform | Artifact | Notes |
| --- | --- | --- |
| **Windows (x64)** | `AI4J.Studio_*_x64-setup.exe` / `.msi` | NSIS and MSI installers with bundled local runtime |
| **macOS (Apple Silicon)** | `AI4J.Studio_*_aarch64.dmg` | Native overlay titlebar with verified ad-hoc bundle seal |
| **Linux (x64)** | `ai4j-studio_*_amd64.deb` / `.rpm` | Native Debian and RPM packages for Ubuntu, Debian, Fedora, and RHEL |

After launching, configure any OpenAI, Anthropic, Gemini, DeepSeek, Qwen, Zhipu, or Ollama provider in Settings, and browse/install official plugins from `LnYo-Cly/ai4j-plugins` directly in the **Plugins & Skills** panel.

---

## 2. Terminal CLI / TUI Installation

### 2.1 Global npm Package (Recommended)

```bash
npm install -g @lnyocly/ai4j
ai4j --help
ai4j doctor
```

`@lnyocly/ai4j` installs the global `ai4j` command with full access to `code`, `tui`, `acp`, `plugin`, `extension`, `run`, `trust`, and `doctor`.

### 2.2 Homebrew (macOS / Linux)

```bash
brew tap LnYo-Cly/tap
# CLI / TUI
brew install ai4j
# macOS Desktop App
brew install --cask ai4j-studio
```

### 2.3 Zero-Dependency Shell Installers (with SHA-256 Verification)

If Node.js or Java is not installed, run the one-line installer. It verifies `SHA256SUMS.txt` and automatically provisions a portable **Eclipse Temurin 25 LTS JRE** under `~/.ai4j/runtime/jre` when needed:

**macOS / Linux:**

```bash
curl -fsSL https://lnyo-cly.github.io/ai4j/install.sh | bash
```

**Windows (PowerShell):**

```powershell
irm https://lnyo-cly.github.io/ai4j/install.ps1 | iex
```

Optional environment overrides:

| Variable | Default | Purpose |
| --- | --- | --- |
| `AI4J_VERSION` | `latest` | Pin a specific release tag (e.g. `studio-v0.1.0`) |
| `AI4J_INSTALL_DIR` | `~/.ai4j` | Override installation root |
| `AI4J_FORCE_PORTABLE_JRE` | `0` | Set to `1` to force an isolated portable JRE |
| `AI4J_SKIP_DOCTOR` | `0` | Set to `1` to skip post-install `ai4j doctor` |

---

## 3. Building from Source and Manual `java -jar`

When hacking on `ai4j-cli` or packaging for air-gapped environments, build the runnable fat jar directly:

```bash
mvn -pl ai4j-cli -am -DskipTests package
```

The shaded artifact is emitted at `ai4j-cli/target/ai4j-cli-<version>-jar-with-dependencies.jar` with main class `io.github.lnyocly.ai4j.cli.Ai4jCliMain`.

### 3.1 Using the Repository Launchers

`ai4j-cli/src/main/distribution/bin/` ships `ai4j` (Unix) and `ai4j.bat` (Windows). Arrange them in `bin/` + `lib/`:

```text
ai4j-cli-<version>/
  bin/
    ai4j
    ai4j.bat
  lib/
    ai4j-cli-<version>-jar-with-dependencies.jar
```

Or point directly to the jar via `AI4J_JAR`:

```bash
export AI4J_JAR=/path/to/ai4j-cli-<version>-jar-with-dependencies.jar
ai4j code --model gpt-5-mini
```

### 3.2 Direct `java -jar`

```bash
java -jar ai4j-cli/target/ai4j-cli-<version>-jar-with-dependencies.jar code --model gpt-5-mini
```

Launchers strictly locate `java` and the fat jar and forward CLI arguments — they never hardcode providers, models, or secrets.

---

## 4. Top-Level `Ai4jCli` Subcommands

| Subcommand | Role |
| --- | --- |
| `code` | Coding Agent interactive session or one-shot host (default) |
| `tui` | Launch the terminal workbench (`code --ui tui`) |
| `acp` | Run as an ACP JSON-RPC stdio server for IDEs and desktop hosts |
| `plugin` | Browse and install official or custom marketplace plugins (e.g. `ai4j plugin install jina-reader`) |
| `extension` | List, inspect, validate, plan, check, and run classpath `Ai4jExtension` packages |
| `run` | Execute an Agent Blueprint YAML once |
| `trust` | Manage trusted workspace hook directories |
| `doctor` | Diagnose local Java, runtime, provider, and workspace setup |

---

## 5. Maven Central vs. Studio Release Pipelines

| Pipeline | Trigger | Audience | Outputs |
| --- | --- | --- | --- |
| **Maven Central (`release` profile)** | SDK releases | Java / Spring Boot integrators | `ai4j`, `ai4j-bom`, `ai4j-spring-boot-starter`, `ai4j-agent`, `ai4j-coding`, `ai4j-cli` + sources/javadoc/GPG signatures |
| **Studio Release (`studio-v*` tag)** | `studio-release.yml` CI | Desktop & CLI end users | Windows `.exe`/`.msi`, macOS `.dmg`, Linux `.deb`/`.rpm`, `SHA256SUMS.txt`, npm `@lnyocly/ai4j`, Homebrew Tap updates |

---

## 6. Further Reading

1. [Coding Agent Quickstart](/docs/products/coding-agent/quickstart)
2. [CLI / TUI Usage Guide](/docs/products/coding-agent/cli-and-tui)
3. [Plugin Packages & Official Catalog](/docs/extending/plugins/plugin-packages)
4. [Coding Agent Harness Integration](/docs/products/coding-agent/harness-integration)
5. [Command Reference](/docs/products/coding-agent/command-reference)
