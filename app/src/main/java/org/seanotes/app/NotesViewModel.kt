package org.seanotes.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class Screen { List, Editor, Settings, Attachments }

/** A file in the location's attachments folder, with the notes that link to it. */
data class AttItem(val name: String, val size: Long, val mtime: Long, val usedBy: List<String>)

val SORT_KEYS = listOf("modified" to "Date modified", "title" to "Title", "size" to "Size")
/** Direction a key starts in when first chosen: newest / largest first, titles A→Z. */
fun defaultAsc(key: String) = key == "title"
fun sortDirectionLabel(key: String, asc: Boolean) = when (key) {
    "modified" -> if (asc) "Oldest first" else "Newest first"
    "size" -> if (asc) "Smallest first" else "Largest first"
    else -> if (asc) "A → Z" else "Z → A"
}

private val chunkRe = Regex("\\d+|\\D+")
/** Case-insensitive, number-aware ("Note 2" sorts before "Note 10"). */
fun naturalCompare(a: String, b: String): Int {
    val x = chunkRe.findAll(a).map { it.value }.toList(); val y = chunkRe.findAll(b).map { it.value }.toList()
    for (i in 0 until minOf(x.size, y.size)) {
        val p = x[i]; val q = y[i]
        val c = if (p[0].isDigit() && q[0].isDigit()) {
            val pn = p.trimStart('0'); val qn = q.trimStart('0')
            if (pn.length != qn.length) pn.length - qn.length else pn.compareTo(qn)
        } else p.compareTo(q, ignoreCase = true)
        if (c != 0) return c
    }
    return x.size - y.size
}

fun noteComparator(key: String, asc: Boolean): Comparator<Note> {
    val base: Comparator<Note> = when (key) {
        "title" -> Comparator { a, b -> naturalCompare(a.title, b.title) }
        "size" -> compareBy { it.text.length }
        else -> compareBy { it.modified }
    }
    val dir = if (asc) base else base.reversed()
    return dir.thenComparing { a, b -> naturalCompare(a.title, b.title) }.thenComparing { a, b -> a.id.compareTo(b.id) }
}

data class UiState(
    val screen: Screen = Screen.List,
    val notes: List<Note> = emptyList(),
    val query: String = "",
    val folder: String = "",
    val attachments: List<AttItem>? = null,       // null = loading
    val attSelected: Set<String> = emptySet(),
    val attUnusedOnly: Boolean = false,
    val attBusy: Boolean = false,
    val attError: String? = null,
    val sortKey: String = "modified",
    val sortAsc: Boolean = false,
    val workspaces: List<Workspace> = emptyList(),
    val activeId: String = "",
    val selected: Set<String> = emptySet(),          // multi-select in the list: notes…
    val selectedFolders: Set<String> = emptySet(),   // …and folders (full paths)
    val lineNumbers: Boolean = false,
    val themeMode: String = "system",
    val pureBlack: Boolean = false,
    val dynamicColor: Boolean = true,
    val wordWrap: Boolean = true,
    val uploading: Boolean = false,
    val toast: String? = null,
    val session: Int = 0,          // bumps whenever a different note is opened, so the editor resets its state
    val startEdit: Boolean = false, // open straight into the editor (e.g. a note just created from a link)
    val trail: List<String> = emptyList(),   // notes we followed links from, for Back   // folder currently shown in the list ("" = root)
    val editingId: String? = null,
    val editText: String = "",
    val syncing: Boolean = false,
    val status: String = "",
    // settings / login
    val repos: List<Repo> = emptyList(),
    val extraFolders: Set<String> = emptySet(),
    val busy: Boolean = false,
    val loginError: String = "",
)

