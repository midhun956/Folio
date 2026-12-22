package com.example.frogreader.ui.discover

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.frogreader.FrogReaderApp
import com.example.frogreader.data.model.ReadingQueueEntry
import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.download.DownloadAction
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.OpenLibraryProvider
import com.example.frogreader.data.online.repository.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal enum class Panel(val title: String) {
    HOME("Discover"), SEARCH("Search books"), RESULTS("Results"), DETAILS("Book details"),
    DOWNLOADS("Downloads"), SETTINGS("Discover settings")
}

internal data class Discovery(
    val panel: Panel = Panel.HOME,
    val settings: OnlineSettings? = null,
    val providers: ProviderManager? = null,
    val query: SearchQuery = SearchQuery(),
    val suggestions: List<String> = emptyList(),
    val results: Page = Page(emptyList()),
    val popular: List<OnlineBook> = emptyList(),
    val trending: List<OnlineBook> = emptyList(),
    val related: List<OnlineBook> = emptyList(),
    val selected: OnlineBook? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val autoOpen: String? = null,
)

internal class DiscoverViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FrogReaderApp
    private val preferences = app.settingsRepository
    val downloads = app.downloads
    val history = preferences.discoverHistory.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, History())
    private val state = MutableStateFlow(Discovery())
    val ui = state.asStateFlow()
    private val covers = Semaphore(3)
    private var request: Job? = null
    private var started = false
    private var previous = Panel.HOME
    private var returnTo = Panel.HOME
    private var submitted = SearchQuery()

    private fun runSafely(action: suspend () -> Unit) = viewModelScope.launch {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update { it.copy(busy = false, message = e.problem().label) }
        }
    }

    fun start(settingsOnly: Boolean) {
        if (started) return
        started = true
        if (settingsOnly) state.update { it.copy(panel = Panel.SETTINGS) }
        runSafely { downloads.load() }
        runSafely {
            preferences.onlineSettings.distinctUntilChanged().flowOn(Dispatchers.IO).collect { settings ->
                configure(settings)
            }
        }
    }

    private suspend fun configure(settings: OnlineSettings) {
        request?.cancel()
        if (!settings.enabled || "google" in settings.disabled) app.googleBooksSessionKey = ""
        val providers = withContext(Dispatchers.IO) {
            ProviderManager(app.onlineClient, settings, app.googleBooksSessionKey)
        }
        val current = state.value.panel
        state.value = Discovery(panel = if (current == Panel.SETTINGS) current else Panel.HOME,
            settings = settings, providers = providers)
        downloads.load()
        downloads.tasks.value.filter { it.active && providers.provider(it.source) == null }
            .forEach { downloads.change(it.id, DownloadAction.PAUSE) }
        if (current != Panel.SETTINGS) home()
    }

    fun configureKey(value: String) {
        app.googleBooksSessionKey = value
        runSafely { configure(state.value.settings ?: return@runSafely) }
    }

    fun save(settings: OnlineSettings) {
        runSafely { preferences.saveOnlineSettings(settings) }
    }

    fun clearHistory() {
        runSafely { preferences.editDiscoverHistory { History() } }
    }

    private fun home() {
        val manager = state.value.providers ?: return
        if (manager.active.isEmpty()) return
        request?.cancel()
        state.update { it.copy(busy = true, message = null) }
        request = runSafely {
            val popular = manager.provider("gutendex")?.let {
                manager.search.search(SearchQuery(source = it.info.id)).books.take(14)
            }.orEmpty()
            state.update { it.copy(popular = popular) }
            val open = manager.provider("openlibrary") as? OpenLibraryProvider
            val trending = withContext(Dispatchers.IO) {
                withTimeoutOrNull(12_000) { open?.trending()?.books?.take(12) }
            }.orEmpty()
            state.update { it.copy(trending = trending, busy = false,
                message = if (popular.isEmpty() && trending.isEmpty() && (open != null || manager.provider("gutendex") != null))
                    "Couldn’t load highlights. Check your connection or search a different source." else null) }
        }
    }

    fun show(panel: Panel) {
        request?.cancel()
        previous = state.value.panel
        state.update { it.copy(panel = panel, busy = false, message = null, autoOpen = null, suggestions = emptyList()) }
        if (panel == Panel.HOME && state.value.popular.isEmpty() && state.value.trending.isEmpty()) home()
    }

    fun back() {
        val target = when (state.value.panel) {
            Panel.DOWNLOADS -> previous
            Panel.SETTINGS, Panel.SEARCH -> Panel.HOME
            Panel.DETAILS -> returnTo
            Panel.RESULTS -> Panel.SEARCH
            Panel.HOME -> return
        }
        show(target)
    }

    fun edit(query: SearchQuery) {
        request?.cancel()
        state.update { it.copy(query = query, suggestions = emptyList(), message = null) }
        if (query.text.trim().length < 3 || query.isbn != null) return
        val manager = state.value.providers ?: return
        request = runSafely {
            delay(375)
            val primary = manager.active.firstOrNull { query.source == null || it.info.id == query.source }
                ?: return@runSafely
            if (primary.info.id !in setOf("gutendex", "openlibrary", "google")) return@runSafely
            val page = manager.search.search(query.copy(source = primary.info.id))
            state.update { it.copy(suggestions = page.books.map { b -> b.title }.distinct().take(4)) }
        }
    }

    fun search(query: SearchQuery = state.value.query, more: Boolean = false) {
        val manager = state.value.providers ?: return
        request?.cancel()
        val old = if (more) state.value.results.books else emptyList()
        if (!more) submitted = query.copy(cursor = null)
        val q = if (more) submitted.copy(cursor = state.value.results.next,
            source = state.value.results.source ?: submitted.source) else submitted
        state.update { it.copy(panel = Panel.RESULTS, query = submitted, busy = true,
            results = Page(old), suggestions = emptyList(), message = null) }
        if (!more && q.text.isNotBlank()) runSafely {
            preferences.editDiscoverHistory { it.copy(searches = (listOf(q.text) + it.searches).distinct().take(12)) }
        }
        request = runSafely {
            val result = manager.search.search(q)
            val merged = withContext(Dispatchers.Default) { (old + result.books).distinctBooks() }
            state.update { it.copy(results = result.copy(books = merged,
                next = result.next ?: q.cursor?.takeIf { result.warnings.isNotEmpty() }), busy = false) }
        }
    }

    fun select(book: OnlineBook) {
        if (book.access == Access.CATALOG) {
            search(SearchQuery(source = book.source, feed = book.details))
            return
        }
        request?.cancel()
        if (state.value.panel != Panel.DETAILS) returnTo = state.value.panel
        val manager = state.value.providers ?: return
        val provider = manager.provider(book.source) ?: return
        state.update { it.copy(panel = Panel.DETAILS, selected = book, busy = true, message = null, related = emptyList()) }
        runSafely {
            preferences.editDiscoverHistory { history ->
                val summary = book.copy(description = book.description.take(1200), links = emptyList())
                // Keep acquisition URLs out of preferences. Re-resolve older results on selection.
                history.copy(recent = (listOf(summary) + history.recent).distinctBy { it.key }.take(12))
            }
        }
        request = runSafely {
            val details = withContext(Dispatchers.IO) {
                withTimeoutOrNull(15_000) { provider.details(book) } ?: throw OnlineError(Problem.PROVIDER)
            }
            val related = (state.value.results.books + state.value.popular + state.value.trending)
                .filter { it.author == book.author && it.author.isNotBlank() && it.key != book.key }.distinctBooks()
            state.update { it.copy(selected = details, busy = false, related = related) }
        }
    }

    fun recent(book: OnlineBook) {
        if (book.access != Access.DOWNLOAD || book.details != null) return select(book)
        val known = (state.value.results.books + state.value.popular).find { it.key == book.key }
        if (known != null) return select(known)
        val manager = state.value.providers ?: return
        request?.cancel()
        request = runSafely {
            val matches = manager.search.search(SearchQuery(text = book.title, source = book.source))
            val found = matches.books.firstOrNull { it.key == book.key } ?: throw OnlineError(Problem.PROVIDER)
            select(found)
        }
    }

    fun addToQueue(book: OnlineBook) {
        runSafely {
            withContext(Dispatchers.IO) {
                val local = downloads.tasks.value.firstOrNull { it.key == book.key && it.bookId != null }?.bookId
                if (local != null && app.bookRepository.bookById(local) != null) {
                    app.bookRepository.addLibraryBookToReadingQueue(local)
                } else {
                    app.bookRepository.saveReadingQueueEntry(null, book.title.take(ReadingQueueEntry.TITLE_LIMIT),
                        book.author.take(ReadingQueueEntry.AUTHOR_LIMIT), "")
                }
            }
            state.update { it.copy(message = "Added to reading queue") }
        }
    }

    fun download(book: OnlineBook, format: Format, read: Boolean) {
        val link = state.value.providers?.provider(book.source)?.download(book, format) ?: return
        runSafely {
            val id = downloads.enqueue(book, link)
            val task = downloads.tasks.value.firstOrNull { it.id == id }
            if (task?.active == false) downloads.change(id, DownloadAction.RESUME)
            show(Panel.DOWNLOADS)
            if (read) state.update { it.copy(autoOpen = id) }
        }
    }

    fun change(id: String, action: DownloadAction) {
        runSafely { downloads.change(id, action) }
    }

    fun opened() = state.update { it.copy(autoOpen = null) }

    fun clearMessage() = state.update { it.copy(message = null) }

    suspend fun cover(url: String): ByteArray? = covers.withPermit {
        try {
            withTimeoutOrNull(10_000) { app.onlineClient.bytes(url, image = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
