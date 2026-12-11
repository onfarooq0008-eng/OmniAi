package app.omniagent.core.tools

import app.omniagent.core.agent.PlanStatus
import app.omniagent.core.agent.PlanStep
import app.omniagent.core.agent.Tool
import app.omniagent.core.agent.ToolContext
import app.omniagent.core.agent.ToolInputException
import app.omniagent.core.agent.ToolMeta
import app.omniagent.core.agent.ToolPolicy
import app.omniagent.core.agent.ToolResult
import app.omniagent.core.agent.ToolRisk
import app.omniagent.core.agent.optBool
import app.omniagent.core.agent.optInt
import app.omniagent.core.agent.optString
import app.omniagent.core.agent.reqString
import app.omniagent.core.agent.toolSpec
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.security.Redactor
import app.omniagent.core.workspace.ChangeKind
import app.omniagent.core.workspace.FileChange
import app.omniagent.core.workspace.ProjectChecker
import app.omniagent.core.workspace.ProjectKind
import app.omniagent.core.workspace.Severity
import app.omniagent.core.workspace.Templates
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

private val ARTIFACT_EXT = setOf("html", "htm", "svg", "md", "json", "css", "js", "png", "jpg", "jpeg", "gif", "webp", "txt", "csv")
private fun artifactsFor(changes: List<FileChange>) = changes.filter { it.kind != ChangeKind.DELETED && it.path.substringAfterLast('.', "").lowercase() in ARTIFACT_EXT }.map { it.path }
private fun fmtChange(c: FileChange) = when (c.kind) {
    ChangeKind.CREATED -> "Created ${c.path} (${c.addedLines} lines)"
    ChangeKind.MODIFIED -> "Updated ${c.path} (+${c.addedLines} -${c.removedLines} lines)"
    ChangeKind.DELETED -> "Deleted ${c.path}"
    ChangeKind.MOVED -> "Moved ${c.fromPath} to ${c.path}"
    ChangeKind.COPIED -> "Copied ${c.fromPath} to ${c.path}"
}

class PlanTool : Tool {
    override val meta = ToolMeta(
        spec = toolSpec("update_plan", "Create or update the visible task plan. Always send the complete list of steps with their current status. Use it at the start of multi-step work and whenever a step starts, finishes or fails.") {
            array(
                "steps", "Ordered plan steps (3-8 recommended).",
                Jx.obj(
                    "type" to "object",
                    "properties" to Jx.obj(
                        "title" to Jx.obj("type" to "string", "description" to "Short step description"),
                        "status" to Jx.obj("type" to "string", "enum" to Jx.arr("pending", "in_progress", "done", "failed")),
                    ),
                    "required" to Jx.arr("title", "status"),
                ),
                required = true,
            )
        },
        title = "Update plan", risk = ToolRisk.READ, group = "planning",
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val arr = args["steps"] as? JsonArray ?: throw ToolInputException("'steps' must be an array")
        if (arr.isEmpty() || arr.size > 20) throw ToolInputException("Provide between 1 and 20 steps")
        val steps = arr.mapIndexed { i, el ->
            val o = el.asObject ?: throw ToolInputException("Step ${i + 1} must be an object")
            val title = o["title"].asString?.trim().orEmpty()
            if (title.isEmpty()) throw ToolInputException("Step ${i + 1} has no title")
            val status = when (o["status"].asString?.lowercase()) {
                "pending" -> PlanStatus.PENDING
                "in_progress" -> PlanStatus.IN_PROGRESS
                "done" -> PlanStatus.DONE
                "failed" -> PlanStatus.FAILED
                else -> throw ToolInputException("Step ${i + 1} has an invalid status")
            }
            PlanStep(title.take(200), status)
        }
        ctx.plan.update(steps)
        return ToolResult.ok("Plan updated: ${steps.count { it.status == PlanStatus.DONE }} of ${steps.size} steps done.")
    }
}

object WorkspaceTools {
    fun all(): List<Tool> = listOf(
        PlanTool(), ListFilesTool(), ReadFileTool(), SearchFilesTool(), WriteFileTool(), EditFileTool(),
        CreateFolderTool(), DeletePathTool(), MovePathTool(), CopyPathTool(), ScaffoldProjectTool(), CheckProjectTool(),
    )
}

class ListFilesTool : Tool {
    override val meta = ToolMeta(
        toolSpec("list_files", "List files and folders in the project. Paths are relative to the project root.") {
            string("path", "Folder to list (default: project root)")
            boolean("recursive", "List all nested files (default false)")
        },
        "List files", ToolRisk.READ, "workspace",
    )

