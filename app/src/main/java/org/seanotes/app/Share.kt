package org.seanotes.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** What another app handed us: text/link, an optional title, and any images. */
data class Shared(val subject: String, val text: String, val uris: List<Uri>, val shortcutId: String?) {
    companion object {
        fun from(i: Intent): Shared {
            val text = (i.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))?.toString().orEmpty()
            val subject = (i.getStringExtra(Intent.EXTRA_SUBJECT) ?: i.getStringExtra(Intent.EXTRA_TITLE)).orEmpty()
            val uris = buildList {
                try {
                    if (Build.VERSION.SDK_INT >= 33) {
                        i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { add(it) }
                        i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { addAll(it) }
                    } else {
                        @Suppress("DEPRECATION") (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { add(it) }
                        @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { addAll(it) }
                    }
                } catch (e: Exception) { /* a single-vs-list mismatch just means "no stream of that kind" */ }
            }.distinct()
            return Shared(subject, text, uris, i.getStringExtra(Intent.EXTRA_SHORTCUT_ID))
        }
    }
}

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val shared = Shared.from(intent)
        setContent {
            val prefs = remember { Prefs(this) }
            val dark = resolveDark(prefs.themeMode)
            DisposableEffect(dark) {
                val bars = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                           else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose {}
            }
            SeaNotesTheme(dark, prefs.pureBlack, prefs.dynamicColor) {
                Surface(Modifier.fillMaxSize()) { ShareScreen(shared) { finish() } }
            }
        }
    }
}

private val urlRe = Regex("https?://\\S+")
private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()

/** Best-effort page title for a shared link (first 128 KB of the page only). */
private fun fetchTitle(url: String): String? = try {
    http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android) SeaNotes").build()).execute().use { r ->
        val src = r.body?.source() ?: return@use null
        src.request(131_072)
        val html = src.buffer.snapshot().utf8()
        Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1)
            ?.let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim().replace(Regex("\\s+"), " ") }
            ?.takeIf { it.isNotEmpty() }?.take(150)
    }
} catch (e: Exception) { null }

