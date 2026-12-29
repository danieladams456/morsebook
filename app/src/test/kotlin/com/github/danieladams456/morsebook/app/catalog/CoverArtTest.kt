package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import morsebook.v1.Book
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverArtTest {
    private fun seBook(externalId: String) = Book.newBuilder()
        .setId("se-test")
        .setTitle("Title")
        .setSource(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS).setExternalId(externalId))
        .build()

    private fun pgBook(externalId: String) = Book.newBuilder()
        .setId("pg-test")
        .setTitle("Title")
        .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId(externalId))
        .build()

    @Test fun coverUrlForStandardEbooksMatchesGithubRepositorySlug() {
        assertEquals(
            "https://raw.githubusercontent.com/standardebooks/jane-austen_pride-and-prejudice/master/images/cover.jpg",
            coverUrlFor(seBook("https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice")),
        )
        assertEquals(
            "https://raw.githubusercontent.com/standardebooks/fyodor-dostoevsky_the-brothers-karamazov_constance-garnett/master/images/cover.jpg",
            coverUrlFor(seBook("https://standardebooks.org/ebooks/fyodor-dostoevsky/the-brothers-karamazov/constance-garnett")),
        )
        val longAuthor = "a".repeat(60)
        val longTitle = "b".repeat(60)
        val expectedRepo = ("${longAuthor}_${longTitle}").take(100)
        assertEquals(100, expectedRepo.length)
        assertEquals(
            "https://raw.githubusercontent.com/standardebooks/$expectedRepo/master/images/cover.jpg",
            coverUrlFor(seBook("https://standardebooks.org/ebooks/$longAuthor/$longTitle")),
        )
    }

    @Test fun coverUrlForProjectGutenbergUsesCacheImagePath() {
        assertEquals(
            "https://www.gutenberg.org/cache/epub/1342/images/cover.jpg",
            coverUrlFor(pgBook("1342")),
        )
    }

    @Test fun coverUrlForRejectsInvalidOrUnsupportedSources() {
        assertNull(coverUrlFor(Book.newBuilder().setId("x").setTitle("No source").build()))
        assertNull(coverUrlFor(pgBook("0")))
        assertNull(coverUrlFor(pgBook("-5")))
        assertNull(coverUrlFor(pgBook("abc")))
        assertNull(coverUrlFor(seBook("http://standardebooks.org/ebooks/a/b")))
        assertNull(coverUrlFor(seBook("https://standardebooks.org/ebooks/onlyone")))
        assertNull(coverUrlFor(seBook("https://example.com/ebooks/a/b")))
    }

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

    @Test fun sampleSizeUsesLargestSafePowerOfTwo() {
        assertEquals(1, computeCoverSampleSize(300, 450, 300, 450))
        assertEquals(1, computeCoverSampleSize(900, 1350, 600, 900))
        assertEquals(2, computeCoverSampleSize(1400, 2100, 600, 900))
        assertEquals(4, computeCoverSampleSize(2400, 3600, 600, 900))
    }

    private fun fakeConnection(
        url: String,
        code: Int,
        body: ByteArray = byteArrayOf(),
        headers: Map<String, String> = emptyMap(),
        contentLength: Long = -1L,
        inputStreamOverride: (() -> InputStream)? = null,
        onDisconnect: () -> Unit = {},
    ): HttpURLConnection = object : HttpURLConnection(URL(url)) {
        override fun connect() {}
        override fun disconnect() { onDisconnect() }
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        override fun getContentLengthLong(): Long = contentLength
        override fun getInputStream(): InputStream = inputStreamOverride?.invoke() ?: body.inputStream()
    }

    @Test fun networkFetcherClassifiesStatusesWithoutTouchingStreamOn404Or410() = runBlocking {
        for (missingCode in listOf(404, 410)) {
            val fetcher = NetworkCoverFetcher(connect = { url ->
                fakeConnection(url, missingCode, inputStreamOverride = {
                    error("inputStream must not be read on HTTP $missingCode")
                })
            })
            assertEquals(CoverFetchResult.Unavailable, fetcher.fetch("https://example.com/cover.jpg"))
        }

        for (transientCode in listOf(429, 500, 502, 503, 403, 204)) {
            val fetcher = NetworkCoverFetcher(connect = { url -> fakeConnection(url, transientCode) })
            assertEquals(CoverFetchResult.Failed, fetcher.fetch("https://example.com/cover.jpg"))
        }

        val ioFetcher = NetworkCoverFetcher(connect = { throw IOException("No network") })
        assertEquals(CoverFetchResult.Failed, ioFetcher.fetch("https://example.com/cover.jpg"))

        // Reject non-HTTPS URLs outright
        val nonHttps = NetworkCoverFetcher(connect = { error("Should not connect to http://") })
        assertEquals(CoverFetchResult.Failed, nonHttps.fetch("http://example.com/cover.jpg"))
    }

    @Test fun networkFetcherEnforcesWireCapAndTruncation(): Unit = runBlocking {
        val exact = ByteArray(1024) { 7 }
        val okFetcher = NetworkCoverFetcher(
            connect = { url -> fakeConnection(url, 200, body = exact, contentLength = exact.size.toLong()) },
            maxBytes = 1024,
        )
        val ok = assertIs<CoverFetchResult.Bytes>(okFetcher.fetch("https://example.com/cover.jpg"))
        assertContentEquals(exact, ok.data)

        // Rejected via Content-Length before reading inputStream
        val headerOverCap = NetworkCoverFetcher(
            connect = { url ->
                fakeConnection(url, 200, contentLength = 1025L, inputStreamOverride = {
                    error("Should not stream when Content-Length exceeds cap")
                })
            },
            maxBytes = 1024,
        )
        assertEquals(CoverFetchResult.Unavailable, headerOverCap.fetch("https://example.com/cover.jpg"))

        // Rejected while streaming when Content-Length is unknown
        var bytesPulled = 0
        val streamOverCap = NetworkCoverFetcher(
            connect = { url ->
                fakeConnection(url, 200, inputStreamOverride = {
                    object : InputStream() {
                        override fun read(): Int { bytesPulled++; return 1 }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            bytesPulled += len
                            return len
                        }
                    }
                })
            },
            maxBytes = 1024,
        )
        assertEquals(CoverFetchResult.Unavailable, streamOverCap.fetch("https://example.com/cover.jpg"))
        assertTrue(bytesPulled <= 1025, "Read too many bytes past cap: $bytesPulled")

        // Truncated response (fewer bytes than Content-Length) is transient failure, not permanent unavailable
        val truncated = NetworkCoverFetcher(
            connect = { url -> fakeConnection(url, 200, body = ByteArray(50), contentLength = 100L) },
            maxBytes = 1024,
        )
        assertEquals(CoverFetchResult.Failed, truncated.fetch("https://example.com/cover.jpg"))

        // Int.MAX_VALUE maxBytes does not overflow byte-budget arithmetic, and non-positive maxBytes is rejected
        val maxCap = NetworkCoverFetcher(
            connect = { url -> fakeConnection(url, 200, body = exact) },
            maxBytes = Int.MAX_VALUE,
        )
        assertContentEquals(exact, assertIs<CoverFetchResult.Bytes>(maxCap.fetch("https://example.com/cover.jpg")).data)
        assertFailsWith<IllegalArgumentException> { NetworkCoverFetcher(maxBytes = 0) }
        assertFailsWith<IllegalArgumentException> { NetworkCoverFetcher(maxBytes = -1) }
    }

    @Test fun networkFetcherHandlesHttpsRedirectsSafely() = runBlocking {
        // 5 HTTPS hops (including relative path) succeeds
        val visited = mutableListOf<String>()
        val payload = byteArrayOf(1, 2, 3, 4)
        val fiveHops = NetworkCoverFetcher(connect = { url ->
            visited += url
            when (visited.size) {
                1 -> fakeConnection(url, 301, headers = mapOf("Location" to "https://cdn.example.com/step2"))
                2 -> fakeConnection(url, 302, headers = mapOf("Location" to "/step3"))
                3 -> fakeConnection(url, 303, headers = mapOf("Location" to "https://cdn.example.com/step4"))
                4 -> fakeConnection(url, 307, headers = mapOf("Location" to "https://cdn.example.com/step5"))
                5 -> fakeConnection(url, 308, headers = mapOf("Location" to "https://cdn.example.com/final.jpg"))
                else -> fakeConnection(url, 200, body = payload)
            }
        })
        val ok = assertIs<CoverFetchResult.Bytes>(fiveHops.fetch("https://example.com/start.jpg"))
        assertContentEquals(payload, ok.data)
        assertEquals("https://cdn.example.com/step3", visited[2])
        assertEquals(6, visited.size)

        // 6th redirect fails
        val tooMany = NetworkCoverFetcher(connect = { url ->
            fakeConnection(url, 302, headers = mapOf("Location" to "https://example.com/loop"))
        })
        assertEquals(CoverFetchResult.Failed, tooMany.fetch("https://example.com/start.jpg"))

        // Reject HTTPS -> HTTP downgrade
        val downgrade = NetworkCoverFetcher(connect = { url ->
            assertTrue(url.startsWith("https://"), "Must never follow http:// redirect: $url")
            fakeConnection(url, 302, headers = mapOf("Location" to "http://insecure.example.com/cover.jpg"))
        })
        assertEquals(CoverFetchResult.Failed, downgrade.fetch("https://example.com/start.jpg"))

        // Reject missing or malformed Location header
        val missingLoc = NetworkCoverFetcher(connect = { url -> fakeConnection(url, 302) })
        assertEquals(CoverFetchResult.Failed, missingLoc.fetch("https://example.com/start.jpg"))

        val malformedLoc = NetworkCoverFetcher(connect = { url ->
            fakeConnection(url, 302, headers = mapOf("Location" to "https://bad host/cover.jpg"))
        })
        assertEquals(CoverFetchResult.Failed, malformedLoc.fetch("https://example.com/start.jpg"))
    }

    @Test fun networkFetcherEnforcesDeadlineAndCancellationOnBlockedRead(): Unit = runBlocking {
        // Deadline fires and classifies blocked read as transient Failed
        val deadlineDisconnected = CountDownLatch(1)
        val slowFetcher = NetworkCoverFetcher(
            connect = { url ->
                fakeConnection(
                    url,
                    200,
                    onDisconnect = { deadlineDisconnected.countDown() },
                    inputStreamOverride = {
                        object : InputStream() {
                            override fun read(): Int {
                                assertTrue(deadlineDisconnected.await(5, TimeUnit.SECONDS))
                                return -1
                            }
                        }
                    },
                )
            },
            deadlineMillis = 100L,
        )
        assertEquals(CoverFetchResult.Failed, slowFetcher.fetch("https://example.com/slow.jpg"))

        // Coroutine cancellation disconnects blocked read off the cancelling thread and propagates CancellationException
        val readStarted = CountDownLatch(1)
        val cancelDisconnected = CountDownLatch(1)
        val disconnectThread = AtomicReference<Thread?>(null)
        val cancelFetcher = NetworkCoverFetcher(
            connect = { url ->
                fakeConnection(
                    url,
                    200,
                    onDisconnect = {
                        disconnectThread.compareAndSet(null, Thread.currentThread())
                        cancelDisconnected.countDown()
                    },
                    inputStreamOverride = {
                        object : InputStream() {
                            override fun read(): Int {
                                readStarted.countDown()
                                assertTrue(cancelDisconnected.await(5, TimeUnit.SECONDS))
                                return -1
                            }
                        }
                    },
                )
            },
            deadlineMillis = 60_000L,
        )
        val deferred = async(Dispatchers.IO) { cancelFetcher.fetch("https://example.com/cancel.jpg") }
        assertTrue(readStarted.await(5, TimeUnit.SECONDS))
        val cancellingThread = Thread.currentThread()
        deferred.cancel()
        assertTrue(cancelDisconnected.await(5, TimeUnit.SECONDS))
        assertNotSame(cancellingThread, assertNotNull(disconnectThread.get()))
        assertFailsWith<CancellationException> { deferred.await() }
    }

    @Test fun networkFetcherClassifiesContentTypesBeforeReadingBody() = runBlocking {
        // Non-image 200 responses (e.g. HTML error/maintenance pages) fail transiently without reading body
        for (transientType in listOf("text/html; charset=utf-8", "text/plain", "application/json", "application/xml")) {
            val fetcher = NetworkCoverFetcher(connect = { url ->
                fakeConnection(
                    url,
                    200,
                    headers = mapOf("Content-Type" to transientType),
                    inputStreamOverride = { error("Must not read body for Content-Type $transientType") },
                )
            })
            assertEquals(CoverFetchResult.Failed, fetcher.fetch("https://example.com/cover.jpg"), transientType)
        }

        // Unsupported image/* formats are definitively unavailable without reading body
        for (unsupportedImage in listOf("image/gif", "image/svg+xml; charset=utf-8", "image/tiff")) {
            val fetcher = NetworkCoverFetcher(connect = { url ->
                fakeConnection(
                    url,
                    200,
                    headers = mapOf("Content-Type" to unsupportedImage),
                    inputStreamOverride = { error("Must not read body for Content-Type $unsupportedImage") },
                )
            })
            assertEquals(CoverFetchResult.Unavailable, fetcher.fetch("https://example.com/cover.jpg"), unsupportedImage)
        }

        // Allowed image types, octet-stream, and absent Content-Type proceed to read body
        val payload = byteArrayOf(1, 2, 3, 4)
        for (allowedType in listOf("image/jpeg", "Image/PNG; charset=binary", "image/webp", "image/jpg", "application/octet-stream", null)) {
            val headers = if (allowedType != null) mapOf("Content-Type" to allowedType) else emptyMap()
            val fetcher = NetworkCoverFetcher(connect = { url -> fakeConnection(url, 200, body = payload, headers = headers) })
            val result = assertIs<CoverFetchResult.Bytes>(fetcher.fetch("https://example.com/cover.jpg"))
            assertContentEquals(payload, result.data)
        }
    }
}
