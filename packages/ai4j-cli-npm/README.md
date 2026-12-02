# `@lnyocly/ai4j`

AI4J CLI & TUI — Java AI Agent Terminal Workbench.

## Install

```bash
npm install -g @lnyocly/ai4j
```

## Usage

```bash
ai4j                        # Launch interactive AI4J TUI workbench
ai4j code --prompt "..."    # Run coding agent task
ai4j serve                  # Start shared local HTTP/SSE daemon
ai4j doctor                 # Check JVM, providers, MCP & environment
```

Downloads the SHA-256 verified `ai4j-cli.jar` runtime directly from [LnYo-Cly/ai4j Releases](https://github.com/LnYo-Cly/ai4j/releases). Automatically activates JDK 25 LTS optimizations (Virtual Threads, Compact Object Headers, Leyden AOT Cache) when running on JDK 25.
