package app.omniagent.core.github

import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpResponse
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.NetworkException
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asInt
import app.omniagent.core.json.asLong
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.json.getArray
import app.omniagent.core.json.getBool
import app.omniagent.core.json.getInt
import app.omniagent.core.json.getLong
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Base64

class GitHubException(val kind: Kind, message: String, val status: Int? = null) : Exception(message) {
    enum class Kind { AUTH_FAILED, FORBIDDEN, NOT_FOUND, RATE_LIMITED, VALIDATION, CONFLICT, NETWORK, INVALID_RESPONSE, SERVER, UNKNOWN }
}

data class GhUser(val login: String, val name: String?, val scopes: String?)
data class GhRepo(val fullName: String, val description: String?, val isPrivate: Boolean, val defaultBranch: String, val updatedAt: String?, val htmlUrl: String?)
data class GhDirEntry(val name: String, val path: String, val type: String, val size: Long)
data class GhFile(val path: String, val sha: String, val size: Long, val bytes: ByteArray)
sealed class GhContent {
    data class Dir(val entries: List<GhDirEntry>) : GhContent()
    data class File(val file: GhFile) : GhContent()
}
data class GhBranch(val name: String, val sha: String, val isProtected: Boolean)
data class GhCommit(val sha: String, val message: String, val author: String?, val date: String?, val url: String?)
data class GhIssue(val number: Int, val title: String, val state: String, val author: String?, val body: String?, val isPullRequest: Boolean, val url: String?, val labels: List<String>)
data class GhCommitResult(val sha: String, val url: String?, val filesChanged: Int)
data class GhPull(val number: Int, val url: String, val title: String)
data class GhRun(val id: Long, val name: String?, val status: String, val conclusion: String?, val branch: String?, val event: String?, val url: String?, val createdAt: String?, val headSha: String?)
data class GhJob(val id: Long, val name: String, val status: String, val conclusion: String?, val failedSteps: List<String>)
data class GhArtifact(val id: Long, val name: String, val sizeBytes: Long, val expired: Boolean)

/** One file in a commit: [bytes] == null deletes the path. */
class GhFileChange(val path: String, val bytes: ByteArray?)

/**
 * GitHub REST client. [tokenProvider] is called per request so a token revoked or replaced in the app takes
 * effect immediately. [http] must follow redirects (log and artifact downloads redirect to blob storage; the
 * credential is dropped on the cross-host hop).
 */
