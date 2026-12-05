# AI4J Monorepo Module Map

AI4J adopts a modular Java 8+ Maven monorepo plus Desktop GUI, Terminal TUI, and docs surfaces so consumers only pull in what they need.

| Module | Role |
| --- | --- |
| `ai4j` | Core SDK: unified multi-provider adapters, Chat / Responses / Messages protocols, streaming, multimodal, realtime |
| `ai4j-agent` | Agent runtime: ReAct, CodeAct, StateGraph, SubAgent, Team orchestration, trace, memory |
| `ai4j-harness` | Built-in durable task ledger, lease/fencing, governance review, escalation, and multi-node Fleet |
| `ai4j-ambient` | Ambient memory, heartbeat, and gated self-evolution runtime |
| `ai4j-rag` | End-to-end RAG: query planning, hybrid retrieval, rerank, citations, and 8 vector store backends |
| `ai4j-document-tika` | Document parsing and extraction powered by Apache Tika |
| `ai4j-mcp` | Model Context Protocol (MCP) Client & Server (Stdio, SSE, Streamable HTTP) |
| `ai4j-a2a` | Agent-to-Agent (A2A) protocol interoperability & official A2UI 1.0 Extension |
| `ai4j-a2ui` | Pure Java 8 A2UI 1.0 declarative generative UI kernel (protocol, Basic/Studio catalogs, macros, Express DSL stream compiler, allowlisted RPC & lifecycle dispatcher) |
| `ai4j-sandbox` | Sandbox execution SPI and abstractions |
| `ai4j-coding` | Coding Agent runtime: workspace tools, approvals, context compaction, checkpoints |
| `ai4j-cli` | CLI, TUI bridge, ACP host, local shared daemon, and official plugin catalog manager |
| `ai4j-desktop` | AI4J Studio Desktop application (React + TypeScript + Tauri v2 + bundled slim JRE 25) |
| `ai4j-tui` | OpenTUI terminal workbench (Bun + SolidJS) |
| `packages/ai4j-cli-npm` | Thin npm launcher published as `@lnyocly/ai4j` |
| `ai4j-spring-boot-starter` | Unified Spring Boot auto-configuration supporting Spring Boot 2 / 3 / 4 with a single dependency |
| `ai4j-web` | Non-intrusive Web SSE adapters (AG-UI / OpenAI SSE) |
| `ai4j-flowgram-spring-boot-starter` | FlowGram visual workflow starter, task APIs, and trace bridge |
| `ai4j-extension-api` | Lightweight extension contract SPI (`ServiceLoader`, manifest, explicit enable/allow/expose gates) |
| `ai4j-plugin-*` | Built-in and official plugin implementations (community catalog at `LnYo-Cly/ai4j-plugins`) |
| `ai4j-testing` | Deterministic record/replay testing fixtures |
| `ai4j-bom` | Maven BOM for aligning versions across modules |
| `docs-site` | Bilingual Docusaurus documentation site |
