package org.seanotes.app

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class SyncResult(val up: Int = 0, val down: Int = 0, val deleted: Int = 0, val conflicts: Int = 0, val errors: List<String> = emptyList(), val attachments: Int = 0) {
    fun summary(): String {
        val parts = buildList {
            if (up > 0) add("$up uploaded"); if (down > 0) add("$down downloaded")
            if (deleted > 0) add("$deleted deleted"); if (conflicts > 0) add("$conflicts conflict(s)")
            if (attachments > 0) add("$attachments attachment${if (attachments == 1) "" else "s"} removed")
        }
        val base = if (parts.isEmpty()) "Up to date" else parts.joinToString(", ")
        return if (errors.isEmpty()) base else "$base · ${errors.size} error(s): ${errors.first()}"
    }
}

/**
 * Two-way sync of the notes folder with a Seafile library folder.
 * Per file we remember the content hash and the Seafile object id as of the last successful sync,
 * so we can tell which side changed. If both changed, the remote copy is kept locally as a
 * "(conflict …)" note and the local version wins on the server — nothing is ever silently lost.
 */
object SyncEngine {
    /** Seafile's object id when present; otherwise modification time + size. */
    private fun sig(e: Dirent) = e.id.ifEmpty { "${e.mtime}:${e.size}" }

    private val lock = Mutex()

    private const val MAX_DEPTH = 8

    /** Sync every location (used by the background worker). */
    suspend fun runAll(ctx: Context): SyncResult {
        var total = SyncResult()
        for (ws in Prefs(ctx).workspaces) {
            val r = run(ctx, ws)
            total = SyncResult(total.up + r.up, total.down + r.down, total.deleted + r.deleted, total.conflicts + r.conflicts,
                total.errors + r.errors.map { "${ws.title}: $it" }, total.attachments + r.attachments)
        }
        return total
    }

    suspend fun run(ctx: Context, ws: Workspace): SyncResult = withContext(Dispatchers.IO) {
        lock.withLock {
            val prefs = Prefs(ctx); val store = NoteStore(ctx, ws.id)
            if (prefs.token.isEmpty()) return@withLock SyncResult(errors = listOf("Not signed in"))
            val api = SeafileApi(prefs.server, prefs.token)
            val repo = ws.repoId
            val base = ws.folder.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }   // "" = library root
            val state = prefs.loadState(ws.id)
            var up = 0; var down = 0; var del = 0; var conf = 0; var attDel = 0; val errors = mutableListOf<String>()
            val knownDirs = mutableSetOf("")   // absolute remote dirs known to exist
            fun abs(rel: String) = base + (if (rel.isEmpty()) "" else "/$rel")
            fun ensureDir(path: String) {
                var cur = ""
                for (seg in path.split('/').filter { it.isNotEmpty() }) {
                    cur += "/$seg"
                    if (knownDirs.add(cur)) api.mkdir(repo, cur)
                }
            }
            val remote = mutableMapOf<String, Dirent>()
            /** One recursive request; keeps only .md files under the sync root, skipping dot-folders. */
            fun load(into: MutableMap<String, Dirent>): Boolean {
                val all = api.listFilesRecursive(repo, base.ifEmpty { "/" }) ?: return false
                for (e in all) {
                    if (!e.name.endsWith(".md")) continue
                    val full = (e.parentDir.trimEnd('/') + "/" + e.name)
                    if (base.isNotEmpty() && !full.startsWith("$base/")) continue
                    val rel = full.removePrefix(base).trimStart('/')
                    val parts = rel.split('/')
                    if (parts.size > MAX_DEPTH + 1 || parts.any { it.startsWith(".") }) continue
                    into[rel] = e
                    var cur = base
                    knownDirs += cur
                    for (seg in parts.dropLast(1)) { cur += "/$seg"; knownDirs += cur }
                }
                return true
            }
            try {
                if (!load(remote)) ensureDir(base)
                val pushed = mutableSetOf<String>()
                val names = (store.ids() + remote.keys + state.keys).toSortedSet()
                for (n in names) {
                    try {
                        val local = store.read(n); val r = remote[n]; val s = state[n]
                        val path = abs(n)
                        fun push(text: String) {
                            val parent = abs(n.substringBeforeLast('/', ""))
                            ensureDir(parent)
                            api.upload(repo, parent.ifEmpty { "/" }, n.substringAfterLast('/'), text)
                            state[n] = SyncEntry(sha1(text), ""); pushed += n; up++   // remote id is filled in from the listing below
                        }
                        fun pull(entry: Dirent) {
                            val text = api.download(repo, path)
                            store.write(n, text, entry.mtime * 1000)
                            state[n] = SyncEntry(sha1(text), sig(entry)); down++
                        }
                        when {
                            local != null && r == null ->
                                if (s == null || sha1(local) != s.hash) { if (local.isNotBlank()) push(local) }
                                else { store.delete(n); state.remove(n); del++ }
                            local == null && r != null ->
                                if (s == null || sig(r) != s.rid) pull(r)
                                else { api.delete(repo, path); state.remove(n); del++ }
                            local != null && r != null -> {
                                val lc = s == null || sha1(local) != s.hash
                                val rc = s == null || sig(r) != s.rid
                                if (lc && rc) {
                                    val remoteText = api.download(repo, path)
                                    if (remoteText == local) state[n] = SyncEntry(sha1(local), sig(r))
                                    else if (s != null && sha1(remoteText) == s.hash) push(local)   // server copy is still what we last synced: not a real conflict
                                    else {
                                        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                                        store.write(n.removeSuffix(".md") + " (conflict $stamp).md", remoteText)
                                        conf++; push(local)
                                    }
                                } else if (lc) push(local) else if (rc) pull(r)
                            }
                            else -> state.remove(n)
                        }
                    } catch (e: Exception) { errors += "$n: ${e.message}" }
                }
                if (pushed.isNotEmpty()) {
                    // Record the server's own id for what we just uploaded, so next time we can tell who changed what.
                    val after = mutableMapOf<String, Dirent>()
                    if (load(after)) for (n in pushed) after[n]?.let { e -> state[n]?.let { st -> state[n] = st.copy(rid = sig(e)) } }
                }
                // Attachments queued for deletion along with their notes. Done last, after pulling, so a note edited elsewhere
                // that started using one again is noticed and the file is kept.
                val pending = prefs.loadPending(ws.id)
                if (pending.isNotEmpty()) {
                    val used = store.list().flatMapTo(mutableSetOf()) { attachmentRefs(it.id, it.text) }
                    val retry = mutableListOf<String>()
                    for (rel in pending) {
                        if (rel in used) continue
                        try { api.delete(repo, abs(rel)); cacheDirFor(ctx, repo, abs(rel)).deleteRecursively(); attDel++ }
                        catch (e: Exception) { retry += rel }
                    }
                    prefs.savePending(ws.id, retry)
                }
                if (errors.isEmpty()) prefs.lastSync = System.currentTimeMillis()
            } catch (e: Exception) { errors += e.message ?: e.javaClass.simpleName }
            prefs.saveState(ws.id, state)
            SyncResult(up, down, del, conf, errors, attDel)
        }
    }

    /** Sync everything as soon as there's a network (used after saving a shared item, when the app may not be open). */
    fun syncSoon(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(ctx).enqueue(req)
    }

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (!Prefs(ctx).configured) { wm.cancelUniqueWork("periodic"); return }
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        wm.enqueueUniquePeriodicWork("periodic", ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

class SyncWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val r = SyncEngine.runAll(applicationContext)
        return if (r.errors.isEmpty()) Result.success() else Result.retry()
    }
}