class GitHubClient(
    private val http: HttpTransport,
    private val tokenProvider: () -> String?,
    private val baseUrl: String = "https://api.github.com",
) {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun encPath(p: String) = p.trim('/').split('/').joinToString("/") { enc(it) }

    private fun repoPath(repo: String): String {
        if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(repo)) throw GitHubException(GitHubException.Kind.VALIDATION, "Repository must look like owner/name, got '$repo'")
        return "/repos/" + repo
    }

    private suspend fun call(
        method: String, path: String, body: JsonObject? = null, query: Map<String, String> = emptyMap(),
        accept: String = "application/vnd.github+json", timeoutMs: Long = 60_000,
    ): HttpResponse {
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: throw GitHubException(GitHubException.Kind.AUTH_FAILED, "GitHub is not connected. Connect it in Connectors.")
        val qs = if (query.isEmpty()) "" else "?" + query.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        val headers = mapOf("Authorization" to "Bearer $token", "Accept" to accept, "X-GitHub-Api-Version" to "2022-11-28", "User-Agent" to "OmniAgent-AI")
        val req = if (body != null) HttpRequest.postJson(baseUrl + path + qs, body, headers, timeoutMs, method) else HttpRequest(method, baseUrl + path + qs, headers, null, timeoutMs)
        val resp = try { http.execute(req) } catch (e: CancellationException) { throw e } catch (e: NetworkException) {
            throw GitHubException(GitHubException.Kind.NETWORK, "Could not reach GitHub: ${e.message}")
        } catch (e: IOException) { throw GitHubException(GitHubException.Kind.NETWORK, "Could not reach GitHub: ${e.message}") }
        if (!resp.ok) throw mapError(resp)
        return resp
    }

    private fun mapError(r: HttpResponse): GitHubException {
        val msg = (Jx.parseObject(r.text())?.getString("message") ?: r.text().take(200)).take(300)
        val remaining = r.header("x-ratelimit-remaining")
        val kind = when {
            r.status == 401 -> GitHubException.Kind.AUTH_FAILED
            r.status == 403 && (remaining == "0" || msg.contains("rate limit", true)) -> GitHubException.Kind.RATE_LIMITED
            r.status == 429 -> GitHubException.Kind.RATE_LIMITED
            r.status == 403 -> GitHubException.Kind.FORBIDDEN
            r.status == 404 -> GitHubException.Kind.NOT_FOUND
            r.status == 409 -> GitHubException.Kind.CONFLICT
            r.status == 422 -> GitHubException.Kind.VALIDATION
            r.status >= 500 -> GitHubException.Kind.SERVER
            else -> GitHubException.Kind.UNKNOWN
        }
        val hint = when (kind) {
            GitHubException.Kind.AUTH_FAILED -> " The GitHub token is invalid, expired or revoked. Reconnect GitHub in Connectors."
            GitHubException.Kind.FORBIDDEN -> " The token may lack the required permission (scope), or the repository blocks this action." + (r.header("x-accepted-oauth-scopes")?.let { " Needed scopes: $it." } ?: "")
            GitHubException.Kind.NOT_FOUND -> " The item does not exist, or the token cannot see it (private repositories need the 'repo' scope)."
            GitHubException.Kind.RATE_LIMITED -> " GitHub rate limit reached; try again later."
            else -> ""
        }
        return GitHubException(kind, "GitHub error ${r.status}: $msg.$hint".replace("..", "."), r.status)
    }

    private fun json(r: HttpResponse): JsonElement = r.json() ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "GitHub returned a response that is not JSON")
    private fun obj(r: HttpResponse): JsonObject = json(r).asObject ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "Unexpected response shape from GitHub")

    // ---- account & repositories ------------------------------------------------------------------------

    suspend fun user(): GhUser {
        val r = call("GET", "/user")
        val o = obj(r)
        return GhUser(o.getString("login") ?: "unknown", o.getString("name"), r.header("x-oauth-scopes"))
    }

    private fun repoOf(o: JsonObject) = GhRepo(
        o.getString("full_name") ?: "", o.getString("description"), o.getBool("private") ?: false,
        o.getString("default_branch") ?: "main", o.getString("updated_at") ?: o.getString("pushed_at"), o.getString("html_url"),
    )

    suspend fun listRepos(perPage: Int = 50, page: Int = 1): List<GhRepo> =
        (json(call("GET", "/user/repos", query = mapOf("sort" to "updated", "per_page" to perPage.toString(), "page" to page.toString(), "affiliation" to "owner,collaborator,organization_member"))).asArray ?: JsonArray(emptyList()))
            .mapNotNull { it.asObject?.let(::repoOf) }

    suspend fun searchRepos(query: String, perPage: Int = 20): List<GhRepo> =
        (obj(call("GET", "/search/repositories", query = mapOf("q" to query, "per_page" to perPage.toString()))).getArray("items") ?: JsonArray(emptyList())).mapNotNull { it.asObject?.let(::repoOf) }

    suspend fun getRepo(repo: String): GhRepo = repoOf(obj(call("GET", repoPath(repo))))

    suspend fun createRepo(name: String, isPrivate: Boolean, description: String?): GhRepo =
        repoOf(obj(call("POST", "/user/repos", Jx.obj("name" to name, "private" to isPrivate, "description" to description, "auto_init" to true))))

    // ---- contents ---------------------------------------------------------------------------------------

    suspend fun getContent(repo: String, path: String, ref: String? = null): GhContent {
        val q = if (ref.isNullOrBlank()) emptyMap() else mapOf("ref" to ref)
        val el = json(call("GET", "${repoPath(repo)}/contents/${encPath(path)}", query = q))
        if (el is JsonArray) {
            return GhContent.Dir(el.mapNotNull { e -> e.asObject?.let { GhDirEntry(it.getString("name") ?: "", it.getString("path") ?: "", it.getString("type") ?: "file", it.getLong("size") ?: 0) } })
        }
        val o = el.asObject ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "Unexpected contents response")
        val b64 = o.getString("content")
        val bytes = if (b64 != null && o.getString("encoding") == "base64") Base64.getMimeDecoder().decode(b64)
        else if (o.getLong("size") ?: 0 > 1_000_000) throw GitHubException(GitHubException.Kind.VALIDATION, "File is larger than 1 MB; the contents API does not return it inline.")
        else ByteArray(0)
        return GhContent.File(GhFile(o.getString("path") ?: path, o.getString("sha") ?: "", o.getLong("size") ?: bytes.size.toLong(), bytes))
    }

    suspend fun createOrUpdateFile(repo: String, path: String, bytes: ByteArray, message: String, branch: String?, sha: String?): GhCommitResult {
        val body = Jx.obj("message" to message, "content" to Base64.getEncoder().encodeToString(bytes), "branch" to branch, "sha" to sha)
        val o = obj(call("PUT", "${repoPath(repo)}/contents/${encPath(path)}", body))
        val c = o.getObject("commit")
        return GhCommitResult(c?.getString("sha") ?: "", c?.getString("html_url"), 1)
    }

    // ---- branches, commits, issues ----------------------------------------------------------------------

    suspend fun listBranches(repo: String): List<GhBranch> =
        (json(call("GET", "${repoPath(repo)}/branches", query = mapOf("per_page" to "100"))).asArray ?: JsonArray(emptyList())).mapNotNull { e ->
            e.asObject?.let { GhBranch(it.getString("name") ?: "", it.getObject("commit")?.getString("sha") ?: "", it.getBool("protected") ?: false) }
        }

    suspend fun branchSha(repo: String, branch: String): String {
        val o = obj(call("GET", "${repoPath(repo)}/git/ref/heads/${encPath(branch)}"))
        return o.getObject("object")?.getString("sha") ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "Branch response had no sha")
    }

    suspend fun createBranch(repo: String, newBranch: String, fromBranch: String?): GhBranch {
        val base = fromBranch?.takeIf { it.isNotBlank() } ?: getRepo(repo).defaultBranch
        val sha = branchSha(repo, base)
        call("POST", "${repoPath(repo)}/git/refs", Jx.obj("ref" to "refs/heads/$newBranch", "sha" to sha))
        return GhBranch(newBranch, sha, false)
    }

    suspend fun listCommits(repo: String, ref: String? = null, path: String? = null, perPage: Int = 20): List<GhCommit> {
        val q = LinkedHashMap<String, String>().apply { put("per_page", perPage.toString()); ref?.let { put("sha", it) }; path?.let { put("path", it) } }
        return (json(call("GET", "${repoPath(repo)}/commits", query = q)).asArray ?: JsonArray(emptyList())).mapNotNull { e ->
            val o = e.asObject ?: return@mapNotNull null
            val c = o.getObject("commit")
            GhCommit(o.getString("sha") ?: "", (c?.getString("message") ?: "").lineSequence().firstOrNull().orEmpty(), c?.getObject("author")?.getString("name"), c?.getObject("author")?.getString("date"), o.getString("html_url"))
        }
    }

    private fun issueOf(o: JsonObject) = GhIssue(
        o.getInt("number") ?: 0, o.getString("title") ?: "", o.getString("state") ?: "", o.getObject("user")?.getString("login"), o.getString("body"),
        o.getObject("pull_request") != null, o.getString("html_url"), o.getArray("labels")?.mapNotNull { it.asObject?.getString("name") } ?: emptyList(),
    )

    suspend fun listIssues(repo: String, state: String = "open", perPage: Int = 30): List<GhIssue> =
        (json(call("GET", "${repoPath(repo)}/issues", query = mapOf("state" to state, "per_page" to perPage.toString()))).asArray ?: JsonArray(emptyList())).mapNotNull { it.asObject?.let(::issueOf) }

    suspend fun getIssue(repo: String, number: Int): Pair<GhIssue, List<Pair<String?, String>>> {
        val issue = issueOf(obj(call("GET", "${repoPath(repo)}/issues/$number")))
        val comments = (json(call("GET", "${repoPath(repo)}/issues/$number/comments", query = mapOf("per_page" to "20"))).asArray ?: JsonArray(emptyList()))
            .mapNotNull { e -> e.asObject?.let { it.getObject("user")?.getString("login") to (it.getString("body") ?: "") } }
        return issue to comments
    }

    // ---- commits through the Git Data API (atomic multi-file) ------------------------------------------

    suspend fun commitFiles(repo: String, branch: String, message: String, files: List<GhFileChange>): GhCommitResult {
        if (files.isEmpty()) throw GitHubException(GitHubException.Kind.VALIDATION, "No files to commit")
        val rp = repoPath(repo)
        val headSha = branchSha(repo, branch)
        val headCommit = obj(call("GET", "$rp/git/commits/$headSha"))
        val baseTree = headCommit.getObject("tree")?.getString("sha") ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "Commit had no tree")
        val entries = ArrayList<JsonElement>()
        for (f in files) {
            if (f.bytes == null) {
                entries.add(Jx.obj("path" to f.path, "mode" to "100644", "type" to "blob", "sha" to null).let { JsonObject(it + ("sha" to kotlinx.serialization.json.JsonNull)) })
            } else {
                val blob = obj(call("POST", "$rp/git/blobs", Jx.obj("content" to Base64.getEncoder().encodeToString(f.bytes), "encoding" to "base64")))
                entries.add(Jx.obj("path" to f.path, "mode" to "100644", "type" to "blob", "sha" to (blob.getString("sha") ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "Blob response had no sha"))))
            }
        }
        val tree = obj(call("POST", "$rp/git/trees", Jx.obj("base_tree" to baseTree, "tree" to JsonArray(entries))))
        val commit = obj(call("POST", "$rp/git/commits", Jx.obj("message" to message, "tree" to tree.getString("sha"), "parents" to Jx.arr(headSha))))
        val newSha = commit.getString("sha") ?: throw GitHubException(GitHubException.Kind.INVALID_RESPONSE, "Commit response had no sha")
        call("PATCH", "$rp/git/refs/heads/${encPath(branch)}", Jx.obj("sha" to newSha, "force" to false))
        return GhCommitResult(newSha, commit.getString("html_url"), files.size)
    }

    suspend fun createPullRequest(repo: String, title: String, head: String, base: String, body: String?, draft: Boolean): GhPull {
        val o = obj(call("POST", "${repoPath(repo)}/pulls", Jx.obj("title" to title, "head" to head, "base" to base, "body" to body, "draft" to draft)))
        return GhPull(o.getInt("number") ?: 0, o.getString("html_url") ?: "", o.getString("title") ?: title)
    }

    // ---- GitHub Actions ---------------------------------------------------------------------------------

    suspend fun dispatchWorkflow(repo: String, workflowFile: String, ref: String, inputs: Map<String, String> = emptyMap()) {
        call("POST", "${repoPath(repo)}/actions/workflows/${enc(workflowFile)}/dispatches", Jx.obj("ref" to ref, "inputs" to if (inputs.isEmpty()) null else inputs))
    }

    private fun runOf(o: JsonObject) = GhRun(
        o.getLong("id") ?: 0, o.getString("name"), o.getString("status") ?: "unknown", o.getString("conclusion"), o.getString("head_branch"),
        o.getString("event"), o.getString("html_url"), o.getString("created_at"), o.getString("head_sha"),
    )

    suspend fun listRuns(repo: String, workflowFile: String? = null, branch: String? = null, event: String? = null, perPage: Int = 10): List<GhRun> {
        val path = if (workflowFile != null) "${repoPath(repo)}/actions/workflows/${enc(workflowFile)}/runs" else "${repoPath(repo)}/actions/runs"
        val q = LinkedHashMap<String, String>().apply { put("per_page", perPage.toString()); branch?.let { put("branch", it) }; event?.let { put("event", it) } }
        return (obj(call("GET", path, query = q)).getArray("workflow_runs") ?: JsonArray(emptyList())).mapNotNull { it.asObject?.let(::runOf) }
    }

    suspend fun getRun(repo: String, runId: Long): GhRun = runOf(obj(call("GET", "${repoPath(repo)}/actions/runs/$runId")))

    suspend fun listJobs(repo: String, runId: Long): List<GhJob> =
        (obj(call("GET", "${repoPath(repo)}/actions/runs/$runId/jobs")).getArray("jobs") ?: JsonArray(emptyList())).mapNotNull { e ->
            val o = e.asObject ?: return@mapNotNull null
            val failed = o.getArray("steps")?.mapNotNull { it.asObject }?.filter { it.getString("conclusion") == "failure" }?.mapNotNull { it.getString("name") } ?: emptyList()
            GhJob(o.getLong("id") ?: 0, o.getString("name") ?: "", o.getString("status") ?: "", o.getString("conclusion"), failed)
        }

    /** Plain-text job log (GitHub redirects to a signed URL; credentials are dropped on that hop). */
    suspend fun jobLog(repo: String, jobId: Long): String = call("GET", "${repoPath(repo)}/actions/jobs/$jobId/logs", accept = "application/vnd.github+json", timeoutMs = 120_000).text()

    suspend fun listArtifacts(repo: String, runId: Long): List<GhArtifact> =
        (obj(call("GET", "${repoPath(repo)}/actions/runs/$runId/artifacts")).getArray("artifacts") ?: JsonArray(emptyList())).mapNotNull { e ->
            e.asObject?.let { GhArtifact(it.getLong("id") ?: 0, it.getString("name") ?: "", it.getLong("size_in_bytes") ?: 0, it.getBool("expired") ?: false) }
        }

    suspend fun downloadArtifact(repo: String, artifactId: Long): ByteArray =
        call("GET", "${repoPath(repo)}/actions/artifacts/$artifactId/zip", accept = "application/vnd.github+json", timeoutMs = 300_000).body
}