class NotesViewModel(app: Application) : AndroidViewModel(app) {
    private var store = NoteStore(app, Prefs(app).active?.id.orEmpty())
    val prefs = Prefs(app)
    val ui = MutableStateFlow(UiState(screen = if (prefs.configured) Screen.List else Screen.Settings, lineNumbers = prefs.lineNumbers, wordWrap = prefs.wordWrap,
        themeMode = prefs.themeMode, pureBlack = prefs.pureBlack, dynamicColor = prefs.dynamicColor,
        workspaces = prefs.workspaces, activeId = prefs.active?.id.orEmpty(),
        sortKey = prefs.sortKey, sortAsc = prefs.sortAsc))
    private var saveJob: Job? = null
    // Must be declared before the init block below: init calls sync(), which uses it.
    private val syncingIds = mutableSetOf<String>()

    init { refresh(); if (prefs.configured) sync() }

    /** Pick up notes written while the app was in the background (e.g. saved from the share sheet). */
    fun reload() = refresh()

    private fun refresh() = ui.update { s -> val notes = store.list(); s.copy(notes = notes, selected = s.selected.intersect(notes.map { it.id }.toSet())) }
    fun setQuery(q: String) = ui.update { it.copy(query = q) }

    /** Search looks everywhere; otherwise only the notes directly in the current folder. */
    fun visibleNotes(s: UiState) =
        (if (s.query.isNotBlank()) s.notes.filter { it.text.contains(s.query, ignoreCase = true) || it.id.contains(s.query, ignoreCase = true) }
        else s.notes.filter { it.folder == s.folder }).sortedWith(noteComparator(s.sortKey, s.sortAsc))

    /** Choosing the current key again reverses it; choosing another starts in that key's natural direction. */
    fun setSort(key: String) {
        val asc = if (key == ui.value.sortKey) !ui.value.sortAsc else defaultAsc(key)
        prefs.sortKey = key; prefs.sortAsc = asc
        ui.update { it.copy(sortKey = key, sortAsc = asc) }
    }

    /** Immediate subfolders of the current folder, with how many notes they contain. */
    fun subfolders(s: UiState): List<Pair<String, Int>> {
        if (s.query.isNotBlank()) return emptyList()
        val prefix = if (s.folder.isEmpty()) "" else s.folder + "/"
        val groups = s.notes.filter { it.id.startsWith(prefix) && it.folder != s.folder }
            .groupBy { it.id.removePrefix(prefix).substringBefore('/') }
        val found = groups.mapValues { it.value.size }.toMutableMap()
        val latest = groups.mapValues { g -> g.value.maxOf { it.modified } }
        s.extraFolders.filter { it.startsWith(prefix) && it != s.folder }.forEach { found.putIfAbsent(it.removePrefix(prefix).substringBefore('/'), 0) }
        // Folders follow the sort too: by title → name; by date → their most recently edited note; otherwise name A→Z.
        val byName = Comparator<Map.Entry<String, Int>> { a, b -> naturalCompare(a.key, b.key) }
        val cmp = when (s.sortKey) {
            "title" -> if (s.sortAsc) byName else byName.reversed()
            "modified" -> compareBy<Map.Entry<String, Int>> { latest[it.key] ?: 0L }.let { if (s.sortAsc) it else it.reversed() }.thenComparing(byName)
            else -> byName
        }
        return found.entries.sortedWith(cmp).map { it.key to it.value }
    }

    fun openFolder(name: String) = ui.update { it.copy(folder = if (it.folder.isEmpty()) name else it.folder + "/" + name, query = "", selected = emptySet(), selectedFolders = emptySet()) }
    fun folderUp() = ui.update { it.copy(folder = it.folder.substringBeforeLast('/', ""), selected = emptySet(), selectedFolders = emptySet()) }

    // ---- folder browser (talks to the server directly) ----
    suspend fun listRemoteFolders(repoId: String, path: String): Result<List<String>?> = withContext(Dispatchers.IO) {
        runCatching {
            SeafileApi(prefs.server, prefs.token).listFolders(repoId, path)
                ?.map { it.name }?.filter { !it.startsWith(".") }?.sortedBy { it.lowercase() }
        }
    }

    suspend fun createRemoteFolder(repoId: String, path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { SeafileApi(prefs.server, prefs.token).mkdir(repoId, path) }
    }

