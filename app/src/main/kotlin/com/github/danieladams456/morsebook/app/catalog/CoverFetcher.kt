package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

internal const val MAX_COVER_WIRE_BYTES = 4 * 1024 * 1024
internal const val COVER_CONNECT_TIMEOUT_MILLIS = 15_000
internal const val COVER_READ_TIMEOUT_MILLIS = 30_000
internal const val COVER_DEADLINE_MILLIS = 60_000L

internal const val MIN_COVER_WIDTH = 240
internal const val MAX_COVER_WIDTH = 600
internal const val MAX_COVER_HEIGHT = 900
internal const val MIN_COVER_PORTRAIT_ASPECT = 1.15f
internal const val MAX_COVER_PORTRAIT_ASPECT = 1.9f
internal const val MAX_COVER_SOURCE_DIMENSION = 10_000
internal const val MAX_COVER_SOURCE_PIXELS = 50_000_000L
internal const val COVER_WEBP_QUALITY = 82

internal val ALLOWED_COVER_MIMES = setOf("image/jpeg", "image/png", "image/webp")
private val ALLOWED_RESPONSE_CONTENT_TYPES = ALLOWED_COVER_MIMES + setOf("image/jpg", "application/octet-stream")

sealed interface CoverFetchResult {
    class Bytes(val data: ByteArray) : CoverFetchResult
    data object Unavailable : CoverFetchResult
    data object Failed : CoverFetchResult
}

fun interface CoverFetcher {
    suspend fun fetch(url: String): CoverFetchResult
}

internal class NetworkCoverFetcher internal constructor(
    internal val callFactory: Call.Factory,
    private val maxBytes: Int = MAX_COVER_WIRE_BYTES,
) : CoverFetcher {
    constructor(
        client: OkHttpClient,
        maxBytes: Int = MAX_COVER_WIRE_BYTES,
        deadlineMillis: Long = COVER_DEADLINE_MILLIS,
        connectTimeoutMillis: Int = COVER_CONNECT_TIMEOUT_MILLIS,
        readTimeoutMillis: Int = COVER_READ_TIMEOUT_MILLIS,
    ) : this(
        callFactory = client.newBuilder()
            .connectTimeout(connectTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(deadlineMillis, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build(),
        maxBytes = maxBytes,
    )

    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
    }

    override suspend fun fetch(url: String): CoverFetchResult {
        val parsed = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return CoverFetchResult.Failed
        val request = Request.Builder().url(parsed).build()
        return try {
            callFactory.newCall(request).awaitAndUse { response ->
                when (response.code) {
                    404, 410 -> CoverFetchResult.Unavailable
                    200 -> {
                        classifyContentType(response.header("Content-Type"))?.let { return@awaitAndUse it }
                        val body = response.body
                        val expectedLength = body.contentLength()
                        if (expectedLength > maxBytes.toLong()) return@awaitAndUse CoverFetchResult.Unavailable
                        readCoverBytes(body, maxBytes, expectedLength)
                    }
                    else -> CoverFetchResult.Failed
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            CoverFetchResult.Failed
        }
    }
}

private fun readCoverBytes(body: ResponseBody, maxBytes: Int, expectedLength: Long): CoverFetchResult {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    body.byteStream().use { stream ->
        while (true) {
            val toRead = minOf(buffer.size.toLong(), maxBytes.toLong() - total + 1L).toInt()
            val n = stream.read(buffer, 0, toRead)
            if (n < 0) break
            total += n.toLong()
            if (total > maxBytes.toLong()) return CoverFetchResult.Unavailable
            output.write(buffer, 0, n)
        }
    }
    if (expectedLength >= 0L && total < expectedLength) {
        return CoverFetchResult.Failed
    }
    return CoverFetchResult.Bytes(output.toByteArray())
}

private fun classifyContentType(rawHeader: String?): CoverFetchResult? {
    val trimmed = rawHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val essenceToken = trimmed.substringBefore(';').trim()
    val mediaType = essenceToken.toMediaTypeOrNull() ?: return CoverFetchResult.Failed
    val essence = "${mediaType.type}/${mediaType.subtype}"
    if (essence in ALLOWED_RESPONSE_CONTENT_TYPES) return null
    if (mediaType.type == "image") return CoverFetchResult.Unavailable
    return CoverFetchResult.Failed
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

internal fun transcodeCoverImage(rawBytes: ByteArray): ByteArray? =
    transcodeCoverImage(rawBytes) { bitmap, format, quality, out -> bitmap.compress(format, quality, out) }

internal fun transcodeCoverImage(
    rawBytes: ByteArray,
    compress: (Bitmap, Bitmap.CompressFormat, Int, ByteArrayOutputStream) -> Boolean,
): ByteArray? {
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
        if (!compress(output, format, COVER_WEBP_QUALITY, encoded)) {
            throw IOException("Failed to encode cover image")
        }
        return encoded.toByteArray().takeIf { it.isNotEmpty() }
            ?: throw IOException("Encoded cover image is empty")
    } finally {
        val intermediate = scaled
        if (intermediate != null && intermediate !== decoded) intermediate.recycle()
        decoded.recycle()
    }
}
