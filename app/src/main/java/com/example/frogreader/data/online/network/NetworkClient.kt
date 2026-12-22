package com.example.frogreader.data.online.network

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class Problem(val label: String) {
    NETWORK("Network unavailable. Check your connection."),
    PROVIDER("Provider unavailable. Try another source or retry later."),
    INVALID("Invalid response from the provider."),
    INCOMPLETE("Incomplete download. Retry to continue."),
    CHECKSUM("Checksum mismatch. The file was discarded."),
    ARCHIVE("Corrupt or unsafe archive."),
    FORMAT("Unsupported ebook format."),
    DRM("DRM-protected content cannot be imported."),
    STORAGE("Insufficient storage. Free some space and retry."),
    LIMIT("This book exceeds the reader’s safety limits."),
    IMPORT("Could not import this book."),
    DISABLED("This source is disabled."),
}

class OnlineError(val reason: Problem) : IOException(reason.label)

fun Throwable.problem(): Problem = when {
    this is OnlineError -> reason
    message?.contains("ENOSPC") == true || message?.contains("No space left") == true -> Problem.STORAGE
    this is IOException -> Problem.NETWORK
    else -> Problem.INVALID
}

fun secureUrl(value: String?): HttpUrl? = value?.takeIf { it.length <= 4096 }
    ?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }

class NetworkClient(
    cacheDir: File? = null,
    private val permitted: (HttpUrl) -> Boolean = { secureUrl(it.toString()) != null },
) {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .apply { if (cacheDir != null) cache(Cache(cacheDir, 24L * 1024 * 1024)) }
        .build()
    private val openLibrary = Mutex()
    private var nextCall = 0L

    private suspend fun throttle(url: HttpUrl) {
        if (url.host == "openlibrary.org") openLibrary.withLock {
            delay((nextCall - System.nanoTime()) / 1_000_000)
            nextCall = System.nanoTime() + 1_010_000_000L
        }
    }

    // The cancellation hook stays active while consuming the body, including blocked reads.
    suspend fun <T : Any> request(
        request: Request,
        consume: (Response) -> T,
    ): T = withContext(Dispatchers.IO) {
        var current = request.newBuilder()
            .header("User-Agent", "Folio/1.0 (+https://github.com/midhun956/Folio)").build()
        repeat(5) {
            if (!permitted(current.url)) throw OnlineError(Problem.INVALID)
            throttle(current.url)
            val call = client.newCall(current)
            var redirect: HttpUrl? = null
            val result = suspendCancellableCoroutine<T?> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    val value = call.execute().use { response ->
                        if (response.isRedirect) {
                            redirect = response.header("Location")?.let(current.url::resolve)
                                ?: throw OnlineError(Problem.INVALID)
                            null
                        } else consume(response)
                    }
                    continuation.resumeWith(Result.success(value))
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
            if (result != null) return@withContext result
            val target = redirect ?: throw OnlineError(Problem.INVALID)
            // A private feed may carry an access token in its path. Never forward credentials.
            val builder = current.newBuilder().url(target)
            if (target.host != current.url.host || target.port != current.url.port) {
                builder.removeHeader("Authorization").removeHeader("X-Goog-Api-Key")
            }
            current = builder.build()
        }
        throw OnlineError(Problem.INVALID)
    }

    suspend fun bytes(url: String, key: String? = null, image: Boolean = false): ByteArray {
        val builder = Request.Builder().url(url)
        if (key != null) builder.header("X-Goog-Api-Key", key).cacheControl(CacheControl.Builder().noStore().build())
        return request(builder.build()) { response ->
            if (response.code != 200) throw OnlineError(Problem.PROVIDER)
            val body = response.body ?: throw OnlineError(Problem.INVALID)
            val limit = if (image) 2_097_152L else 4_194_304L
            if (body.contentLength() > limit || body.source().request(limit + 1)) throw OnlineError(Problem.LIMIT)
            if (image && body.contentType()?.type != "image") throw OnlineError(Problem.INVALID)
            body.bytes().also { if (it.isEmpty()) throw OnlineError(Problem.INVALID) }
        }
    }

    suspend fun text(url: String, key: String? = null) = bytes(url, key).toString(Charsets.UTF_8)
}
