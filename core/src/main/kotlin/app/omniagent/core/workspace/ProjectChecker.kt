package app.omniagent.core.workspace

import app.omniagent.core.json.Jx
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

enum class Severity { ERROR, WARNING, INFO }

data class CheckIssue(val severity: Severity, val path: String?, val message: String) {
    override fun toString() = "${severity.name}${if (path != null) " [$path]" else ""}: $message"
}

/**
 * Static consistency checks. Nothing is executed or compiled: it verifies that referenced files, resources,
 * manifest classes and Gradle catalog aliases exist, and that JSON/XML files are well-formed.
 */
object ProjectChecker {
    private const val MAX_ISSUES = 60

    fun check(ws: Workspace): List<CheckIssue> {
        val issues = ArrayList<CheckIssue>()
        val files = ws.allFiles().map { it.path }
        if (files.isEmpty()) return listOf(CheckIssue(Severity.INFO, null, "The project has no files yet."))
        fun add(sev: Severity, path: String?, msg: String) { if (issues.size < MAX_ISSUES) issues.add(CheckIssue(sev, path, msg)) }

        checkSyntax(ws, files, ::add)
        checkHtmlRefs(ws, files, ::add)
        val isAndroid = files.any { it.endsWith("AndroidManifest.xml") } || files.any { it == "settings.gradle.kts" || it == "settings.gradle" }
        if (isAndroid) {
            checkAndroid(ws, files, ::add)
            checkCatalog(ws, files, ::add)
        }
        if (issues.isEmpty()) issues.add(CheckIssue(Severity.INFO, null, "No problems found by the static checks (${files.size} files). This is not a compile or run test."))
        return issues
    }

    private fun checkSyntax(ws: Workspace, files: List<String>, add: (Severity, String?, String) -> Unit) {
        for (f in files) {
            val lower = f.lowercase()
            if (lower.endsWith(".json") && !lower.endsWith("tsconfig.json")) {
                val text = ws.readTextOrNull(f) ?: continue
                if (text.isNotBlank() && Jx.parseOrNull(text) == null) add(Severity.ERROR, f, "Not valid JSON.")
            } else if (lower.endsWith(".xml") || lower.endsWith(".svg")) {
                val text = ws.readTextOrNull(f) ?: continue
                try {
                    val dbf = DocumentBuilderFactory.newInstance()
                    dbf.isNamespaceAware = true
                    dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                    dbf.newDocumentBuilder().apply { setErrorHandler(null) }.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
                } catch (e: Exception) {
                    add(Severity.ERROR, f, "Not well-formed XML: ${(e.message ?: "parse error").lineSequence().first().take(160)}")
                }
            }
        }
    }

