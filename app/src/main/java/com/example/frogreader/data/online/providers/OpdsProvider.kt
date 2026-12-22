package com.example.frogreader.data.online.providers

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.Capability.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

class OpdsProvider(private val http: NetworkClient, private val catalog: Catalog) : BookProvider {
    private val gutenberg = catalog.id == "gutenberg"
    override val info = if (gutenberg) ProviderInfo(catalog.id, catalog.name, TITLE, AUTHOR, DOWNLOAD)
        else ProviderInfo(catalog.id, catalog.name, TITLE, AUTHOR, ISBN, YEAR, LANGUAGE, DOWNLOAD, BROWSE)
    private val origin = catalog.url.toHttpUrl()
    private var cached: Pair<Long, String>? = null

    private fun resolve(base: String, href: String, external: Boolean = false): String? {
        if (href.isBlank()) return null
        val address = secureUrl(base.toHttpUrl().resolve(href)?.toString()) ?: return null
        return address.takeIf { external || (it.host == origin.host && it.port == origin.port) }?.toString()
    }

    override suspend fun search(query: SearchQuery): Page {
        val encoded = java.net.URLEncoder.encode(query.terms, "UTF-8").replace("+", "%20")
        // Local slices retain their feed URL, even when slicing the second remote page.
        val remote = query.cursor?.let { if (it.startsWith("https://")) it else it.substringAfter('|') }
        val address = when {
            remote != null -> resolve(catalog.url, remote) ?: throw OnlineError(Problem.INVALID)
            query.feed != null -> query.feed
            gutenberg -> url(catalog.url, "query" to query.terms)
            else -> catalog.url.replace("{searchTerms}", encoded)
        }
        val cachedFeed = cached?.takeIf { address == catalog.url && System.nanoTime() - it.first < 900_000_000_000L }
        val payload = cachedFeed?.second ?: http.text(address).also {
            if (address == catalog.url && catalog.id == "wiki") cached = System.nanoTime() to it
        }
        return parse(payload, address, query)
    }

    internal fun parse(payload: String, address: String, query: SearchQuery): Page {
        val feed = Jsoup.parse(payload, address, Parser.xmlParser()).children().firstOrNull()
            ?.takeIf { it.normalName() == "feed" } ?: throw OnlineError(Problem.INVALID)
        val localSearch = !gutenberg && !catalog.url.contains("{searchTerms}")
        val items = feed.children().asSequence().filter { it.normalName() == "entry" }.mapNotNull { entry ->
            book(entry, address)
        }.filter { book ->
            (!localSearch || query.text.isBlank() ||
                listOf(book.title, book.author, book.isbn).any { it.contains(query.isbn ?: query.text, true) }) &&
                (query.language.isBlank() || book.language.equals(query.language, true)) &&
                (query.year.isBlank() || query.year == book.year) &&
                book.author.contains(query.author, true)
        }.toList()
        val next = feed.children().firstOrNull { it.attr("rel") == "next" }
            ?.let { resolve(address, it.attr("href")) }
        val offset = query.cursor?.substringBefore('|')?.toIntOrNull() ?: 0
        val cursor = if (offset + 32 < items.size) "${offset + 32}|$address" else next?.takeUnless { it == address }
        return Page(items.drop(offset).take(32), cursor)
    }

    private fun book(entry: Element, base: String): OnlineBook? {
        fun field(name: String) = entry.children().firstOrNull {
            it.normalName().substringAfter(':') == name
        }?.text().orEmpty()
        val title = field("title").takeIf { it.isNotBlank() } ?: return null
        val refs = entry.children().filter { it.normalName() == "link" }
        fun link(rel: String, external: Boolean = false) = refs.firstOrNull { it.attr("rel").endsWith(rel) }
            ?.let { resolve(base, it.attr("href"), external) }
        val links = refs.mapNotNull { ref ->
            val relation = ref.attr("rel").replaceFirst("https://", "http://")
            if (relation != "http://opds-spec.org/acquisition" &&
                relation != "http://opds-spec.org/acquisition/open-access") return@mapNotNull null
            val format = Format.entries.find { it.mime == ref.attr("type").substringBefore(';') } ?: return@mapNotNull null
            val href = resolve(base, ref.attr("href")) ?: return@mapNotNull null
            Acquisition(format, href, ref.attr("length").toLongOrNull(),
                ref.attr("sha256").takeIf { ref.hasAttr("sha256") })
        }.distinctBy { it.format }
        val child = link("subsection") ?: refs.firstOrNull {
            it.attr("rel").isBlank() && it.attr("type").startsWith("application/atom+xml")
        }?.let { resolve(base, it.attr("href")) }
        if (gutenberg && child != null && !child.endsWith(".opds")) return null
        val preview = link("/sample", true)
        val borrow = link("/borrow", true)
        val access = when {
            links.isNotEmpty() -> Access.DOWNLOAD
            borrow != null -> Access.BORROW
            preview != null -> Access.PREVIEW
            child != null && !gutenberg -> Access.CATALOG
            else -> Access.METADATA
        }
        val content = field("content")
        val author = entry.select("author > name").joinToString { it.text() }
            .ifBlank { if (gutenberg && child != null) content else field("creator") }
        val page = refs.firstOrNull { it.attr("type") == "text/html" && it.attr("rel") == "alternate" }
            ?.let { resolve(base, it.attr("href"), true) }
        return OnlineBook(info.id, field("id").ifBlank { child ?: links.firstOrNull()?.url ?: title }, title,
            author, link("/image") ?: link("/thumbnail") ?: link("/cover"),
            field("summary").ifBlank { content }.take(5000),
            field("language").ifBlank { entry.attr("xml:lang") }, field("publisher"),
            field("issued").ifBlank { field("published") }.take(4), field("edition"),
            field("identifier").removePrefix("urn:isbn:").takeIf { it.matches(Regex("[0-9X-]{10,17}")) }.orEmpty(),
            borrow ?: preview ?: page, child, links, access)
    }

    override suspend fun details(book: OnlineBook): OnlineBook {
        val address = book.details ?: return book
        if (!gutenberg) return book
        val entries = parse(http.text(address), address, SearchQuery()).books
        val edition = entries.lastOrNull { it.links.isNotEmpty() } ?: throw OnlineError(Problem.FORMAT)
        return edition.copy(id = book.id, author = book.author, publisher = "Project Gutenberg",
            page = address.removeSuffix(".opds"), details = null)
    }
}
