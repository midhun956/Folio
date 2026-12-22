package com.example.frogreader.ui.discover

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.download.DownloadAction
import com.example.frogreader.data.online.download.Status

@Composable
internal fun Details(vm: DiscoverViewModel, book: OnlineBook, state: Discovery, open: (String) -> Unit) {
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var format by remember(book.key, book.links) {
        mutableStateOf(book.links.firstOrNull { it.format == state.query.format }?.format ?: book.links.firstOrNull()?.format)
    }
    val tasks by vm.downloads.tasks.collectAsStateWithLifecycle()
    val books by (context.applicationContext as com.example.frogreader.FrogReaderApp)
        .bookRepository.books.collectAsStateWithLifecycle()
    val local = tasks.firstOrNull { it.key == book.key && it.link.format == format &&
        books.any { b -> b.id == it.bookId } }?.bookId
    fun start(read: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        vm.download(book, format ?: return, read)
    }
    key(book.key) {
        LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Cover(book, vm, Modifier.width(184.dp))
                    Spacer(Modifier.height(18.dp))
                    Text(book.title, style = MaterialTheme.typography.headlineSmall)
                    Text(book.author, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (state.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            item {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.providers?.provider(book.source)?.info?.name.orEmpty(), style = MaterialTheme.typography.titleMedium)
                        val metadata = listOf(book.publisher, book.year, book.language, book.edition,
                            book.isbn.takeIf { it.isNotBlank() }?.let { "ISBN $it" }.orEmpty())
                            .filter(String::isNotBlank).joinToString(" · ")
                        if (metadata.isNotBlank()) Text(metadata)
                        if (book.links.isEmpty()) Text(book.access.label)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            book.links.forEach { link ->
                                FilterChip(link.format == format, { format = link.format }, {
                                    Text(listOfNotNull(link.format.name, link.size?.let {
                                        Formatter.formatShortFileSize(context, it)
                                    }).joinToString(" · "))
                                })
                            }
                        }
                    }
                }
            }
            if (local != null) item { Button({ open(local) }, Modifier.fillMaxWidth()) { Text("Read now") } }
            else if (format != null) item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button({ start(true) }, Modifier.weight(1f)) { Text("Read now") }
                    FilledTonalButton({ start(false) }, Modifier.weight(1f)) { Text("Download") }
                }
            }
            item {
                OutlinedButton({ vm.addToQueue(book) }, Modifier.fillMaxWidth()) { Text("Add to reading queue") }
            }
            if (book.page != null) item {
                TextButton({ runCatching { browser.openUri(book.page) } }) {
                    Text(when (book.access) {
                        Access.BORROW -> "Borrow at source"
                        Access.PREVIEW -> "Preview at source"
                        else -> "View at source"
                    })
                }
            }
            if (book.description.isNotBlank()) item { Text(book.description, style = MaterialTheme.typography.bodyLarge) }
            if (state.related.isNotEmpty()) item { Shelf("By the same author", state.related, vm) }
        }
    }
}

@Composable
internal fun Downloads(vm: DiscoverViewModel, autoOpen: String?, open: (String) -> Unit) {
    val context = LocalContext.current
    val tasks by vm.downloads.tasks.collectAsStateWithLifecycle()
    val progress by vm.downloads.progress.collectAsStateWithLifecycle()
    val ready = tasks.find { it.id == autoOpen }?.bookId
    LaunchedEffect(ready) {
        if (ready != null) {
            vm.opened()
            open(ready)
        }
    }
    if (tasks.isEmpty()) EmptyState("Your downloads will appear here.", "Back", vm::back)
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(tasks, key = { it.id }) { task ->
            Card(shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(task.title, style = MaterialTheme.typography.titleMedium)
                    Text("${task.link.format} · ${task.status.name.lowercase().replaceFirstChar { it.uppercase() }}")
                    if (task.id == autoOpen && task.active) Text("Opens automatically when ready")
                    task.error?.let { Text(it.label, color = MaterialTheme.colorScheme.error) }
                    val p = progress?.takeIf { it.first == task.id }?.second
                    if (p != null && task.status == Status.DOWNLOADING) {
                        fun size(n: Long) = Formatter.formatShortFileSize(context, n)
                        if (p.total != null && p.total > 0) {
                            LinearProgressIndicator({ p.received.toFloat() / p.total }, Modifier.fillMaxWidth())
                        } else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(size(p.received) + (p.total?.let { " / ${size(it)}" } ?: "") + " · ${size(p.speed)}/s")
                    }
                    Row {
                        when (task.status) {
                            Status.IMPORTING -> LinearProgressIndicator()
                            Status.COMPLETE -> TextButton({ open(task.bookId!!) }) { Text("Open") }
                            Status.PAUSED, Status.FAILED -> TextButton({ vm.change(task.id, DownloadAction.RESUME) }) {
                                Text(if (task.status == Status.PAUSED) "Resume" else "Retry")
                            }
                            else -> TextButton({ vm.change(task.id, DownloadAction.PAUSE) }) { Text("Pause") }
                        }
                        if (task.status != Status.IMPORTING) TextButton({ vm.change(task.id, DownloadAction.CANCEL) }) {
                            Text(if (task.status == Status.COMPLETE) "Dismiss" else "Cancel")
                        }
                    }
                }
            }
        }
    }
}
