@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.newChat
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.TextInputDialog
import app.omniagent.ai.ui.components.highlightCode
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.theme.CodeFont
import app.omniagent.core.editor.EditHistory
import app.omniagent.core.editor.EditorOps
import app.omniagent.core.editor.EditorSnapshot
import app.omniagent.core.editor.FindEngine
import app.omniagent.core.highlight.Highlighter
import app.omniagent.core.workspace.ChangeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One open file. [saved] is what is on disk; the editor autosaves a moment after typing stops. */
class EditorTab(val path: String, initial: String) {
    var value by mutableStateOf(TextFieldValue(initial))
    var saved by mutableStateOf(initial)
    val history = EditHistory(EditorSnapshot(initial, 0))
    val dirty: Boolean get() = value.text != saved
    val language: String? = Highlighter.languageFor(path)
}

class EditorVm(private val c: AppContainer, val projectId: String) : ViewModel() {
    val tabs = mutableStateListOf<EditorTab>()
    var active by mutableStateOf(0)
    var message by mutableStateOf<String?>(null)
    private val ws get() = c.projects.workspace(projectId)

    fun open(path: String) {
        val i = tabs.indexOfFirst { it.path == path }
        if (i >= 0) { active = i; return }
        viewModelScope.launch(Dispatchers.IO) {
            val text = runCatching { ws.readTextOrNull(path) }.getOrNull()
            if (text == null) { message = "$path is binary, too large (over 5 MB) or unreadable, so it cannot be edited here."; return@launch }
            tabs.add(EditorTab(path, text)); active = tabs.lastIndex
        }
    }

    fun onChange(tab: EditorTab, new: TextFieldValue) {
        val old = tab.value
        var v = new
        // Enter key: keep indentation and open a block.
        val cur = new.selection.start
        if (new.text.length == old.text.length + 1 && new.selection.collapsed && cur > 0 && new.text[cur - 1] == '\n' && new.text.removeRange(cur - 1, cur) == old.text) {
            val (t, c2) = EditorOps.newline(old.text, cur - 1, tab.language)
            v = TextFieldValue(t, TextRange(c2))
        }
        tab.value = v
        tab.history.record(EditorSnapshot(v.text, v.selection.start), System.currentTimeMillis())
    }

    fun undo(tab: EditorTab) { tab.history.undo()?.let { tab.value = TextFieldValue(it.text, TextRange(it.cursor.coerceIn(0, it.text.length))) } }
    fun redo(tab: EditorTab) { tab.history.redo()?.let { tab.value = TextFieldValue(it.text, TextRange(it.cursor.coerceIn(0, it.text.length))) } }

    fun edit(tab: EditorTab, f: (String, Int, Int) -> String) {
        val v = tab.value
        val t = f(v.text, v.selection.min, v.selection.max)
        onChangeProgrammatic(tab, TextFieldValue(t, TextRange(v.selection.min.coerceAtMost(t.length))))
    }

    fun onChangeProgrammatic(tab: EditorTab, v: TextFieldValue) {
        tab.value = v
        tab.history.record(EditorSnapshot(v.text, v.selection.start), System.currentTimeMillis(), typing = false)
    }

    fun save(tab: EditorTab) {
        val text = tab.value.text
        if (text == tab.saved) return
        try { ws.writeText(tab.path, text, ChangeSource.USER); tab.saved = text } catch (e: Exception) { message = "Could not save ${tab.path}: ${e.message}" }
    }

    fun saveAll() { tabs.forEach { save(it) } }

    fun close(i: Int) {
        if (i !in tabs.indices) return
        save(tabs[i]); tabs.removeAt(i); active = active.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    }

    /** Re-reads a file the agent may have changed. Unsaved edits are kept unless [force]. */
    fun reloadIfChanged(tab: EditorTab) {
        if (tab.dirty) return
        val disk = runCatching { ws.readTextOrNull(tab.path) }.getOrNull() ?: return
        if (disk != tab.saved) { tab.saved = disk; tab.value = TextFieldValue(disk) }
    }

    fun askAi(prompt: String, onChat: (String) -> Unit) = viewModelScope.launch { saveAll(); onChat(c.newChat(projectId, prompt, agentMode = true)) }
}

