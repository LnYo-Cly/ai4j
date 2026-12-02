<p align="center">
  <img src="ai4j-desktop/public/logo.svg" width="76" height="76" alt="AI4J Logo" />
</p>

<h1 align="center">AI4J · Java AI Agentic SDK & AI4J Studio</h1>

<p align="center">
  <strong>One Core, Two Flagship Surfaces</strong> — A full-stack <strong>JDK 8+</strong> Java AI Agentic SDK paired with the cross-platform <strong>AI4J Studio Desktop & CLI/TUI</strong>
</p>

<p align="center">
  <a href="https://search.maven.org/artifact/io.github.lnyo-cly/ai4j"><img src="https://img.shields.io/maven-central/v/io.github.lnyo-cly/ai4j?color=2563EB&label=Maven%20Central" alt="Maven Central" /></a>
  <a href="https://www.npmjs.com/package/@lnyocly/ai4j"><img src="https://img.shields.io/npm/v/%40lnyocly%2Fai4j?color=CB3837&label=npm%20%40lnyocly%2Fai4j" alt="npm @lnyocly/ai4j" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j/releases"><img src="https://img.shields.io/github/v/release/LnYo-Cly/ai4j?include_prereleases&color=7C3AED&label=AI4J%20Studio" alt="AI4J Studio Release" /></a>
  <img src="https://img.shields.io/badge/JDK-8%2B%20%7C%2025%20LTS-16A34A" alt="JDK 8+ | 25 LTS" />
  <img src="https://img.shields.io/badge/Spring%20Boot-2%20%7C%203%20%7C%204-6DB33F" alt="Spring Boot 2 | 3 | 4" />
</p>

<p align="center">
  <a href="https://lnyo-cly.github.io/ai4j/"><img src="https://img.shields.io/badge/Docs-Documentation-0A7EA4" alt="Docs" /></a>
  <a href="https://deepwiki.com/LnYo-Cly/ai4j"><img src="https://deepwiki.com/badge.svg" alt="Ask DeepWiki" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j-plugins"><img src="https://img.shields.io/badge/Plugins-Official%20Registry-F59E0B" alt="Official Plugins" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-1F6FEB" alt="Apache-2.0" /></a>
</p>

<p align="center">
  <a href="README.md">中文</a> · <strong>English</strong> · <a href="https://github.com/LnYo-Cly/ai4j/releases">Download AI4J Studio</a> · <a href="https://lnyo-cly.github.io/ai4j/">Docs</a> · <a href="https://github.com/LnYo-Cly/ai4j-plugins">Plugin Registry</a>
</p>

---

## One Core, Three Ways to Use AI4J

| Surface | Best For | Distribution | Key Strengths |
|---|---|---|---|
| **AI4J Studio Desktop** | Engineers, architects, daily coding | [GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases)<br/>Win `.exe`/`.msi` · macOS ARM64 `.dmg` · Linux `.deb`/`.rpm` | Zero-dependency installer (bundled runtime) · System tray · Built-in Harness Control Plane · Memory Explorer · Plugin Hub · Mobile QR pairing |
| **AI4J CLI & TUI** | Terminal power users, CI, IDE ACP | `npm i -g @lnyocly/ai4j`<br/>or Homebrew / install scripts | Run `ai4j` for interactive TUI · `ai4j code` / `serve` / `acp` / `doctor` · Native MCP, Skills & live plugin install |
| **AI4J Java SDK & Starter** | Java / Spring Boot applications | Maven Central `io.github.lnyo-cly:ai4j` | **JDK 8+** bytecode · Single starter across **Spring Boot 2 / 3 / 4** · 12+ LLM providers · Built-in RAG, Agents & `ai4j-harness` |

---

## Architecture Overview

