# AI Council

Several models, each with a role, work on one task in a shared workspace. Every member is a **real request** to its own configured account (provider adapter, key from the Keystore). Nothing is simulated.

## How it works
- **Groups**: name, description, icon, members (account + model + role), mode, limits, instructions, optional project. Save any group as a reusable template. Built-in templates: Android, Website, Research, Business, Software, General, Custom.
- **Roles**: 14 built-in (Lead Architect, Researcher, Developer, Code Reviewer, Security Expert, UI/UX Designer, Performance Analyst, Tester/QA, Moderator, Analyst, Fact Checker, Strategist, Critic, Generalist) plus custom roles with your own instructions.
- **Modes**: Roundtable, Manager and workers, Debate, Parallel execution, Expert review, Democratic consensus, Custom workflow. The planner compiles a mode into stages; optional review/debate stages are skipped when nothing is left to settle. `maxRounds` includes the final-positions round.
- **Protocol**: members answer in a validated JSON message (InitialProposal, ResearchFinding, ReviewComment, Agreement, Disagreement, Question, Revision, TaskDelegation, TaskResult, ConsensusProposal, FinalContribution). A reply that does not follow the format is shown as written and **never acted on**.
- **Research**: only the app searches (when a member asks), dedupes, keeps source URLs, numbers results `[R#]`, flags citations of ids that do not exist, and treats result text as untrusted data.
- **Files**: members only *request* operations. `CouncilFiles` checks the path (project sandbox), role permission and base version, serializes writes, tracks ownership, and never overwrites silently: a stale write becomes a conflict that is kept for you. Deletes need your approval. Changes are PENDING until approved; Roll back restores the previous version.
- **Consensus** is computed by the app (votes, open objections), not claimed by a model. In Democratic mode a blocking concern prevents consensus. Remaining disagreements are shown.
- **Budget**: caps for rounds, parallelism, tokens, cost, duration, tool calls. Token numbers are provider-reported; calls without usage are estimated (chars/4) for the token cap only. The cost cap uses reported cost (e.g. OpenRouter) or a price you entered; otherwise cost is shown as unknown. Nothing switches you to a paid model.
- **Failures**: invalid key, no credits, model not found, bad request, or content block skips that member for the task; rate limit or repeated failure also skips. The group continues; partial results are labelled.
- **Keys** never enter prompts, shared context, or storage outside the Keystore; all outgoing text is redacted against every member's key.

## Limits (be aware)
- Members have **no native tool calling**; they use the JSON protocol. They cannot use GitHub/MCP/Drive tools, only *suggest* actions (listed as "not executed").
- No background service: a task runs while the app is alive; tasks open at launch are marked INTERRUPTED.
- Caps are checked between calls; a call in flight can overshoot.
- Agree/Disagree work only while a task runs. Ask/Expand make one extra real call.
- Approve/Roll back work while the run is in memory; afterwards use project file history.
- Database version stays 1 (app unreleased): installing over an older debug build needs a data clear.
- Generated code is never executed on the device.