@Composable
fun EditorScreen(projectId: String, initialPath: String, onBack: () -> Unit, onHistory: (String) -> Unit, onOpenChat: (String) -> Unit) {
    val vm = containerViewModel(key = "editor-$projectId") { EditorVm(it, projectId) }
    LaunchedEffect(initialPath) { vm.open(initialPath) }
    DisposableEffect(Unit) { onDispose { vm.saveAll() } }
    val tab = vm.tabs.getOrNull(vm.active)
    var menu by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val plain = MaterialTheme.colorScheme.onSurface

    LaunchedEffect(tab?.value?.text) { if (tab != null && tab.dirty) { delay(1500); vm.save(tab) } }
    LaunchedEffect(vm.active, vm.tabs.size) { tab?.let { vm.reloadIfChanged(it) } }

    fun codeContext(t: EditorTab): String {
        val sel = t.value.selection
        val body = if (!sel.collapsed) t.value.text.substring(sel.min, sel.max) else t.value.text.take(8000)
        val lang = t.language ?: ""
        return "File `${t.path}`" + (if (!sel.collapsed) " (selected part)" else if (t.value.text.length > 8000) " (first 8000 characters)" else "") + ":\n```$lang\n$body\n```"
    }

    Scaffold(
        topBar = {
            AppTopBar(tab?.let { it.path.substringAfterLast('/') + if (it.dirty) " •" else "" } ?: "Editor", { vm.saveAll(); onBack() }) {
                if (tab != null) {
                    IconButton(onClick = { vm.undo(tab) }, enabled = tab.history.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                    IconButton(onClick = { vm.redo(tab) }, enabled = tab.history.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                    IconButton(onClick = { vm.save(tab) }) { Icon(Icons.Filled.Save, "Save") }
                    IconButton(onClick = { finding = !finding }) { Icon(Icons.Filled.Search, "Find and replace") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("AI: explain") }, onClick = { menu = false; vm.askAi("Explain this code clearly and point out anything suspicious.\n\n${codeContext(tab)}", onOpenChat) })
                        DropdownMenuItem(text = { Text("AI: find and fix bugs") }, onClick = { menu = false; vm.askAi("Review `${tab.path}` for bugs. Fix real problems with edit_file and tell me what you changed.\n\n${codeContext(tab)}", onOpenChat) })
                        DropdownMenuItem(text = { Text("AI: refactor") }, onClick = { menu = false; vm.askAi("Refactor `${tab.path}` for readability without changing behavior. Apply the change with edit_file and summarize it.\n\n${codeContext(tab)}", onOpenChat) })
                        DropdownMenuItem(text = { Text("AI: generate / change…") }, onClick = { menu = false; generating = true })
                        DropdownMenuItem(text = { Text("Version history") }, onClick = { menu = false; vm.save(tab); onHistory(tab.path) })
                        DropdownMenuItem(text = { Text("Toggle line comment") }, onClick = { menu = false; EditorOps.commentPrefix(tab.language)?.let { p -> vm.edit(tab) { t, a, b -> EditorOps.toggleLineComment(t, a, b, p) } } })
                        DropdownMenuItem(text = { Text("Indent") }, onClick = { menu = false; vm.edit(tab) { t, a, b -> EditorOps.indentLines(t, a, b, false) } })
                        DropdownMenuItem(text = { Text("Outdent") }, onClick = { menu = false; vm.edit(tab) { t, a, b -> EditorOps.indentLines(t, a, b, true) } })
                        DropdownMenuItem(text = { Text("Close file") }, onClick = { menu = false; vm.close(vm.active) })
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            if (vm.tabs.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.tabs.forEachIndexed { i, t -> FilterChip(selected = i == vm.active, onClick = { vm.active = i }, label = { Text(t.path.substringAfterLast('/') + if (t.dirty) " •" else "") }, trailingIcon = { Icon(Icons.Filled.Close, "Close", Modifier.size(14.dp).let { m -> m }) }) }
            }
            vm.message?.let { InfoCard("Editor", it, Modifier.padding(12.dp), isError = true) { TextButton(onClick = { vm.message = null }) { Text("OK") } } }
            if (tab == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Opening…") }; return@Column }
            if (finding) FindBar(vm, tab)
            val style = TextStyle(fontFamily = CodeFont, fontSize = 13.sp, lineHeight = 20.sp, color = plain)
            val big = tab.value.text.length > 150_000
            val transformation = remember(tab.language, dark, big) {
                if (big || tab.language == null) VisualTransformation.None
                else VisualTransformation { t -> TransformedText(highlightCode(t.text, tab.language, dark, plain), OffsetMapping.Identity) }
            }
            val lines = tab.value.text.count { it == '\n' } + 1
            val numbers = remember(lines) { (1..lines).joinToString("\n") }
            Row(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState())) {
                Text(numbers, style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End), modifier = Modifier.width(44.dp).padding(end = 8.dp, top = 8.dp))
                Box(Modifier.horizontalScroll(rememberScrollState())) {
                    BasicTextField(
                        value = tab.value, onValueChange = { vm.onChange(tab, it) }, textStyle = style, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        visualTransformation = transformation, modifier = Modifier.padding(top = 8.dp, end = 24.dp, bottom = 200.dp),
                    )
                }
            }
            val keys = listOf("⇥" to "    ", "{" to "{", "}" to "}", "(" to "(", ")" to ")", "[" to "[", "]" to "]", ";" to ";", "\"" to "\"", "=" to "=", "<" to "<", ">" to ">", "/" to "/")
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).horizontalScroll(rememberScrollState())) {
                keys.forEach { (label, ins) -> TextButton(onClick = { vm.edit(tab) { t, a, b -> t.substring(0, a) + ins + t.substring(b) }.also { tab.value = tab.value.copy(selection = TextRange((tab.value.selection.min + ins.length).coerceAtMost(tab.value.text.length))) } }) { Text(label, fontFamily = CodeFont) } }
            }
        }
    }
    if (generating && tab != null) TextInputDialog("What should the AI do?", "", "e.g. add a dark mode toggle", "Send", singleLine = false, onConfirm = { vm.askAi("$it\n\nWork on `${tab.path}` (use the file tools to apply the change).\n\n${codeContext(tab)}", onOpenChat) }, onDismiss = { generating = false })
}