/** GitHub OAuth device flow: the user approves on github.com, no client secret or redirect URI is needed. */
object GitHubOAuth {
    data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val expiresInSec: Int, val intervalSec: Int)
    sealed class PollResult {
        data class Token(val accessToken: String, val scope: String?) : PollResult()
        object Pending : PollResult()
        data class SlowDown(val newIntervalSec: Int) : PollResult()
        data class Failed(val reason: String) : PollResult()
    }

    private val jsonHeaders = mapOf("Accept" to "application/json", "User-Agent" to "OmniAgent-AI")

    suspend fun requestDeviceCode(http: HttpTransport, clientId: String, scope: String = "repo workflow", base: String = "https://github.com"): DeviceCode {
        if (clientId.isBlank()) throw GitHubException(GitHubException.Kind.VALIDATION, "Enter your GitHub OAuth app client ID first (see CONNECTORS.md), or use a personal access token.")
        val resp = http.execute(HttpRequest.postForm("$base/login/device/code", mapOf("client_id" to clientId, "scope" to scope), jsonHeaders))
        val o = resp.json().asObject
        if (!resp.ok || o?.getString("device_code") == null) {
            val err = o?.getString("error_description") ?: o?.getString("error") ?: "HTTP ${resp.status}"
            throw GitHubException(GitHubException.Kind.AUTH_FAILED, "GitHub did not start the device flow: $err. Make sure 'Enable Device Flow' is ticked for your OAuth app.")
        }
        return DeviceCode(o.getString("device_code")!!, o.getString("user_code") ?: "", o.getString("verification_uri") ?: "https://github.com/login/device", o.getInt("expires_in") ?: 900, o.getInt("interval") ?: 5)
    }

    suspend fun pollOnce(http: HttpTransport, clientId: String, deviceCode: String, base: String = "https://github.com"): PollResult {
        val resp = http.execute(HttpRequest.postForm("$base/login/oauth/access_token", mapOf("client_id" to clientId, "device_code" to deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"), jsonHeaders))
        val o = resp.json().asObject ?: return PollResult.Failed("Unexpected response from GitHub")
        o.getString("access_token")?.let { return PollResult.Token(it, o.getString("scope")) }
        return when (val err = o.getString("error")) {
            "authorization_pending" -> PollResult.Pending
            "slow_down" -> PollResult.SlowDown(o.getInt("interval") ?: 10)
            "expired_token" -> PollResult.Failed("The code expired. Start again.")
            "access_denied" -> PollResult.Failed("Authorization was denied.")
            else -> PollResult.Failed(o.getString("error_description") ?: err ?: "Unknown error")
        }
    }

    /** Polls until approved, denied or expired. Cancel the calling coroutine to stop. */
    suspend fun awaitToken(http: HttpTransport, clientId: String, code: DeviceCode, sleep: suspend (Long) -> Unit = { delay(it) }, base: String = "https://github.com"): PollResult.Token {
        var interval = code.intervalSec.coerceAtLeast(1)
        var waited = 0
        while (waited <= code.expiresInSec) {
            sleep(interval * 1000L); waited += interval
            when (val r = pollOnce(http, clientId, code.deviceCode, base)) {
                is PollResult.Token -> return r
                PollResult.Pending -> Unit
                is PollResult.SlowDown -> interval = r.newIntervalSec.coerceAtLeast(interval + 5)
                is PollResult.Failed -> throw GitHubException(GitHubException.Kind.AUTH_FAILED, r.reason)
            }
        }
        throw GitHubException(GitHubException.Kind.AUTH_FAILED, "The code expired. Start again.")
    }
}
