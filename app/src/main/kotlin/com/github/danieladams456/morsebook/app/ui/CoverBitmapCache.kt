package com.github.danieladams456.morsebook.app.ui

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.github.danieladams456.morsebook.app.catalog.ALLOWED_COVER_MIMES
import com.github.danieladams456.morsebook.app.catalog.MAX_COVER_SOURCE_DIMENSION
import com.github.danieladams456.morsebook.app.catalog.MAX_COVER_SOURCE_PIXELS
import com.github.danieladams456.morsebook.app.catalog.MAX_COVER_WIRE_BYTES
import com.github.danieladams456.morsebook.app.catalog.computeCoverSampleSize
import com.github.danieladams456.morsebook.app.data.Book
import com.google.protobuf.ByteString
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import morsebook.v1.Book as Metadata

internal const val MIN_DEFAULT_COVER_BITMAP_CACHE_BYTES = 4L * 1024 * 1024
internal const val MAX_DEFAULT_COVER_BITMAP_CACHE_BYTES = 24L * 1024 * 1024

internal fun defaultCoverBitmapCacheBytes(
    maxMemoryBytes: Long = Runtime.getRuntime().maxMemory(),
): Int = minOf(maxMemoryBytes / 8L, MAX_DEFAULT_COVER_BITMAP_CACHE_BYTES)
    .coerceAtLeast(MIN_DEFAULT_COVER_BITMAP_CACHE_BYTES)
    .toInt()

internal fun interface CoverFileResolver {
    fun resolve(book: Metadata, installed: Book?): File?
}

internal sealed interface CoverSourceKey {
    data class FileSource(val absolutePath: String) : CoverSourceKey
    data class BytesSource(val data: ByteString) : CoverSourceKey
}

internal data class CoverBitmapKey(
    val source: CoverSourceKey,
    val targetWidthPx: Int,
    val targetHeightPx: Int,
)

internal data class FileStamp(
    val length: Long,
    val lastModifiedMillis: Long,
)

internal fun readCoverFileStamp(file: File): FileStamp? {
    if (!file.isFile) return null
    val length = file.length()
    if (length <= 0L) return null
    val mtime = try {
        Files.getLastModifiedTime(file.toPath()).toMillis()
    } catch (_: IOException) {
        file.lastModified()
    }
    return FileStamp(length = length, lastModifiedMillis = mtime)
}

internal fun readCoverFileSha256(file: File): ByteArray? {
    if (!file.isFile) return null
    val length = file.length()
    if (length <= 0L || length > MAX_COVER_WIRE_BYTES.toLong()) return null
    return try {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var total = 0L
        file.inputStream().use { stream ->
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_COVER_WIRE_BYTES.toLong()) return null
                digest.update(buffer, 0, n)
            }
        }
        if (total <= 0L) null else digest.digest()
    } catch (_: Exception) {
        null
    }
}

internal fun decodeCoverFile(file: File, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
    if (targetWidthPx <= 0 || targetHeightPx <= 0 || !file.isFile || file.length() <= 0L) return null
    return decodeCover(targetWidthPx, targetHeightPx) { opts -> BitmapFactory.decodeFile(file.path, opts) }
}

