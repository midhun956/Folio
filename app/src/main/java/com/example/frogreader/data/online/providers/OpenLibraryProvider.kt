package com.example.frogreader.data.online.providers

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.Capability.*
import java.util.Locale
import kotlinx.serialization.json.jsonObject

class OpenLibraryProvider(private val http: NetworkClient) : BookProvider {
    override val info = ProviderInfo("openlibrary", "Open Library", TITLE, AUTHOR, LANGUAGE, ISBN, YEAR, TRENDING, CATEGORY)

    override suspend fun search(query: SearchQuery): Page {
        val number = query.cursor?.toInt() ?: 1
        val lang = query.language.takeIf { it.length == 2 }?.let {
            runCatching { Locale.forLanguageTag(it).isO3Language }.getOrNull()
        } ?: query.language
        val address = url("https://openlibrary.org/search.json",
            "q" to query.text.takeIf { query.isbn == null }, "isbn" to query.isbn,
            "author" to query.author, "subject" to query.category, "language" to lang,
            "first_publish_year" to query.year, "page" to number.toString(), "limit" to "24",
            "fields" to "key,title,cover_i,author_name,language,first_publish_year,ebook_access,publisher,isbn,edition_count")
        return parse(http.text(address), number)
    }

    suspend fun trending() = parse(http.text("https://openlibrary.org/trending/daily.json?limit=12"), 1, "works")

    internal fun parse(payload: String, number: Int, field: String = "docs"): Page {
        val data = payload.json()
        val books = data.required(field).map {
            val row = it.jsonObject
            val id = row.field("key").substringAfterLast('/')
            require(id.matches(Regex("OL[0-9]+W")))
            val page = "https://openlibrary.org/works/$id"
            OnlineBook(info.id, id, row.field("title"), row.strings("author_name").joinToString(),
                cover = row.str("cover_i").toLongOrNull()?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" },
                language = row.strings("language").take(12).joinToString(),
                year = row.str("first_publish_year"), publisher = row.strings("publisher").firstOrNull().orEmpty(),
                isbn = row.strings("isbn").firstOrNull().orEmpty(),
                edition = row.str("edition_count").takeIf(String::isNotBlank)?.let { "$it editions" }.orEmpty(),
                page = page, details = "$page.json",
                access = when (row.str("ebook_access")) {
                    "borrowable" -> Access.BORROW
                    "public" -> Access.PREVIEW
                    else -> Access.METADATA
                })
        }
        return Page(books, if ((data.str("numFound").toIntOrNull() ?: 0) > number * 24) (number + 1).toString() else null)
    }

    override suspend fun details(book: OnlineBook): OnlineBook {
        val data = http.text(book.details ?: return book).json()
        return book.copy(description = data.str("description").ifBlank { data.obj("description").str("value") }.take(6000),
            cover = book.cover?.replace("-M.jpg", "-L.jpg"))
    }
}
