package org.seanotes.app

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val vm: NotesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        intent?.getStringExtra("ws")?.let(vm::switchTo)
        setContent {
            val s by vm.ui.collectAsStateWithLifecycle()
            val dark = resolveDark(s.themeMode)
            // Keep status/navigation bar icons readable when the app theme differs from the system theme.
            DisposableEffect(dark) {
                val bars = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                           else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose {}
            }
            SeaNotesTheme(dark, s.pureBlack, s.dynamicColor) {
                Surface(Modifier.fillMaxSize()) { Root(vm) }
            }
        }
    }

    override fun onStart() { super.onStart(); vm.reload() }

    // A launcher/share shortcut can ask for a particular location.
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); intent.getStringExtra("ws")?.let(vm::switchTo) }

    override fun onStop() { super.onStop(); if (vm.ui.value.screen == Screen.Editor) vm.edit(vm.ui.value.editText) }
}

@Composable
fun Root(vm: NotesViewModel) {
    val s by vm.ui.collectAsStateWithLifecycle()
    when (s.screen) {
        Screen.List -> ListScreen(vm, s)
        Screen.Editor -> EditorScreen(vm, s)
        Screen.Settings -> SettingsScreen(vm, s)
        Screen.Attachments -> AttachmentsScreen(vm, s)
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ListScreen(vm: NotesViewModel, s: UiState) {
    val notes = vm.visibleNotes(s)
    val folders = vm.subfolders(s)
    var searching by remember { mutableStateOf(false) }
    var wsMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var newFolderDialog by remember { mutableStateOf(false) }
    val selecting = s.selected.isNotEmpty() || s.selectedFolders.isNotEmpty()
    val selCount = s.selected.size + s.selectedFolders.size
    var moveDialogSel by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting || searching || s.folder.isNotEmpty()) {
        if (selecting) vm.clearSelection()
        else if (searching) { searching = false; vm.setQuery("") } else vm.folderUp()
    }
    Scaffold(
        topBar = {
            if (selecting) TopAppBar(
                title = { Text("$selCount selected") },
                navigationIcon = { IconButton(vm::clearSelection) { Icon(Icons.Default.Close, "Cancel selection") } },
                actions = {
                    IconButton(vm::selectAll) { Icon(Icons.Default.SelectAll, "Select all") }
                    IconButton({ moveDialogSel = true }) { Icon(Icons.Default.DriveFileMove, "Move selected") }
                    IconButton({ confirmDeleteSelected = true }) { Icon(Icons.Default.Delete, "Delete selected") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) else TopAppBar(
                title = {
                    if (searching) TextField(s.query, vm::setQuery, singleLine = true, placeholder = { Text("Search") },
                        colors = TextFieldDefaults.colors(focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent))
                    else Box {
                        // At the top level the title is a location switcher; inside a folder it's just the folder name.
                        Row(Modifier.clickable(enabled = s.folder.isEmpty()) { wsMenu = true }, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f, fill = false)) {
                                val ws = s.workspaces.firstOrNull { it.id == s.activeId }
                                // A library and path is long, and its end matters most, so it gets smaller text and a second line.
                                if (s.folder.isEmpty() && ws != null && ws.title != ws.name) Text(ws.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                else Text(if (s.folder.isEmpty()) (ws?.title ?: "Notes") else s.folder.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (s.status.isNotEmpty()) Text(s.status, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (s.folder.isEmpty()) Icon(Icons.Default.ArrowDropDown, "Switch location")
                        }
                        DropdownMenu(wsMenu, { wsMenu = false }) {
                            s.workspaces.forEach { w ->
                                DropdownMenuItem(
                                    text = { LocationLabel(w, w.id == s.activeId) },
                                    leadingIcon = { if (w.id == s.activeId) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                                    onClick = { wsMenu = false; vm.switchTo(w.id) },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Manage locations…") }, leadingIcon = { Icon(Icons.Default.Settings, null) }, onClick = { wsMenu = false; vm.openSettings() })
                        }
                    }
                },
                navigationIcon = { if (s.folder.isNotEmpty() && !searching) IconButton(vm::folderUp) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") } },
                actions = {
                    IconButton({ searching = !searching; if (!searching) vm.setQuery("") }) { Icon(if (searching) Icons.Default.Close else Icons.Default.Search, "Search") }
                    if (s.syncing) CircularProgressIndicator(Modifier.size(24.dp).padding(2.dp), strokeWidth = 2.dp)
                    else IconButton(vm::sync) { Icon(Icons.Default.Sync, "Sync") }
                    Box {
                        IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            SORT_KEYS.forEach { (key, label) ->
                                val cur = s.sortKey == key
                                DropdownMenuItem(
                                    text = { Column { Text(label); if (cur) Text(sortDirectionLabel(key, s.sortAsc), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) } },
                                    leadingIcon = { RadioButton(cur, null) },
                                    trailingIcon = { if (cur) Icon(if (s.sortAsc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward, null) },
                                    onClick = { sortMenu = false; vm.setSort(key) },
                                )
                            }
                            HorizontalDivider()
                            Text("Tap the current option to reverse it", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                    Box {
                        IconButton({ moreMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(moreMenu, { moreMenu = false }) {
                            DropdownMenuItem(text = { Text("New folder") }, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) }, onClick = { moreMenu = false; newFolderDialog = true })
                            DropdownMenuItem(text = { Text("Attachments") }, leadingIcon = { Icon(Icons.Default.AttachFile, null) }, onClick = { moreMenu = false; vm.openAttachments() })
                            DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Default.Settings, null) }, onClick = { moreMenu = false; vm.openSettings() })
                        }
                    }
                },
            )
        },
        floatingActionButton = { if (!selecting) FloatingActionButton(vm::newNote) { Icon(Icons.Default.Add, "New note") } },
    ) { pad ->
        if (confirmDeleteSelected) {
        val attCount = remember(s.selected, s.selectedFolders, s.notes) { vm.selectionAttachmentCandidates(s).size }
        var alsoAtt by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = {
                val n = vm.selectionNoteCount(s); val f = s.selectedFolders.size
                Text("Delete $n note${if (n == 1) "" else "s"}" + (if (f > 0) " and $f folder${if (f == 1) "" else "s"}" else "") + "?")
            },
            text = {
                Column {
                    Text((if (s.selectedFolders.isNotEmpty()) "This includes everything inside the selected folders. " else "") + "They will also be removed from Seafile on the next sync.")
                    if (attCount > 0) AttachmentCheck(attCount, alsoAtt) { alsoAtt = it }
                }
            },
            confirmButton = { TextButton({ confirmDeleteSelected = false; vm.deleteSelected(alsoAtt && attCount > 0) }) { Text("Delete") } },
            dismissButton = { TextButton({ confirmDeleteSelected = false }) { Text("Cancel") } },
        )
        }
        if (moveDialogSel) FolderDialog("Move $selCount item${if (selCount == 1) "" else "s"} to folder", s.folder, "Empty = top level", "Move", { moveDialogSel = false }, vm::moveSelected)
        if (newFolderDialog) FolderDialog("New folder", "", "Name (a/b for nested)", "Create", { newFolderDialog = false }, vm::createFolder)
        if (notes.isEmpty() && folders.isEmpty()) Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) {
            Text(if (s.query.isBlank()) "No notes yet" else "No matches", color = MaterialTheme.colorScheme.outline)
        } else LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(folders, key = { "dir:" + it.first }) { (name, count) ->
                val full = if (s.folder.isEmpty()) name else s.folder + "/" + name
                val fsel = full in s.selectedFolders
                Card(
                    Modifier.fillMaxWidth().combinedClickable(onClick = { if (selecting) vm.toggleSelectFolder(name) else vm.openFolder(name) }, onLongClick = { vm.toggleSelectFolder(name) }),
                    colors = CardDefaults.cardColors(containerColor = if (fsel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (selecting) Icon(if (fsel) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, tint = if (fsel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                        Icon(Icons.Default.Folder, null)
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("$count", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            items(notes, key = { it.id }) { n ->
                val sel = n.id in s.selected
                Card(
                    Modifier.fillMaxWidth().combinedClickable(onClick = { if (selecting) vm.toggleSelect(n.id) else vm.open(n) }, onLongClick = { vm.toggleSelect(n.id) }),
                    colors = if (sel) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors(),
                ) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (selecting) Icon(if (sel) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    Column(Modifier.weight(1f)) {
                        Text(n.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (n.preview.isNotEmpty()) Text(n.preview, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (s.query.isNotBlank() && n.folder.isNotEmpty()) Text("📁 ${n.folder}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(n.modified)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                } }
            }
        }
    }
}

@Composable
fun FolderDialog(title: String, initial: String, hint: String, confirm: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, singleLine = true, placeholder = { Text(hint) }) },
        confirmButton = { TextButton({ onOk(v); onDismiss() }) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: NotesViewModel, s: UiState) {
    BackHandler { vm.closeEditor() }
    var confirmDelete by remember { mutableStateOf(false) }
    var moveDialog by remember { mutableStateOf(false) }
    // Existing notes open rendered; new notes open ready to type.
    var preview by remember(s.session) { mutableStateOf(s.editingId != null && !s.startEdit) }
    val st = remember(s.session) { EditorState(s.editText) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val snack = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    val depth = (s.editingId?.substringBeforeLast('/', "") ?: s.folder).split('/').count { it.isNotEmpty() }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.uploadImage(uri, depth) { md -> st.set(MdOps.insertBlock(st.value, md), false); vm.edit(st.value.text) }
    }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.uploadImage(uri, depth) { md -> st.set(MdOps.insertBlock(st.value, md), false); vm.edit(st.value.text) }
    }
    LaunchedEffect(s.toast) { s.toast?.let { snack.showSnackbar(it); vm.clearToast() } }
    val words = remember(s.editText) { s.editText.split(Regex("\\s+")).count { it.isNotEmpty() } }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    val f = s.editingId?.substringBeforeLast('/', "") ?: s.folder
                    Column {
                        if (f.isNotEmpty()) Text(f, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("$words words", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                },
                navigationIcon = { IconButton(vm::closeEditor) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton({
                        if (preview) st.syncExternal(s.editText)   // pick up checkbox toggles made in the preview
                        preview = !preview
                    }) { Icon(if (preview) Icons.Default.Edit else Icons.Default.Visibility, if (preview) "Edit" else "Preview") }
                    if (s.editingId != null) IconButton({ moveDialog = true }) { Icon(Icons.Default.DriveFileMove, "Move") }
                    if (s.editingId != null) IconButton({ confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
                    if (s.uploading) CircularProgressIndicator(Modifier.size(24.dp).padding(2.dp), strokeWidth = 2.dp)
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Line numbers") }, trailingIcon = { Checkbox(s.lineNumbers, null) }, onClick = { vm.setLineNumbers(!s.lineNumbers) })
                            DropdownMenuItem(text = { Text("Word wrap") }, trailingIcon = { Checkbox(s.wordWrap, null) }, onClick = { vm.setWordWrap(!s.wordWrap) })
                        }
                    }
                },
            )
        },
    ) { pad ->
        val box = Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()
        if (preview) MarkdownView(
            s.editText, s.editingId?.substringBeforeLast('/', "") ?: s.folder,
            { vm.edit(toggleTask(s.editText, it)) }, vm::followLink,
            box.verticalScroll(rememberScrollState()).padding(16.dp),
        ) else MarkdownEditor(st, vm::edit, focus, s.lineNumbers, s.wordWrap, {
            picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
        }, { filePicker.launch(arrayOf("*/*")) }, box)
        LaunchedEffect(preview, s.session) { if (!preview) focus.requestFocus() }
    }
    if (moveDialog) FolderDialog("Move to folder", s.editingId?.substringBeforeLast('/', "") ?: "", "Empty = top level", "Move", { moveDialog = false }, vm::moveCurrent)
    if (confirmDelete) {
    val attCount = remember(confirmDelete) { vm.currentNoteAttachmentCandidates(s).size }
    var alsoAtt by remember(confirmDelete) { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete note?") },
        text = {
            Column {
                Text("It will also be removed from Seafile on the next sync.")
                if (attCount > 0) AttachmentCheck(attCount, alsoAtt) { alsoAtt = it }
            }
        },
        confirmButton = { TextButton({ confirmDelete = false; vm.deleteCurrent(alsoAtt && attCount > 0) }) { Text("Delete") } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
    )
    }
}

/** A location in a menu: its name with the library and folder below it, or only those if it has no name. */
@Composable
fun LocationLabel(w: Workspace, active: Boolean) {
    Column {
        Text(w.title, style = MaterialTheme.typography.titleMedium, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (w.named != null) Text("${w.repoName} → ${w.folderLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun LocationDialog(vm: NotesViewModel, title: String, repos: List<Repo>, initial: Workspace?, onDismiss: () -> Unit, onSave: (String, Repo, String) -> Unit) {
    var name by remember { mutableStateOf(initial?.named ?: "") }
    var folder by remember { mutableStateOf(initial?.folder?.let { if (it == "/") "" else it } ?: "") }
    var repoId by remember { mutableStateOf(initial?.repoId ?: "") }
    var picker by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true,
                    placeholder = { Text(repos.firstOrNull { it.id == repoId }?.let { Workspace.defaultTitle(it.name, folder) } ?: "e.g. Work notes") })
                OutlinedTextField(folder, { folder = it }, label = { Text("Folder (optional)") }, singleLine = true,
                    trailingIcon = { IconButton({ picker = true }, enabled = repoId.isNotEmpty()) { Icon(Icons.Default.FolderOpen, "Browse folders") } },
                    supportingText = { Text(if (repoId.isEmpty()) "Pick a library below, then browse its folders" else "Empty = whole library. Tap the folder icon to browse or create one.") })
                Text("Library", style = MaterialTheme.typography.titleSmall)
                if (repos.isEmpty()) Text("Loading libraries…", color = MaterialTheme.colorScheme.outline)
                repos.forEach { r ->
                    Row(Modifier.fillMaxWidth().clickable { repoId = r.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(r.id == repoId, null); Spacer(Modifier.width(8.dp)); Text(r.name)
                    }
                }
                if (initial != null) Text("Changing the library or folder starts a fresh sync for this location.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = {
            TextButton(enabled = repos.any { it.id == repoId }, onClick = { repos.first { it.id == repoId }.let { onSave(name, it, folder) }; onDismiss() }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
    if (picker) repos.firstOrNull { it.id == repoId }?.let { r ->
        FolderPickerDialog(vm, r, folder, { picker = false }) { picked -> folder = if (picked == "/") "" else picked }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: NotesViewModel, s: UiState) {
    val p = vm.prefs
    var server by remember { mutableStateOf(p.server) }
    var user by remember { mutableStateOf(p.user) }
    var pass by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    val loggedIn = p.token.isNotEmpty()
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Workspace?>(null) }
    var removing by remember { mutableStateOf<Workspace?>(null) }
    LaunchedEffect(loggedIn, s.workspaces.isEmpty()) { if (loggedIn && s.workspaces.isEmpty()) showAdd = true }
    LaunchedEffect(loggedIn) { if (loggedIn) vm.loadRepos() }
    BackHandler(enabled = p.configured) { vm.closeSettings() }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = {
            if (p.configured) IconButton(vm::closeSettings) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showAdd) LocationDialog(vm, "Add location", s.repos, null, { showAdd = false }) { n, r, f -> vm.addLocation(n, r, f) }
            editing?.let { w -> LocationDialog(vm, "Edit location", s.repos, w, { editing = null }) { n, r, f -> vm.editLocation(w.id, n, r, f) } }
            removing?.let { w ->
                AlertDialog(
                    onDismissRequest = { removing = null },
                    title = { Text("Remove “${w.name}”?") },
                    text = { Text("This removes the location and its notes from this phone only. Notes already synced stay on Seafile; anything not yet synced is lost.") },
                    confirmButton = { TextButton({ removing = null; vm.removeLocation(w.id) }) { Text("Remove") } },
                    dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
                )
            }
            if (!loggedIn) {
                Text("Sign in to your Seafile server. Only an access token is stored on the device, not your password.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(server, { server = it }, label = { Text("Server URL") }, placeholder = { Text("https://seafile.example.com") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(user, { user = it }, label = { Text("Email / username") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(otp, { otp = it }, label = { Text("2FA code (if enabled)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (s.loginError.isNotEmpty()) Text(s.loginError, color = MaterialTheme.colorScheme.error)
                Button({ vm.login(server, user, pass, otp) }, enabled = !s.busy && server.isNotBlank() && user.isNotBlank() && pass.isNotEmpty()) {
                    if (s.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Sign in")
                }
            } else {
                Text("Signed in as ${p.user} on ${p.server}", style = MaterialTheme.typography.bodyMedium)
                Text("Locations", style = MaterialTheme.typography.titleMedium)
                Text("Each location is a library, or a folder inside one, with its own notes. Switch between them from the title on the notes screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                if (s.workspaces.isEmpty()) Text("No locations yet.", color = MaterialTheme.colorScheme.outline)
                s.workspaces.forEach { w ->
                    ListItem(
                        headlineContent = { Text(w.title) },
                        supportingContent = if (w.named != null) { { Text("${w.repoName} → ${w.folderLabel}") } } else null,
                        leadingContent = { RadioButton(selected = w.id == s.activeId, onClick = null) },
                        trailingContent = {
                            Row {
                                IconButton({ editing = w }) { Icon(Icons.Default.Edit, "Edit") }
                                IconButton({ removing = w }) { Icon(Icons.Default.Delete, "Remove") }
                            }
                        },
                        modifier = Modifier.clickable { vm.switchTo(w.id) },
                    )
                }
                Button({ showAdd = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Add location") }
                OutlinedButton(vm::logout) { Text("Sign out") }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system" to "Auto", "light" to "Light", "dark" to "Dark").forEach { (key, label) ->
                    FilterChip(selected = s.themeMode == key, onClick = { vm.setThemeMode(key) }, label = { Text(label) })
                }
            }
            ListItem(
                headlineContent = { Text("Pure black") }, supportingContent = { Text("True black background in dark mode (saves power on OLED)") },
                trailingContent = { Switch(s.pureBlack, vm::setPureBlack) },
            )
            ListItem(
                headlineContent = { Text("Material You colours") }, supportingContent = { Text("Off uses Seafile orange") },
                trailingContent = { Switch(s.dynamicColor, vm::setDynamicColor) },
            )
        }
    }
}
