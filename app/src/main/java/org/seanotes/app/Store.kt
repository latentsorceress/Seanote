package org.seanotes.app

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

data class Note(val id: String, val text: String, val modified: Long) {
    /** Folder path relative to the sync root, "" for top level. */
    val folder: String get() = id.substringBeforeLast('/', "")
    val title: String get() = text.lineSequence().map { it.trim().trimStart('#').trim() }.firstOrNull { it.isNotEmpty() } ?: "Untitled"
    val preview: String get() = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.drop(1).take(2).joinToString(" ")
}

fun sha1(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** Notes are plain Markdown files in app-private storage; ids are paths relative to the sync root ("a/b/note.md"). */
class NoteStore(ctx: Context, wsId: String) {
    private val dir = File(ctx.filesDir, "ws/${wsId.ifEmpty { "_none" }}/notes").apply { mkdirs() }
    private fun file(id: String) = File(dir, id)

    fun ids(): List<String> = dir.walkTopDown()
        .onEnter { d -> d == dir || !d.name.startsWith(".") }
        .filter { it.isFile && it.name.endsWith(".md") && !it.name.startsWith(".") }
        .map { it.relativeTo(dir).path }.toList()
    fun list(): List<Note> = ids().mapNotNull { get(it) }.sortedByDescending { it.modified }
    fun get(id: String): Note? = file(id).takeIf { it.isFile }?.let { Note(id, it.readText(), it.lastModified()) }
    fun read(id: String): String? = file(id).takeIf { it.isFile }?.readText()
    fun write(id: String, text: String, modified: Long? = null) {
        require(!id.split('/').any { it == ".." || it.isEmpty() }) { "bad path $id" }
        val f = file(id); f.parentFile?.mkdirs(); f.writeText(text)
        if (modified != null) f.setLastModified(modified)
    }
    fun delete(id: String) {
        file(id).delete()
        var p = file(id).parentFile
        while (p != null && p != dir && p.isDirectory && p.list().isNullOrEmpty()) { p.delete(); p = p.parentFile }
    }
    fun exists(id: String) = file(id).exists()

    private fun slug(text: String) = text.lineSequence().map { it.trim().trimStart('#').trim() }.firstOrNull { it.isNotEmpty() }
        ?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "")?.trim()?.take(48)?.trim('.', ' ').orEmpty().ifEmpty { "Note" }

    private fun unique(folder: String, base: String): String {
        val prefix = folder.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        var id = "$prefix$base.md"; var n = 2
        while (exists(id)) id = "$prefix$base $n.md".also { n++ }
        return id
    }
    fun newId(text: String, folder: String = ""): String = unique(folder, slug(text))
    /** New id for an existing note moved into [folder], keeping its file name. */
    fun movedId(id: String, folder: String): String = unique(folder, id.substringAfterLast('/').removeSuffix(".md"))
}

@Serializable data class SyncEntry(val hash: String, val rid: String)

/** One synced location: a library (or a folder inside it) with its own local notes and sync state. */
@Serializable data class Workspace(val id: String, val name: String, val repoId: String, val repoName: String, val folder: String = "/") {
    val folderLabel: String get() = if (folder == "/") "whole library" else folder
    /** Whether the user gave it a name; otherwise [name] is the library's. */
    val named: String? get() = name.takeIf { it != repoName }
    /** The name to show: its own, or the library and path, so folders of one library can be told apart. */
    val title: String get() = named ?: defaultTitle(repoName, folder)
    /** [title], plus the library and path if the title doesn't have them. */
    val fullTitle: String get() = if (named != null) "$title · $repoName → $folderLabel" else title

    companion object {
        fun defaultTitle(repoName: String, folder: String): String = folder.trim().trim('/').let { if (it.isEmpty()) repoName else "$repoName/$it" }
    }
}

