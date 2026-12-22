package com.example.frogreader.data.online

import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.online.providers.*
import com.example.frogreader.data.online.repository.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DiscoveryTest {
    private val http = NetworkClient()
    private val book = OnlineBook("test", "1", "Anna", "Leo")
    private fun provider(id: String, search: suspend (SearchQuery) -> Page) = object : BookProvider {
        override val info = ProviderInfo(id, id, Capability.TITLE)
        override suspend fun search(query: SearchQuery) = search.invoke(query)
    }

    @Test fun fallbackTimeoutPaginationAndManualSelection() = runBlocking {
        val providers = listOf(
            provider("offline") { throw IOException() },
            provider("timeout") { delay(5000); Page(emptyList()) },
            provider("empty") { Page(emptyList()) },
            provider("test") {
                if (it.cursor == null) Page(listOf(book, book), "2")
                else Page(listOf(book.copy(id = "2")))
            },
        )
        val manager = SearchManager(providers, 100)
        val results = manager.search(SearchQuery("Anna"))
        assertEquals(listOf(book), results.books)
        assertEquals(2, results.warnings.size)
        val page = manager.search(SearchQuery("Anna", cursor = results.next, source = "test"))
        assertEquals("2", page.books.single().id)
        assertNull(page.next)
        assertTrue(manager.search(SearchQuery("Anna", source = "empty")).books.isEmpty())
        assertEquals(1, manager.search(SearchQuery("Anna", source = "offline")).warnings.size)
    }

    @Test fun cancellationStopsFallback() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val task = launch {
            SearchManager(listOf(provider("one") { entered.complete(Unit); awaitCancellation() },
                provider("two") { error("should not be reached") })).search(SearchQuery("x"))
        }
        entered.await()
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
    }

    @Test fun parsesGutendexAndRejectsMalformedMetadata() {
        val gutendex = GutendexProvider(http)
        val page = gutendex.parse("""{"next":"https://gutendex.com/books/?page=2",
          "results":[{"id":42,"title":"Example","authors":[{"name":"Jane"}],"copyright":false,
          "formats":{"application/epub+zip":"https://www.gutenberg.org/ebooks/42.epub"}}]}""")
        assertEquals("2", page.next)
        assertEquals(Format.EPUB, page.books.single().links.single().format)
        assertTrue(runCatching { gutendex.parse("""{"error":true}""") }.isFailure)
        assertTrue(runCatching { gutendex.parse("<html>") }.isFailure)
        assertNull(secureUrl("http://example.com"))
        assertNull(secureUrl("https://user:pass@example.com"))
    }

    @Test fun opdsSeparatesLicensingAndResolvesRelativeLinks() {
        val feed = "https://catalog.example/opds/"
        val opds = OpdsProvider(http, Catalog("home", "My books", feed))
        val page = opds.parse("""<feed xmlns="http://www.w3.org/2005/Atom">
          <link rel="next" href="?page=2"/>
          <entry><title>Alpha</title><id>a</id><author><name>Jane</name></author>
          <link rel="http://opds-spec.org/acquisition/open-access" type="application/pdf" length="123" href="file"/>
          <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="http://unsafe/"/></entry>
          <entry><title>Beta</title><id>b</id><link rel="http://opds-spec.org/acquisition/borrow"
             type="application/pdf" href="loan"/></entry>
          </feed>""", feed, SearchQuery())
        assertEquals(Acquisition(Format.PDF, feed + "file", 123), page.books.first().links.single())
        assertEquals(Access.BORROW, page.books.last().access)
        assertTrue(page.books.last().links.isEmpty())
        assertEquals(feed + "?page=2", page.next)
    }

    @Test fun openLibraryNeverInfersDownloadFromAvailability() {
        val result = OpenLibraryProvider(http).parse("""{"numFound":30,"docs":[
          {"key":"/works/OL45W","title":"Example","ebook_access":"borrowable","has_fulltext":true}]}""", 1)
        assertEquals("2", result.next)
        assertEquals(Access.BORROW, result.books.single().access)
        assertTrue(result.books.single().links.isEmpty())
    }
}