internal fun decodeCoverBytes(bytes: ByteArray, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
    if (targetWidthPx <= 0 || targetHeightPx <= 0 || bytes.isEmpty()) return null
    return decodeCover(targetWidthPx, targetHeightPx) { opts ->
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

private inline fun decodeCover(
    targetWidthPx: Int,
    targetHeightPx: Int,
    decode: (BitmapFactory.Options) -> Bitmap?,
): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(bounds)?.recycle()
    val valid = bounds.outMimeType in ALLOWED_COVER_MIMES &&
        bounds.outWidth in 1..MAX_COVER_SOURCE_DIMENSION &&
        bounds.outHeight in 1..MAX_COVER_SOURCE_DIMENSION &&
        bounds.outWidth.toLong() * bounds.outHeight.toLong() <= MAX_COVER_SOURCE_PIXELS
    if (!valid) {
        null
    } else {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeCoverSampleSize(bounds.outWidth, bounds.outHeight, targetWidthPx, targetHeightPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        decode(opts)?.let(::ensureSoftwareArgb8888)
    }
} catch (_: OutOfMemoryError) {
    null
} catch (_: Exception) {
    null
}

private fun ensureSoftwareArgb8888(decoded: Bitmap): Bitmap? {
    if (decoded.width <= 0 || decoded.height <= 0) {
        decoded.recycle()
        return null
    }
    if (decoded.config == Bitmap.Config.ARGB_8888) return decoded
    return try {
        decoded.copy(Bitmap.Config.ARGB_8888, false)
    } finally {
        decoded.recycle()
    }
}

/**
 * Memory-bounded in-memory LRU cache and off-main-thread downsampling decoder for book covers.
 *
 * Cached bitmaps are always software [Bitmap.Config.ARGB_8888] (compatible with `extractCoverTint`)
 * and are never recycled on LRU eviction. `peek*` methods touch only memory; file stamps, SHA-256
 * content checks (preserving cached sizes when `CoverCache.peek()` advances `mtime`), and decoding
 * run strictly on [ioDispatcher].
 */
internal class CoverBitmapCache(
    val maxBytes: Int = defaultCoverBitmapCacheBytes(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val decodeFile: (File, Int, Int) -> Bitmap? = ::decodeCoverFile,
    private val decodeBytes: (ByteArray, Int, Int) -> Bitmap? = ::decodeCoverBytes,
    private val readStamp: (File) -> FileStamp? = ::readCoverFileStamp,
    private val hashFile: (File) -> ByteArray? = ::readCoverFileSha256,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    private class Entry(
        val bitmap: Bitmap,
        val byteCount: Int,
        @Volatile var stamp: FileStamp?,
        val sha256: ByteArray?,
    )

    private class KeyGate {
        val mutex = Mutex()
        var waiters = 0
    }

    private val lru = object : LruCache<CoverBitmapKey, Entry>(maxBytes) {
        override fun sizeOf(key: CoverBitmapKey, value: Entry): Int = value.byteCount
    }
    private val resolvedPaths = LruCache<String, String>(256)
    private val gateLock = Any()
    private val keyGates = mutableMapOf<CoverBitmapKey, KeyGate>()

    val sizeBytes: Int get() = lru.size()
    val entryCount: Int get() = lru.snapshot().size

    fun peek(key: CoverBitmapKey): Bitmap? {
        val entry = lru.get(key) ?: return null
        if (entry.bitmap.isRecycled) {
            lru.remove(key)
            return null
        }
        return entry.bitmap
    }

    fun peekFile(file: File, targetWidthPx: Int, targetHeightPx: Int): Bitmap? =
        if (targetWidthPx > 0 && targetHeightPx > 0) {
            peek(CoverBitmapKey(CoverSourceKey.FileSource(file.absolutePath), targetWidthPx, targetHeightPx))
        } else null

    fun peekBytes(bytes: ByteString, targetWidthPx: Int, targetHeightPx: Int): Bitmap? =
        if (targetWidthPx > 0 && targetHeightPx > 0 && !bytes.isEmpty) {
            peek(CoverBitmapKey(CoverSourceKey.BytesSource(bytes), targetWidthPx, targetHeightPx))
        } else null

    fun peekBook(book: Metadata, coverFile: File? = null, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
        if (targetWidthPx <= 0 || targetHeightPx <= 0) return null
        coverFile?.let { peekFile(it, targetWidthPx, targetHeightPx) }?.let { return it }
        resolvedPaths.get(book.id)?.let { path ->
            peek(CoverBitmapKey(CoverSourceKey.FileSource(path), targetWidthPx, targetHeightPx))?.let { return it }
        }
        val thumb = book.coverArt.thumbnailWebp
        if (!thumb.isEmpty) {
            peekBytes(thumb, targetWidthPx, targetHeightPx)?.let { return it }
            val source = CoverSourceKey.BytesSource(thumb)
            lru.snapshot().entries.firstOrNull { it.key.source == source && !it.value.bitmap.isRecycled }
                ?.value?.bitmap?.let { return it }
        }
        return null
    }

    fun put(key: CoverBitmapKey, bitmap: Bitmap, stamp: FileStamp? = null, sha256: ByteArray? = null) {
        if (bitmap.isRecycled) return
        val bytes = bitmap.allocationByteCount.coerceAtLeast(1)
        if (bytes > maxBytes) {
            lru.remove(key)
            return
        }
        lru.put(key, Entry(bitmap, bytes, stamp, sha256))
    }

    fun trimToSize(targetBytes: Int) = lru.trimToSize(targetBytes.coerceAtLeast(0))

    fun evictAll() {
        lru.evictAll()
        resolvedPaths.evictAll()
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> trimToSize(maxBytes / 2)
        }
    }

    suspend fun loadFile(file: File, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
        require(targetWidthPx > 0 && targetHeightPx > 0) { "Target cover dimensions must be positive" }
        val path = file.absolutePath
        val key = CoverBitmapKey(CoverSourceKey.FileSource(path), targetWidthPx, targetHeightPx)
        return withContext(ioDispatcher) {
            val fastStamp = readStamp(file) ?: run {
                evictFile(path)
                return@withContext null
            }
            reconcileFileEntries(file, path, fastStamp)
            lru.get(key)?.takeIf { !it.bitmap.isRecycled && it.stamp == fastStamp }?.let { return@withContext it.bitmap }

            withKeyGate(key) {
                val stamp = readStamp(file) ?: run {
                    evictFile(path)
                    return@withKeyGate null
                }
                val verifiedHash = reconcileFileEntries(file, path, stamp)
                lru.get(key)?.takeIf { !it.bitmap.isRecycled && it.stamp == stamp }?.let { return@withKeyGate it.bitmap }

                val hash = verifiedHash ?: hashFile(file)
                val decoded = decodeFile(file, targetWidthPx, targetHeightPx) ?: run {
                    evictFile(path)
                    return@withKeyGate null
                }
                val afterStamp = readStamp(file)
                val finalStamp = when {
                    afterStamp == stamp -> stamp
                    afterStamp != null && afterStamp.length == stamp.length &&
                        hash != null && hashFile(file)?.contentEquals(hash) == true -> afterStamp
                    else -> null
                }
                if (finalStamp != null) put(key, decoded, finalStamp, hash)
                decoded
            }
        }
    }

    suspend fun loadBytes(bytes: ByteString, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
        require(targetWidthPx > 0 && targetHeightPx > 0) { "Target cover dimensions must be positive" }
        if (bytes.isEmpty) return null
        val key = CoverBitmapKey(CoverSourceKey.BytesSource(bytes), targetWidthPx, targetHeightPx)
        peek(key)?.let { return it }
        return withContext(ioDispatcher) {
            peek(key)?.let { return@withContext it }
            withKeyGate(key) {
                peek(key)?.let { return@withKeyGate it }
                val decoded = decodeBytes(bytes.toByteArray(), targetWidthPx, targetHeightPx) ?: return@withKeyGate null
                put(key, decoded)
                decoded
            }
        }
    }

    suspend fun loadCoverBitmap(
        book: Metadata,
        installed: Book? = null,
        coverFile: File? = installed?.coverFile,
        targetWidthPx: Int,
        targetHeightPx: Int,
        resolveCachedFile: CoverFileResolver? = null,
    ): Bitmap? {
        require(targetWidthPx > 0 && targetHeightPx > 0) { "Target cover dimensions must be positive" }
        val primary = coverFile ?: installed?.coverFile
        if (primary != null) {
            loadFile(primary, targetWidthPx, targetHeightPx)?.let { bitmap ->
                if (book.id.isNotEmpty()) resolvedPaths.put(book.id, primary.absolutePath)
                return bitmap
            }
        }
        if (resolveCachedFile != null) {
            // Pass installed = null when primary already failed so resolver checks Layer 1 instead.
            val resolved = withContext(ioDispatcher) {
                try {
                    resolveCachedFile.resolve(book, if (primary != null) null else installed)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (resolved != null && resolved.absolutePath != primary?.absolutePath) {
                loadFile(resolved, targetWidthPx, targetHeightPx)?.let { bitmap ->
                    if (book.id.isNotEmpty()) resolvedPaths.put(book.id, resolved.absolutePath)
                    return bitmap
                }
            }
            if (book.id.isNotEmpty()) resolvedPaths.remove(book.id)
        } else if (primary != null && book.id.isNotEmpty()) {
            resolvedPaths.remove(book.id)
        }
        val thumb = book.coverArt.thumbnailWebp
        return if (!thumb.isEmpty) loadBytes(thumb, targetWidthPx, targetHeightPx) else null
    }

    private fun evictFile(path: String) {
        val source = CoverSourceKey.FileSource(path)
        for (key in lru.snapshot().keys) {
            if (key.source == source) lru.remove(key)
        }
        for ((bookId, hintPath) in resolvedPaths.snapshot()) {
            if (hintPath == path) resolvedPaths.remove(bookId)
        }
    }

    private fun reconcileFileEntries(file: File, path: String, stamp: FileStamp): ByteArray? {
        val source = CoverSourceKey.FileSource(path)
        val stale = lru.snapshot().entries.filter { it.key.source == source && it.value.stamp != stamp }
        if (stale.isEmpty()) return null
        val sameLength = stale.any { it.value.stamp?.length == stamp.length && it.value.sha256 != null }
        val actualHash = if (sameLength) hashFile(file) else null
        for ((key, entry) in stale) {
            if (actualHash != null &&
                entry.stamp?.length == stamp.length &&
                entry.sha256?.contentEquals(actualHash) == true
            ) {
                entry.stamp = stamp
            } else if (lru.get(key) === entry) {
                lru.remove(key)
            }
        }
        return actualHash
    }

    private suspend inline fun <T> withKeyGate(key: CoverBitmapKey, block: () -> T): T {
        val gate = synchronized(gateLock) { keyGates.getOrPut(key) { KeyGate() }.also { it.waiters++ } }
        return try {
            gate.mutex.withLock { block() }
        } finally {
            synchronized(gateLock) {
                if (--gate.waiters == 0 && keyGates[key] === gate) keyGates.remove(key)
            }
        }
    }
}