```mermaid
flowchart TB
    subgraph Surfaces["Surfaces"]
        GUI["AI4J Studio Desktop<br/>(Tauri v2 + React · Win / macOS / Linux)"]
        CLI["AI4J CLI / TUI / ACP<br/>(npm @lnyocly/ai4j)"]
        APP["Your Java / Spring Boot App<br/>(Spring Boot 2 / 3 / 4 Single Starter)"]
    end

    subgraph Runtime["Agent & Harness Runtime"]
        CODING["ai4j-coding<br/>Workspace Tools · Approvals · Compaction · Shadow Git"]
        HARNESS["ai4j-harness<br/>Durable Task Ledger · Leases · Review Gates · Self-Hosted"]
        AGENT["ai4j-agent<br/>ReAct · CodeAct · StateGraph · SubAgents & Teams"]
    end

    subgraph Core["Core Capabilities (JDK 8+)"]
        SDK["ai4j Core SDK<br/>12+ Providers · Chat / Responses / Messages · Multimodal"]
        RAG["ai4j-rag<br/>8 Vector Stores · Hybrid Retrieval · Rerank · Tika / MinerU"]
        INTEROP["Ecosystem Interop<br/>MCP Client/Server · A2A · AgentFlow · ai4j-plugins"]
    end

    GUI --> CODING
    CLI --> CODING
    APP --> AGENT
    APP --> SDK
    CODING --> HARNESS
    CODING --> AGENT
    HARNESS --> AGENT
    AGENT --> SDK
    AGENT --> RAG
    AGENT --> INTEROP
```

---

## Quickstart in 30 Seconds

### Track A: AI4J Studio Desktop & CLI

#### 1. Desktop App (Zero Java Setup Required)
Download the native installer from **[GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases)**:
- **Windows (x64)**: `AI4J.Studio_*_x64-setup.exe` or `.msi`
- **macOS (Apple Silicon)**: `AI4J.Studio_*_aarch64.dmg`
- **Linux (x64)**: `AI4J.Studio_*_amd64.deb` / `.rpm`

#### 2. CLI & TUI (`ai4j`)

```bash
# Install globally via npm (Node >= 18; downloads SHA-256 verified ai4j-cli.jar)
npm i -g @lnyocly/ai4j

# Launch interactive terminal TUI
ai4j

# One-shot coding task / shared local daemon / environment check / plugin install
ai4j code --prompt "Summarize this repository's module boundaries"
ai4j serve
ai4j doctor
ai4j plugin install jina-reader
```

> Prefer a zero-Node shell installer?
> - Windows PowerShell: `irm https://raw.githubusercontent.com/LnYo-Cly/ai4j/main/scripts/install.ps1 | iex`
> - macOS / Linux: `curl -fsSL https://raw.githubusercontent.com/LnYo-Cly/ai4j/main/scripts/install.sh | bash`

---

### Track B: Java SDK & Spring Boot Starter

#### Spring Boot (Single Starter for Spring Boot 2, 3 & 4)

```xml
<dependency>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-spring-boot-starter</artifactId>
    <version>2.8.1</version>
</dependency>
```

```yaml
ai:
  openai:
    api-key: ${OPENAI_API_KEY}
```

```java
@Autowired
private AiService aiService;
```

#### Plain Java (JDK 8+)

```xml
<dependency>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j</artifactId>
    <version>2.8.1</version>
</dependency>
```

```java
OpenAiConfig config = new OpenAiConfig();
config.setApiKey(System.getenv("OPENAI_API_KEY"));
Configuration configuration = new Configuration();
configuration.setOpenAiConfig(config);

AiService aiService = new AiService(configuration);
IChatService chatService = aiService.getChatService(PlatformType.OPENAI);

ChatCompletion request = ChatCompletion.builder()
        .model("gpt-4o-mini")
        .message(ChatMessage.withUser("Describe AI4J in one sentence"))
        .build();

ChatCompletionResponse response = chatService.chatCompletion(request);
System.out.println(response.getChoices().get(0).getMessage().getContent().getText());
```

> Switching to DeepSeek, Anthropic, DashScope, Doubao, Zhipu, MiniMax, Moonshot, or Ollama requires only changing `PlatformType` and its config object.

---

## Highlights

- **Unified 12+ Provider Access**: OpenAI (and compatible endpoints), Anthropic, DeepSeek, DashScope, Doubao, Zhipu, Moonshot, MiniMax, Hunyuan, Lingyi, Ollama, Baichuan, and Suno across Chat, Responses, Messages, SSE streaming, tool calling, Embedding, Rerank, and multimodal APIs.
- **Complete Agent Orchestration**: Built-in ReAct, CodeAct, Deep Research, StateGraph workflows, subagent delegation, and multi-agent teams.
- **Built-in `ai4j-harness` Governance Engine**: Durable File/JDBC task ledgers, multi-worker leases, independent review gates ("done ≠ accepted"), full event audit trail, and decision-to-rule learning reflow — active by default in AI4J Studio with zero external CLI dependency.
- **End-to-End Built-in RAG**: Document loaders (Tika & MinerU OCR/Markdown), semantic chunking, 8 vector stores (Pinecone, Qdrant, pgvector, Milvus, Redis, Elasticsearch, Chroma, InMemory), hybrid retrieval, reranking, and citations.
- **Open Interop & Enterprise Safety**: MCP Client & Server (Stdio / SSE / Streamable HTTP), A2A protocol, Dify/Coze/n8n AgentFlow bridges, sandbox SPI, approval policies, Shadow Git checkpoints, secret/PII redaction, and `ai4j-testing` deterministic replay fixtures.

