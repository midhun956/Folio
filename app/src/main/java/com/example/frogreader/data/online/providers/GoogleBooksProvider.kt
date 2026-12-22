package com.example.frogreader.data.online.providers

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.Capability.*
import kotlinx.serialization.json.jsonObject

/** Optional. A user-supplied API key lives only in the Discover session. */
class GoogleBooksProvider(private val http: NetworkClient, private val apiKey: String) : BookProvider {
    override val info = ProviderInfo("google", "Google Books", TITLE, AUTHOR, ISBN, LANGUAGE, YEAR, CATEGORY)

    override suspend fun search(query: SearchQuery): Page {
        if (apiKey.isBlank()) throw OnlineError(Problem.DISABLED)
        val start = query.cursor?.toInt() ?: 0
        val terms = listOfNotNull(query.isbn?.let { "isbn:$it" } ?: query.text,
            query.author.ifBlank { null }?.let { "inauthor:\"$it\"" },
            query.category.ifBlank { null }?.let { "subject:$it" }).joinToString(" ").trim()
        val address = url("https://www.googleapis.com/books/v1/volumes",
            "q" to terms, "langRestrict" to query.language, "startIndex" to start.toString(), "maxResults" to "24")
        val data = http.text(address, apiKey).json()
        val total = data.field("totalItems").toInt()
        if (total == 0) return Page(emptyList())
        val books = data.required("items").map {
            val row = it.jsonObject
            val volume = row.obj("volumeInfo")
            val preview = row.obj("accessInfo").str("viewability") in setOf("PARTIAL", "ALL_PAGES")
            OnlineBook(info.id, row.field("id"), volume.field("title"), volume.strings("authors").joinToString(),
                cover = secureUrl(volume.obj("imageLinks").str("thumbnail").replaceFirst("http://", "https://"))?.toString(),
                description = volume.str("description").take(6000), publisher = volume.str("publisher"),
                year = volume.str("publishedDate").take(4), language = volume.str("language"),
                isbn = volume.list("industryIdentifiers").firstOrNull()?.jsonObject?.str("identifier").orEmpty(),
                page = secureUrl(volume.str(if (preview) "previewLink" else "infoLink")
                    .replaceFirst("http://", "https://"))?.toString(),
                access = if (preview) Access.PREVIEW else Access.METADATA)
        }
        return Page(books, if (start + 24 < total) (start + 24).toString() else null)
    }
}
