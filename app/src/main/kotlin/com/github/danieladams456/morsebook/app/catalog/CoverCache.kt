package com.github.danieladams456.morsebook.app.catalog

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.UUID

internal const val DEFAULT_COVER_CACHE_MAX_BYTES = 20L * 1024 * 1024
internal const val DEFAULT_COVER_CACHE_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000

private const val HEX_DIGITS = "0123456789abcdef"

internal fun coverCacheKey(url: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0f])
        }
    }
}

internal fun moveFileAtomically(source: File, target: File) {
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

internal class CoverCache(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_COVER_CACHE_MAX_BYTES,
    private val ttlMillis: Long = DEFAULT_COVER_CACHE_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        require(ttlMillis > 0L) { "ttlMillis must be positive" }
    }

    private val diskLock = Any()

    fun peek(url: String): File? = synchronized(diskLock) {
        if (!directory.isDirectory) return null
        val file = directory.resolve(coverCacheKey(url))
        if (!file.isFile) return null
        if (file.length() <= 0L) {
            file.delete()
            return null
        }
        val now = clock()
        val modified = fileLastModifiedMillis(file)
        if (now - modified >= ttlMillis) {
            file.delete()
            return null
        }
        touchFile(file, now)
        file
    }

    fun put(url: String, bytes: ByteArray): File? = synchronized(diskLock) {
        if (bytes.isEmpty()) return null
        if (!directory.isDirectory && !directory.mkdirs()) return null
        val key = coverCacheKey(url)
        val target = directory.resolve(key)
        val temp = directory.resolve("$key.${UUID.randomUUID()}.tmp")
        val now = clock()
        try {
            temp.writeBytes(bytes)
            touchFile(temp, now)
            moveFileAtomically(temp, target)
            touchFile(target, now)
        } catch (_: IOException) {
            temp.delete()
            return null
        }
        pruneLocked(now, justWrittenName = key)
        target.takeIf { it.isFile && it.length() > 0L }
    }

    private fun pruneLocked(now: Long, justWrittenName: String) {
        val files = directory.listFiles() ?: return
        val evictable = mutableListOf<Pair<File, Long>>()
        var totalBytes = 0L
        var justWritten: File? = null
        for (file in files) {
            if (!file.isFile) continue
            if (file.name.endsWith(".tmp")) {
                file.delete()
                continue
            }
            val length = file.length()
            if (length <= 0L) {
                file.delete()
                continue
            }
            if (file.name == justWrittenName) {
                justWritten = file
                totalBytes += length
                continue
            }
            val modified = fileLastModifiedMillis(file)
            if (now - modified >= ttlMillis) {
                file.delete()
                continue
            }
            evictable += file to modified
            totalBytes += length
        }
        if (totalBytes > maxBytes) {
            evictable.sortWith(compareBy<Pair<File, Long>>({ it.second }, { it.first.name }))
            for ((file, _) in evictable) {
                if (totalBytes <= maxBytes) break
                val length = file.length()
                if (file.delete()) {
                    totalBytes -= length
                }
            }
            if (totalBytes > maxBytes && justWritten != null) {
                justWritten.delete()
            }
        }
    }

    private fun fileLastModifiedMillis(file: File): Long = try {
        Files.getLastModifiedTime(file.toPath()).toMillis()
    } catch (_: IOException) {
        file.lastModified()
    }

    private fun touchFile(file: File, timestampMillis: Long) {
        try {
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(timestampMillis))
        } catch (_: IOException) {
            file.setLastModified(timestampMillis)
        }
    }
}