    fun toggleSelect(id: String) = ui.update { it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id) }
    fun toggleSelectFolder(name: String) {
        val full = if (ui.value.folder.isEmpty()) name else ui.value.folder + "/" + name
        ui.update { it.copy(selectedFolders = if (full in it.selectedFolders) it.selectedFolders - full else it.selectedFolders + full) }
    }
    fun selectAll() = ui.update { s ->
        s.copy(
            selected = s.selected + visibleNotes(s).map { it.id },
            selectedFolders = s.selectedFolders + subfolders(s).map { (n, _) -> if (s.folder.isEmpty()) n else s.folder + "/" + n },
        )
    }
    fun clearSelection() = ui.update { it.copy(selected = emptySet(), selectedFolders = emptySet()) }

    /** Every note affected by the selection: the selected notes plus everything inside selected folders. */
    private fun affected(s: UiState): Set<String> =
        (s.selected + s.notes.filter { n -> s.selectedFolders.any { n.id.startsWith("$it/") } }.map { it.id }).toSet()
    fun selectionNoteCount(s: UiState) = affected(s).size

    fun deleteSelected(alsoAttachments: Boolean = false) {
        val s = ui.value; val ids = affected(s); val folders = s.selectedFolders
        if (ids.isEmpty() && folders.isEmpty()) return
        val doomed = if (alsoAttachments) selectionAttachmentCandidates(s) else emptySet()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ids.forEach { store.delete(it) } }
            queueAttachmentDeletes(doomed)
            ui.update {
                it.copy(
                    selected = emptySet(), selectedFolders = emptySet(),
                    extraFolders = it.extraFolders.filterNot { e -> folders.any { f -> e == f || e.startsWith("$f/") } }.toSet(),
                    status = "Deleted ${ids.size} note${if (ids.size == 1) "" else "s"}",
                )
            }
            refresh(); sync()
        }
    }

    /** Move selected notes (and whole folders, keeping their structure) into [rawTarget]. */
    fun moveSelected(rawTarget: String) {
        val target = rawTarget.trim().trim('/')
        val s = ui.value
        if (s.selectedFolders.any { target == it || target.startsWith("$it/") }) {
            ui.update { it.copy(status = "Can't move a folder into itself") }; return
        }
        viewModelScope.launch {
            val moved = withContext(Dispatchers.IO) {
                var n = 0
                fun mv(id: String, destFolder: String) {
                    if (id.substringBeforeLast('/', "") == destFolder) return   // already there
                    val note = store.get(id) ?: return
                    val dest = store.movedId(id, destFolder)
                    store.write(dest, note.text, note.modified); store.delete(id); n++
                }
                s.selected.forEach { mv(it, target) }
                for (f in s.selectedFolders) {
                    val name = f.substringAfterLast('/')
                    store.ids().filter { it.startsWith("$f/") }.forEach { id ->
                        val rest = id.removePrefix("$f/").substringBeforeLast('/', "")
                        mv(id, listOf(target, name, rest).filter { it.isNotEmpty() }.joinToString("/"))
                    }
                }
                n
            }
            ui.update { it.copy(selected = emptySet(), selectedFolders = emptySet(), status = "Moved $moved note${if (moved == 1) "" else "s"}") }
            refresh(); sync()
        }
    }
    fun createFolder(raw: String) {
        val name = raw.trim().trim('/').replace(Regex("[\\\\:*?\"<>|]"), "").trim()
        if (name.isEmpty() || name.split('/').any { it.startsWith(".") }) return
        val full = if (ui.value.folder.isEmpty()) name else ui.value.folder + "/" + name
        // empty folders only exist on screen until a note is saved in them
        ui.update { it.copy(folder = full, extraFolders = it.extraFolders + full) }
    }

    fun sync() {
        val ws = prefs.active ?: return
        if (!prefs.configured || ws.id in syncingIds) return
        syncingIds += ws.id
        ui.update { it.copy(syncing = true) }
        viewModelScope.launch {
            val r = SyncEngine.run(getApplication(), ws)
            syncingIds -= ws.id
            // the user may have switched location while this was running; only touch the screen if it's still the same one
            if (ws.id == ui.value.activeId) { refresh(); ui.update { it.copy(syncing = false, status = r.summary()) } }
        }
    }

    // ---- locations (workspaces) ----
    fun switchTo(id: String) {
        if (id == ui.value.activeId || prefs.workspaces.none { it.id == id }) return
        prefs.activeId = id
        store = NoteStore(getApplication(), id)
        ui.update {
            it.copy(screen = Screen.List, activeId = id, folder = "", query = "", selected = emptySet(), selectedFolders = emptySet(),
                extraFolders = emptySet(), notes = emptyList(), status = "", syncing = false)
        }
        refresh(); sync()
    }

    private fun normFolder(f: String) = "/" + f.trim().trim('/')

    fun addLocation(name: String, repo: Repo, folder: String) {
        val ws = Workspace(java.util.UUID.randomUUID().toString().take(8), name.trim().ifEmpty { repo.name }, repo.id, repo.name, normFolder(folder))
        prefs.workspaces = prefs.workspaces + ws
        ui.update { it.copy(workspaces = prefs.workspaces) }
        SyncEngine.schedule(getApplication()); Shortcuts.publish(getApplication())
        switchTo(ws.id)
    }

    fun editLocation(id: String, name: String, repo: Repo, folder: String) {
        val old = prefs.workspaces.firstOrNull { it.id == id } ?: return
        val nw = old.copy(name = name.trim().ifEmpty { repo.name }, repoId = repo.id, repoName = repo.name, folder = normFolder(folder))
        if (old.repoId != nw.repoId || old.folder != nw.folder) prefs.clearState(id)   // new place = fresh start
        prefs.workspaces = prefs.workspaces.map { if (it.id == id) nw else it }
        ui.update { it.copy(workspaces = prefs.workspaces) }
        Shortcuts.publish(getApplication())
        if (id == ui.value.activeId) sync()
    }

    /** Removes the location and its local copy from this phone only; nothing is deleted on the server. */
    fun removeLocation(id: String) {
        prefs.deleteWorkspaceData(id)
        prefs.workspaces = prefs.workspaces.filter { it.id != id }
        ui.update { it.copy(workspaces = prefs.workspaces) }
        if (ui.value.activeId == id) {
            val next = prefs.workspaces.firstOrNull()
            ui.update { it.copy(activeId = "") }
            if (next != null) switchTo(next.id)
            else { prefs.activeId = ""; store = NoteStore(getApplication(), ""); ui.update { it.copy(notes = emptyList(), screen = Screen.Settings) } }
        }
        SyncEngine.schedule(getApplication()); Shortcuts.publish(getApplication())
    }

    // ---- editor ----
    fun newNote() = ui.update { it.copy(screen = Screen.Editor, editingId = null, editText = "", session = it.session + 1, startEdit = true, trail = emptyList()) }
    fun open(n: Note) = ui.update { it.copy(screen = Screen.Editor, editingId = n.id, editText = n.text, session = it.session + 1, startEdit = false, trail = emptyList()) }

    /** Follow [text](path.md) or [[Wiki link]] from the current note; missing targets are created. */
    fun followLink(target: String, wiki: Boolean) {
        if (target.startsWith("#")) return
        if (!wiki && isFileLink(target)) { openAttachment(target); return }
        saveJob?.cancel()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { persist() }
            val cur = ui.value.editingId
            val folder = cur?.substringBeforeLast('/', "") ?: ui.value.folder
            val (id, created) = withContext(Dispatchers.IO) { resolveNote(target, wiki, folder) } ?: return@launch
            val text = withContext(Dispatchers.IO) { store.read(id).orEmpty() }
            refresh()
            ui.update { it.copy(screen = Screen.Editor, editingId = id, editText = text, session = it.session + 1, startEdit = created, trail = if (cur != null) it.trail + cur else it.trail) }
        }
    }

    // ---- attachments tied to notes ----
    /** Attachments used by the given notes and by no other note: safe to remove along with them. */
    private fun attachmentCandidates(notes: List<Note>, ids: Set<String>): Set<String> {
        val doomed = notes.filter { it.id in ids }.flatMapTo(mutableSetOf()) { attachmentRefs(it.id, it.text) }
        if (doomed.isEmpty()) return doomed
        val kept = notes.filter { it.id !in ids }.flatMapTo(mutableSetOf()) { attachmentRefs(it.id, it.text) }
        return doomed - kept
    }
    fun currentNoteAttachmentCandidates(s: UiState): Set<String> {
        val id = s.editingId ?: return emptySet()
        return attachmentCandidates(s.notes.map { if (it.id == id) it.copy(text = s.editText) else it }, setOf(id))
    }
    fun selectionAttachmentCandidates(s: UiState): Set<String> = attachmentCandidates(s.notes, affected(s))

    /** Remembered on disk and carried out by the next sync (which re-checks that nothing links to them any more). */
    private fun queueAttachmentDeletes(rels: Set<String>) {
        if (rels.isEmpty()) return
        val id = ui.value.activeId
        prefs.savePending(id, (prefs.loadPending(id) + rels).distinct())
    }

    // ---- attachments manager ----
    fun openAttachments() {
        ui.update { it.copy(screen = Screen.Attachments, attachments = null, attSelected = emptySet(), attError = null) }
        loadAttachments()
    }
    fun closeAttachments() = ui.update { it.copy(screen = Screen.List, attSelected = emptySet()) }
    fun setAttUnusedOnly(v: Boolean) = ui.update { it.copy(attUnusedOnly = v) }
    fun toggleAtt(name: String) = ui.update { it.copy(attSelected = if (name in it.attSelected) it.attSelected - name else it.attSelected + name) }
    fun clearAttSelection() = ui.update { it.copy(attSelected = emptySet()) }
    fun selectUnusedAttachments() = ui.update { s -> s.copy(attSelected = s.attachments.orEmpty().filter { it.usedBy.isEmpty() }.map { it.name }.toSet()) }

    fun loadAttachments() {
        val ws = prefs.active ?: return
        viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    val base = ws.folder.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
                    val files = SeafileApi(prefs.server, prefs.token).listDir(ws.repoId, "$base/attachments")?.filter { it.type == "file" } ?: emptyList()
                    val used = store.list().flatMap { n -> attachmentRefs(n.id, n.text).map { it to n.id } }.groupBy({ it.first }, { it.second })
                    files.map { f -> AttItem(f.name, f.size, f.mtime, used["attachments/${f.name}"].orEmpty().distinct()) }
                        .sortedWith(compareBy<AttItem> { it.usedBy.isNotEmpty() }.thenBy { it.name.lowercase() })   // unused first
                }
                ui.update { it.copy(attachments = items, attError = null, attSelected = it.attSelected.intersect(items.map { i -> i.name }.toSet())) }
            } catch (e: Exception) {
                ui.update { it.copy(attachments = emptyList(), attError = e.message ?: "Couldn't load attachments") }
            }
        }
    }

    fun deleteSelectedAttachments() {
        val ws = prefs.active ?: return
        val names = ui.value.attSelected
        if (names.isEmpty()) return
        ui.update { it.copy(attBusy = true) }
        viewModelScope.launch {
            var failed = 0
            withContext(Dispatchers.IO) {
                val api = SeafileApi(prefs.server, prefs.token)
                val base = ws.folder.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
                for (n in names) {
                    try { api.delete(ws.repoId, "$base/attachments/$n"); cacheDirFor(getApplication(), ws.repoId, "$base/attachments/$n").deleteRecursively() }
                    catch (e: Exception) { failed++ }
                }
            }
            val ok = names.size - failed
            ui.update { it.copy(attBusy = false, attSelected = emptySet(), toast = if (failed == 0) "Deleted $ok file${if (ok == 1) "" else "s"}" else "Deleted $ok, $failed failed") }
            loadAttachments()
        }
    }

    /** Download an attached file (cached) and hand it to whichever app can open it. */
    private fun openAttachment(target: String) {
        val folder = ui.value.editingId?.substringBeforeLast('/', "") ?: ui.value.folder
        val rel = resolveRel(folder, android.net.Uri.decode(target.substringBefore('#').substringBefore('?')))
        if (rel == null) { ui.update { it.copy(toast = "Can't open that link") }; return }
        openAttachmentRel(rel)
    }

    fun openAttachmentRel(rel: String) {
        val ws = prefs.active ?: return
        val name = rel.substringAfterLast('/')
        ui.update { it.copy(toast = "Opening $name…") }
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val file = withContext(Dispatchers.IO) {
                    val base = ws.folder.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
                    val path = "$base/$rel"
                    val dir = cacheDirFor(app, ws.repoId, path).apply { mkdirs() }
                    java.io.File(dir, name).also { f -> if (!f.exists()) SeafileApi(prefs.server, prefs.token).downloadTo(ws.repoId, path, f) }
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
                val view = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                try { app.startActivity(view) }
                catch (e: android.content.ActivityNotFoundException) { ui.update { it.copy(toast = "No app on this phone can open $name") } }
            } catch (e: Exception) {
                ui.update { it.copy(toast = "Couldn't open $name: ${e.message}") }
            }
        }
    }

    private fun resolveNote(target: String, wiki: Boolean, folder: String): Pair<String, Boolean>? {
        val t = android.net.Uri.decode(target.substringBefore('#').trim())
        if (t.isEmpty()) return null
        if (wiki) {
            val name = t.removeSuffix(".md")
            store.list().firstOrNull { it.id.substringAfterLast('/').removeSuffix(".md").equals(name, true) || it.title.equals(name, true) }
                ?.let { return it.id to false }
            val id = store.newId("# $name", folder); store.write(id, "# $name\n\n"); return id to true
        }
        var id = resolveRel(folder, t) ?: return null
        val last = id.substringAfterLast('/')
        if (last.contains('.') && !last.endsWith(".md")) return null   // not a note (pdf, zip, …)
        if (!id.endsWith(".md")) id += ".md"
        if (store.exists(id)) return id to false
        store.write(id, "# ${id.substringAfterLast('/').removeSuffix(".md")}\n\n"); return id to true
    }

    fun edit(text: String) {
        ui.update { it.copy(editText = text) }
        saveJob?.cancel()
        saveJob = viewModelScope.launch { delay(400); persist() }
    }

    // Serialised so a debounced autosave and a save-on-close can never both create a new file for the same note.
    private val persistLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun persist() = persistLock.withLock {
        withContext(Dispatchers.IO) {
            val s = ui.value
            if (s.editText.isBlank()) return@withContext
            val id = s.editingId ?: store.newId(s.editText, s.folder).also { id -> ui.update { it.copy(editingId = id) } }
            store.write(id, s.editText)
        }
    }

    fun moveCurrent(target: String) {
        saveJob?.cancel()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                persist()
                val s = ui.value; val old = s.editingId ?: return@withContext
                if (old.substringBeforeLast('/', "") == target.trim().trim('/')) return@withContext
                val dest = store.movedId(old, target.trim().trim('/'))
                if (dest == old) return@withContext
                store.write(dest, s.editText); store.delete(old)
                ui.update { it.copy(editingId = dest) }
            }
            refresh()
        }
    }

    fun closeEditor() {
        saveJob?.cancel()
        viewModelScope.launch {
            val s = ui.value
            if (s.editText.isBlank()) s.editingId?.let { withContext(Dispatchers.IO) { store.delete(it) } } else persist()
            val back = s.trail.lastOrNull()?.let { id -> withContext(Dispatchers.IO) { store.get(id) } }
            if (back != null) {   // Back after following a link returns to the previous note
                ui.update { it.copy(editingId = back.id, editText = back.text, session = it.session + 1, startEdit = false, trail = it.trail.dropLast(1)) }
                refresh(); return@launch
            }
            ui.update { it.copy(screen = Screen.List, trail = emptyList(), editingId = null, editText = "", folder = it.editingId?.substringBeforeLast('/', "") ?: it.folder) }
            refresh(); sync()
        }
    }

    fun deleteCurrent(alsoAttachments: Boolean = false) {
        saveJob?.cancel()
        val doomed = if (alsoAttachments) currentNoteAttachmentCandidates(ui.value) else emptySet()
        viewModelScope.launch {
            ui.value.editingId?.let { withContext(Dispatchers.IO) { store.delete(it) } }
            queueAttachmentDeletes(doomed)
            ui.update { it.copy(screen = Screen.List, editingId = null, editText = "") }
            refresh(); sync()
        }
    }

    fun setThemeMode(v: String) { prefs.themeMode = v; ui.update { it.copy(themeMode = v) } }
    fun setPureBlack(v: Boolean) { prefs.pureBlack = v; ui.update { it.copy(pureBlack = v) } }
    fun setDynamicColor(v: Boolean) { prefs.dynamicColor = v; ui.update { it.copy(dynamicColor = v) } }
    fun setLineNumbers(v: Boolean) { prefs.lineNumbers = v; ui.update { it.copy(lineNumbers = v) } }
    fun setWordWrap(v: Boolean) { prefs.wordWrap = v; ui.update { it.copy(wordWrap = v) } }
    fun clearToast() = ui.update { it.copy(toast = null) }

    /**
     * Uploads a picked image to `<sync location>/attachments/` and hands back the Markdown to insert,
     * with a path relative to the current note ([depth] = how many folders deep the note is).
     */
    fun uploadImage(uri: android.net.Uri, depth: Int, onDone: (String) -> Unit) {
        if (!prefs.configured) { ui.update { it.copy(toast = "Set up Seafile sync first") }; return }
        val session = ui.value.session
        ui.update { it.copy(uploading = true) }
        viewModelScope.launch {
            try {
                val ws = prefs.active ?: error("No location")
                val (name, md) = withContext(Dispatchers.IO) { Attachments.upload(getApplication(), prefs, ws, uri, depth) }
                if (ui.value.session == session) onDone(md)
                else ui.update { it.copy(toast = "Uploaded $name, but you had left that note") }
            } catch (e: Exception) {
                ui.update { it.copy(toast = "Upload failed: ${e.message}") }
            } finally { ui.update { it.copy(uploading = false) } }
        }
    }

    // ---- settings ----
    fun openSettings() = ui.update { it.copy(screen = Screen.Settings, loginError = "") }
    fun closeSettings() { if (prefs.configured) ui.update { it.copy(screen = Screen.List) } }

    fun login(server: String, user: String, pass: String, otp: String) {
        ui.update { it.copy(busy = true, loginError = "") }
        viewModelScope.launch {
            try {
                val url = server.trim().let { if (it.startsWith("http")) it else "https://$it" }
                val (token, repos) = withContext(Dispatchers.IO) {
                    val t = SeafileApi(url).login(user.trim(), pass, otp)
                    t to SeafileApi(url, t).repos()
                }
                prefs.server = url; prefs.user = user.trim(); prefs.token = token
                ui.update { it.copy(busy = false, repos = repos) }
            } catch (e: Exception) {
                ui.update { it.copy(busy = false, loginError = e.message ?: "Login failed") }
            }
        }
    }

    fun loadRepos() {
        if (prefs.token.isEmpty()) return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { SeafileApi(prefs.server, prefs.token).repos() } }
                .onSuccess { r -> ui.update { it.copy(repos = r) } }
        }
    }

    fun logout() {
        prefs.token = ""   // locations and their notes stay on the phone; sign in again to resume syncing
        SyncEngine.schedule(getApplication())
        ui.update { it.copy(repos = emptyList(), status = "", screen = Screen.Settings) }
    }
}
