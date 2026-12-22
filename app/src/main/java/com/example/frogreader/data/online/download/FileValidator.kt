package com.example.frogreader.data.online.download

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import com.example.frogreader.data.parser.ReaderResourceLimits
import com.example.frogreader.data.parser.validateArchiveEntry
import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlinx.coroutines.*

object FileValidator {
    const val MAX_BYTES = 512L * 1024 * 1024

    suspend fun verify(file: File, link: Acquisition) = withContext(Dispatchers.IO) {
        if (file.length() == 0L) throw OnlineError(Problem.INVALID)
        if (file.length() > MAX_BYTES) throw OnlineError(Problem.LIMIT)
        if (link.size != null && file.length() != link.size) throw OnlineError(Problem.INCOMPLETE)
        val buffer = ByteArray(65536)
        val header = file.inputStream().use { input ->
            val n = input.read(buffer)
            if (n <= 0) throw OnlineError(Problem.INVALID)
            val prefix = String(buffer, 0, minOf(n, 1024), Charsets.ISO_8859_1)
            if (link.sha256 != null) {
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(buffer, 0, n)
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!hash.equals(link.sha256, ignoreCase = true)) throw OnlineError(Problem.CHECKSUM)
            }
            prefix
        }
        if (header.trimStart().firstOrNull() in listOf('<', '{', '[')) throw OnlineError(Problem.INVALID)
        when (link.format) {
            Format.PDF -> if (!header.startsWith("%PDF-")) throw OnlineError(Problem.FORMAT)
            Format.EPUB -> {
                if (!header.startsWith("PK\u0003\u0004")) throw OnlineError(Problem.FORMAT)
                checkArchive(file, buffer)
            }
        }
    }

    // ZipFile verifies the directory, but does not guarantee entry CRCs on every platform.
    // Package semantics (including OPF recovery and obfuscated fonts) belong to the reader.
    private suspend fun checkArchive(file: File, buffer: ByteArray) {
        val limits = ReaderResourceLimits.DEFAULT
        try {
            ZipFile(file).use { archive ->
                if (archive.size() !in 1..limits.maxArchiveEntries) throw OnlineError(Problem.LIMIT)
                var total = 0L
                val names = HashSet<String>()
                for (entry in archive.entries()) {
                    if (!names.add(entry.name)) throw OnlineError(Problem.ARCHIVE)
                    validateArchiveEntry(entry.name, entry.size, entry.compressedSize,
                        limits.maxArchiveReadBytes - total, "download", limits)
                    if (entry.name.equals("META-INF/rights.xml", true) ||
                        entry.name.equals("META-INF/license.lcpl", true)) throw OnlineError(Problem.DRM)
                    val crc = CRC32()
                    var count = 0L
                    archive.getInputStream(entry).use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            count += n
                            if (total > limits.maxArchiveReadBytes || count > entry.size) throw OnlineError(Problem.LIMIT)
                            crc.update(buffer, 0, n)
                        }
                    }
                    if (count != entry.size || crc.value != entry.crc) throw OnlineError(Problem.ARCHIVE)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OnlineError) {
            throw e
        } catch (e: Exception) {
            throw OnlineError(if (e.message?.contains("encrypted", true) == true) Problem.DRM else Problem.ARCHIVE)
        }
    }
}