class Prefs(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    init { migrateLegacy() }

    var server: String get() = sp.getString("server", "")!!; set(v) = sp.edit().putString("server", v).apply()
    var user: String get() = sp.getString("user", "")!!; set(v) = sp.edit().putString("user", v).apply()
    var token: String get() = sp.getString("token", "")!!; set(v) = sp.edit().putString("token", v).apply()

    var workspaces: List<Workspace>
        get() = runCatching { json.decodeFromString<List<Workspace>>(sp.getString("workspaces", "[]")!!) }.getOrDefault(emptyList())
        set(v) = sp.edit().putString("workspaces", json.encodeToString(v)).apply()
    var activeId: String get() = sp.getString("activeId", "")!!; set(v) = sp.edit().putString("activeId", v).apply()
    val active: Workspace? get() = workspaces.let { l -> l.firstOrNull { it.id == activeId } ?: l.firstOrNull() }
    // convenience accessors for the active location
    val repoId: String get() = active?.repoId.orEmpty()
    val folder: String get() = active?.folder ?: "/"
    var lastSync: Long get() = sp.getLong("lastSync", 0); set(v) = sp.edit().putLong("lastSync", v).apply()
    /** "system" | "light" | "dark" */
    var themeMode: String get() = sp.getString("themeMode", "system")!!; set(v) = sp.edit().putString("themeMode", v).apply()
    var pureBlack: Boolean get() = sp.getBoolean("pureBlack", false); set(v) = sp.edit().putBoolean("pureBlack", v).apply()
    var dynamicColor: Boolean get() = sp.getBoolean("dynamicColor", true); set(v) = sp.edit().putBoolean("dynamicColor", v).apply()
    /** "modified" | "title" | "size" */
    var sortKey: String get() = sp.getString("sortKey", "modified")!!; set(v) = sp.edit().putString("sortKey", v).apply()
    var sortAsc: Boolean get() = sp.getBoolean("sortAsc", false); set(v) = sp.edit().putBoolean("sortAsc", v).apply()
    var lastShareWs: String get() = sp.getString("lastShareWs", "")!!; set(v) = sp.edit().putString("lastShareWs", v).apply()
    fun lastShareFolder(wsId: String): String = sp.getString("shareFolder_$wsId", "")!!
    fun setLastShareFolder(wsId: String, f: String) { sp.edit().putString("shareFolder_$wsId", f).apply() }
    var lineNumbers: Boolean get() = sp.getBoolean("lineNumbers", false); set(v) = sp.edit().putBoolean("lineNumbers", v).apply()
    var wordWrap: Boolean get() = sp.getBoolean("wordWrap", true); set(v) = sp.edit().putBoolean("wordWrap", v).apply()
    val configured get() = token.isNotEmpty() && active != null

    private fun stateFile(wsId: String) = File(ctx.filesDir, "ws/$wsId/sync_state.json")
    fun loadState(wsId: String): MutableMap<String, SyncEntry> = runCatching {
        json.decodeFromString<Map<String, SyncEntry>>(stateFile(wsId).readText()).toMutableMap()
    }.getOrDefault(mutableMapOf())
    fun saveState(wsId: String, m: Map<String, SyncEntry>) { stateFile(wsId).apply { parentFile?.mkdirs() }.writeText(json.encodeToString(m)) }
    fun clearState(wsId: String) { stateFile(wsId).delete() }
    /** Attachment paths waiting to be removed from the server on the next sync (so deleting works offline too). */
    private fun pendingFile(wsId: String) = File(ctx.filesDir, "ws/$wsId/pending_attachment_deletes.json")
    fun loadPending(wsId: String): List<String> = runCatching { json.decodeFromString<List<String>>(pendingFile(wsId).readText()) }.getOrDefault(emptyList())
    fun savePending(wsId: String, l: List<String>) {
        if (l.isEmpty()) { pendingFile(wsId).delete(); return }
        pendingFile(wsId).apply { parentFile?.mkdirs() }.writeText(json.encodeToString(l))
    }
    fun deleteWorkspaceData(wsId: String) { File(ctx.filesDir, "ws/$wsId").deleteRecursively() }

    /** Older versions had a single library/folder and kept notes in filesDir/notes; turn that into the first workspace. */
    private fun migrateLegacy() {
        if (sp.contains("workspaces")) return
        val rid = sp.getString("repoId", "").orEmpty()
        if (rid.isEmpty()) { sp.edit().putString("workspaces", "[]").apply(); return }
        val name = sp.getString("repoName", "").orEmpty()
        val w = Workspace("main", name.ifEmpty { "Notes" }, rid, name, sp.getString("folder", "/") ?: "/")
        File(ctx.filesDir, "ws/main").mkdirs()
        File(ctx.filesDir, "notes").takeIf { it.exists() }?.renameTo(File(ctx.filesDir, "ws/main/notes"))
        File(ctx.filesDir, "sync_state.json").takeIf { it.exists() }?.renameTo(stateFile("main"))
        sp.edit().putString("workspaces", json.encodeToString(listOf(w))).putString("activeId", "main").apply()
    }
}
