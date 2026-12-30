package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverFetcherTest {
    private fun encodeBitmap(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(64, 96, 128))
        return try {
            ByteArrayOutputStream().also { out ->
                assertTrue(bitmap.compress(format, 90, out))
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun pngWithDeclaredDimensions(width: Int, height: Int): ByteArray {
        val png = encodeBitmap(1, 1, Bitmap.CompressFormat.PNG)
        ByteBuffer.wrap(png, 16, 8).putInt(width).putInt(height)
        val crc = CRC32().apply { update(png, 12, 17) }.value.toInt()
        ByteBuffer.wrap(png, 29, 4).putInt(crc)
        return png
    }

    private fun unreadStream(message: String): InputStream = object : InputStream() {
        override fun read(): Int = error(message)
        override fun read(b: ByteArray, off: Int, len: Int): Int = error(message)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transcodeAcceptsJpegPngWebpDownsamplesWithoutUpscalingAndEncodesWebp() {
        for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSY)) {
            val raw = encodeBitmap(1400, 2100, format)
            val transcoded = assertNotNull(transcodeCoverImage(raw), "Expected transcode success for $format")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(transcoded, 0, transcoded.size, bounds)
            assertEquals("image/webp", bounds.outMimeType)
            assertEquals(600, bounds.outWidth)
            assertEquals(900, bounds.outHeight)
        }

        // Preserve non-2:3 portrait aspect ratios inside 600x900
        val widePortrait = assertNotNull(transcodeCoverImage(encodeBitmap(1200, 1440, Bitmap.CompressFormat.PNG)))
        val wideBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(widePortrait, 0, widePortrait.size, wideBounds)
        assertEquals(600, wideBounds.outWidth)
        assertEquals(720, wideBounds.outHeight)

        val tallPortrait = assertNotNull(transcodeCoverImage(encodeBitmap(1000, 1800, Bitmap.CompressFormat.PNG)))
        val tallBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(tallPortrait, 0, tallPortrait.size, tallBounds)
        assertEquals(500, tallBounds.outWidth)
        assertEquals(900, tallBounds.outHeight)

        // Do not upscale images already within 600x900
        val small = assertNotNull(transcodeCoverImage(encodeBitmap(300, 450, Bitmap.CompressFormat.JPEG)))
        val smallBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(small, 0, small.size, smallBounds)
        assertEquals(300, smallBounds.outWidth)
        assertEquals(450, smallBounds.outHeight)

        // Boundary aspect ratios 1.15 and 1.90 at minimum width 240
        assertNotNull(transcodeCoverImage(encodeBitmap(240, 276, Bitmap.CompressFormat.PNG)))
        assertNotNull(transcodeCoverImage(encodeBitmap(240, 456, Bitmap.CompressFormat.PNG)))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transcodeRejectsInvalidDimensionsAspectFormatsCorruptAndBombs() {
        assertNull(transcodeCoverImage(byteArrayOf()))
        assertNull(transcodeCoverImage("<html>404</html>".toByteArray()))
        assertNull(transcodeCoverImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00, 0x01)))
        // Minimal GIF89a 300x450 header (unsupported MIME)
        val gifHeader = byteArrayOf(
            'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
            '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
            0x2C, 0x01, 0xC2.toByte(), 0x01, 0x80.toByte(), 0, 0,
            0, 0, 0, 255.toByte(), 255.toByte(), 255.toByte(),
            0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3B,
        )
        assertNull(transcodeCoverImage(gifHeader))
        // Too narrow (< 240)
        assertNull(transcodeCoverImage(encodeBitmap(239, 360, Bitmap.CompressFormat.PNG)))
        // Square (aspect 1.0 < 1.15)
        assertNull(transcodeCoverImage(encodeBitmap(400, 400, Bitmap.CompressFormat.PNG)))
        // Landscape (aspect 0.67 < 1.15)
        assertNull(transcodeCoverImage(encodeBitmap(600, 400, Bitmap.CompressFormat.PNG)))
        // Too tall/skinny (aspect 2.0 > 1.9)
        assertNull(transcodeCoverImage(encodeBitmap(300, 600, Bitmap.CompressFormat.PNG)))
        // Decompression bomb headers rejected before decode (bounds are parsed as valid PNG first)
        for ((w, h) in listOf(8_000 to 12_000, 12_000 to 18_000)) {
            val bomb = pngWithDeclaredDimensions(w, h)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bomb, 0, bomb.size, bounds)
            assertEquals("image/png", bounds.outMimeType)
            assertEquals(w, bounds.outWidth)
            assertEquals(h, bounds.outHeight)
            assertNull(transcodeCoverImage(bomb))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transcodeThrowsIoExceptionOnLocalEncodingFailure() {
        val valid = encodeBitmap(300, 450, Bitmap.CompressFormat.PNG)
        assertFailsWith<IOException> {
            transcodeCoverImage(valid) { _, _, _, _ -> false }
        }
        assertFailsWith<IOException> {
            transcodeCoverImage(valid) { _, _, _, _ -> true }
        }
    }

    @Test fun sampleSizeUsesLargestSafePowerOfTwo() {
        assertEquals(1, computeCoverSampleSize(300, 450, 300, 450))
        assertEquals(1, computeCoverSampleSize(900, 1350, 600, 900))
        assertEquals(2, computeCoverSampleSize(1400, 2100, 600, 900))
        assertEquals(4, computeCoverSampleSize(2400, 3600, 600, 900))
    }

    @Test fun networkFetcherClassifiesStatusesWithoutReadingBodyOn404Or410() = runTest {
        for (missingCode in listOf(404, 410)) {
            val fetcher = NetworkCoverFetcher(
                callFactory = fakeCallFactory { request, _ ->
                    fakeResponse(
                        request = request,
                        code = missingCode,
                        inputStream = { unreadStream("body must not be read on HTTP $missingCode") },
                    )
                },
            )
            assertEquals(CoverFetchResult.Unavailable, fetcher.fetch("https://example.com/cover.jpg"))
        }

        for (transientCode in listOf(429, 500, 502, 503, 403, 204, 301, 302, 307, 308)) {
            val fetcher = NetworkCoverFetcher(
                callFactory = fakeCallFactory { request, _ ->
                    fakeResponse(
                        request = request,
                        code = transientCode,
                        inputStream = { unreadStream("body must not be read on HTTP $transientCode") },
                    )
                },
            )
            assertEquals(CoverFetchResult.Failed, fetcher.fetch("https://example.com/cover.jpg"), "HTTP $transientCode")
        }

        val ioFetcher = NetworkCoverFetcher(
            callFactory = fakeCallFactory { _, _ -> throw IOException("No network") },
        )
        assertEquals(CoverFetchResult.Failed, ioFetcher.fetch("https://example.com/cover.jpg"))

        // Reject non-HTTPS and malformed URLs outright without invoking Call.Factory
        val nonHttps = NetworkCoverFetcher(
            callFactory = fakeCallFactory { _, _ -> error("Should not connect to non-HTTPS or malformed URL") },
        )
        assertEquals(CoverFetchResult.Failed, nonHttps.fetch("http://example.com/cover.jpg"))
        assertEquals(CoverFetchResult.Failed, nonHttps.fetch("https://bad host/cover.jpg"))
    }

    @Test fun networkFetcherEnforcesWireCapAndTruncation() = runTest {
        val exact = ByteArray(1024) { 7 }
        val okFetcher = NetworkCoverFetcher(
            callFactory = fakeCallFactory { request, _ ->
                fakeResponse(request, code = 200, body = exact, contentLength = exact.size.toLong())
            },
            maxBytes = 1024,
        )
        val ok = assertIs<CoverFetchResult.Bytes>(okFetcher.fetch("https://example.com/cover.jpg"))
        assertContentEquals(exact, ok.data)

        // Rejected via Content-Length before reading stream
        val headerOverCap = NetworkCoverFetcher(
            callFactory = fakeCallFactory { request, _ ->
                fakeResponse(
                    request = request,
                    code = 200,
                    contentLength = 1025L,
                    inputStream = { unreadStream("Should not stream when Content-Length exceeds cap") },
                )
            },
            maxBytes = 1024,
        )
        assertEquals(CoverFetchResult.Unavailable, headerOverCap.fetch("https://example.com/cover.jpg"))

        // Rejected while streaming when Content-Length is unknown
        var bytesPulled = 0
        val streamOverCap = NetworkCoverFetcher(
            callFactory = fakeCallFactory { request, _ ->
                fakeResponse(
                    request = request,
                    code = 200,
                    contentLength = -1L,
                    inputStream = {
                        object : InputStream() {
                            override fun read(): Int { bytesPulled++; return 1 }
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                bytesPulled += len
                                return len
                            }
                        }
                    },
                )
            },
            maxBytes = 1024,
        )
        assertEquals(CoverFetchResult.Unavailable, streamOverCap.fetch("https://example.com/cover.jpg"))
        // Okio buffers one 8 KiB segment on refill; verify we stop immediately without draining further.
        assertTrue(bytesPulled <= 8192, "Read too many bytes past cap: $bytesPulled")

        // Truncated response (fewer bytes than Content-Length) is transient failure, not permanent unavailable
        val truncated = NetworkCoverFetcher(
            callFactory = fakeCallFactory { request, _ ->
                fakeResponse(request, code = 200, body = ByteArray(50), contentLength = 100L)
            },
            maxBytes = 1024,
        )
        assertEquals(CoverFetchResult.Failed, truncated.fetch("https://example.com/cover.jpg"))

        // Int.MAX_VALUE maxBytes does not overflow byte-budget arithmetic, and non-positive maxBytes is rejected
        val maxCap = NetworkCoverFetcher(
            callFactory = fakeCallFactory { request, _ -> fakeResponse(request, code = 200, body = exact) },
            maxBytes = Int.MAX_VALUE,
        )
        assertContentEquals(exact, assertIs<CoverFetchResult.Bytes>(maxCap.fetch("https://example.com/cover.jpg")).data)
        assertFailsWith<IllegalArgumentException> { NetworkCoverFetcher(createHttpClient(), maxBytes = 0) }
        assertFailsWith<IllegalArgumentException> { NetworkCoverFetcher(createHttpClient(), maxBytes = -1) }
    }

    @Test fun networkFetcherDerivesSharedClientWithHttpsOnlyRedirectPolicyAndCoverTimeouts() {
        val shared = createHttpClient()
        val fetcher = NetworkCoverFetcher(shared)
        val derived = assertIs<OkHttpClient>(fetcher.callFactory)
        assertEquals(shared.connectionPool, derived.connectionPool)
        assertEquals(shared.dispatcher, derived.dispatcher)
        assertTrue(derived.followRedirects)
        assertFalse(derived.followSslRedirects)
        assertEquals(COVER_CONNECT_TIMEOUT_MILLIS, derived.connectTimeoutMillis)
        assertEquals(COVER_READ_TIMEOUT_MILLIS, derived.readTimeoutMillis)
        assertEquals(COVER_DEADLINE_MILLIS.toInt(), derived.callTimeoutMillis)
    }

    @Test fun networkFetcherEnforcesCallTimeoutAndCancellationOnBlockedRead() = runTest {
        // Real OkHttp callTimeout fires and classifies stalled call as transient Failed
        val timedOut = CountDownLatch(1)
        val timeoutClient = interceptingClient(
            configure = {
                eventListener(object : EventListener() {
                    override fun canceled(call: Call) { timedOut.countDown() }
                })
            },
        ) { request, _ ->
            assertTrue(timedOut.await(5, TimeUnit.SECONDS), "Timed out waiting for OkHttp callTimeout")
            fakeResponse(request = request, code = 200, body = byteArrayOf(1, 2, 3))
        }
        val slowFetcher = NetworkCoverFetcher(timeoutClient, deadlineMillis = 100L)
        assertEquals(CoverFetchResult.Failed, slowFetcher.fetch("https://example.com/slow.jpg"))

        // Coroutine cancellation cancels the OkHttp call off the cancelling thread and propagates CancellationException
        val readStarted = CompletableDeferred<Unit>()
        val cancelCalled = CountDownLatch(1)
        val cancelThread = AtomicReference<Thread?>(null)
        val cancelFetcher = NetworkCoverFetcher(
            callFactory = fakeCallFactory(
                onCancel = {
                    cancelThread.compareAndSet(null, Thread.currentThread())
                    cancelCalled.countDown()
                },
            ) { request, _ ->
                fakeResponse(
                    request = request,
                    code = 200,
                    contentLength = -1L,
                    inputStream = {
                        object : InputStream() {
                            override fun read(): Int {
                                readStarted.complete(Unit)
                                assertTrue(cancelCalled.await(5, TimeUnit.SECONDS))
                                return -1
                            }
                        }
                    },
                )
            },
        )
        val deferred = async(Dispatchers.IO) { cancelFetcher.fetch("https://example.com/cancel.jpg") }
        readStarted.await()
        val cancellingThread = Thread.currentThread()
        deferred.cancel()
        assertTrue(cancelCalled.await(5, TimeUnit.SECONDS))
        assertNotSame(cancellingThread, assertNotNull(cancelThread.get()))
        assertFailsWith<CancellationException> { deferred.await() }
    }

    @Test fun networkFetcherClassifiesContentTypesBeforeReadingBody() = runTest {
        // Non-image 200 responses and malformed non-empty headers fail transiently without reading body
        for (transientType in listOf("text/html; charset=utf-8", "text/plain", "application/json", "application/xml", "invalid", "; charset=utf-8")) {
            val fetcher = NetworkCoverFetcher(
                callFactory = fakeCallFactory { request, _ ->
                    fakeResponse(
                        request = request,
                        code = 200,
                        headers = mapOf("Content-Type" to transientType),
                        inputStream = { unreadStream("Must not read body for Content-Type $transientType") },
                    )
                },
            )
            assertEquals(CoverFetchResult.Failed, fetcher.fetch("https://example.com/cover.jpg"), transientType)
        }

        // Unsupported image/* formats are definitively unavailable without reading body
        for (unsupportedImage in listOf("image/gif", "image/svg+xml; charset=utf-8", "image/tiff", "image/gif; quirky")) {
            val fetcher = NetworkCoverFetcher(
                callFactory = fakeCallFactory { request, _ ->
                    fakeResponse(
                        request = request,
                        code = 200,
                        headers = mapOf("Content-Type" to unsupportedImage),
                        inputStream = { unreadStream("Must not read body for Content-Type $unsupportedImage") },
                    )
                },
            )
            assertEquals(CoverFetchResult.Unavailable, fetcher.fetch("https://example.com/cover.jpg"), unsupportedImage)
        }

        // Allowed image types (including trailing semicolons / quirky parameters), octet-stream, and absent Content-Type proceed to read body
        val payload = byteArrayOf(1, 2, 3, 4)
        for (allowedType in listOf(
            "image/jpeg",
            "image/jpeg;",
            "Image/PNG; charset=binary",
            "image/png; quirky-param",
            "image/webp; charset=",
            "image/jpg",
            "application/octet-stream",
            null,
        )) {
            val headers = if (allowedType != null) mapOf("Content-Type" to allowedType) else emptyMap()
            val fetcher = NetworkCoverFetcher(
                callFactory = fakeCallFactory { request, _ ->
                    fakeResponse(request, code = 200, body = payload, headers = headers)
                },
            )
            val result = assertIs<CoverFetchResult.Bytes>(fetcher.fetch("https://example.com/cover.jpg"), "Content-Type=$allowedType")
            assertContentEquals(payload, result.data)
        }
    }
}
