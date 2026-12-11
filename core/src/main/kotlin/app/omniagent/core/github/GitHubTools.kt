package app.omniagent.core.github

import app.omniagent.core.agent.*
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asString
import app.omniagent.core.workspace.ChangeKind
import app.omniagent.core.workspace.ChangeSource
import app.omniagent.core.workspace.FileChange
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** Build lifecycle. Each state is only reported after GitHub confirmed it. */
enum class BuildState { SOURCE_PUSHED, BUILD_STARTED, RUNNING, BUILD_SUCCESS, APK_AVAILABLE, FAILED, UNKNOWN }

data class BuildStatus(val state: BuildState, val run: GhRun?, val detail: String, val artifacts: List<GhArtifact> = emptyList(), val failedJobs: List<GhJob> = emptyList())

/** Remote build abstraction. Nothing is ever compiled or executed on the phone. */
interface SandboxAdapter {
    val label: String
    suspend fun start(repo: String, ref: String): BuildStatus
    suspend fun status(repo: String, runId: Long? = null, ref: String? = null): BuildStatus
}

class GitHubActionsSandbox(private val gh: GitHubClient, private val workflowFile: String = "android-debug.yml", private val sleep: suspend (Long) -> Unit = { delay(it) }) : SandboxAdapter {
    override val label = "GitHub Actions"

    override suspend fun start(repo: String, ref: String): BuildStatus {
        val before = gh.listRuns(repo, workflowFile, branch = ref, event = "workflow_dispatch", perPage = 1).firstOrNull()?.id
        gh.dispatchWorkflow(repo, workflowFile, ref)
        repeat(5) {
            sleep(2_000)
            val run = gh.listRuns(repo, workflowFile, branch = ref, event = "workflow_dispatch", perPage = 1).firstOrNull()
            if (run != null && run.id != before) return BuildStatus(BuildState.BUILD_STARTED, run, "GitHub accepted the request and started run #${run.id}.")
        }
        return BuildStatus(BuildState.UNKNOWN, null, "GitHub accepted the dispatch request, but no new run is visible yet. Check status again in a moment. (Make sure $workflowFile exists on '$ref' and has a workflow_dispatch trigger.)")
    }

    override suspend fun status(repo: String, runId: Long?, ref: String?): BuildStatus {
        val run = if (runId != null) gh.getRun(repo, runId) else gh.listRuns(repo, workflowFile, branch = ref, perPage = 1).firstOrNull()
            ?: return BuildStatus(BuildState.UNKNOWN, null, "No runs of $workflowFile found.")
        return when {
            run.status != "completed" -> BuildStatus(BuildState.RUNNING, run, "Run #${run.id} is ${run.status}.")
            run.conclusion == "success" -> {
                val arts = gh.listArtifacts(repo, run.id).filter { !it.expired }
                if (arts.isEmpty()) BuildStatus(BuildState.BUILD_SUCCESS, run, "Run #${run.id} succeeded but no downloadable artifact is available (it may have expired or the workflow does not upload one).")
                else BuildStatus(BuildState.APK_AVAILABLE, run, "Run #${run.id} succeeded. Artifacts: " + arts.joinToString { "${it.name} (${it.sizeBytes / 1024} KB)" }, arts)
            }
            else -> BuildStatus(BuildState.FAILED, run, "Run #${run.id} finished with '${run.conclusion}'.", failedJobs = gh.listJobs(repo, run.id).filter { it.conclusion == "failure" })
        }
    }

    suspend fun failureLogTail(repo: String, job: GhJob, maxChars: Int = 6000): String = gh.jobLog(repo, job.id).takeLast(maxChars)
}

private fun repoArg(args: JsonObject) = args.reqString("repo")

private suspend fun <T> gh(block: suspend () -> T): Pair<T?, ToolResult?> =
    try { block() to null } catch (e: GitHubException) { null to ToolResult.error(e.message ?: "GitHub error") }

private fun readTool(name: String, desc: String, title: String, block: SchemaBuilder.() -> Unit) =
    ToolMeta(toolSpec(name, desc, block), title, ToolRisk.READ, "github", requiredConnector = "github", untrustedOutput = true)

