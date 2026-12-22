package com.example.frogreader.data.online.download

import com.example.frogreader.data.online.Acquisition
import com.example.frogreader.data.online.network.*
import java.io.File
import java.io.IOException
import java.net.ProtocolException
import kotlinx.coroutines.*
import okhttp3.CacheControl
import okhttp3.Request
import okhttp3.Response

data class Progress(val received: Long, val total: Long?, val speed: Long)

class Transfer(private val http: NetworkClient) {
    suspend fun fetch(link: Acquisition, part: File, report: (Progress) -> Unit = {}) = withContext(Dispatchers.IO) {
        val validator = File(part.path + ".etag")
        val previous = validator.takeIf { it.isFile }?.readText()?.takeIf { strong(it) }
        if ((link.size ?: 0) > FileValidator.MAX_BYTES) throw OnlineError(Problem.LIMIT)
        // Only append after an exact range response for the same strong entity.
        repeat(2) { attempt ->
            val offset = if (attempt == 0 && previous != null) part.length() else 0L
            val request = Request.Builder().url(link.url).header("Accept-Encoding", "identity")
                .cacheControl(CacheControl.Builder().noStore().build())
            if (offset > 0) request.header("Range", "bytes=$offset-").header("If-Range", previous!!)
            val job = currentCoroutineContext().job
            val success = http.request(request.build()) { response ->
                val tag = response.header("ETag")
                val resume = response.code == 206 && offset > 0
                if (response.code == 416 && offset > 0) return@request false
                if (response.code != 200 && !resume) throw OnlineError(
                    if (response.code >= 500 || response.code == 429) Problem.PROVIDER else Problem.INVALID)
                val body = response.body ?: throw OnlineError(Problem.INVALID)
                val mime = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
                if (mime.contains("html") || mime.contains("json") || mime.startsWith("text/") ||
                    response.header("Content-Encoding")?.lowercase() !in listOf(null, "identity")) {
                    throw OnlineError(Problem.INVALID)
                }
                val length = body.contentLength().takeIf { it >= 0 }
                val total = if (resume) {
                    if (tag != previous) return@request false
                    rangeTotal(response, offset, length) ?: return@request false
                } else length ?: link.size
                if (total != null && total > FileValidator.MAX_BYTES) throw OnlineError(Problem.LIMIT)
                if (link.size != null && total != link.size) throw OnlineError(Problem.INCOMPLETE)
                val start = if (resume) offset else 0L
                if (part.parentFile!!.usableSpace < (total ?: 0) - start + 1_048_576) throw OnlineError(Problem.STORAGE)
                if (!resume) {
                    // Invalidate old bytes before publishing a new validator, even across process death.
                    part.outputStream().close()
                    if (tag != null && strong(tag)) validator.writeText(tag) else validator.delete()
                }
                var received = start
                var last = System.nanoTime()
                var sample = start
                val buffer = ByteArray(65536)
                val input = body.byteStream()
                java.io.FileOutputStream(part, resume).use { output ->
                    while (true) {
                        job.ensureActive()
                        val n = try {
                            input.read(buffer)
                        } catch (_: ProtocolException) {
                            throw OnlineError(Problem.INCOMPLETE)
                        } catch (_: IOException) {
                            throw OnlineError(Problem.NETWORK)
                        }
                        if (n < 0) break
                        received += n
                        if (received > FileValidator.MAX_BYTES) throw OnlineError(Problem.LIMIT)
                        if (total != null && received > total) throw OnlineError(Problem.INVALID)
                        output.write(buffer, 0, n)
                        val now = System.nanoTime()
                        if (now - last >= 750_000_000L) {
                            report(Progress(received, total, (received - sample) * 1_000_000_000L / (now - last)))
                            last = now
                            sample = received
                        }
                    }
                    output.fd.sync()
                }
                if (received == 0L) throw OnlineError(Problem.INVALID)
                if (total != null && received != total) throw OnlineError(Problem.INCOMPLETE)
                report(Progress(received, total, 0))
                true
            }
            if (success) return@withContext
            validator.delete()
        }
        throw OnlineError(Problem.INCOMPLETE)
    }

    private fun strong(value: String) = value.length in 2..512 && value.startsWith('"') && value.endsWith('"')

    private fun rangeTotal(response: Response, start: Long, length: Long?): Long? {
        val match = Regex("""bytes (\d+)-(\d+)/(\d+)""").matchEntire(response.header("Content-Range").orEmpty())
            ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        return total.takeIf {
            start < total && match.groupValues[1].toLongOrNull() == start &&
                match.groupValues[2].toLongOrNull() == total - 1 && (length == null || length == total - start)
        }
    }
}
