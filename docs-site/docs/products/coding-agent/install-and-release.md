---
title: 安装与发布
description: 覆盖 AI4J Studio 桌面端、npm 全局 CLI (@lnyocly/ai4j)、Homebrew Tap、零依赖一键安装脚本、fat jar 手动构建与 Maven Central 发布的完整安装与分发矩阵。
tags: [how-to]
---

# 安装与发布

AI4J 面向两类使用者提供清晰的产物边界：

- **终端与桌面开发者（AI4J Studio / CLI / TUI）**：开箱即用的跨平台桌面安装包、npm CLI、Homebrew Tap 与零依赖安装脚本，无需手动配置 Maven 或 JDK。
- **Java 生态集成开发者（SDK / Starter / 插件）**：通过 Maven Central 获取 `ai4j`、`ai4j-spring-boot-starter`、`ai4j-agent`、`ai4j-coding`、`ai4j-cli` 等标准 Java 8+ 构件。

---

## 1. AI4J Studio 桌面端（推荐，零 JDK 依赖）

从 [GitHub Releases (`studio-v*`)](https://github.com/LnYo-Cly/ai4j/releases) 直接下载对应平台安装包。桌面版基于 **Tauri v2** 构建并内嵌精简 **JRE 25** 运行时，双击即可启动，无需提前安装 Java：

| 平台 | 安装产物 | 说明 |
| --- | --- | --- |
| **Windows (x64)** | `AI4J.Studio_*_x64-setup.exe` / `.msi` | NSIS 与 MSI 安装包，支持自动注册快捷方式与内置运行时 |
| **macOS (Apple Silicon)** | `AI4J.Studio_*_aarch64.dmg` | 原生 Overlay 标题栏、已做 ad-hoc bundle seal 校验 |
| **Linux (x64)** | `ai4j-studio_*_amd64.deb` / `.rpm` | 原生 Debian / RPM 软件包，适配 Ubuntu / Debian / Fedora / RHEL |

安装完成后可直接在设置中心配置任意 OpenAI / Anthropic / Gemini / DeepSeek / 通义千问 / 智谱 / Ollama Provider，并在 **插件与技能** 面板浏览和安装官方插件目录（`LnYo-Cly/ai4j-plugins`）。

---

## 2. 终端 CLI / TUI 安装

### 2.1 npm 全局安装（推荐）

```bash
npm install -g @lnyocly/ai4j
ai4j --help
ai4j doctor
```

`@lnyocly/ai4j` 会安装全局 `ai4j` 命令入口，并自动复用本地 Java 运行时或按需拉取便携运行时，支持 `code` / `tui` / `acp` / `plugin` / `extension` / `doctor` 等全部子命令。

### 2.2 Homebrew（macOS / Linux）

```bash
brew tap LnYo-Cly/tap
# CLI / TUI
brew install ai4j
# macOS 桌面应用
brew install --cask ai4j-studio
```

### 2.3 零依赖一键安装脚本（含 SHA-256 校验）

如果机器上没有 Node.js 或 Java，可直接运行一键脚本；脚本会校验 `SHA256SUMS.txt`，并在未检测到合适 JDK 时自动将便携版 **Eclipse Temurin 25 LTS JRE** 安装到 `~/.ai4j/runtime/jre`：

**macOS / Linux：**

```bash
curl -fsSL https://lnyo-cly.github.io/ai4j/install.sh | bash
```

**Windows (PowerShell)：**

```powershell
irm https://lnyo-cly.github.io/ai4j/install.ps1 | iex
```

支持的可选环境变量：

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `AI4J_VERSION` | `latest` | 指定特定 release tag（如 `studio-v0.1.0`） |
| `AI4J_INSTALL_DIR` | `~/.ai4j` | 自定义安装目录 |
| `AI4J_FORCE_PORTABLE_JRE` | `0` | 设为 `1` 强制使用隔离的便携版 JRE |
| `AI4J_SKIP_DOCTOR` | `0` | 设为 `1` 安装后跳过 `ai4j doctor` 自检 |

---

## 3. 从源码构建与手动 `java -jar`

如果你在开发 `ai4j-cli` 或需要在内网离线环境中自行打包，可直接构建 fat jar：

```bash
mvn -pl ai4j-cli -am -DskipTests package
```

编译产物位于 `ai4j-cli/target/ai4j-cli-<version>-jar-with-dependencies.jar`，主类为 `io.github.lnyocly.ai4j.cli.Ai4jCliMain`。

### 3.1 使用仓库内 launcher

仓库 `ai4j-cli/src/main/distribution/bin/` 下提供 `ai4j`（Unix）和 `ai4j.bat`（Windows）启动脚本，按 `bin/` + `lib/` 目录摆放即可运行：

```text
ai4j-cli-<version>/
  bin/
    ai4j
    ai4j.bat
  lib/
    ai4j-cli-<version>-jar-with-dependencies.jar
```

也可直接通过 `AI4J_JAR` 显式指向 fat jar：

```bash
export AI4J_JAR=/path/to/ai4j-cli-<version>-jar-with-dependencies.jar
ai4j code --model gpt-5-mini
```

### 3.2 直接运行 fat jar

```bash
java -jar ai4j-cli/target/ai4j-cli-<version>-jar-with-dependencies.jar code --model gpt-5-mini
```

launcher 遵循严格职责边界：仅负责定位 `java` 与 fat jar 并透传参数，不硬编码 Provider / 模型 / 密钥，所有配置解析仍由 `Ai4jCli` 负责。

---

## 4. `Ai4jCli` 顶层子命令一览

| 子命令 | 作用 |
| --- | --- |
| `code` | Coding Agent 交互会话或单次任务宿主（默认子命令） |
| `tui` | 启动终端工作台界面（等价于 `code --ui tui`） |
| `acp` | 以 ACP JSON-RPC stdio server 模式供 IDE / 桌面端接入 |
| `plugin` | 管理官方/自定义插件市场目录与安装（如 `ai4j plugin install jina-reader`） |
| `extension` | 检查、校验、预览并运行 classpath 上的 `Ai4jExtension` 插件包 |
| `run` | 执行一次 Agent Blueprint YAML |
| `trust` | 管理工作区 Hook 信任列表 |
| `doctor` | 诊断本地 Java、运行时、Provider 与工作区环境 |

---

## 5. Maven Central 发布 vs Studio 发布链路

仓库维护两条独立且互补的发布链路：

| 发布链路 | 触发方式 | 目标受众 | 产物 |
| --- | --- | --- | --- |
| **Maven Central (`release` profile)** | SDK 版本发布 | Java / Spring Boot 集成方 | `ai4j`、`ai4j-bom`、`ai4j-spring-boot-starter`、`ai4j-agent`、`ai4j-coding`、`ai4j-cli` 等标准 jar + sources + javadoc + GPG 签名 |
| **Studio Release (`studio-v*` tag)** | `studio-release.yml` CI | AI4J Studio 桌面与终端用户 | Windows `.exe`/`.msi`、macOS `.dmg`、Linux `.deb`/`.rpm`、`SHA256SUMS.txt`、npm `@lnyocly/ai4j`、Homebrew Tap 同步 |

---

## 6. 推荐下一步

1. [Coding Agent 快速开始](/docs/products/coding-agent/quickstart)
2. [CLI / TUI 使用指南](/docs/products/coding-agent/cli-and-tui)
3. [插件包与官方插件目录](/docs/extending/plugins/plugin-packages)
4. [Coding Agent Harness 集成](/docs/products/coding-agent/harness-integration)
5. [命令参考](/docs/products/coding-agent/command-reference)
