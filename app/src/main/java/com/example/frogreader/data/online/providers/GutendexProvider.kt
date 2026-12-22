package com.example.frogreader.data.online.providers

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.Capability.*
import kotlinx.serialization.json.jsonObject

class GutendexProvider(private val http: NetworkClient) : BookProvider {
    override val info = ProviderInfo("gutendex", "Gutendex", TITLE, AUTHOR, LANGUAGE, DOWNLOAD, POPULAR, CATEGORY)

    override suspend fun search(query: SearchQuery): Page {
        val address = url("https://gutendex.com/books/",
            "search" to query.terms, "languages" to query.language.lowercase(),
            "topic" to query.category, "page" to query.cursor,
            "mime_type" to query.format?.mime)
        return parse(http.text(address))
    }

    internal fun parse(payload: String): Page {
        val data = payload.json()
        val books = data.required("results").mapNotNull {
            val row = it.jsonObject
            if (row.str("copyright") != "false") return@mapNotNull null
            val id = row.field("id").toLong().toString()
            val formats = row.obj("formats")
            val links = Format.entries.mapNotNull { format ->
                formats.link(format.mime)?.takeIf {
                    secureUrl(it)?.host in setOf("www.gutenberg.org", "gutenberg.org")
                }?.let { Acquisition(format, it) }
            }
            OnlineBook(info.id, id, row.field("title"),
                author = row.list("authors").joinToString { it.jsonObject.str("name") },
                cover = formats.link("image/jpeg"),
                description = row.strings("summaries").firstOrNull().orEmpty().take(5000),
                language = row.strings("languages").joinToString(),
                publisher = "Project Gutenberg", edition = "Gutenberg #$id",
                page = "https://www.gutenberg.org/ebooks/$id", links = links)
        }
        return Page(books, secureUrl(data.str("next"))?.queryParameter("page"))
    }
}
