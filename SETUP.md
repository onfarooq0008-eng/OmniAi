# Setup

You can do everything from a phone browser; no Android SDK is needed on your side because GitHub builds the APK.

## 1. Put the code on GitHub

1. Unzip the project. On GitHub create a new **private** repository (empty, no README).
2. Upload the files (web UI "Add file > Upload files" works, but keep the folder structure and the hidden
   `.github/workflows` folder), or from a computer:
   ```
   git init && git add . && git commit -m "Initial commit"
   git branch -M main
   git remote add origin https://github.com/<you>/<repo>.git
   git push -u origin main
   ```
3. `.gitignore` already excludes keystores, `local.properties`, keys and build output. Check `git status` shows none of them.

## 2. First build

Actions tab > **Android debug APK** > Run workflow. It runs the core tests, then builds the debug APK.
If it fails, open the failed step, copy the error lines and fix them (this is expected on a first run, see PROGRESS.md).
When green, download the artifact `omniagent-debug-apk`, unzip, install the `.apk` (allow "install unknown apps" for
your browser or file manager once).

## 3. First launch

Add a provider ([API_CONFIGURATION.md](API_CONFIGURATION.md)), press **Test connection**, pick a model, then start a chat.
For GitHub, web search and MCP see [CONNECTORS.md](CONNECTORS.md).

## Toolchain note

Versions in `gradle/libs.versions.toml` and the Gradle version in the workflows were chosen from documentation but could
not be resolved against Maven in the authoring environment. If a version does not exist, change it in
`libs.versions.toml` (plugins, Compose BOM, Room) and re-run. Android Studio's "Upgrade Assistant" can also help.
