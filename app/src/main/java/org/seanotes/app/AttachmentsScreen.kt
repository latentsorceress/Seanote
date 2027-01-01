package org.seanotes.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** "Also delete N attachments" option shown in the delete-note dialogs. */
@Composable
fun AttachmentCheck(count: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null)
        Spacer(Modifier.width(8.dp))
        Column {
            Text("Also delete $count attachment${if (count == 1) "" else "s"} only used here")
            Text("Removed from Seafile on the next sync; may be recoverable from the library's trash.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
}

private fun iconFor(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
    "png", "jpg", "jpeg", "gif", "webp", "heic", "bmp", "svg" -> Icons.Default.Image
    "pdf" -> Icons.Default.PictureAsPdf
    "mp4", "mov", "mkv", "webm", "avi" -> Icons.Default.Movie
    "mp3", "m4a", "wav", "flac", "ogg" -> Icons.Default.AudioFile
    "zip", "7z", "rar", "gz", "tar" -> Icons.Default.FolderZip
    else -> Icons.Default.Description
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AttachmentsScreen(vm: NotesViewModel, s: UiState) {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.toast) { s.toast?.let { snack.showSnackbar(it); vm.clearToast() } }
    val all = s.attachments
    val shown = all?.filter { !s.attUnusedOnly || it.usedBy.isEmpty() }
    val selecting = s.attSelected.isNotEmpty()
    var confirm by remember { mutableStateOf(false) }
    val ws = s.workspaces.firstOrNull { it.id == s.activeId }
    BackHandler { if (selecting) vm.clearAttSelection() else vm.closeAttachments() }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = { Text(if (selecting) "${s.attSelected.size} selected" else "Attachments") },
                navigationIcon = {
                    if (selecting) IconButton(vm::clearAttSelection) { Icon(Icons.Default.Close, "Cancel selection") }
                    else IconButton(vm::closeAttachments) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (s.attBusy) CircularProgressIndicator(Modifier.size(24.dp).padding(2.dp), strokeWidth = 2.dp)
                    else {
                        IconButton(vm::selectUnusedAttachments, enabled = all?.any { it.usedBy.isEmpty() } == true) { Icon(Icons.Default.DeleteSweep, "Select all unused") }
                        if (selecting) IconButton({ confirm = true }) { Icon(Icons.Default.Delete, "Delete selected") }
                        else IconButton(vm::loadAttachments) { Icon(Icons.Default.Refresh, "Refresh") }
                    }
                },
                colors = if (selecting) TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else TopAppBarDefaults.topAppBarColors(),
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            if (all != null) {
                val unused = all.filter { it.usedBy.isEmpty() }
                Text(
                    "${ws?.name ?: ""} · ${all.size} file${if (all.size == 1) "" else "s"}, ${humanSize(all.sumOf { it.size })}" +
                        if (unused.isNotEmpty()) " · ${unused.size} unused (${humanSize(unused.sumOf { it.size })})" else "",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!s.attUnusedOnly, { vm.setAttUnusedOnly(false) }, label = { Text("All") })
                    FilterChip(s.attUnusedOnly, { vm.setAttUnusedOnly(true) }, label = { Text("Unused") })
                }
            }
            when {
                shown == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                s.attError != null -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { Text(s.attError, color = MaterialTheme.colorScheme.error) }
                shown.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(if (s.attUnusedOnly) "No unused attachments" else "No attachments in this location", color = MaterialTheme.colorScheme.outline)
                }
                else -> LazyColumn {
                    items(shown, key = { it.name }) { a ->
                        val sel = a.name in s.attSelected
                        ListItem(
                            headlineContent = { Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Column {
                                    Text("${humanSize(a.size)} · ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(a.mtime * 1000))}")
                                    if (a.usedBy.isEmpty()) Text("Unused", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                                    else Text(
                                        "Used by " + a.usedBy.first().removeSuffix(".md") + if (a.usedBy.size > 1) " and ${a.usedBy.size - 1} more" else "",
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            leadingContent = { Icon(iconFor(a.name), null) },
                            trailingContent = { Checkbox(sel, { vm.toggleAtt(a.name) }) },
                            colors = if (sel) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ListItemDefaults.colors(),
                            modifier = Modifier.combinedClickable(
                                onClick = { if (selecting) vm.toggleAtt(a.name) else vm.openAttachmentRel("attachments/${a.name}") },
                                onLongClick = { vm.toggleAtt(a.name) },
                            ),
                        )
                    }
                }
            }
        }
    }

    if (confirm) {
        val used = all.orEmpty().filter { it.name in s.attSelected && it.usedBy.isNotEmpty() }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete ${s.attSelected.size} attachment${if (s.attSelected.size == 1) "" else "s"}?") },
            text = {
                Text(
                    (if (used.isNotEmpty()) "${used.size} of these ${if (used.size == 1) "is" else "are"} still linked from notes; those links will stop working. " else "") +
                        "They are removed from Seafile and may be recoverable from the library's trash.",
                )
            },
            confirmButton = { TextButton({ confirm = false; vm.deleteSelectedAttachments() }) { Text("Delete") } },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
        )
    }
}
