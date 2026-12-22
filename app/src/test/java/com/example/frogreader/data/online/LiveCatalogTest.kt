package com.example.frogreader.data.online

import com.example.frogreader.data.online.download.FileValidator
import com.example.frogreader.data.online.download.Transfer
import com.example.frogreader.data.online.network.NetworkClient
import com.example.frogreader.data.online.repository.ProviderManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Explicit opt-in only. Normal unit tests never require a third-party service. */
class LiveCatalogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun gutendexAuthor() = runBlocking {
        assumeTrue(System.getenv("FOLIO_LIVE") == "1")
        val manager = ProviderManager(NetworkClient(), OnlineSettings())
        val gutendex = manager.provider("gutendex")!!
        assertTrue(gutendex.search(SearchQuery("Austen")).books.any { it.links.isNotEmpty() })
    }

    @Test fun publicCatalogs() = runBlocking {
        assumeTrue(System.getenv("FOLIO_LIVE") == "1")
        val manager = ProviderManager(NetworkClient(), OnlineSettings())
        for (id in listOf("openlibrary", "gutenberg", "wiki")) {
            val provider = manager.provider(id)!!
            val page = provider.search(SearchQuery(if (id == "wiki") "" else "Pride and Prejudice"))
            assertTrue(id, page.books.isNotEmpty())
            val details = provider.details(page.books.first())
            if (id != "openlibrary") assertTrue(id, details.links.isNotEmpty())
        }
    }

    @Test fun publicDomainDownload() = runBlocking {
        assumeTrue(System.getenv("FOLIO_LIVE") == "1")
        val http = NetworkClient()
        val manager = ProviderManager(http, OnlineSettings())
        val page = manager.search.search(SearchQuery("Pride and Prejudice"))
        val match = page.books.first { it.title.equals("Pride and Prejudice", ignoreCase = true) }
        val provider = requireNotNull(manager.provider(match.source))
        println("Selected ${provider.info.name} after ${page.warnings.size} provider failures")
        val book = provider.details(match)
        val link = requireNotNull(provider.download(book, Format.EPUB))
        val part = temp.newFile("download.part")
        try {
            Transfer(http).fetch(link, part)
        } catch (e: Exception) {
            throw AssertionError("Gutenberg transfer failed", e)
        }
        FileValidator.verify(part, link)
        assertTrue(part.length() > 0)
    }
}
