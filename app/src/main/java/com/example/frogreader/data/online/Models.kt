package com.example.frogreader.data.online

import kotlinx.serialization.Serializable

@Serializable
enum class Access(val label: String) {
    DOWNLOAD("Downloadable"), PREVIEW("Preview"), BORROW("Borrow"), METADATA("Catalog only"), CATALOG("Browse catalog")
}

@Serializable
enum class Format(val mime: String) { EPUB("application/epub+zip"), PDF("application/pdf") }

@Serializable
data class Acquisition(
    val format: Format,
    val url: String,
    val size: Long? = null,
    val sha256: String? = null,
)

@Serializable
data class OnlineBook(
    val source: String,
    val id: String,
    val title: String,
    val author: String = "",
    val cover: String? = null,
    val description: String = "",
    val language: String = "",
    val publisher: String = "",
    val year: String = "",
    val edition: String = "",
    val isbn: String = "",
    val page: String? = null,
    val details: String? = null,
    val links: List<Acquisition> = emptyList(),
    val access: Access = if (links.isEmpty()) Access.METADATA else Access.DOWNLOAD,
) {
    val key get() = "$source:$id"
}

data class SearchQuery(
    val text: String = "",
    val author: String = "",
    val language: String = "",
    val year: String = "",
    val format: Format? = null,
    val source: String? = null,
    val category: String = "",
    val cursor: String? = null,
    val feed: String? = null,
) {
    val isbn get() = text.replace("-", "").replace(" ", "").takeIf {
        it.matches(Regex("""(?:\d{9}[\dXx]|\d{13})"""))
    }
    val terms get() = listOf(text, author).filter(String::isNotBlank).joinToString(" ")
}

data class Page(
    val books: List<OnlineBook>,
    val next: String? = null,
    val warnings: List<String> = emptyList(),
    val source: String? = books.firstOrNull()?.source,
)

@Serializable
data class Catalog(val id: String, val name: String, val url: String)

@Serializable
data class OnlineSettings(
    val enabled: Boolean = true,
    val disabled: Set<String> = setOf("google"),
    val order: List<String> = emptyList(),
    val catalogs: List<Catalog> = emptyList(),
)

@Serializable
data class History(val searches: List<String> = emptyList(), val recent: List<OnlineBook> = emptyList())
