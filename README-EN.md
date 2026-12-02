<p align="center">
  <img src="ai4j-desktop/public/logo.svg" width="76" height="76" alt="AI4J Logo" />
</p>

<h1 align="center">AI4J</h1>

<p align="center">
  <strong>Java AI Agentic SDK</strong> &amp; <strong>AI4J Studio (GUI / TUI)</strong><br/>
  A <strong>JDK 8+</strong> Java AI framework paired with a zero-dependency cross-platform desktop &amp; terminal Agent workbench
</p>

<p align="center">
  <a href="https://search.maven.org/artifact/io.github.lnyo-cly/ai4j"><img src="https://img.shields.io/maven-central/v/io.github.lnyo-cly/ai4j?color=2563EB&label=Maven%20Central" alt="Maven Central" /></a>
  <a href="https://www.npmjs.com/package/@lnyocly/ai4j"><img src="https://img.shields.io/npm/v/%40lnyocly%2Fai4j?color=CB3837&label=npm%20%40lnyocly%2Fai4j" alt="npm @lnyocly/ai4j" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j/releases"><img src="https://img.shields.io/github/v/release/LnYo-Cly/ai4j?color=7C3AED&label=AI4J%20Studio" alt="AI4J Studio Release" /></a>
  <img src="https://img.shields.io/badge/JDK-8%2B%20%7C%2025%20LTS-16A34A" alt="JDK 8+ | 25 LTS" />
  <img src="https://img.shields.io/badge/Spring%20Boot-2%20%7C%203%20%7C%204-6DB33F" alt="Spring Boot 2 | 3 | 4" />
</p>

<p align="center">
  <a href="https://lnyo-cly.github.io/ai4j/en/"><img src="https://img.shields.io/badge/Docs-Documentation-0A7EA4" alt="Docs" /></a>
  <a href="https://deepwiki.com/LnYo-Cly/ai4j"><img src="https://deepwiki.com/badge.svg" alt="Ask DeepWiki" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j-plugins"><img src="https://img.shields.io/badge/Plugins-Official%20Registry-F59E0B" alt="Official Plugins" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-1F6FEB" alt="Apache-2.0" /></a>
</p>

<p align="center">
  <a href="README.md">中文</a> · <strong>English</strong> · <a href="https://github.com/LnYo-Cly/ai4j/releases">Download AI4J Studio</a> · <a href="https://lnyo-cly.github.io/ai4j/en/">Docs</a> · <a href="https://github.com/LnYo-Cly/ai4j-plugins">Plugin Registry</a>
</p>

---

## Using AI4J Studio (Desktop GUI / Terminal CLI & TUI)

If you want to use AI4J directly as an Agent workbench for coding and engineering tasks — no Java development required:

### Desktop App (GUI, Zero JDK Setup)

Download the native installer for your OS from **[GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases)** (ships with a slim embedded runtime, built-in Harness control plane, and plugin marketplace):

- **Windows (x64)**: `AI4J.Studio_*_x64-setup.exe` / `.msi`
- **macOS (Apple Silicon)**: `AI4J.Studio_*_aarch64.dmg`
- **Linux (x64)**: `AI4J.Studio_*_amd64.deb` / `.rpm`

### CLI & Terminal Workbench (CLI / TUI)

```bash
# Install via npm (Node >= 18)
npm i -g @lnyocly/ai4j

# Launch interactive terminal workbench
ai4j

# One-shot coding task / local daemon / diagnostics
ai4j code --prompt "Inspect the repository layout"
ai4j serve
ai4j doctor
```

> Or install without Node.js (automatically provisions a portable runtime if Java is missing):
> - macOS / Linux: `curl -fsSL https://lnyo-cly.github.io/ai4j/install.sh | bash`
> - Windows PowerShell: `irm https://lnyo-cly.github.io/ai4j/install.ps1 | iex`

See the [Install and Release Guide](https://lnyo-cly.github.io/ai4j/en/docs/products/coding-agent/install-and-release) for full CLI options and distribution channels.

---

## Embedding AI4J as a Java SDK

If you are building Java or Spring Boot applications and want to integrate multi-provider LLM calls, RAG, MCP, Agents, or Harness:

### Spring Boot (One Starter for Spring Boot 2 / 3 / 4)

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

### Plain Java (JDK 8+)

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
        .message(ChatMessage.withUser("Introduce AI4J in one sentence"))
        .build();

ChatCompletionResponse response = chatService.chatCompletion(request);
System.out.println(response.getChoices().get(0).getMessage().getContent().getText());
```

> For the full feature set — providers, RAG, MCP, Agents, Harness, and FlowGram — see the **[Documentation Site](https://lnyo-cly.github.io/ai4j/en/)**.

---

## Plugin Ecosystem

Official plugins are maintained in **[LnYo-Cly/ai4j-plugins](https://github.com/LnYo-Cly/ai4j-plugins)**:

- Browse and install directly inside **AI4J Studio → Plugins & Skills** or via `ai4j plugin install <id>`.
- Consume the same Java 8 plugin JARs in **Java / Spring Boot** projects via Maven with `ServiceLoader` discovery and explicit `enable / allow / expose` security gates.

See [LnYo-Cly/ai4j-plugins](https://github.com/LnYo-Cly/ai4j-plugins) and the [Plugin Packages Guide](https://lnyo-cly.github.io/ai4j/en/docs/extending/plugins/plugin-packages) for details.

---

## Documentation & Navigation

- **[Documentation Site](https://lnyo-cly.github.io/ai4j/en/)**: Guides, feature map, and API reference
- **[DeepWiki](https://deepwiki.com/LnYo-Cly/ai4j)**: AI-assisted interactive codebase guide
- **[Monorepo Module Map](MODULES.md)**: Overview of every module in this repository
- **[Contributing Guide](CONTRIBUTING.md)**: Development workflow and PR guidelines

---

## Related Projects

- **[Harness Anything](https://github.com/FairladyZ625/harness-anything)**: Durable task ledger, evidence tracking, independent review, and engineering governance for AI coding agents — an important inspiration and companion for AI4J's Harness governance design.

---

## License

[Apache License 2.0](LICENSE)
