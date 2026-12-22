@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.frogreader.ui.discover

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.example.frogreader.data.online.*
import com.example.frogreader.ui.library.FrogSearchField

@Composable
internal fun DiscoverScreen(
    settingsOnly: Boolean,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    vm: DiscoverViewModel = viewModel(),
) {
    LaunchedEffect(vm) { vm.start(settingsOnly) }
    val state by vm.ui.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val back = { if (settingsOnly || state.panel == Panel.HOME) onBack() else vm.back() }
    BackHandler(!settingsOnly && state.panel != Panel.HOME) { vm.back() }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snack.showSnackbar(it)
            vm.clearMessage()
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = { Text(state.panel.title) },
                navigationIcon = {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                },
                actions = {
                    if (state.panel !in listOf(Panel.DOWNLOADS, Panel.SETTINGS)) {
                        IconButton({ vm.show(Panel.DOWNLOADS) }) { Icon(Icons.Rounded.Download, "Downloads") }
                    }
                    if (state.panel == Panel.HOME) {
                        IconButton({ vm.show(Panel.SETTINGS) }) { Icon(Icons.Rounded.Tune, "Discover settings") }
                    }
                },
            )
        },
    ) { padding ->
        val settings = state.settings
        val providers = state.providers
        if (settings == null || providers == null) {
            LinearProgressIndicator(Modifier.padding(padding).fillMaxWidth())
            return@Scaffold
        }
        val recent = remember(history, providers) { history.recent.filter { providers.provider(it.source) != null } }
        val recommended = remember(recent, state.popular, state.trending) {
            val authors = recent.map { it.author }.filter { it.isNotBlank() }.toSet()
            (state.popular + state.trending).filter { book ->
                book.author in authors && recent.none { it.key == book.key }
            }.take(8)
        }
        AnimatedContent(state.panel, Modifier.padding(padding).fillMaxSize().imePadding(), label = "Discover") { panel ->
            when (panel) {
                Panel.HOME -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    if (providers.active.isEmpty()) {
                        item {
                            EmptyState("Online discovery is off. Your library stays available offline.", "Manage sources") {
                                vm.show(Panel.SETTINGS)
                            }
                        }
                    } else {
                        item {
                            FrogSearchField("", {}, "Title, author or ISBN", Modifier.padding(horizontal = 16.dp),
                                enabled = false, onClick = { vm.show(Panel.SEARCH) },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                        }
                        item {
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf("Fiction", "Mystery", "Fantasy", "Science", "History", "Romance", "Poetry"),
                                    key = { it }) { genre ->
                                    SuggestionChip({ vm.search(SearchQuery(category = genre)) }, { Text(genre) })
                                }
                            }
                        }
                        if (state.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        if (state.popular.isNotEmpty()) item("popular") { Shelf("Popular", state.popular, vm) }
                        if (state.trending.isNotEmpty()) item("trending") { Shelf("Trending", state.trending, vm) }
                        if (recommended.isNotEmpty()) item("recommended") { Shelf("More from authors you viewed", recommended, vm) }
                        if (recent.isNotEmpty()) item("recent") { Shelf("Recently viewed", recent, vm, vm::recent) }
                        if (!state.busy && state.popular.isEmpty() && state.trending.isEmpty()) {
                            item { EmptyState("Search your enabled catalogs or browse a personal feed.", "Search") { vm.show(Panel.SEARCH) } }
                        }
                    }
                }
                Panel.SEARCH -> SearchScreen(vm, state, history)
                Panel.RESULTS -> Results(vm, state)
                Panel.DETAILS -> state.selected?.let { Details(vm, it, state, onOpen) }
                Panel.DOWNLOADS -> Downloads(vm, state.autoOpen, onOpen)
                Panel.SETTINGS -> SourceSettings(vm, settings, providers)
            }
        }
    }
}

