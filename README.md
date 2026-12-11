# OmniAgent AI

**One AI workspace. Your models. Your tools. Your projects.**

An Android app (Kotlin, Jetpack Compose, Material 3) that turns your own AI provider keys into a chat and agent workspace:
stream answers, let an agent plan and edit files in a private project folder, connect GitHub, web search and remote MCP
servers, and build an APK remotely on GitHub Actions. "OmniAgent AI" is a working name.

> **Honest status.** The platform-independent core (`:core`) compiles and passes 82 unit and end-to-end tests
> (against fake HTTP servers). The Android layer (`:app`: Compose UI, Room, Keystore, OkHttp glue) and the Gradle and
> CI setup were written without an Android SDK and **have never been compiled or run**. Expect a few compile errors on
> the first CI run; paste the log back and fix them. See [PROGRESS.md](PROGRESS.md) for exactly what is verified.

## What it does

- **Bring your own key**: NVIDIA NIM, OpenRouter, OpenAI, Gemini, Anthropic, Groq, Mistral, DeepSeek, xAI, Together,
  and any custom endpoint (base URL, protocol, auth header, extra headers, request-body overrides). Test Connection,
  model list with search, favorites, recents, default, refresh. Capabilities show *unknown* when a provider does not say.
- **Chat**: streaming, Markdown, highlighted code, copy, regenerate, stop, edit, retry, attachments (images, PDF, TXT,
  DOCX, CSV, JSON, code) with size limits and honest truncation notices, search/pin/archive/rename/delete, per-chat model.
- **Agent**: plan, tool loop, max steps, cancel, timeouts, retries, tool-call validation, native tool calling with a strict
  JSON fallback. Model text is never executed as a command. Prompt-injection guard: untrusted content is fenced, and
  consequential tools ask again after the agent reads it.
- **Workspace**: private project files, explorer, ZIP import/export, code editor with tabs, undo/redo, find/replace and AI
  actions, version history with diff and restore, sandboxed preview, Android project generation.
- **Connectors**: GitHub (device-flow OAuth or token; repos, files, commits, branches, issues, PRs, remote APK build),
  web search (Brave, Tavily, SearXNG) with citations, remote MCP (current spec, tools reviewed before enabling),
  Local Files through the system picker.
- **Safety**: Keystore-encrypted keys, one permission (`INTERNET`), no analytics, tool permission manager, approvals.

## What it deliberately does not do

- No fake AI replies, fake connectors or simulated successes. If a provider fails you see its real error.
- No compiling or running generated code on the phone, no shell for the agent. Builds run in GitHub Actions.
- Not implemented: Google Drive API connector (Drive files are reachable through the system picker only), OAuth for MCP
  servers, MCP sampling/elicitation, background execution when the app is closed.

## Quick start

1. Create a GitHub repository and push this folder ([SETUP.md](SETUP.md)).
2. Open the **Actions** tab, run **Android debug APK**, download `omniagent-debug-apk`, install it.
3. In the app: Settings > Providers > add NVIDIA NIM or OpenRouter ([API_CONFIGURATION.md](API_CONFIGURATION.md)).
4. Release signing: [BUILD_INSTRUCTIONS.md](BUILD_INSTRUCTIONS.md).

## Documents

[SETUP.md](SETUP.md) · [BUILD_INSTRUCTIONS.md](BUILD_INSTRUCTIONS.md) · [API_CONFIGURATION.md](API_CONFIGURATION.md) ·
[CONNECTORS.md](CONNECTORS.md) · [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md) · [PROGRESS.md](PROGRESS.md)

## AI Council
Multi-model collaboration with roles, shared research and a guarded shared workspace. See [COUNCIL.md](COUNCIL.md).
