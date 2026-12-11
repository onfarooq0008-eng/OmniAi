package app.omniagent.core.web

import app.omniagent.core.agent.*
import app.omniagent.core.http.HttpRequest
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.NetworkException
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asObject
import app.omniagent.core.json.getArray
import app.omniagent.core.json.getString
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder

data class SearchResult(val title: String, val url: String, val snippet: String)

class SearchException(message: String) : Exception(message)

interface SearchProvider {
    val id: String
    val label: String
    suspend fun search(query: String, count: Int): List<SearchResult>
}

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

private fun clean(s: String?) = HtmlText.decodeEntities((s ?: "").replace(Regex("<[^>]+>"), "")).trim()

private fun failure(provider: String, status: Int, body: String): SearchException {
    val hint = when (status) {
        401, 403 -> "The API key was rejected. Check it in Connectors."
        402 -> "The account has no remaining quota."
        429 -> "Rate limit or quota reached."
        else -> ""
    }
    return SearchException("$provider search failed (HTTP $status). $hint ${body.take(160)}".trim())
}

class BraveSearch(private val http: HttpTransport, private val key: () -> String?, private val base: String = "https://api.search.brave.com") : SearchProvider {
    override val id = "brave"
    override val label = "Brave Search"
    override suspend fun search(query: String, count: Int): List<SearchResult> {
        val k = key()?.takeIf { it.isNotBlank() } ?: throw SearchException("No Brave Search API key set. Add one in Connectors > Web Search.")
        val r = http.execute(HttpRequest.get("$base/res/v1/web/search?q=${enc(query)}&count=${count.coerceIn(1, 20)}", mapOf("X-Subscription-Token" to k, "Accept" to "application/json")))
        if (!r.ok) throw failure(label, r.status, r.text())
        val arr = r.json()?.asObject?.get("web")?.asObject?.getArray("results") ?: return emptyList()
        return arr.mapNotNull { e -> e.asObject?.let { SearchResult(clean(it.getString("title")), it.getString("url") ?: return@let null, clean(it.getString("description"))) } }
    }
}

class TavilySearch(private val http: HttpTransport, private val key: () -> String?, private val base: String = "https://api.tavily.com") : SearchProvider {
    override val id = "tavily"
    override val label = "Tavily"
    override suspend fun search(query: String, count: Int): List<SearchResult> {
        val k = key()?.takeIf { it.isNotBlank() } ?: throw SearchException("No Tavily API key set. Add one in Connectors > Web Search.")
        val r = http.execute(HttpRequest.postJson("$base/search", Jx.obj("query" to query, "max_results" to count.coerceIn(1, 20)), mapOf("Authorization" to "Bearer $k"), 30_000))
        if (!r.ok) throw failure(label, r.status, r.text())
        val arr = r.json()?.asObject?.getArray("results") ?: return emptyList()
        return arr.mapNotNull { e -> e.asObject?.let { SearchResult(clean(it.getString("title")), it.getString("url") ?: return@let null, clean(it.getString("content"))) } }
    }
}

/** Self-hosted SearXNG; the instance must have the json format enabled in settings.yml. */
class SearxngSearch(private val http: HttpTransport, private val baseUrl: () -> String?) : SearchProvider {
    override val id = "searxng"
    override val label = "SearXNG"
    override suspend fun search(query: String, count: Int): List<SearchResult> {
        val b = baseUrl()?.trim()?.trimEnd('/')?.takeIf { it.startsWith("http") } ?: throw SearchException("No SearXNG instance URL set. Add one in Connectors > Web Search.")
        val r = http.execute(HttpRequest.get("$b/search?q=${enc(query)}&format=json", mapOf("Accept" to "application/json")))
        if (r.status == 403) throw SearchException("SearXNG refused the request (403). Enable the 'json' format under search.formats in the instance's settings.yml.")
        if (!r.ok) throw failure(label, r.status, r.text())
        val arr = r.json()?.asObject?.getArray("results") ?: throw SearchException("SearXNG returned no JSON result list")
        return arr.take(count.coerceIn(1, 20)).mapNotNull { e -> e.asObject?.let { SearchResult(clean(it.getString("title")), it.getString("url") ?: return@let null, clean(it.getString("content"))) } }
    }
}