@Composable
private fun FindBar(vm: EditorVm, tab: EditorTab) {
    var q by remember { mutableStateOf("") }
    var r by remember { mutableStateOf("") }
    var cs by remember { mutableStateOf(false) }
    var rx by remember { mutableStateOf(false) }
    var idx by remember { mutableStateOf(0) }
    var info by remember { mutableStateOf<String?>(null) }
    val matches = remember(q, cs, rx, tab.value.text) { FindEngine.findAll(tab.value.text, q, cs, rx) }
    fun goto(i: Int) {
        if (matches.isEmpty()) return
        val k = ((i % matches.size) + matches.size) % matches.size
        idx = k; tab.value = tab.value.copy(selection = TextRange(matches[k].first, matches[k].last + 1))
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(q, { q = it; idx = 0 }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Find") }, isError = rx && !FindEngine.isValidRegex(q) && q.isNotEmpty())
            Text(if (q.isEmpty()) "" else "${if (matches.isEmpty()) 0 else idx + 1}/${matches.size}", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { goto(idx - 1) }) { Text("Prev") }
            TextButton(onClick = { goto(if (matches.isEmpty()) 0 else idx + 1) }) { Text("Next") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(r, { r = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Replace with") })
            TextButton(onClick = { matches.getOrNull(idx)?.let { m -> vm.onChangeProgrammatic(tab, TextFieldValue(FindEngine.replaceRange(tab.value.text, m, r), TextRange(m.first))) } }) { Text("Replace") }
            TextButton(onClick = { val (t, n) = FindEngine.replaceAll(tab.value.text, q, r, cs, rx); if (n > 0) vm.onChangeProgrammatic(tab, TextFieldValue(t)); info = "$n replaced" }) { Text("All") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = cs, onClick = { cs = !cs }, label = { Text("Aa") })
            FilterChip(selected = rx, onClick = { rx = !rx }, label = { Text("Regex") })
            info?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