private fun writeMeta(name: String, desc: String, title: String, destructive: Boolean = false, block: SchemaBuilder.() -> Unit) =
    ToolMeta(toolSpec(name, desc, block), title, ToolRisk.EXTERNAL, "github", requiredConnector = "github", destructive = destructive)

class GhListReposTool(private val c: GitHubClient) : Tool {
    override val meta = readTool("github_list_repos", "List the user's GitHub repositories, or search public repositories with 'query'.", "List GitHub repositories") {
        string("query", "Optional search text")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val q = args.optString("query")?.takeIf { it.isNotBlank() }
        val (repos, err) = gh { if (q == null) c.listRepos() else c.searchRepos(q) }
        if (err != null) return err
        return ToolResult.ok(repos!!.joinToString("\n") { "${it.fullName}${if (it.isPrivate) " (private)" else ""} — default branch ${it.defaultBranch}${it.description?.let { d -> " — $d" } ?: ""}" }.ifBlank { "No repositories found." }, untrusted = true)
    }
}

class GhGetFileTool(private val c: GitHubClient) : Tool {
    override val meta = readTool("github_get_file", "Read a file or list a directory in a GitHub repository.", "Read from GitHub") {
        string("repo", "owner/name", required = true); string("path", "Path in the repository ('' for the root)"); string("ref", "Branch, tag or commit")
    }
    override fun describe(args: JsonObject) = "Read ${args.optString("repo")}/${args.optString("path") ?: ""}"
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (content, err) = gh { c.getContent(repoArg(args), args.optString("path") ?: "", args.optString("ref")) }
        if (err != null) return err
        return when (val x = content!!) {
            is GhContent.Dir -> ToolResult.ok(x.entries.joinToString("\n") { "${if (it.type == "dir") "[dir] " else ""}${it.path}${if (it.type == "file") " (${it.size} bytes)" else ""}" }.ifBlank { "(empty directory)" }, untrusted = true)
            is GhContent.File -> {
                val t = String(x.file.bytes, Charsets.UTF_8)
                if (x.file.bytes.any { it.toInt() == 0 }) ToolResult.ok("${x.file.path} is a binary file (${x.file.size} bytes).", untrusted = true)
                else ToolResult.ok("File ${x.file.path} (${x.file.size} bytes, sha ${x.file.sha.take(8)})" + (if (t.length > 30_000) ", truncated to 30000 characters" else "") + ":\n" + t.take(30_000), untrusted = true)
            }
        }
    }
}

class GhListBranchesTool(private val c: GitHubClient) : Tool {
    override val meta = readTool("github_list_branches", "List branches of a repository.", "List branches") { string("repo", "owner/name", required = true) }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (b, err) = gh { c.listBranches(repoArg(args)) }
        return err ?: ToolResult.ok(b!!.joinToString("\n") { it.name + if (it.isProtected) " (protected)" else "" }.ifBlank { "No branches." }, untrusted = true)
    }
}

class GhListCommitsTool(private val c: GitHubClient) : Tool {
    override val meta = readTool("github_list_commits", "List recent commits (optionally for a branch or path).", "List commits") {
        string("repo", "owner/name", required = true); string("ref", "Branch or sha"); string("path", "Only commits touching this path")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (l, err) = gh { c.listCommits(repoArg(args), args.optString("ref"), args.optString("path")) }
        return err ?: ToolResult.ok(l!!.joinToString("\n") { "${it.sha.take(7)} ${it.date ?: ""} ${it.author ?: ""}: ${it.message}" }.ifBlank { "No commits." }, untrusted = true)
    }
}

class GhListIssuesTool(private val c: GitHubClient) : Tool {
    override val meta = readTool("github_list_issues", "List issues and pull requests, or read one with 'number'.", "Read issues") {
        string("repo", "owner/name", required = true); string("state", "open, closed or all", enum = listOf("open", "closed", "all")); integer("number", "Issue or PR number to read in full")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val n = args.optInt("number")
        if (n != null) {
            val (r, err) = gh { c.getIssue(repoArg(args), n) }
            if (err != null) return err
            val (i, comments) = r!!
            return ToolResult.ok("#${i.number} ${i.title} [${i.state}] by ${i.author}\n${i.body ?: ""}\n\n" + comments.joinToString("\n---\n") { "${it.first}: ${it.second}" }, untrusted = true)
        }
        val (l, err) = gh { c.listIssues(repoArg(args), args.optString("state") ?: "open") }
        return err ?: ToolResult.ok(l!!.joinToString("\n") { "#${it.number} ${if (it.isPullRequest) "[PR] " else ""}${it.title} [${it.state}]" }.ifBlank { "No issues." }, untrusted = true)
    }
}

