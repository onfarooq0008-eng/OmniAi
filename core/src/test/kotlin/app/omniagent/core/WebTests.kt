package app.omniagent.core

import app.omniagent.core.agent.ToolContext
import app.omniagent.core.http.NetworkException
import app.omniagent.core.http.UrlGuard
import app.omniagent.core.json.Jx
import app.omniagent.core.web.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WebTest {
    private val ctx = ToolContext("t", null, null)

    @Test fun htmlExtraction() {
        val p = HtmlText.extract("<html><head><title>A &amp; B</title><style>x{}</style></head><body><h1>Hi</h1><script>evil()</script><p>One&nbsp;two</p><ul><li>x</li></ul></body></html>")
        assertEquals("A & B", p.title)
        assertTrue(p.text.contains("# Hi")); assertTrue(p.text.contains("- x")); assertFalse(p.text.contains("evil"))
    }

    @Test fun ssrfGuardBlocksPrivateTargets() {
        for (u in listOf("http://127.0.0.1/", "http://localhost:8080", "http://10.0.0.5", "http://192.168.1.1", "http://169.254.169.254/latest", "http://[::1]/", "http://[::ffff:127.0.0.1]/", "file:///etc/passwd", "http://intranet/", "http://2130706433/", "http://u:p@example.com/"))
            assertTrue(u, runCatching { UrlGuard.requirePublic(u) }.exceptionOrNull() is NetworkException)
        UrlGuard.requirePublic("https://example.com/x")
    }

    @Test fun braveSearchParsesAndSendsKey() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/res/v1/web/search", Reply(200, """{"web":{"results":[{"title":"<b>T</b>","url":"https://a.b","description":"d &amp; e"}]}}"""))
            val tool = WebSearchTool { BraveSearch(testTransport(), { "k" }, s.baseUrl) }
            val r = tool.execute(Jx.obj("query" to "kotlin"), ctx)
            assertFalse(r.isError); assertTrue(r.untrusted); assertTrue(r.content.contains("[1] T")); assertTrue(r.content.contains("d & e"))
            assertEquals("k", s.requests[0].headers["x-subscription-token"])
        }
    }

    @Test fun searchWithoutKeyIsHonestError() = runBlocking {
        val r = WebSearchTool { BraveSearch(testTransport(), { null }) }.execute(Jx.obj("query" to "x"), ctx)
        assertTrue(r.isError); assertTrue(r.content.contains("API key"))
        assertTrue(WebSearchTool { null }.execute(Jx.obj("query" to "x"), ctx).isError)
    }

    @Test fun tavilyAndSearxng() = runBlocking {
        MockServer().use { s ->
            s.route("POST", "/search", Reply(200, """{"results":[{"title":"T","url":"https://x.y","content":"c"}]}"""))
            assertEquals(1, TavilySearch(testTransport(), { "k" }, s.baseUrl).search("q", 3).size)
            assertEquals("Bearer k", s.requests[0].headers["authorization"])
        }
        MockServer().use { s ->
            s.route("GET", "/search", Reply(403, "no"))
            val e = runCatching { SearxngSearch(testTransport(), { s.baseUrl }).search("q", 3) }.exceptionOrNull()
            assertTrue(e is SearchException && e.message!!.contains("json"))
        }
    }

    @Test fun fetchUrlBlocksPrivateByDefaultAndTruncates() = runBlocking {
        MockServer().use { s ->
            s.route("GET", "/p", Reply(200, "<html><body><p>" + "a".repeat(100) + "</p></body></html>", "text/html"))
            val blocked = FetchUrlTool(testTransport()).execute(Jx.obj("url" to s.baseUrl + "/p"), ctx)
            assertTrue(blocked.isError)
            val open = FetchUrlTool(testTransport(), blockPrivate = false, maxChars = 40).execute(Jx.obj("url" to s.baseUrl + "/p"), ctx)
            assertFalse(open.isError); assertTrue(open.untrusted); assertTrue(open.content.contains("Truncated"))
        }
    }
}
