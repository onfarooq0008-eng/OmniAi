@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.omniagent.ai.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.omniagent.ai.ui.components.EmptyState
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.core.workspace.Workspace
import java.io.ByteArrayInputStream

private const val HOST = "preview.local"

private fun mimeFor(path: String): String = when (val ext = path.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> "text/html"; "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"; "svg" -> "image/svg+xml"
    "wasm" -> "application/wasm"; "txt", "md" -> "text/plain"; "xml" -> "application/xml"
    else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
}

/**
 * Serves project files to the WebView from memory under https://preview.local/. The page cannot read the file system,
 * has no JavaScript bridge to the app, and (unless the user allows it) cannot reach the internet.
 */
private class PreviewClient(private val ws: Workspace, private val allowInternet: () -> Boolean, private val onLoading: (Boolean) -> Unit) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (url.host == HOST) {
            val raw = (url.path ?: "/").trimStart('/')
            val path = try { ws.normalize(raw.ifEmpty { "index.html" }) } catch (_: Exception) { null }
            val candidates = listOfNotNull(path, path?.let { if (ws.isDirectory(it)) "$it/index.html".trimStart('/') else null })
            for (p in candidates) {
                val bytes = try { ws.readBytes(p) } catch (_: Exception) { continue }
                return WebResourceResponse(mimeFor(p), if (mimeFor(p).startsWith("text") || p.endsWith("js") || p.endsWith("json")) "utf-8" else null, 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
            }
            return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream("Not found in project: $raw".toByteArray()))
        }
        if (!allowInternet()) return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream("Blocked: the preview has no internet access (change this in the preview menu).".toByteArray()))
        return null
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = onLoading(true)
    override fun onPageFinished(view: WebView, url: String?) = onLoading(false)
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.url.host != HOST && !allowInternet()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewTab(vm: ProjectVm, fullscreen: Boolean, onFullscreen: (Boolean) -> Unit) {
    val ws = vm.ws
    val htmlFiles = remember(vm.entries, vm.project.value?.updatedAt) { runCatching { ws.allFiles().map { it.path }.filter { it.endsWith(".html") || it.endsWith(".htm") } }.getOrDefault(emptyList()) }
    var entry by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var desktop by remember { mutableStateOf(false) }
    var internet by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val current = entry ?: htmlFiles.firstOrNull { it == "index.html" } ?: htmlFiles.firstOrNull()
    DisposableEffect(Unit) { onDispose { webView?.destroy(); webView = null } }

    if (current == null) { EmptyState(Icons.Filled.DesktopWindows, "Nothing to preview yet", "Ask the agent to build a web page, or add an index.html. Only HTML projects can be previewed on the phone."); return }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { webView?.goBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            IconButton(onClick = { webView?.goForward() }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward") }
            IconButton(onClick = { webView?.reload() }) { Icon(Icons.Filled.Refresh, "Refresh") }
            TextButton(onClick = { menu = true }, modifier = Modifier.weight(1f)) { Text(current, maxLines = 1) }
            DropdownMenu(menu, { menu = false }) {
                htmlFiles.forEach { f -> DropdownMenuItem(text = { Text(f) }, onClick = { entry = f; menu = false; webView?.loadUrl("https://$HOST/$f") }) }
            }
            IconButton(onClick = { desktop = !desktop }) { Icon(if (desktop) Icons.Filled.DesktopWindows else Icons.Filled.PhoneAndroid, if (desktop) "Desktop view" else "Mobile view") }
            IconButton(onClick = { onFullscreen(!fullscreen) }) { Icon(if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, "Toggle fullscreen") }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = internet, onClick = { internet = !internet; webView?.reload() }, label = { Text(if (internet) "Internet allowed" else "Offline sandbox") })
            if (loading) Text("Loading…", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.setSupportMultipleWindows(false)
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setGeolocationEnabled(false)
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true; settings.displayZoomControls = false
                    webViewClient = PreviewClient(ws, { internet }, { loading = it })
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                            vm.console.add("[${m.messageLevel().name.lowercase()}] ${m.message()} (${m.sourceId().substringAfterLast('/')}:${m.lineNumber()})")
                            if (vm.console.size > 300) vm.console.removeAt(0)
                            return true
                        }
                    }
                    webView = this
                    loadUrl("https://$HOST/$current")
                }
            },
            update = { w ->
                if (w.tag != desktop) {
                    val first = w.tag == null
                    w.tag = desktop
                    w.settings.userAgentString = if (desktop) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36" else null
                    w.settings.useWideViewPort = desktop
                    if (!first) w.reload()
                }
            },
        )
        if (vm.console.isNotEmpty()) {
            Text("Console", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp, top = 4.dp))
            LazyColumn(Modifier.height(110.dp).fillMaxWidth().padding(horizontal = 12.dp)) { items(vm.console.takeLast(60).reversed()) { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("[error]")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) } }
        }
    }
}