---

## Official Plugin Registry (`LnYo-Cly/ai4j-plugins`)

AI4J plugins are standard Java 8 JARs discovered via `ServiceLoader` behind explicit `enable / allow / expose` security gates — **the same package works in both Java SDK projects and AI4J Studio / CLI**:

| Plugin | Extension ID | Description | Key Requirement |
|---|---|---|---|
| **Jina Reader** | `jina-reader` | Convert public web pages to clean Markdown (`r.jina.ai`) | **Keyless** (optional `JINA_API_KEY`) |
| **Bocha Search** | `bocha-search` | Bocha AI Web Search (Chinese & international web retrieval) | `BOCHA_API_KEY` |
| **Tavily Search** | `tavily-search` | Tavily AI web & news search with direct answers | `TAVILY_API_KEY` |
| **GitHub Ops** | `github-ops` | Inspect repo metadata, open issues, PRs & releases | **Keyless for public repos** (optional `GITHUB_TOKEN`) |
| **Dynamic Workflow** | `dynamic-workflow` | Host-mediated dynamic workflow orchestration | None |
| **You.com Search** | `you-search` | You.com web search grounding | `YDC_API_KEY` |

- **One-click in Studio / CLI**: Open **Plugins & Skills** in AI4J Studio or run `ai4j plugin install jina-reader` (Registry feed: `https://raw.githubusercontent.com/LnYo-Cly/ai4j-plugins/main/registry.json`).
- **Java SDK**: See [LnYo-Cly/ai4j-plugins](https://github.com/LnYo-Cly/ai4j-plugins) and the [Plugin Author Cookbook](docs-site/docs/extending/plugins/plugin-author-cookbook.md).

---

## Monorepo Modules

| Module | Responsibility |
|---|---|
| `ai4j` | Core SDK: 12+ providers, Chat/Responses/Messages, multimodal & realtime APIs |
| `ai4j-agent` | Agent runtime: ReAct, CodeAct, StateGraph, SubAgents, Teams, Trace & Memory |
| `ai4j-harness` / `ai4j-ambient` | Durable task ledger, leases, review gates & ambient daemon runtime |
| `ai4j-rag` / `ai4j-document-tika` | Built-in RAG, 8 vector stores, reranking, Tika & MinerU parsing |
| `ai4j-mcp` / `ai4j-a2a` / `ai4j-sandbox` | MCP Client/Server, A2A protocol, Sandbox SPI |
| `ai4j-coding` / `ai4j-cli` | Coding Agent runtime, CLI / TUI / ACP / HTTP+SSE daemon & plugin manager |
| `ai4j-desktop` / `packages/ai4j-cli-npm` | **AI4J Studio Desktop (Tauri v2 + React)** & **`@lnyocly/ai4j` npm CLI** |
| `ai4j-spring-boot-starter` | Unified single-package Spring Boot starter (**Spring Boot 2 / 3 / 4**) |
| `ai4j-flowgram-spring-boot-starter` | FlowGram visual workflow starter & runtime bridge |
| `ai4j-extension-api` / `ai4j-plugin-*` | Lightweight extension SPI & official plugin packages |
| `ai4j-testing` / `ai4j-bom` | Deterministic record/replay testing fixtures & version alignment BOM |

---

## Documentation & Community

- **[Official Documentation](https://lnyo-cly.github.io/ai4j/)**: Bilingual guides with source-aligned architecture diagrams
- **[DeepWiki](https://deepwiki.com/LnYo-Cly/ai4j)**: Ask natural-language questions about any part of the codebase
- **Key Guides**: [Feature Map](docs-site/docs/getting-started/feature-map.md) · [Spring Boot Quickstart](docs-site/docs/integrations/spring-boot/quickstart.md) · [AI4J Studio Install & Release](docs-site/docs/products/coding-agent/install-and-release.md) · [Harness Runtime](docs-site/docs/agent/harness-runtime.md) · [Contributing](CONTRIBUTING.md)

## License

[Apache License 2.0](LICENSE)