    override fun describe(args: JsonObject) = "List ${args.optString("path")?.ifBlank { null } ?: "project root"}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val entries = ws.list(args.optString("path") ?: "", args.optBool("recursive") ?: false)
        if (entries.isEmpty()) return ToolResult.ok("(empty)", untrusted = ctx.untrustedProjectContent)
        val shown = entries.take(400)
        val text = shown.joinToString("\n") { if (it.isDirectory) "${it.path}/" else "${it.path}  (${it.sizeBytes} bytes)" } +
            if (entries.size > shown.size) "\n... ${entries.size - shown.size} more entries" else ""
        return ToolResult.ok(text, untrusted = ctx.untrustedProjectContent)
    }
}

class ReadFileTool : Tool {
    override val meta = ToolMeta(
        toolSpec("read_file", "Read a text file from the project. Large files are truncated; use start_line/end_line to page.") {
            string("path", "File path relative to the project root", required = true)
            integer("start_line", "First line to return (1-based)")
            integer("end_line", "Last line to return")
        },
        "Read file", ToolRisk.READ, "workspace",
    )

    override fun describe(args: JsonObject) = "Read ${args.optString("path")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val r = ws.readText(args.reqString("path"), args.optInt("start_line"), args.optInt("end_line"))
        if (r.isBinary) return ToolResult.ok("${r.path} is a binary file (${r.totalBytes} bytes); it cannot be shown as text.")
        val header = "File ${r.path}: ${r.totalLines} lines, ${r.totalBytes} bytes. Showing lines ${r.startLine}-${r.endLine}." +
            if (r.truncated) " Output was truncated; request a later line range for the rest." else ""
        return ToolResult.ok("$header\n${r.content}", untrusted = ctx.untrustedProjectContent)
    }
}

class SearchFilesTool : Tool {
    override val meta = ToolMeta(
        toolSpec("search_files", "Search text inside project files (case-insensitive by default).") {
            string("query", "Text or regular expression", required = true)
            boolean("regex", "Treat query as a regular expression")
            boolean("case_sensitive", "Case-sensitive search")
            string("path", "Folder to search in")
            string("glob", "File name pattern such as *.kt")
            integer("max_results", "Maximum matches (default 50)")
        },
        "Search files", ToolRisk.READ, "workspace",
    )

    override fun describe(args: JsonObject) = "Search for \"${args.optString("query")}\""

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val hits = ws.search(
            args.reqString("query"), args.optBool("regex") ?: false, args.optBool("case_sensitive") ?: false,
            args.optString("path") ?: "", args.optString("glob"), (args.optInt("max_results") ?: 50).coerceIn(1, 200),
        )
        if (hits.isEmpty()) return ToolResult.ok("No matches.")
        return ToolResult.ok(hits.joinToString("\n") { "${it.path}:${it.line}: ${it.text}" }, untrusted = ctx.untrustedProjectContent)
    }
}

class WriteFileTool : Tool {
    override val meta = ToolMeta(
        toolSpec("write_file", "Create a file or completely replace its content. Parent folders are created automatically. Provide the full file content.") {
            string("path", "File path relative to the project root", required = true)
            string("content", "Complete file content", required = true)
        },
        "Write file", ToolRisk.WORKSPACE_WRITE, "workspace",
    )

    override fun describe(args: JsonObject) = "Write ${args.optString("path")} (${args.optString("content")?.length ?: 0} characters)"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val content = args.reqString("content")
        if (Redactor.containsSecret(content)) {
            return ToolResult.error("The content appears to contain a secret (API key or token). Secrets must never be written into project files. Use a placeholder and tell the user where to configure the real value.")
        }
        val change = ws.writeText(args.reqString("path"), content)
        return ToolResult.ok(fmtChange(change), listOf(change), artifacts = artifactsFor(listOf(change)))
    }
}

class EditFileTool : Tool {
    override val meta = ToolMeta(
        toolSpec("edit_file", "Replace exact text in an existing file. old_text must match the file exactly and be unique (or set replace_all).") {
            string("path", "File path", required = true)
            string("old_text", "Exact text to find", required = true)
            string("new_text", "Replacement text (may be empty to delete)", required = true)
            boolean("replace_all", "Replace every occurrence")
        },
        "Edit file", ToolRisk.WORKSPACE_WRITE, "workspace",
    )

