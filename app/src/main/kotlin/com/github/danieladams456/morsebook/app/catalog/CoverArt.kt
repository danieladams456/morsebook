package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.github.danieladams456.morsebook.catalog.gutenbergNumber
import com.github.danieladams456.morsebook.catalog.standardEbooksUrl
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.schedule
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import morsebook.v1.Book as Metadata

private const val STANDARD_EBOOKS_PREFIX = "https://standardebooks.org/ebooks/"
private const val STANDARD_EBOOKS_REPO_MAX_LENGTH = 100

internal const val MAX_COVER_WIRE_BYTES = 4 * 1024 * 1024
internal const val COVER_CONNECT_TIMEOUT_MILLIS = 15_000
internal const val COVER_READ_TIMEOUT_MILLIS = 30_000
internal const val COVER_DEADLINE_MILLIS = 60_000L
private const val MAX_COVER_REDIRECTS = 5

internal const val MIN_COVER_WIDTH = 240
internal const val MAX_COVER_WIDTH = 600
internal const val MAX_COVER_HEIGHT = 900
internal const val MIN_COVER_PORTRAIT_ASPECT = 1.15f
internal const val MAX_COVER_PORTRAIT_ASPECT = 1.9f
internal const val MAX_COVER_SOURCE_DIMENSION = 10_000
internal const val MAX_COVER_SOURCE_PIXELS = 50_000_000L
internal const val COVER_WEBP_QUALITY = 82

private val ALLOWED_COVER_MIMES = setOf("image/jpeg", "image/png", "image/webp")
private val ALLOWED_RESPONSE_CONTENT_TYPES = ALLOWED_COVER_MIMES + setOf("image/jpg", "application/octet-stream")
private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

internal fun coverUrlFor(book: Metadata): String? {
    book.standardEbooksUrl()?.let { canonical ->
        val repo = canonical.removePrefix(STANDARD_EBOOKS_PREFIX)
            .replace('/', '_')
            .take(STANDARD_EBOOKS_REPO_MAX_LENGTH)
        return "https://raw.githubusercontent.com/standardebooks/$repo/master/images/cover.jpg"
    }
    book.gutenbergNumber()?.let { number ->
        return "https://www.gutenberg.org/cache/epub/$number/images/cover.jpg"
    }
    return null
}

sealed interface CoverFetchResult {
    class Bytes(val data: ByteArray) : CoverFetchResult
    data object Unavailable : CoverFetchResult
    data object Failed : CoverFetchResult
}

fun interface CoverFetcher {
    suspend fun fetch(url: String): CoverFetchResult
}

internal class NetworkCoverFetcher(
    private val connect: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
    private val maxBytes: Int = MAX_COVER_WIRE_BYTES,
    private val deadlineMillis: Long = COVER_DEADLINE_MILLIS,
    private val connectTimeoutMillis: Int = COVER_CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = COVER_READ_TIMEOUT_MILLIS,
) : CoverFetcher {
    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    override suspend fun fetch(url: String): CoverFetchResult = withContext(Dispatchers.IO) {
        var currentUrl = parseHttpsUrl(url) ?: return@withContext CoverFetchResult.Failed
        val activeConnection = AtomicReference<HttpURLConnection?>(null)
        val expired = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        // A read timeout alone never expires on a connection that keeps trickling data.
        val timer = Timer("Cover download deadline", true)
        timer.schedule(deadlineMillis) {
            expired.set(true)
            activeConnection.get()?.disconnect()
        }
        fun checkCancelled() {
            if (cancelled.get()) throw CancellationException("Cover download cancelled")
        }
        coroutineScope {
            // Armed synchronously on the current IO thread; on cancellation, the finally block
            // resumes on Dispatchers.IO so disconnect() never runs on the cancelling (e.g. Main) thread.
            val cancelWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    suspendCancellableCoroutine<Nothing> { cont ->
                        cont.invokeOnCancellation {
                            if (!finished.get()) {
                                cancelled.set(true)
                            }
                        }
                    }
                } finally {
                    if (!finished.get()) {
                        cancelled.set(true)
                        activeConnection.get()?.disconnect()
                    }
                }
            }
            try {
                var hops = 0
                while (true) {
                    checkCancelled()
                    if (expired.get()) return@coroutineScope CoverFetchResult.Failed
                    val connection = connect(currentUrl.toString())
                    activeConnection.set(connection)
                    try {
                        if (cancelled.get() || expired.get()) {
                            connection.disconnect()
                            checkCancelled()
                            return@coroutineScope CoverFetchResult.Failed
                        }
                        connection.instanceFollowRedirects = false
                        connection.connectTimeout = connectTimeoutMillis
                        connection.readTimeout = readTimeoutMillis
                        val code = connection.responseCode
                        checkCancelled()
                        if (expired.get()) return@coroutineScope CoverFetchResult.Failed
                        when (code) {
                            in REDIRECT_CODES -> {
                                if (hops >= MAX_COVER_REDIRECTS) return@coroutineScope CoverFetchResult.Failed
                                val location = connection.getHeaderField("Location")?.trim()
                                    ?.takeIf { it.isNotEmpty() }
                                    ?: return@coroutineScope CoverFetchResult.Failed
                                currentUrl = resolveHttpsRedirect(currentUrl, location)
                                    ?: return@coroutineScope CoverFetchResult.Failed
                                hops++
                            }
                            404, 410 -> return@coroutineScope CoverFetchResult.Unavailable
                            200 -> {
                                classifyContentType(connection.getHeaderField("Content-Type"))?.let {
                                    return@coroutineScope it
                                }
                                val expectedLength = connection.contentLengthLong
                                if (expectedLength > maxBytes) return@coroutineScope CoverFetchResult.Unavailable
                                val output = ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                var total = 0
                                connection.inputStream.use { stream ->
                                    while (true) {
                                        checkCancelled()
                                        if (expired.get()) return@coroutineScope CoverFetchResult.Failed
                                        val toRead = minOf(buffer.size.toLong(), maxBytes.toLong() - total.toLong() + 1L).toInt()
                                        val n = stream.read(buffer, 0, toRead)
                                        checkCancelled()
                                        if (expired.get()) return@coroutineScope CoverFetchResult.Failed
                                        if (n < 0) break
                                        total += n
                                        if (total > maxBytes) return@coroutineScope CoverFetchResult.Unavailable
                                        output.write(buffer, 0, n)
                                    }
                                }
                                checkCancelled()
                                if (expired.get()) return@coroutineScope CoverFetchResult.Failed
                                if (expectedLength >= 0 && total.toLong() < expectedLength) {
                                    return@coroutineScope CoverFetchResult.Failed
                                }
                                return@coroutineScope CoverFetchResult.Bytes(output.toByteArray())
                            }
                            else -> return@coroutineScope CoverFetchResult.Failed
                        }
                    } finally {
                        activeConnection.compareAndSet(connection, null)
                        connection.disconnect()
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                CoverFetchResult.Failed
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                checkCancelled()
                CoverFetchResult.Failed
            } finally {
                finished.set(true)
                cancelWatcher.cancel()
                timer.cancel()
                activeConnection.getAndSet(null)?.disconnect()
            }
        }
    }
}

