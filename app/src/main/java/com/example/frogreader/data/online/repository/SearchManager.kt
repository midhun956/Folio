package com.example.frogreader.data.online.repository

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.*
import kotlinx.coroutines.*
import java.util.LinkedHashMap

class SearchManager(
    private val providers: List<BookProvider>,
    private val timeoutMillis: Long = 12_000,
) {
    private val cache = LinkedHashMap<SearchQuery, Pair<Long, Page>>(12, .75f, true)

    suspend fun search(query: SearchQuery): Page = withContext(Dispatchers.IO) {
        val failures = mutableListOf<String>()
        var empty: Page? = null
        val candidates = providers.filter { query.source == null || query.source == it.info.id }
        for (provider in candidates) {
            val features = provider.info.features
            if (query.format != null && Capability.DOWNLOAD !in features ||
                query.isbn != null && Capability.ISBN !in features ||
                query.language.isNotBlank() && Capability.LANGUAGE !in features ||
                query.year.isNotEmpty() && Capability.YEAR !in features ||
                query.category.isNotEmpty() && Capability.CATEGORY !in features) continue
            try {
                val normalized = query.copy(source = provider.info.id)
                val cached = synchronized(cache) { cache[normalized] }
                val page = if (cached != null && System.nanoTime() - cached.first < 300_000_000_000L) {
                    cached.second
                } else withTimeoutOrNull(timeoutMillis) { provider.search(query) }
                    ?: throw OnlineError(Problem.PROVIDER)
                val books = page.books.filter { book ->
                    (query.format == null || book.links.any { it.format == query.format }) &&
                        (query.year.isBlank() || book.year == query.year) &&
                        (query.author.isBlank() || query.author.split(' ').all { book.author.contains(it, true) })
                }.distinctBooks()
                val result = Page(books, page.next, failures.toList(), provider.info.id)
                if (books.isNotEmpty()) {
                    if (failures.isEmpty() && cached?.second !== page) synchronized(cache) {
                        cache[normalized] = System.nanoTime() to result
                        if (cache.size > 12) cache.remove(cache.keys.first())
                    }
                    return@withContext result
                }
                if (empty == null || page.next != null) empty = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += "${provider.info.name} · ${e.problem().label}"
            }
        }
        if (empty == null && failures.isEmpty()) failures += "No enabled source supports these filters."
        (empty ?: Page(emptyList())).copy(warnings = failures)
    }
}

fun List<OnlineBook>.distinctBooks(): List<OnlineBook> {
    val ids = hashSetOf<String>()
    val isbns = hashSetOf<String>()
    return filter { ids.add(it.key) && (it.isbn.isBlank() || isbns.add(it.isbn.replace("-", ""))) }
}