private fun foldersOf(ids: List<String>): List<String> =
    ids.flatMap { id -> val p = id.split('/').dropLast(1); p.indices.map { p.take(it + 1).joinToString("/") } }
        .distinct().sortedWith { a, b -> naturalCompare(a, b) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(shared: Shared, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val workspaces = remember { prefs.workspaces }
    val scope = rememberCoroutineScope()

    if (prefs.token.isEmpty() || workspaces.isEmpty()) {
        Scaffold(topBar = { TopAppBar(title = { Text("Save to SeaNotes") }, navigationIcon = { IconButton(onClose) { Icon(Icons.Default.Close, "Close") } }) }) { pad ->
            Column(Modifier.padding(pad).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Set up a Seafile location in SeaNotes first, then share again.")
                Button({ ctx.startActivity(Intent(ctx, MainActivity::class.java)); onClose() }) { Text("Open SeaNotes") }
            }
        }
        return
    }

    // ---- target ----
    val shortcutWs = shared.shortcutId?.removePrefix(Shortcuts.ID_PREFIX)
    var wsId by remember {
        mutableStateOf(
            listOfNotNull(shortcutWs, prefs.lastShareWs.ifEmpty { null }, prefs.active?.id).firstOrNull { id -> workspaces.any { it.id == id } }
                ?: workspaces.first().id
        )
    }
    val ws = workspaces.first { it.id == wsId }
    val store = remember(wsId) { NoteStore(ctx, wsId) }
    var folder by remember(wsId) { mutableStateOf(prefs.lastShareFolder(wsId)) }
    var append by remember { mutableStateOf(false) }
    var appendId by remember(wsId) { mutableStateOf<String?>(null) }
    var wsMenu by remember { mutableStateOf(false) }
    var folderDialog by remember { mutableStateOf(false) }
    var noteDialog by remember { mutableStateOf(false) }

    // ---- content ----
    val url = remember { urlRe.find(shared.text)?.value?.trimEnd('.', ',', ')', ';') }
    val rest = remember { (if (url != null) shared.text.replace(url, "") else shared.text).trim() }
    var title by remember { mutableStateOf(shared.subject.ifBlank { if (url != null) rest.lineSequence().firstOrNull().orEmpty().take(120) else "" }) }
    var body by remember { mutableStateOf(if (url != null) (if (shared.subject.isBlank() && title.isNotBlank()) rest.removePrefix(title).trim() else rest) else shared.text.trim()) }
    val images = shared.uris   // any file type; images are embedded, everything else becomes a link
    var skipImages by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(url) {
        if (url != null && title.isBlank()) withContext(Dispatchers.IO) { fetchTitle(url) }?.let { if (title.isBlank()) title = it }
    }

    val useImages = images.isNotEmpty() && !skipImages
    val hasContent = title.isNotBlank() || body.isNotBlank() || url != null || useImages
    val allNotes = remember(wsId) { store.list() }

    fun save() {
        saving = true; error = null
        scope.launch {
            try {
                val targetFolder = if (append) (allNotes.firstOrNull { it.id == appendId }?.folder ?: "") else folder
                val depth = targetFolder.split('/').count { it.isNotEmpty() }
                val md = if (useImages) withContext(Dispatchers.IO) { images.map { Attachments.upload(ctx, prefs, ws, it, depth).second } } else emptyList()
                val heading = title.trim().let { if (it.isEmpty()) "" else (if (append) "### " else "# ") + it + "\n\n" }
                val content = buildString {
                    append(heading)
                    if (url != null) append(url).append("\n\n")
                    if (body.isNotBlank()) append(body.trim()).append("\n\n")
                    md.forEach { append(it).append("\n\n") }
                }.trim() + "\n"
                withContext(Dispatchers.IO) {
                    if (append && appendId != null) store.write(appendId!!, (store.read(appendId!!) ?: "").trimEnd() + "\n\n" + content)
                    else store.write(store.newId(content, folder), content)
                }
                prefs.lastShareWs = wsId; prefs.setLastShareFolder(wsId, folder)
                SyncEngine.syncSoon(ctx)
                Toast.makeText(ctx, "Saved to ${ws.name}", Toast.LENGTH_SHORT).show()
                onClose()
            } catch (e: Exception) {
                saving = false
                error = if (useImages) "Couldn't upload the file(s): ${e.message}" else "Couldn't save: ${e.message}"
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Save to SeaNotes") }, navigationIcon = { IconButton(onClose) { Icon(Icons.Default.Close, "Close") } }) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (saving) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Button(::save, enabled = !saving && hasContent && (!append || appendId != null)) { Text(if (append) "Add to note" else "Save note") }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // location
            Box {
                OutlinedCard(Modifier.fillMaxWidth().clickable { wsMenu = true }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Cloud, null); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Location", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                            Text("${ws.name}  ·  ${ws.repoName} → ${ws.folderLabel}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Default.ArrowDropDown, null)
                    }
                }
                DropdownMenu(wsMenu, { wsMenu = false }) {
                    workspaces.forEach { w ->
                        DropdownMenuItem(
                            text = { Column { Text(w.name); Text("${w.repoName} → ${w.folderLabel}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) } },
                            leadingIcon = { if (w.id == wsId) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                            onClick = { wsMenu = false; wsId = w.id },
                        )
                    }
                }
            }
            // new note vs append
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!append, { append = false }, label = { Text("New note") })
                FilterChip(append, { append = true }, enabled = allNotes.isNotEmpty(), label = { Text("Add to existing note") })
            }
            if (!append) OutlinedCard(Modifier.fillMaxWidth().clickable { folderDialog = true }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Folder, null); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Folder", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        Text(if (folder.isEmpty()) "Top level" else folder)
                    }
                    Icon(Icons.Default.ChevronRight, null)
                }
            } else OutlinedCard(Modifier.fillMaxWidth().clickable { noteDialog = true }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Description, null); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Note", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        val n = allNotes.firstOrNull { it.id == appendId }
                        Text(n?.let { (if (it.folder.isEmpty()) "" else it.folder + " / ") + it.title } ?: "Choose a note…", color = if (n == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    Icon(Icons.Default.ChevronRight, null)
                }
            }

            HorizontalDivider()

            OutlinedTextField(title, { title = it }, label = { Text(if (append) "Heading (optional)" else "Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (url != null) Text(url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            OutlinedTextField(body, { body = it }, label = { Text("Text") }, minLines = 3, modifier = Modifier.fillMaxWidth())
            if (images.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AttachFile, null); Spacer(Modifier.width(8.dp))
                    Text(if (skipImages) "${images.size} file${if (images.size == 1) "" else "s"} — not included" else "${images.size} file${if (images.size == 1) "" else "s"} will be uploaded to attachments", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ skipImages = !skipImages }) { Text(if (skipImages) "Include" else "Skip") }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }

    if (folderDialog) FolderChoiceDialog(foldersOf(store.ids()), folder, { folderDialog = false }) { folder = it }
    if (noteDialog) NoteChoiceDialog(allNotes, { noteDialog = false }) { appendId = it }
}

@Composable
private fun FolderChoiceDialog(folders: List<String>, current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose folder") },
        text = {
            Column {
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(listOf("") + folders, key = { it }) { f ->
                        val depth = f.split('/').count { it.isNotEmpty() }
                        ListItem(
                            headlineContent = { Text(if (f.isEmpty()) "Top level" else f.substringAfterLast('/')) },
                            leadingContent = { RadioButton(f == current, null) },
                            modifier = Modifier.clickable { onPick(f); onDismiss() }.padding(start = (maxOf(depth - 1, 0) * 16).dp),
                        )
                    }
                }
                OutlinedTextField(newName, { newName = it }, label = { Text("Or a new folder") }, singleLine = true,
                    placeholder = { Text("e.g. Inbox or Work/Reading") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = newName.isNotBlank(), onClick = {
                val clean = newName.trim().trim('/').split('/').map { s -> s.replace(Regex("[\\\\:*?\"<>|\\p{Cntrl}]"), "").trim() }.filter { it.isNotEmpty() && !it.startsWith(".") }.joinToString("/")
                if (clean.isNotEmpty()) { onPick(clean); onDismiss() }
            }) { Text("Use new folder") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NoteChoiceDialog(notes: List<Note>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(q, notes) { notes.filter { q.isBlank() || it.title.contains(q, true) || it.id.contains(q, true) }.take(100) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to which note?") },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 300.dp).padding(top = 8.dp)) {
                    items(shown, key = { it.id }) { n ->
                        ListItem(
                            headlineContent = { Text(n.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = if (n.folder.isNotEmpty()) ({ Text(n.folder) }) else null,
                            modifier = Modifier.clickable { onPick(n.id); onDismiss() },
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
