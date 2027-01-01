package org.seanotes.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Browse the real folders of a Seafile library, step into them, and create new ones on the server.
 * Calls [onPick] with a path like "/" (whole library) or "/Docs/Notes".
 */
@Composable
fun FolderPickerDialog(vm: NotesViewModel, repo: Repo, initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var path by remember { mutableStateOf(initial.trim().trim('/').let { if (it.isEmpty()) "/" else "/$it" }) }
    var folders by remember { mutableStateOf<List<String>?>(null) }   // null = loading
    var exists by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(path, reload, repo.id) {
        folders = null; error = null
        vm.listRemoteFolders(repo.id, path).fold(
            onSuccess = { r -> exists = r != null; folders = r ?: emptyList() },
            onFailure = { e -> error = e.message ?: "Couldn't load folders"; folders = emptyList() },
        )
    }

    fun child(n: String) = if (path == "/") "/$n" else "$path/$n"
    val segs = path.split('/').filter { it.isNotEmpty() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose folder") },
        text = {
            Column {
                Text(repo.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ path = "/" }) { Icon(Icons.Default.Home, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Root") }
                    segs.forEachIndexed { i, seg ->
                        Text("›", color = MaterialTheme.colorScheme.outline)
                        TextButton({ path = "/" + segs.take(i + 1).joinToString("/") }) { Text(seg) }
                    }
                }
                HorizontalDivider()
                Box(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 280.dp)) {
                    val list = folders
                    if (list == null) CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.dp)
                    else LazyColumn {
                        if (segs.isNotEmpty()) item("up") {
                            ListItem(
                                headlineContent = { Text("..") }, leadingContent = { Icon(Icons.Default.ArrowUpward, null) },
                                modifier = Modifier.clickable { path = if (segs.size == 1) "/" else "/" + segs.dropLast(1).joinToString("/") },
                            )
                        }
                        items(list, key = { it }) { n ->
                            ListItem(
                                headlineContent = { Text(n) }, leadingContent = { Icon(Icons.Default.Folder, null) },
                                trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                                modifier = Modifier.clickable { path = child(n) },
                            )
                        }
                        if (list.isEmpty()) item("empty") {
                            Text(
                                if (!exists) "This folder doesn't exist yet. It will be created when you save." else "No subfolders",
                                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        error?.let { e -> item("err") { Text(e, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
                    }
                }
                TextButton({ creating = true }, enabled = exists && folders != null) {
                    Icon(Icons.Default.CreateNewFolder, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("New folder here")
                }
            }
        },
        confirmButton = { TextButton({ onPick(path); onDismiss() }) { Text(if (path == "/") "Use whole library" else "Select this folder") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )

    if (creating) FolderDialog("New folder in ${if (path == "/") repo.name else segs.last()}", "", "Folder name", "Create", { creating = false }) { raw ->
        val name = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "").trim()
        if (name.isEmpty() || name.startsWith(".")) { error = "That name isn't allowed"; return@FolderDialog }
        scope.launch {
            vm.createRemoteFolder(repo.id, child(name)).fold(
                onSuccess = { path = child(name) },   // step into the new folder
                onFailure = { e -> error = "Couldn't create folder: ${e.message}"; reload++ },
            )
        }
    }
}
