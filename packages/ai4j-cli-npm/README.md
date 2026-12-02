# `@lnyo-cly/ai4j`

AI4J CLI & OpenTUI — Java AI Agent Terminal Workbench.

## Install

```bash
npm install -g @lnyo-cly/ai4j
```

## Usage

```bash
ai4j                        # Launch interactive OpenTUI workbench
ai4j "Explain this repo"    # One-shot coding agent prompt
ai4j serve                  # Start shared local HTTP/SSE daemon
ai4j doctor                 # Check JVM, providers, MCP & environment
```

Downloads verified release binaries (`ai4j-cli.jar` + native `ai4j-tui`) directly from [LnYo-Cly/ai4j Releases](https://github.com/LnYo-Cly/ai4j/releases). Automatically activates JDK 25 LTS optimizations (Virtual Threads, Compact Object Headers, Leyden AOT Cache) when running on JDK 25.
