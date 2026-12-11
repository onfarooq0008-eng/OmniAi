package app.omniagent.core

import app.omniagent.core.github.*
import app.omniagent.core.agent.ToolContext
import app.omniagent.core.json.Jx
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GitHubTest {
    private fun client(s: MockServer, token: String? = "tok") = GitHubClient(testTransport(), { token }, s.baseUrl)

    @Test fun commitFilesUsesGitDataApiAndSendsBearer() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/repos/o/r/git/ref/heads/main", Reply(200, """{"object":{"sha":"h1"}}"""))
            s.route("GET", "/repos/o/r/git/commits/h1", Reply(200, """{"tree":{"sha":"t0"}}"""))
            s.route("POST", "/repos/o/r/git/blobs", Reply(201, """{"sha":"b1"}"""))
            s.route("POST", "/repos/o/r/git/trees", Reply(201, """{"sha":"t1"}"""))
            s.route("POST", "/repos/o/r/git/commits", Reply(201, """{"sha":"c1","html_url":"u"}"""))
            s.route("PATCH", "/repos/o/r/git/refs/heads/main", Reply(200, "{}"))
            val res = client(s).commitFiles("o/r", "main", "msg", listOf(GhFileChange("a.txt", "hi".toByteArray()), GhFileChange("old.txt", null)))
            assertEquals("c1", res.sha); assertEquals(2, res.filesChanged)
            assertTrue(s.requests.all { it.headers["authorization"] == "Bearer tok" })
            val tree = s.requests.first { it.path.endsWith("/git/trees") }.body
            assertTrue(tree.contains("\"base_tree\":\"t0\"")); assertTrue(tree.contains("null"))
        }
    }

    @Test fun errorsAreMappedHonestly() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/user", Reply(401, """{"message":"Bad credentials"}"""))
            s.route("GET", "/repos/o/r", Reply(404, """{"message":"Not Found"}"""))
            s.route("GET", "/repos/o/x", Reply(403, """{"message":"API rate limit exceeded"}"""))
            assertEquals(GitHubException.Kind.AUTH_FAILED, runCatching { client(s).user() }.exceptionOrNull().let { (it as GitHubException).kind })
            assertEquals(GitHubException.Kind.NOT_FOUND, runCatching { client(s).getRepo("o/r") }.exceptionOrNull().let { (it as GitHubException).kind })
            assertEquals(GitHubException.Kind.RATE_LIMITED, runCatching { client(s).getRepo("o/x") }.exceptionOrNull().let { (it as GitHubException).kind })
            assertEquals(GitHubException.Kind.AUTH_FAILED, runCatching { client(s, null).user() }.exceptionOrNull().let { (it as GitHubException).kind })
            assertTrue(runCatching { client(s).getRepo("../etc") }.exceptionOrNull() is GitHubException)
        }
    }

    @Test fun getContentDecodesFileAndDir() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/repos/o/r/contents/a.txt", Reply(200, """{"path":"a.txt","sha":"s","size":2,"encoding":"base64","content":"aGk=\n"}"""))
            s.route("GET", "/repos/o/r/contents/d", Reply(200, """[{"name":"x","path":"d/x","type":"file","size":1}]"""))
            val f = client(s).getContent("o/r", "a.txt") as GhContent.File
            assertEquals("hi", String(f.file.bytes))
            assertEquals(1, (client(s).getContent("o/r", "d") as GhContent.Dir).entries.size)
        }
    }

    @Test fun deviceFlowPollsUntilToken() = runBlocking {
        MockServer().use { s ->
            var n = 0
            s.route("POST", "/login/device/code", Reply(200, """{"device_code":"dc","user_code":"AB-CD","verification_uri":"https://github.com/login/device","expires_in":900,"interval":1}"""))
            s.route("POST", "/login/oauth/access_token") { if (++n < 3) Reply(200, """{"error":"authorization_pending"}""") else Reply(200, """{"access_token":"gho_x","scope":"repo"}""") }
            val code = GitHubOAuth.requestDeviceCode(testTransport(), "cid", base = s.baseUrl)
            assertEquals("AB-CD", code.userCode)
            val t = GitHubOAuth.awaitToken(testTransport(), "cid", code, sleep = {}, base = s.baseUrl)
            assertEquals("gho_x", t.accessToken); assertEquals(3, n)
        }
    }
}

class GitHubToolsTest {
    private val dir = java.io.File.createTempFile("ghws", "").let { it.delete(); it.mkdirs(); it }

    @Test fun commitToolRefusesSecretsAndReportsOnlyConfirmedResults() = runBlocking {
        MockServer().use { s ->
            val c = GitHubClient(testTransport(), { "tok" }, s.baseUrl)
            val ws = app.omniagent.core.workspace.Workspace(dir)
            ws.writeText("ok.txt", "hello")
            java.io.File(dir, "key.txt").writeText("ghp_" + "a".repeat(36))
            val tool = GhCommitFilesTool(c)
            val ctx = ToolContext("t", "p", ws)
            val bad = tool.execute(Jx.obj("repo" to "o/r", "branch" to "main", "message" to "m", "paths" to Jx.arr("key.txt")), ctx)
            assertTrue(bad.isError); assertTrue(s.requests.isEmpty())
            // GitHub refuses (404): the tool must report an error, never success
            val r = tool.execute(Jx.obj("repo" to "o/r", "branch" to "main", "message" to "m", "paths" to Jx.arr("ok.txt")), ctx)
            assertTrue(r.isError); assertFalse(r.content.contains("confirmed"))
        }
    }

    @Test fun buildStatusStatesFollowGitHub() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/repos/o/r/actions/workflows/android-debug.yml/runs", Reply(200, """{"workflow_runs":[{"id":7,"status":"completed","conclusion":"success","head_branch":"main"}]}"""))
            s.route("GET", "/repos/o/r/actions/runs/7/artifacts", Reply(200, """{"artifacts":[{"id":9,"name":"app-debug","size_in_bytes":2048,"expired":false}]}"""))
            val sb = GitHubActionsSandbox(GitHubClient(testTransport(), { "t" }, s.baseUrl), sleep = {})
            assertEquals(BuildState.APK_AVAILABLE, sb.status("o/r", null, "main").state)
        }
        MockServer().use { s ->
            s.route("GET", "/repos/o/r/actions/workflows/android-debug.yml/runs", Reply(200, """{"workflow_runs":[]}"""))
            s.route("POST", "/repos/o/r/actions/workflows/android-debug.yml/dispatches", Reply(204, ""))
            val st = GitHubActionsSandbox(GitHubClient(testTransport(), { "t" }, s.baseUrl), sleep = {}).start("o/r", "main")
            assertEquals(BuildState.UNKNOWN, st.state) // dispatch accepted but no run seen: not claimed as started
        }
    }
}
