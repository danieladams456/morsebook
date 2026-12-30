package com.github.danieladams456.morsebook.app.catalog

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val BOOK_CONNECT_TIMEOUT_MILLIS = 15_000L
internal const val BOOK_READ_TIMEOUT_MILLIS = 30_000L
internal const val BOOK_DOWNLOAD_TIMEOUT_MILLIS = 120_000L

internal fun createHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(BOOK_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .readTimeout(BOOK_READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .callTimeout(BOOK_DOWNLOAD_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
    .followRedirects(true)
    .followSslRedirects(false)
    .build()

internal suspend fun <T> Call.awaitAndUse(consume: (Response) -> T): T {
    currentCoroutineContext().ensureActive()
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                try {
                    cancel()
                } catch (_: Throwable) {
                }
            }
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { res ->
                        if (!cont.isActive) return
                        val value = consume(res)
                        if (call.isCanceled() && cont.isActive) {
                            throw InterruptedIOException("Request timed out or canceled")
                        }
                        value
                    }
                    if (cont.isActive) cont.resume(result)
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }
}

internal suspend fun <T> download(
    callFactory: Call.Factory,
    url: String,
    limit: Int,
    consume: (InputStream) -> T,
): T {
    require(limit > 0) { "Download limit must be positive" }
    val request = Request.Builder().url(url).build()
    return callFactory.newCall(request).awaitAndUse { response ->
        if (response.code != 200) throw IOException("Book unavailable")
        val body = response.body
        val expectedLength = body.contentLength()
        if (expectedLength > limit.toLong()) throw IOException("Book exceeds import limit")
        boundedInputStream(body.byteStream(), limit).use(consume)
    }
}

internal fun boundedInputStream(input: InputStream, limit: Int): InputStream {
    require(limit > 0) { "Download limit must be positive" }
    return object : FilterInputStream(input) {
        private var remaining = limit.toLong()

        private fun checkWithinLimit() {
            if (remaining < 0L) throw IOException("Book exceeds import limit")
        }

        private fun counted(n: Long) {
            if (n <= 0L) return
            remaining -= n
            checkWithinLimit()
        }

        override fun read(): Int {
            checkWithinLimit()
            return super.read().also { if (it >= 0) counted(1L) }
        }

        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || len > buffer.size - off) throw IndexOutOfBoundsException()
            checkWithinLimit()
            if (len == 0) return 0
            val toRead = minOf(len.toLong(), remaining + 1L).toInt()
            return super.read(buffer, off, toRead).also { if (it > 0) counted(it.toLong()) }
        }

        override fun skip(n: Long): Long {
            checkWithinLimit()
            if (n <= 0L) return 0L
            val toSkip = minOf(n, remaining + 1L)
            return super.skip(toSkip).also { if (it > 0L) counted(it) }
        }
    }
}