@Composable
private fun SearchScreen(vm: DiscoverViewModel, state: Discovery, history: History) {
    val q = state.query
    val browse = q.source?.let { state.providers?.provider(it) } is com.example.frogreader.data.online.providers.OpdsProvider
    val valid = (q.text.isNotBlank() || q.author.isNotBlank() || browse || q.source == "gutendex") &&
        (q.year.isBlank() || q.year.length == 4)
    fun submit() {
        if (valid) vm.search(q.copy(text = q.text.trim(), author = q.author.trim(), category = "", feed = null))
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            OutlinedTextField(q.text, { vm.edit(q.copy(text = it.take(240))) }, Modifier.fillMaxWidth(),
                singleLine = true, label = { Text("Title, author or ISBN") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }))
        }
        items(state.suggestions, key = { "suggest-$it" }) { suggestion ->
            Text(suggestion, Modifier.fillMaxWidth().clickable { vm.search(q.copy(text = suggestion, category = "")) }
                .padding(8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        item {
            OutlinedTextField(q.author, { vm.edit(q.copy(author = it.take(120))) }, Modifier.fillMaxWidth(),
                label = { Text("Author") }, singleLine = true)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(q.language, { vm.edit(q.copy(language = it.filter(Char::isLetter).take(3))) },
                    Modifier.weight(1f), label = { Text("Language (en)") }, singleLine = true)
                OutlinedTextField(q.year, { vm.edit(q.copy(year = it.filter(Char::isDigit).take(4))) },
                    Modifier.weight(1f), label = { Text("Year") }, singleLine = true)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Format.entries.forEach { format ->
                    FilterChip(q.format == format,
                        { vm.edit(q.copy(format = if (q.format == format) null else format)) }, { Text(format.name) })
                }
                TextButton({ vm.edit(SearchQuery()) }) { Text("Reset") }
            }
        }
        item { Text("Source", style = MaterialTheme.typography.titleMedium) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(q.source == null, { vm.edit(q.copy(source = null)) }, { Text("Automatic") })
                state.providers?.active?.forEach { provider ->
                    FilterChip(q.source == provider.info.id, { vm.edit(q.copy(source = provider.info.id, feed = null)) },
                        { Text(provider.info.name) })
                }
            }
        }
        item { Button({ submit() }, Modifier.fillMaxWidth(), enabled = valid) {
            Text(if (browse && q.terms.isEmpty()) "Browse catalog" else "Search")
        } }
        if (history.searches.isNotEmpty()) item { Text("Recent searches", style = MaterialTheme.typography.titleMedium) }
        items(history.searches, key = { "history-$it" }) { text ->
            Text(text, Modifier.fillMaxWidth().clickable { vm.search(SearchQuery(text = text)) }.padding(10.dp))
        }
    }
}

@Composable
private fun Results(vm: DiscoverViewModel, state: Discovery) {
    val result = state.results
    LazyVerticalGrid(GridCells.Adaptive(138.dp), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (result.warnings.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Text(result.warnings.joinToString("\n"), color = MaterialTheme.colorScheme.error)
        }
        items(result.books, key = { it.key }) { book ->
            BookTile(book, vm, Modifier.fillMaxWidth()) { vm.select(book) }
        }
        if (state.busy) items(6) {
            Box(Modifier.fillMaxWidth().aspectRatio(.7f).clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
        } else item(span = { GridItemSpan(maxLineSpan) }) {
            when {
                result.next != null -> Button({ vm.search(more = true) }) { Text("Load more") }
                result.books.isEmpty() -> EmptyState("No matches. Try fewer filters or another source.", "Edit search") {
                    vm.show(Panel.SEARCH)
                }
                else -> TextButton({ vm.show(Panel.SEARCH) }) { Text("Edit search") }
            }
        }
    }
}

@Composable
internal fun EmptyState(text: String, button: String, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        FilledTonalButton(click) { Text(button) }
    }
}

@Composable
internal fun Shelf(title: String, books: List<OnlineBook>, vm: DiscoverViewModel, click: (OnlineBook) -> Unit = vm::select) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(books, key = { it.key }) { book ->
                BookTile(book, vm, Modifier.width(130.dp)) { click(book) }
            }
        }
    }
}

@Composable
private fun BookTile(book: OnlineBook, vm: DiscoverViewModel, modifier: Modifier, click: () -> Unit) {
    Column(modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = click),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Cover(book, vm, Modifier.fillMaxWidth())
        Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.bodySmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (book.details != null && book.source == "gutenberg") "View formats" else book.access.label,
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun Cover(book: OnlineBook, vm: DiscoverViewModel, modifier: Modifier) {
    val image by produceState<ByteArray?>(null, book.cover) {
        value = null
        book.cover?.let { value = vm.cover(it) }
    }
    Box(modifier.aspectRatio(.69f).clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        if (image == null) Icon(Icons.AutoMirrored.Rounded.MenuBook, null, Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.onSecondaryContainer)
        else AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
