# Progress and verification

## Verified here
- `:core` compiles and **82 tests pass** (`bash tools/core-test.sh`): provider adapters against fake servers, SSE,
  agent loop, permission gate and injection handling, workspace path safety, GitHub client and tools, device flow,
  web search, MCP, documents, Markdown, highlighter, editor logic, costs, and an end-to-end agent run.
- A secret scan of the tree found only test fixtures and the redactor's own patterns.
- Every call from the UI to a repository or DAO method was checked by script to exist.

## NOT verified (written without an Android SDK)
- Compilation of `:app` (Compose UI, Room/KSP, Keystore, OkHttp transport, DataStore). Likely first-run issues: wrong
  import, Compose API signature drift, a Room query typo.
- The Gradle files, the version pins (AGP 8.13.2, Kotlin 2.3.0, KSP 2.3.7, Compose BOM 2025.12.01, Room 2.7.2 ...) and
  both GitHub workflows. The pins could not be resolved against Maven here.
- Anything that needs a device: UI behaviour, Keystore, the WebView preview, SAF pickers, real provider/GitHub calls
  from the app (the same code paths are tested in `:core` against fakes, not against the live services).

## Known limitations
Custom editor (fewer features than a library); PDF extraction is best-effort (text PDFs only, native PDF upload where
the provider supports it); no background execution; Drive and MCP OAuth not implemented; GitHub sign-in needs your own
OAuth App client ID.

## AI Council (added)
- Core engine `core/.../council` with 17 tests (verified locally, 99 core tests pass).
- Room entities (11), repository, runner and screens written but NOT compiled here: build on CI and send errors.
