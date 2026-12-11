package app.omniagent.ai.data.repo

import android.content.Context
import android.net.Uri
import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.FileVersionEntity
import app.omniagent.ai.data.db.ProjectEntity
import app.omniagent.ai.data.db.ProjectFileEntity
import app.omniagent.core.workspace.ChangeSource
import app.omniagent.core.workspace.ImportResult
import app.omniagent.core.workspace.ProjectKind
import app.omniagent.core.workspace.Templates
import app.omniagent.core.workspace.VersionSink
import app.omniagent.core.workspace.Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class ProjectRepository(private val context: Context, private val db: AppDatabase) {
    private val root = File(context.filesDir, "projects").also { it.mkdirs() }

    /** One thread keeps history rows in the order the changes happened. */
    private val sinkScope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher())
    private val workspaces = ConcurrentHashMap<String, Workspace>()

    fun observeProjects(): Flow<List<ProjectEntity>> = db.projects().observeAll()
    fun observeProject(id: String): Flow<ProjectEntity?> = db.projects().observe(id)
    fun observeVersions(projectId: String, path: String) = db.projects().observeVersions(projectId, path)
    fun observeArtifacts(projectId: String) = db.projects().observeArtifacts(projectId)
    fun observeFileIndex(projectId: String) = db.projects().observeFiles(projectId)
    suspend fun project(id: String): ProjectEntity? = db.projects().get(id)

    fun projectDir(id: String) = File(root, id)

    /** Workspace for a project. Every text change is recorded in the version history. */
    fun workspace(projectId: String): Workspace = workspaces.getOrPut(projectId) {
        Workspace(File(projectDir(projectId), "files"), versions = object : VersionSink {
            override fun onTextChanged(path: String, oldContent: String?, newContent: String, source: ChangeSource) {
                val now = System.currentTimeMillis()
                sinkScope.launch {
                    db.projects().insertVersion(FileVersionEntity(projectId = projectId, path = path, content = oldContent, source = source.name, createdAt = now))
                    db.projects().trimVersions(projectId, path, 60)
                    db.projects().upsertFile(ProjectFileEntity(projectId, path, newContent.toByteArray().size.toLong(), source.name, now))
                    db.projects().touch(projectId, now)
                }
            }

            override fun onDeleted(path: String, oldContent: String?, source: ChangeSource) {
                val now = System.currentTimeMillis()
                sinkScope.launch {
                    if (oldContent != null) db.projects().insertVersion(FileVersionEntity(projectId = projectId, path = path, content = oldContent, source = source.name, label = "deleted", createdAt = now))
                    db.projects().deleteFile(projectId, path)
                    db.projects().touch(projectId, now)
                }
            }

            override fun onMoved(from: String, to: String) {
                sinkScope.launch {
                    db.projects().moveVersions(projectId, from, to)
                    db.projects().deleteFile(projectId, from)
                    db.projects().upsertFile(ProjectFileEntity(projectId, to, 0, ChangeSource.USER.name, System.currentTimeMillis()))
                }
            }
        })
    }

    suspend fun create(name: String, kind: ProjectKind, description: String = "", useTemplate: Boolean = true, packageName: String? = null): ProjectEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val p = ProjectEntity(UUID.randomUUID().toString(), name.trim().ifBlank { "Untitled project" }, description, kind.name, createdAt = now, updatedAt = now)
        db.projects().upsert(p)
        val ws = workspace(p.id)
        if (useTemplate) {
            Templates.forKind(kind)?.let { t ->
                Templates.files(t, p.name, packageName).forEach { (path, content) -> ws.writeText(path, content, ChangeSource.TEMPLATE) }
            }
        }
        p
    }

    suspend fun update(p: ProjectEntity) = db.projects().upsert(p.copy(updatedAt = System.currentTimeMillis()))

    suspend fun linkGithub(projectId: String, repo: String?, branch: String?) {
        val p = db.projects().get(projectId) ?: return
        db.projects().upsert(p.copy(githubRepo = repo, githubBranch = branch, updatedAt = System.currentTimeMillis()))
    }

    suspend fun markImported(projectId: String) {
        val p = db.projects().get(projectId) ?: return
        if (!p.importedContent) db.projects().upsert(p.copy(importedContent = true))
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        workspaces.remove(id)
        db.projects().deleteVersions(id)
        db.projects().deleteFiles(id)
        db.projects().deleteArtifacts(id)
        db.projects().delete(id)
        projectDir(id).deleteRecursively()
    }

    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        workspaces.clear()
        db.projects().all().forEach { delete(it.id) }
        root.deleteRecursively(); root.mkdirs()
    }

    suspend fun importZip(projectId: String, uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "import-${UUID.randomUUID()}.zip")
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: error("Could not open the selected file")
            val r = workspace(projectId).importZip(tmp)
            markImported(projectId)
            reindex(projectId)
            r
        } finally { tmp.delete() }
    }

    suspend fun exportZip(projectId: String, uri: Uri, rootFolderName: String? = null) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { out -> workspace(projectId).exportZip(out, rootFolderName) } ?: error("Could not write to the selected location")
    }

    /** Copies text/binary files chosen through the system picker (which includes Google Drive's document provider) into the project. */
    suspend fun importFiles(projectId: String, uris: List<Uri>, intoDir: String = ""): Int = withContext(Dispatchers.IO) {
        val ws = workspace(projectId)
        var n = 0
        for (u in uris) {
            val name = queryName(u) ?: "imported-${n + 1}"
            val bytes = context.contentResolver.openInputStream(u)?.use { it.readBytes() } ?: continue
            ws.writeBytes(listOf(intoDir.trim('/'), name).filter { it.isNotEmpty() }.joinToString("/"), bytes, ChangeSource.IMPORT)
            n++
        }
        if (n > 0) markImported(projectId)
        reindex(projectId)
        n
    }

    private fun queryName(uri: Uri): String? = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.replace(Regex("[\\\\/:*?\"<>|]"), "_") else null
    }

    suspend fun reindex(projectId: String) = withContext(Dispatchers.IO) {
        val ws = workspace(projectId)
        db.projects().deleteFiles(projectId)
        val now = System.currentTimeMillis()
        ws.allFiles().forEach { db.projects().upsertFile(ProjectFileEntity(projectId, it.path, it.sizeBytes, ChangeSource.IMPORT.name, it.modifiedAt.takeIf { m -> m > 0 } ?: now)) }
        db.projects().touch(projectId, now)
    }

    suspend fun restoreVersion(projectId: String, versionId: Long): Boolean = withContext(Dispatchers.IO) {
        val v = db.projects().version(versionId) ?: return@withContext false
        val content = v.content ?: return@withContext false
        workspace(projectId).writeText(v.path, content, ChangeSource.RESTORE)
        true
    }

    suspend fun addArtifact(projectId: String, conversationId: String?, path: String) {
        if (db.projects().artifactCount(projectId, path) > 0) return
        val ext = path.substringAfterLast('.', "").lowercase()
        val kind = when (ext) { "html", "htm" -> "html"; "md", "markdown" -> "markdown"; "svg" -> "svg"; "png", "jpg", "jpeg", "webp", "gif" -> "image"; else -> "code" }
        db.projects().insertArtifact(app.omniagent.ai.data.db.ArtifactEntity(projectId = projectId, conversationId = conversationId, path = path, title = path.substringAfterLast('/'), kind = kind, createdAt = System.currentTimeMillis()))
    }
}
