package com.example.frogreader.data.online

import com.example.frogreader.data.online.download.*
import com.example.frogreader.data.online.network.*
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class TransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val part by lazy { temp.newFile("book.part") }
    private val link by lazy { Acquisition(Format.EPUB, server.url("/book").toString()) }
    private fun transfer() = Transfer(NetworkClient { it.host == "localhost" && it.port == server.port })

    @After fun close() { server.shutdown() }

    private fun partial() {
        part.writeText("abc")
        File(part.path + ".etag").writeText("\"v1\"")
    }

    @Test fun resumeAfterInterruptionAndProcessRestart() = runBlocking {
        val original = "0123456789".repeat(2048)
        server.enqueue(MockResponse().setHeader("ETag", "\"v1\"").setBody(original)
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertTrue(runCatching { transfer().fetch(link, part) }.isFailure)
        val offset = part.length().toInt()
        assertTrue(offset in 1 until original.length)
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"")
            .setHeader("Content-Range", "bytes $offset-${original.lastIndex}/${original.length}")
            .setBody(original.drop(offset)))
        transfer().fetch(link, part)
        server.takeRequest()
        val request = server.takeRequest()
        assertEquals("bytes=$offset-", request.getHeader("Range"))
        assertEquals("\"v1\"", request.getHeader("If-Range"))
        assertEquals(original, part.readText())
    }

    @Test fun rangeNotSatisfiableAndChangedEntitiesRestart() = runBlocking {
        for (bad in listOf(MockResponse().setResponseCode(416),
            MockResponse().setResponseCode(206).setHeader("ETag", "\"v2\"").setHeader("Content-Range", "bytes 3-5/6").setBody("def"),
            MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"").setHeader("Content-Range", "bytes 1-3/4").setBody("def"))) {
            partial()
            server.enqueue(bad)
            server.enqueue(MockResponse().setBody("new"))
            transfer().fetch(link, part)
            assertEquals("new", part.readText())
            assertNotNull(server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    @Test fun ignoredRangeTruncatesOldBytes() = runBlocking {
        partial()
        server.enqueue(MockResponse().setBody("xyz"))
        transfer().fetch(link, part)
        assertEquals("xyz", part.readText())
    }

    @Test fun cancelBlockedRequestAndRetry() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val address = link
        val work = launch(Dispatchers.IO) { transfer().fetch(address, part) }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withTimeout(3000) { work.cancelAndJoin() }
        server.enqueue(MockResponse().setBody("retry"))
        transfer().fetch(address, part)
        assertEquals("retry", part.readText())
    }

    @Test fun rejectsErrorPagesAndInvalidLengths() = runBlocking {
        for (response in listOf(MockResponse().setBody("<html>").setHeader("Content-Type", "text/html"),
            MockResponse().setResponseCode(404), MockResponse().setBody(""),
            MockResponse().setBody("short"))) {
            server.enqueue(response)
            assertTrue(runCatching { transfer().fetch(link.copy(size = 32), part) }.isFailure)
        }
        for (text in listOf("<html>Oops", """{"error":42}""", "")) {
            part.writeText(text)
            assertEquals(Problem.INVALID, runCatching { FileValidator.verify(part, link) }.exceptionOrNull()?.problem())
        }
    }

    @Test fun checksumCorruptionAndUnsafePathsFailClosed() = runBlocking {
        fun archive(name: String) {
            ZipOutputStream(part.outputStream()).use {
                it.putNextEntry(ZipEntry(name))
                it.write("data".toByteArray())
                it.closeEntry()
            }
        }
        archive("book.opf")
        assertEquals(Problem.CHECKSUM, runCatching {
            FileValidator.verify(part, link.copy(sha256 = "00".repeat(32)))
        }.exceptionOrNull()?.problem())
        part.writeBytes(part.readBytes().dropLast(12).toByteArray())
        assertEquals(Problem.ARCHIVE, runCatching { FileValidator.verify(part, link) }.exceptionOrNull()?.problem())
        archive("../secret")
        assertTrue(runCatching { FileValidator.verify(part, link) }.isFailure)
        archive("META-INF/rights.xml")
        assertEquals(Problem.DRM, runCatching { FileValidator.verify(part, link) }.exceptionOrNull()?.problem())
    }
}