class GhImportFilesTool(private val c: GitHubClient) : Tool {
    override val meta = ToolMeta(
        toolSpec("github_import_files", "Copy files from a GitHub directory (recursive, up to 60 files) into the project workspace.") {
            string("repo", "owner/name", required = true); string("path", "Directory or file in the repository ('' = root)"); string("ref", "Branch, tag or commit"); string("into", "Project folder to write into ('' = project root)")
        },
        "Import from GitHub", ToolRisk.WORKSPACE_WRITE, "github", requiredConnector = "github", untrustedOutput = true,
    )
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val repo = repoArg(args); val ref = args.optString("ref"); val base = (args.optString("path") ?: "").trim('/'); val into = (args.optString("into") ?: "").trim('/')
        val changes = ArrayList<FileChange>(); val skipped = ArrayList<String>()
        try {
            suspend fun walk(path: String, depth: Int) {
                when (val x = c.getContent(repo, path, ref)) {
                    is GhContent.File -> {
                        if (changes.size >= 60) { skipped.add(x.file.path + " (limit)"); return }
                        val rel = if (base.isNotEmpty() && x.file.path.startsWith("$base/")) x.file.path.removePrefix("$base/") else x.file.path.substringAfterLast('/')
                        changes.add(ws.writeBytes(listOf(into, rel).filter { it.isNotEmpty() }.joinToString("/"), x.file.bytes, ChangeSource.IMPORT))
                    }
                    is GhContent.Dir -> for (e in x.entries) {
                        if (e.type == "dir") { if (depth < 6) walk(e.path, depth + 1) else skipped.add(e.path + " (too deep)") }
                        else if (e.type == "file") walk(e.path, depth)
                        else skipped.add(e.path + " (${e.type})")
                    }
                }
            }
            walk(base, 0)
        } catch (e: GitHubException) { return ToolResult.error(e.message ?: "GitHub error") }
        catch (e: app.omniagent.core.workspace.WorkspaceException) { return ToolResult.error(e.message ?: "Workspace error") }
        return ToolResult.ok("Imported ${changes.size} file(s) from $repo." + if (skipped.isNotEmpty()) " Skipped: ${skipped.take(10).joinToString()}" else "", changes, untrusted = true)
    }
}

class GhCommitFilesTool(private val c: GitHubClient) : Tool {
    override val meta = writeMeta("github_commit_files", "Commit project files (and optional deletions) to a branch of a GitHub repository in one commit. This changes the remote repository.", "Commit to GitHub") {
        string("repo", "owner/name", required = true); string("branch", "Target branch (must exist)", required = true); string("message", "Commit message", required = true)
        array("paths", "Project file paths to upload", Jx.obj("type" to "string"), required = true)
        array("delete_paths", "Repository paths to delete", Jx.obj("type" to "string"))
        string("remote_folder", "Optional folder in the repository to place files under")
    }
    override fun describe(args: JsonObject) = "Commit ${args.optArray("paths")?.size ?: 0} file(s) to ${args.optString("repo")}@${args.optString("branch")}: ${args.optString("message")}"
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val folder = (args.optString("remote_folder") ?: "").trim('/')
        val changes = ArrayList<GhFileChange>()
        for (p in args.optArray("paths").orEmpty()) {
            val path = p.asString ?: throw ToolInputException("paths must be strings")
            val bytes = try { ws.readBytes(path) } catch (e: app.omniagent.core.workspace.WorkspaceException) { throw ToolInputException(e.message ?: "Cannot read $path") }
            if (app.omniagent.core.security.Redactor.containsSecret(String(bytes, Charsets.UTF_8))) return ToolResult.error("Refusing to commit $path: it appears to contain a secret or API key. Remove it first.")
            changes.add(GhFileChange(listOf(folder, ws.normalize(path)).filter { it.isNotEmpty() }.joinToString("/"), bytes))
        }
        for (p in args.optArray("delete_paths").orEmpty()) changes.add(GhFileChange((p.asString ?: continue).trim('/'), null))
        val (r, err) = gh { c.commitFiles(repoArg(args), args.reqString("branch"), args.reqString("message"), changes) }
        return err ?: ToolResult.ok("GitHub confirmed commit ${r!!.sha.take(7)} with ${r.filesChanged} file change(s).${r.url?.let { " $it" } ?: ""}")
    }
}

