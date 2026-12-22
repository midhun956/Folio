package com.example.frogreader.data.online.download

import android.net.Uri
import androidx.work.*
import com.example.frogreader.FrogReaderApp
import com.example.frogreader.data.*
import com.example.frogreader.data.model.Book
import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.pdf.compat.PdfTextClient
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class Status { QUEUED, DOWNLOADING, VERIFYING, IMPORTING, PAUSED, FAILED, COMPLETE }

enum class DownloadAction { RESUME, PAUSE, CANCEL }

@Serializable
data class DownloadTask(
    val id: String,
    val key: String,
    val source: String,
    val title: String,
    val link: Acquisition,
    val status: Status = Status.QUEUED,
    val error: Problem? = null,
    val bookId: String? = null,
    val generation: Int = 0,
) {
    val active get() = status in setOf(Status.QUEUED, Status.DOWNLOADING, Status.VERIFYING, Status.IMPORTING)
}

internal suspend fun BookRepository.importVerified(uri: Uri, format: Format, title: String? = null): Book {
    val staged = stageImport(uri)
    try {
        if (format.name != staged.format.name) throw OnlineError(Problem.FORMAT)
        val duplicate = staged.duplicateOf
        if (duplicate?.match == DuplicateMatch.SAME_FILE) {
            val current = bookById(duplicate.book.id)
            if (current?.contentHash == staged.contentHash && bookFileFor(current)?.isFile == true) return current
        }
        // A different edition must never replace the user's annotations or position.
        val named = if (staged.metadata.title.isNullOrBlank() && !title.isNullOrBlank()) {
            StagedImport(staged.file, staged.metadata, staged.format, title, staged.author,
                staged.contentHash, staged.sizeBytes, staged.coverBytes, staged.duplicateOf)
        } else staged
        return commitImport(named, if (duplicate == null) ImportMode.New else ImportMode.Clone)
    } finally {
        withContext(NonCancellable) { discardImport(staged) }
    }
}

internal class BookDownloadManager(private val app: FrogReaderApp) {
    private val dir by lazy { File(app.noBackupFilesDir, "downloads").apply { mkdirs() } }
    private val store by lazy {
        AtomicJsonFile(File(dir, "queue.json"), Json { ignoreUnknownKeys = true }, ListSerializer(DownloadTask.serializer()))
    }
    private val scheduler by lazy { WorkManager.getInstance(app) }
    private val lock = Mutex()
    private val transferLock = Mutex()
    private val mutableTasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks = mutableTasks.asStateFlow()
    val progress = MutableStateFlow<Pair<String, Progress>?>(null)
    private var loaded = false

    private fun part(id: String) = File(dir, "$id.part")
    private fun clean(id: String) {
        part(id).delete()
        File(dir, "$id.part.etag").delete()
    }

    private fun write(tasks: List<DownloadTask>) {
        store.write(tasks)
        mutableTasks.value = tasks
    }