    private val htmlRef = Regex("""(?:src|href)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    private fun checkHtmlRefs(ws: Workspace, files: List<String>, add: (Severity, String?, String) -> Unit) {
        val set = files.toSet()
        for (f in files.filter { it.lowercase().endsWith(".html") || it.lowercase().endsWith(".htm") }) {
            val text = ws.readTextOrNull(f) ?: continue
            val dir = f.substringBeforeLast('/', "")
            for (m in htmlRef.findAll(text)) {
                var ref = m.groupValues[1].trim()
                if (ref.isEmpty() || ref.startsWith("#") || ref.startsWith("//") || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(ref)) continue
                ref = ref.substringBefore('#').substringBefore('?')
                if (ref.isEmpty()) continue
                val target = try { ws.normalize(if (ref.startsWith("/")) ref else if (dir.isEmpty()) ref else "$dir/$ref") } catch (_: WorkspaceException) { add(Severity.ERROR, f, "Reference '$ref' leaves the project."); continue }
                if (target !in set && !set.any { it.startsWith("$target/") }) add(Severity.ERROR, f, "References '$ref' but that file does not exist.")
            }
        }
    }

    private fun checkAndroid(ws: Workspace, files: List<String>, add: (Severity, String?, String) -> Unit) {
        val set = files.toSet()
        fun has(vararg names: String) = names.any { it in set }
        if (!has("settings.gradle.kts", "settings.gradle")) add(Severity.ERROR, null, "Missing settings.gradle.kts.")
        if (!has("build.gradle.kts", "build.gradle")) add(Severity.ERROR, null, "Missing root build.gradle.kts.")
        if (!has("app/build.gradle.kts", "app/build.gradle")) add(Severity.ERROR, null, "Missing app/build.gradle.kts.")
        if (!has("gradle.properties")) add(Severity.WARNING, null, "Missing gradle.properties (android.useAndroidX=true is required).")
        val manifestPath = files.firstOrNull { it.endsWith("src/main/AndroidManifest.xml") } ?: run { add(Severity.ERROR, null, "Missing app/src/main/AndroidManifest.xml."); null }
        val appGradle = listOf("app/build.gradle.kts", "app/build.gradle").firstOrNull { it in set }?.let { ws.readTextOrNull(it) }.orEmpty()
        if (appGradle.isNotEmpty() && !appGradle.contains("namespace")) add(Severity.ERROR, "app/build.gradle.kts", "No `namespace` set (required by the Android Gradle Plugin).")

        val sources = files.filter { it.endsWith(".kt") || it.endsWith(".java") }
        val sourceText = sources.associateWith { ws.readTextOrNull(it).orEmpty() }
        val allSource = sourceText.values.joinToString("\n")

        if (manifestPath != null) {
            val manifest = ws.readTextOrNull(manifestPath).orEmpty()
            if (!manifest.contains("<application")) add(Severity.ERROR, manifestPath, "No <application> element.")
            if (!manifest.contains("android.intent.action.MAIN")) add(Severity.WARNING, manifestPath, "No launcher activity (MAIN/LAUNCHER intent filter).")
            val nameRe = Regex("""<(?:activity|service|receiver|provider|application)\b[^>]*?android:name\s*=\s*"([^"]+)"""")
            for (m in nameRe.findAll(manifest)) {
                val cls = m.groupValues[1].substringAfterLast('.')
                if (cls.isNotEmpty() && !Regex("""\b(class|object)\s+$cls\b""").containsMatchIn(allSource)) add(Severity.ERROR, manifestPath, "Declares '${m.groupValues[1]}' but no class named $cls exists in the sources.")
            }
        }

        // Resources
        val defined = HashSet<String>()
        for (f in files.filter { it.contains("/res/") }) {
            val rel = f.substringAfter("/res/")
            val folder = rel.substringBefore('/')
            val type = folder.substringBefore('-')
            val base = rel.substringAfterLast('/').substringBeforeLast('.')
            if (type == "values") {
                val text = ws.readTextOrNull(f) ?: continue
                for (m in Regex("""<(string|color|style|dimen|array|string-array|integer-array|integer|bool|plurals|attr)\s[^>]*?name\s*=\s*"([^"]+)"""").findAll(text)) {
                    val t = when (m.groupValues[1]) { "string-array", "integer-array" -> "array"; else -> m.groupValues[1] }
                    defined.add("$t/${m.groupValues[2].replace('.', '_')}")
                }
            } else defined.add("$type/${base.replace('.', '_')}")
        }
        val resTypes = "string|color|drawable|mipmap|style|dimen|layout|xml|raw|font|array|integer|bool|plurals"
        val xmlRef = Regex("""(?<![\w:])@($resTypes)/([A-Za-z0-9_.]+)""")
        val codeRef = Regex("""\bR\.($resTypes)\.([A-Za-z0-9_]+)""")
        fun checkRef(path: String, type: String, name: String) {
            if ("$type/${name.replace('.', '_')}" !in defined) add(Severity.ERROR, path, "Uses resource $type/$name but it is not defined in res/.")
        }
        for (f in files.filter { it.endsWith("AndroidManifest.xml") || (it.contains("/res/") && it.endsWith(".xml")) }) {
            val text = ws.readTextOrNull(f) ?: continue
            for (m in xmlRef.findAll(text)) checkRef(f, m.groupValues[1], m.groupValues[2])
        }
        for ((f, text) in sourceText) for (m in codeRef.findAll(text)) checkRef(f, m.groupValues[1], m.groupValues[2])
    }

    private fun norm(s: String) = s.replace('-', '.').replace('_', '.')

    private fun checkCatalog(ws: Workspace, files: List<String>, add: (Severity, String?, String) -> Unit) {
        val gradleFiles = files.filter { it.endsWith(".gradle.kts") }
        val usesCatalog = gradleFiles.any { (ws.readTextOrNull(it) ?: "").contains("libs.") }
        val tomlPath = "gradle/libs.versions.toml"
        if (!usesCatalog) return
        val toml = ws.readTextOrNull(tomlPath)
        if (toml == null) { add(Severity.ERROR, null, "Gradle files use the `libs.` version catalog but $tomlPath does not exist."); return }
        val sections = HashMap<String, MutableSet<String>>()
        var section = ""
        for (line in toml.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("[") && t.endsWith("]")) { section = t.trim('[', ']'); continue }
            val key = Regex("""^([A-Za-z0-9_.\-]+)\s*=""").find(t)?.groupValues?.get(1) ?: continue
            sections.getOrPut(section) { HashSet() }.add(norm(key))
        }
        for (f in gradleFiles) {
            val text = ws.readTextOrNull(f) ?: continue
            for (m in Regex("""\blibs\.([A-Za-z0-9_.]+)""").findAll(text)) {
                var ref = m.groupValues[1]
                val (kind, rest) = when {
                    ref.startsWith("plugins.") -> "plugins" to ref.removePrefix("plugins.")
                    ref.startsWith("versions.") -> "versions" to ref.removePrefix("versions.")
                    ref.startsWith("bundles.") -> "bundles" to ref.removePrefix("bundles.")
                    else -> "libraries" to ref
                }
                val keys = sections[kind].orEmpty()
                // Accessors like libs.androidx.core.ktx.get() or .asProvider(): accept any defined key that is a prefix of the reference.
                val ok = keys.any { rest == it || rest.startsWith("$it.") }
                if (!ok) add(Severity.ERROR, f, "libs.$ref is not defined in [$kind] of $tomlPath.")
            }
        }
    }
}