    override fun describe(args: JsonObject) = "Edit ${args.optString("path")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val newText = args.reqString("new_text")
        if (Redactor.containsSecret(newText)) return ToolResult.error("The replacement text appears to contain a secret. Secrets must never be written into project files.")
        val change = ws.editText(args.reqString("path"), args.reqString("old_text"), newText, args.optBool("replace_all") ?: false)
        return ToolResult.ok(fmtChange(change), listOf(change), artifacts = artifactsFor(listOf(change)))
    }
}

class CreateFolderTool : Tool {
    override val meta = ToolMeta(
        toolSpec("create_folder", "Create a folder (and parents).") { string("path", "Folder path", required = true) },
        "Create folder", ToolRisk.WORKSPACE_WRITE, "workspace",
    )

    override fun describe(args: JsonObject) = "Create folder ${args.optString("path")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val c = ctx.requireWorkspace().createFolder(args.reqString("path"))
        return ToolResult.ok("Folder ${c.path} is ready.", listOf(c))
    }
}

class DeletePathTool : Tool {
    override val meta = ToolMeta(
        toolSpec("delete_path", "Delete a file or folder from the project. Earlier text versions stay restorable from file history.") { string("path", "Path to delete", required = true) },
        "Delete", ToolRisk.WORKSPACE_WRITE, "workspace", defaultPolicy = ToolPolicy.ASK, destructive = true,
    )

    override fun describe(args: JsonObject) = "Delete ${args.optString("path")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val changes = ctx.requireWorkspace().delete(args.reqString("path"))
        return ToolResult.ok("Deleted ${changes.size} file(s) at ${args.optString("path")}.", changes)
    }
}

class MovePathTool : Tool {
    override val meta = ToolMeta(
        toolSpec("move_path", "Move or rename a file or folder.") {
            string("from", "Existing path", required = true)
            string("to", "New path", required = true)
        },
        "Move or rename", ToolRisk.WORKSPACE_WRITE, "workspace",
    )

    override fun describe(args: JsonObject) = "Move ${args.optString("from")} to ${args.optString("to")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val c = ctx.requireWorkspace().move(args.reqString("from"), args.reqString("to"))
        return ToolResult.ok(fmtChange(c), listOf(c))
    }
}

class CopyPathTool : Tool {
    override val meta = ToolMeta(
        toolSpec("copy_path", "Copy a file or folder.") {
            string("from", "Existing path", required = true)
            string("to", "Destination path", required = true)
        },
        "Copy", ToolRisk.WORKSPACE_WRITE, "workspace",
    )

    override fun describe(args: JsonObject) = "Copy ${args.optString("from")} to ${args.optString("to")}"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val c = ctx.requireWorkspace().copy(args.reqString("from"), args.reqString("to"))
        return ToolResult.ok(fmtChange(c), listOf(c))
    }
}

class ScaffoldProjectTool : Tool {
    override val meta = ToolMeta(
        toolSpec("scaffold_project", "Write starter files for a project type. Existing files are never overwritten. Templates: ${Templates.ids.joinToString()}.") {
            string("template", "Template id", required = true, enum = Templates.ids)
            string("name", "Project name", required = true)
            string("package_name", "Android application id, e.g. com.example.notes")
        },
        "Create starter files", ToolRisk.WORKSPACE_WRITE, "workspace",
    )

    override fun describe(args: JsonObject) = "Create ${args.optString("template")} starter files"

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val ws = ctx.requireWorkspace()
        val files = Templates.files(args.reqString("template"), args.reqString("name"), args.optString("package_name"))
        val changes = ArrayList<FileChange>()
        val skipped = ArrayList<String>()
        for ((path, content) in files) {
            if (ws.exists(path)) skipped.add(path) else changes.add(ws.writeText(path, content, app.omniagent.core.workspace.ChangeSource.TEMPLATE))
        }
        val text = "Created ${changes.size} files." + if (skipped.isNotEmpty()) " Skipped existing: ${skipped.joinToString()}." else ""
        return ToolResult.ok(text + "\n" + changes.joinToString("\n") { it.path }, changes, artifacts = artifactsFor(changes))
    }
}

class CheckProjectTool : Tool {
    override val meta = ToolMeta(
        toolSpec("check_project", "Run static consistency checks on the project (missing referenced files, undefined Android resources, manifest classes, Gradle catalog aliases, invalid JSON/XML). It does not compile or run anything.") {},
        "Check project", ToolRisk.READ, "workspace",
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val issues = ProjectChecker.check(ctx.requireWorkspace())
        val errors = issues.count { it.severity == Severity.ERROR }
        val head = if (errors == 0) "No errors found." else "$errors error(s) found. Fix them and run check_project again."
        return ToolResult.ok(head + "\n" + issues.joinToString("\n"))
    }
}