class WebSearchTool(private val provider: () -> SearchProvider?) : Tool {
    override val meta = ToolMeta(
        toolSpec("web_search", "Search the web. Returns numbered results (title, URL, snippet). Cite sources by number and URL in your answer.") {
            string("query", "Search query", required = true)
            integer("count", "Number of results (1-10, default 5)")
        },
        "Web search", ToolRisk.EXTERNAL, "web", requiredConnector = "web", untrustedOutput = true,
    )

    override fun describe(args: JsonObject) = "Search the web for \"${args.optString("query")}\""

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val p = provider() ?: return ToolResult.error("Web search is not configured. Ask the user to add a search API key in Connectors > Web Search.")
        val q = args.reqString("query").trim()
        if (q.isEmpty()) throw ToolInputException("query must not be empty")
        val results = try { p.search(q, (args.optInt("count") ?: 5).coerceIn(1, 10)) }
        catch (e: SearchException) { return ToolResult.error(e.message ?: "Search failed") }
        catch (e: NetworkException) { return ToolResult.error("Could not reach ${p.label}: ${e.message}") }
        if (results.isEmpty()) return ToolResult.ok("No results from ${p.label} for \"$q\".", untrusted = true)
        val text = results.mapIndexed { i, r -> "[${i + 1}] ${r.title}\n${r.url}\n${r.snippet}" }.joinToString("\n\n")
        return ToolResult.ok("Results from ${p.label} for \"$q\":\n\n$text", untrusted = true)
    }
}

class FetchUrlTool(private val http: HttpTransport, private val blockPrivate: Boolean = true, private val maxChars: Int = 20_000) : Tool {
    override val meta = ToolMeta(
        toolSpec("fetch_url", "Fetch a public web page (http/https) and return it as readable text. Cannot reach private or local addresses and does not run JavaScript.") {
            string("url", "Absolute http or https URL", required = true)
            integer("start", "Character offset to continue from when a previous result was truncated")
        },
        "Fetch web page", ToolRisk.EXTERNAL, "web", requiredConnector = "web", untrustedOutput = true,
    )

    override fun describe(args: JsonObject) = "Fetch ${args.optString("url")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val url = args.reqString("url").trim()
        val start = (args.optInt("start") ?: 0).coerceAtLeast(0)
        val req = HttpRequest("GET", url, mapOf("User-Agent" to "Mozilla/5.0 (compatible; OmniAgent-AI)", "Accept" to "text/html,text/plain,application/json;q=0.9,*/*;q=0.5"), null, 30_000, 2L * 1024 * 1024, true, blockPrivate)
        val r = try {
            if (blockPrivate) app.omniagent.core.http.UrlGuard.requirePublic(url)
            http.execute(req)
        } catch (e: NetworkException) { return ToolResult.error("Could not fetch: ${e.message}") }
        if (!r.ok) return ToolResult.error("The server answered HTTP ${r.status} for $url")
        val type = (r.header("content-type") ?: "").substringBefore(';').trim().lowercase()
        val body = r.text()
        val (title, text) = when {
            type.contains("html") || (type.isEmpty() && body.trimStart().startsWith("<")) -> HtmlText.extract(body).let { it.title to it.text }
            type.startsWith("text/") || type.contains("json") || type.contains("xml") -> null to body
            else -> return ToolResult.error("Unsupported content type '$type'. Only text, HTML, JSON and XML pages can be read.")
        }
        if (start >= text.length && text.isNotEmpty()) return ToolResult.error("start is beyond the end of the page (${text.length} characters).")
        val slice = text.drop(start).take(maxChars)
        val end = start + slice.length
        val note = if (end < text.length) "\n\n[Truncated: showing characters $start-$end of ${text.length}. Call fetch_url again with start=$end for more.]" else ""
        return ToolResult.ok("URL: $url\n" + (title?.let { "Title: $it\n" } ?: "") + "\n$slice$note", untrusted = true)
    }
}

object WebTools {
    fun all(http: HttpTransport, provider: () -> SearchProvider?): List<Tool> = listOf(WebSearchTool(provider), FetchUrlTool(http))
}