private fun classifyContentType(rawHeader: String?): CoverFetchResult? {
    val mediaType = rawHeader?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        ?.takeIf { it.isNotEmpty() } ?: return null
    if (mediaType in ALLOWED_RESPONSE_CONTENT_TYPES) return null
    if (mediaType.startsWith("image/")) return CoverFetchResult.Unavailable
    return CoverFetchResult.Failed
}

private fun parseHttpsUrl(raw: String): URL? = try {
    val parsed = URI(raw).toURL()
    parsed.takeIf { it.protocol.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() }
} catch (_: Exception) {
    null
}

private fun resolveHttpsRedirect(base: URL, location: String): URL? = try {
    val resolved = base.toURI().resolve(location).toURL()
    resolved.takeIf { it.protocol.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() }
} catch (_: Exception) {
    null
}

internal fun computeCoverSampleSize(srcWidth: Int, srcHeight: Int, targetWidth: Int, targetHeight: Int): Int {
    var sampleSize = 1
    while ((srcWidth / (sampleSize * 2)) >= targetWidth && (srcHeight / (sampleSize * 2)) >= targetHeight) {
        sampleSize *= 2
    }
    return sampleSize
}

internal fun targetCoverDimensions(srcWidth: Int, srcHeight: Int): Pair<Int, Int> {
    if (srcWidth <= MAX_COVER_WIDTH && srcHeight <= MAX_COVER_HEIGHT) {
        return srcWidth to srcHeight
    }
    val scale = minOf(
        MAX_COVER_WIDTH.toFloat() / srcWidth.toFloat(),
        MAX_COVER_HEIGHT.toFloat() / srcHeight.toFloat(),
    )
    val width = (srcWidth * scale).roundToInt().coerceIn(1, MAX_COVER_WIDTH)
    val height = (srcHeight * scale).roundToInt().coerceIn(1, MAX_COVER_HEIGHT)
    return width to height
}

internal fun transcodeCoverImage(rawBytes: ByteArray): ByteArray? {
    if (rawBytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    val mime = bounds.outMimeType
    val srcWidth = bounds.outWidth
    val srcHeight = bounds.outHeight
    if (mime !in ALLOWED_COVER_MIMES) return null
    if (srcWidth < MIN_COVER_WIDTH || srcHeight <= 0) return null
    if (srcWidth > MAX_COVER_SOURCE_DIMENSION || srcHeight > MAX_COVER_SOURCE_DIMENSION) return null
    if (srcWidth.toLong() * srcHeight.toLong() > MAX_COVER_SOURCE_PIXELS) return null
    val aspect = srcHeight.toFloat() / srcWidth.toFloat()
    if (aspect !in MIN_COVER_PORTRAIT_ASPECT..MAX_COVER_PORTRAIT_ASPECT) return null

    val (targetWidth, targetHeight) = targetCoverDimensions(srcWidth, srcHeight)
    val decodeOptions = BitmapFactory.Options().apply {
        inSampleSize = computeCoverSampleSize(srcWidth, srcHeight, targetWidth, targetHeight)
    }
    val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions) ?: return null
    var scaled: Bitmap? = null
    try {
        if (decoded.width <= 0 || decoded.height <= 0) return null
        val output = if (decoded.width > targetWidth || decoded.height > targetHeight) {
            Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true).also { scaled = it }
        } else {
            decoded
        }
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        val encoded = ByteArrayOutputStream()
        if (!output.compress(format, COVER_WEBP_QUALITY, encoded)) return null
        return encoded.toByteArray().takeIf { it.isNotEmpty() }
    } finally {
        val intermediate = scaled
        if (intermediate != null && intermediate !== decoded) intermediate.recycle()
        decoded.recycle()
    }
}