    private fun replace(task: DownloadTask) =
        write(tasks.value.map { if (it.id == task.id) task else it })

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!loaded) {
                mutableTasks.value = store.read().orEmpty()
                loaded = true
                val keep = tasks.value.filter { it.status != Status.COMPLETE }.map { it.id }.toSet()
                dir.listFiles()?.filter { it.name.contains(".part") && it.name.substringBefore('.') !in keep }
                    ?.forEach { it.delete() }
                // Covers process death between saving the task and enqueueing it.
                tasks.value.filter { it.active }.forEach { schedule(it) }
            }
        }
    }

    private fun schedule(task: DownloadTask) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("id" to task.id, "generation" to task.generation))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        scheduler.enqueueUniqueWork("ebook-${task.id}-${task.generation}", ExistingWorkPolicy.KEEP, request)
    }

    suspend fun enqueue(book: OnlineBook, link: Acquisition): String = withContext(Dispatchers.IO) {
        load()
        lock.withLock {
            val current = tasks.value.firstOrNull {
                it.key == book.key && it.link.format == link.format && it.status != Status.COMPLETE
            }
            if (current != null) {
                if (!current.active && current.link != link) {
                    clean(current.id)
                    replace(current.copy(link = link))
                }
                return@withLock current.id
            }
            val task = DownloadTask(UUID.randomUUID().toString(), book.key, book.source, book.title.take(240), link)
            val pending = tasks.value.filter { it.status != Status.COMPLETE }
            if (pending.size >= 32) throw OnlineError(Problem.LIMIT)
            write(listOf(task) + pending + tasks.value.filter { it.status == Status.COMPLETE }.take(24))
            schedule(task)
            task.id
        }
    }

    suspend fun change(id: String, action: DownloadAction) = withContext(Dispatchers.IO) {
        lock.withLock {
            val task = tasks.value.find { it.id == id } ?: return@withLock
            if (task.status == Status.IMPORTING) return@withLock
            when (action) {
                DownloadAction.RESUME -> if (!task.active && task.status != Status.COMPLETE) {
                    val next = task.copy(status = Status.QUEUED, generation = task.generation + 1, error = null)
                    replace(next)
                    schedule(next)
                }
                DownloadAction.PAUSE, DownloadAction.CANCEL -> {
                    if (action == DownloadAction.PAUSE && !task.active) return@withLock
                    if (action == DownloadAction.PAUSE) replace(task.copy(status = Status.PAUSED))
                    else write(tasks.value - task)
                    scheduler.cancelUniqueWork("ebook-$id-${task.generation}")
                    if (action == DownloadAction.CANCEL) clean(id)
                    Unit
                }
            }
        }
    }

    suspend fun run(id: String, generation: Int, attempt: Int, notify: (String, Progress?) -> Unit): Boolean {
        load()
        return transferLock.withLock {
            val task = tasks.value.find { it.id == id && it.active && it.generation == generation }
                ?: return@withLock false
            suspend fun update(next: DownloadTask) = lock.withLock {
                if (tasks.value.none { it.id == id && it.active && it.generation == generation }) {
                    throw CancellationException("Task stopped")
                }
                replace(next)
            }
            val file = part(id)
            var importing = false
            try {
                val settings = app.settingsRepository.onlineSettings.first()
                if (!settings.enabled || task.source in settings.disabled ||
                    (task.source.startsWith("custom-") && settings.catalogs.none { it.id == task.source })) {
                    throw OnlineError(Problem.DISABLED)
                }
                update(task.copy(status = Status.DOWNLOADING))
                notify(task.title, null)
                Transfer(app.onlineClient).fetch(task.link, file) {
                    progress.value = id to it
                    notify(task.title, it)
                }
                update(task.copy(status = Status.VERIFYING))
                FileValidator.verify(file, task.link)
                if (dir.usableSpace < file.length() * 2 + 1_048_576) throw OnlineError(Problem.STORAGE)
                importing = true
                val uri = Uri.fromFile(file)
                if (task.link.format == Format.PDF) {
                    // A local import allows metadata fallback. For a network file require a successful sandbox open.
                    withTimeoutOrNull(25_000) { PdfTextClient.connect(app, uri, null).use { it.pageCount } }
                        ?: throw OnlineError(Problem.IMPORT)
                }
                update(task.copy(status = Status.IMPORTING))
                withContext(NonCancellable) {
                    val book = app.bookRepository.importVerified(uri, task.link.format, task.title)
                    update(task.copy(status = Status.COMPLETE, bookId = book.id))
                    clean(id)
                }
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val reason = when {
                    e is OnlineError || e.problem() == Problem.STORAGE -> e.problem()
                    e.message?.contains("password", true) == true -> Problem.DRM
                    importing -> Problem.IMPORT
                    else -> e.problem()
                }
                val recoverable = reason in setOf(Problem.NETWORK, Problem.INCOMPLETE, Problem.PROVIDER)
                val retry = recoverable && attempt < 3
                if (!recoverable && reason != Problem.STORAGE) clean(id)
                update(task.copy(status = if (retry) Status.QUEUED else Status.FAILED, error = reason))
                retry
            } finally {
                progress.value = null
                if (tasks.value.none { it.id == id }) clean(id)
            }
        }
    }
}
