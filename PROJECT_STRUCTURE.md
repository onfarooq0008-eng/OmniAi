# Project structure

```
core/   Pure Kotlin/JVM module. No Android classes, so it is unit-tested without an SDK.
  provider/   Adapters (OpenAI-compatible, Anthropic, Gemini), presets, error taxonomy, capabilities (YES/NO/UNKNOWN)
  agent/      AgentEngine loop, Tool + ToolMeta, permission gate, prompts, structured-JSON fallback
  tools/      Workspace tools (list/read/write/edit/search/plan...)
  workspace/  Path-safe workspace, ZIP, line diff, project checker, Android templates
  github/     REST + Git Data API client, GitHub tools, device-flow OAuth, Actions build "sandbox"
  web/        Search providers, HTML-to-text, fetch_url
  mcp/        MCP client (2026-07-28 + legacy fallback) and tool wrapper
  security/   Secret redactor, untrusted-content fencing     http/  transport interface, SSE, SSRF guard
  docs/       TXT/CSV/JSON/DOCX/PDF extraction            markdown/ highlight/ editor/ usage/
app/    Android application (package app.omniagent.ai)
  data/db       Room entities, DAOs        data/security  Keystore credential store
  data/net      OkHttp transport           data/prefs     DataStore settings
  data/repo     Provider/Chat/Project/Connector repositories
  agent/        AgentRunner (runs the engine, persists tasks) and permission store
  ui/           Compose theme, components, screens, navigation
tools/  core-test.sh (offline core tests), android-syntax-check.sh (best-effort, not a compile)
.github/workflows/  android-debug.yml, android-release.yml
```

Data model (Room): Conversation, Message, Provider, Model, Project, ProjectFile, FileVersion, Connector, ToolPermission,
AgentTask, ToolRun, Artifact, Usage. Secrets are never in Room or DataStore; they are in `CredentialStore`.

Design choices: manual DI (`AppContainer`), no WorkManager or foreground service (the agent runs while the process is
alive; tasks interrupted by process death are marked failed on next launch), custom Compose code editor and Markdown
renderer (no third-party editor library), preview served from memory at `https://preview.local/` with no JS bridge.

## Council
- `core/.../council/`: protocol, planner, orchestrator, budget, research, files.
- `data/repo/CouncilRepository.kt`, `agent/CouncilRunner.kt`, `ui/screens/CouncilGroupScreens.kt`, `CouncilTaskScreen.kt`.
