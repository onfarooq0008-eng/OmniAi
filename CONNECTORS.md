# Connectors

| Connector | State | Notes |
|---|---|---|
| GitHub | Implemented | Device-flow OAuth with **your** OAuth App client ID, or a personal access token |
| Web search | Implemented | Brave Search, Tavily or your SearXNG; citations; `fetch_url` with SSRF guard |
| Remote MCP | Implemented, bearer token only | Tools listed before enabling; no OAuth, sampling or elicitation |
| Local files | Implemented via system picker | Import files/ZIP, export ZIP |
| Google Drive | **Not a connector** | Reachable only through the system picker; no Drive API or OAuth |
| Slack, Notion, Calendar... | Not implemented | Use an MCP server if the service offers one |

## GitHub
**Device flow (recommended):** GitHub > Settings > Developer settings > OAuth Apps > New. Any homepage/callback URL
(for example your repo URL). Tick **Enable Device Flow**. Copy the **Client ID** (no secret needed or stored) into
Connectors > GitHub, press Sign in, enter the shown code at github.com/login/device. Requested scopes: `repo workflow`.
**Token:** create a token with repository contents, pull requests, issues and Actions (read/write) access and paste it;
it is verified against GitHub before saving.
Reads run freely; commits, branch creation, pull requests, issues, repository creation and builds always ask first.
A GitHub Actions build needs a workflow file in the target repository; the agent can add one, with your approval.

## Web search
Pick a provider, paste its key (Brave: <https://brave.com/search/api>, Tavily: <https://tavily.com>) or enter your SearXNG
URL (JSON output enabled). Press **Test** for a real query. Results are untrusted data and cited in answers.

## Remote MCP
Add an https URL and optional bearer token. The app speaks the 2026-07-28 stateless protocol first and falls back to the
2025-06-18 session flow. Its tools are shown with descriptions; each is off until you switch it on, and calls need approval.
Tool output is fenced as untrusted. Private and local addresses are blocked.

## Extending
Implement `Tool` (see `core/.../agent/Tool.kt`), give it a `ToolMeta` risk class, and register it in
`ConnectorRepository.tools()`. The permission manager picks it up automatically.