class GhCreateBranchTool(private val c: GitHubClient) : Tool {
    override val meta = writeMeta("github_create_branch", "Create a branch in a GitHub repository.", "Create branch") {
        string("repo", "owner/name", required = true); string("branch", "New branch name", required = true); string("from", "Base branch (default: repository default)")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (b, err) = gh { c.createBranch(repoArg(args), args.reqString("branch"), args.optString("from")) }
        return err ?: ToolResult.ok("GitHub confirmed branch '${b!!.name}' at ${b.sha.take(7)}.")
    }
}

class GhCreatePrTool(private val c: GitHubClient) : Tool {
    override val meta = writeMeta("github_create_pull_request", "Open a pull request.", "Open pull request") {
        string("repo", "owner/name", required = true); string("title", "PR title", required = true); string("head", "Branch with the changes", required = true)
        string("base", "Branch to merge into", required = true); string("body", "Description"); boolean("draft", "Open as draft")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (p, err) = gh { c.createPullRequest(repoArg(args), args.reqString("title"), args.reqString("head"), args.reqString("base"), args.optString("body"), args.optBool("draft") ?: false) }
        return err ?: ToolResult.ok("GitHub confirmed pull request #${p!!.number}: ${p.url}")
    }
}

class GhCreateRepoTool(private val c: GitHubClient) : Tool {
    override val meta = writeMeta("github_create_repo", "Create a new repository under the user's account. Private by default.", "Create repository") {
        string("name", "Repository name", required = true); string("description", "Description"); boolean("private", "Private (default true)")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (r, err) = gh { c.createRepo(args.reqString("name"), args.optBool("private") ?: true, args.optString("description")) }
        return err ?: ToolResult.ok("GitHub confirmed repository ${r!!.fullName} (${if (r.isPrivate) "private" else "public"}): ${r.htmlUrl}")
    }
}

class GhTriggerBuildTool(private val sandbox: SandboxAdapter) : Tool {
    override val meta = writeMeta("github_trigger_build", "Start the project's remote GitHub Actions build (workflow android-debug.yml). Nothing is compiled on the phone.", "Start remote build") {
        string("repo", "owner/name", required = true); string("ref", "Branch to build", required = true)
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (s, err) = gh { sandbox.start(repoArg(args), args.reqString("ref")) }
        return err ?: ToolResult.ok("${s!!.state}: ${s.detail}${s.run?.url?.let { " $it" } ?: ""}")
    }
}

class GhBuildStatusTool(private val sandbox: SandboxAdapter) : Tool {
    override val meta = readTool("github_build_status", "Check the latest remote build (or a run id). Reports APK_AVAILABLE only when a downloadable artifact exists, and failed job names when it fails.", "Build status") {
        string("repo", "owner/name", required = true); string("ref", "Branch"); integer("run_id", "Specific run id")
    }
    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val (s, err) = gh { sandbox.status(repoArg(args), args.optInt("run_id")?.toLong(), args.optString("ref")) }
        if (err != null) return err
        val extra = if (s!!.failedJobs.isNotEmpty()) "\nFailed jobs: " + s.failedJobs.joinToString { "${it.name} (steps: ${it.failedSteps.joinToString()})" } else ""
        return ToolResult.ok("${s.state}: ${s.detail}$extra${s.run?.url?.let { "\n$it" } ?: ""}", untrusted = true)
    }
}

object GitHubTools {
    fun all(c: GitHubClient, sandbox: SandboxAdapter): List<Tool> = listOf(
        GhListReposTool(c), GhGetFileTool(c), GhListBranchesTool(c), GhListCommitsTool(c), GhListIssuesTool(c), GhImportFilesTool(c),
        GhCommitFilesTool(c), GhCreateBranchTool(c), GhCreatePrTool(c), GhCreateRepoTool(c), GhTriggerBuildTool(sandbox), GhBuildStatusTool(sandbox),
    )
}
