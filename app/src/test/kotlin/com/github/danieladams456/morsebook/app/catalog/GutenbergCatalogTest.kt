package com.github.danieladams456.morsebook.app.catalog

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient

class GutenbergCatalogTest {
    @Test fun downloadAcceptsBomIndentationAndCrLfAndStripsEnvelopeDuringImport() = runTest {
        val text = "\uFEFF\t*** START OF THIS PROJECT GUTENBERG EBOOK Alice ***\r\n" +
            "Hello world.\r\n  *** END OF THIS PROJECT GUTENBERG EBOOK Alice ***\r\nFooter"
        assertEquals("Hello world.", importResponse(text).chapters.single().text)
    }

    @Test fun htmlWithBogusGutenbergMarkerFailsAtDownload() = runTest {
        val html = "<html><body>\r\n*** START OF THIS PROJECT GUTENBERG EBOOK Alice ***\r\nDenied</body></html>"
        assertFailsWith<IOException> { importResponse(html) }
    }

    private suspend fun importResponse(text: String): ImportedBook {
        val callFactory = fakeCallFactory { request, _ ->
            fakeResponse(request, code = 200, body = text.toByteArray())
        }
        val book = catalogBook(11, "Alice", "Carroll", "")
        return GutenbergImporter(GutenbergDownloads(callFactory)::download).importBook(book.metadata)
    }

    @Test fun callTimeoutCancelsBlockedReadAndRejectsPartialText() = runTest {
        val canceled = CountDownLatch(1)
        val client = interceptingClient(
            configure = {
                callTimeout(100, TimeUnit.MILLISECONDS)
                eventListener(object : EventListener() {
                    override fun canceled(call: Call) { canceled.countDown() }
                })
            },
        ) { request, _ ->
            assertTrue(canceled.await(5, TimeUnit.SECONDS), "Timed out waiting for OkHttp callTimeout")
            fakeResponse(request = request, code = 200, body = "partial".toByteArray())
        }
        assertFailsWith<InterruptedIOException> {
            downloadText(client, "https://example.com/pg11.txt")
        }
    }

    @Test fun cancellingDownloadCancelsOkHttpCallOffThreadAndPropagatesCancellation() = runTest {
        val readStarted = CompletableDeferred<Unit>()
        val canceled = CountDownLatch(1)
        val cancelThread = AtomicReference<Thread?>(null)
        val callFactory = fakeCallFactory(
            onCancel = {
                cancelThread.compareAndSet(null, Thread.currentThread())
                canceled.countDown()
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
                            check(canceled.await(5, TimeUnit.SECONDS))
                            return -1
                        }
                    }
                },
            )
        }

        val job = async(Dispatchers.IO) {
            downloadText(callFactory, "https://example.com/pg11.txt")
        }
        readStarted.await()
        val cancellingThread = Thread.currentThread()
        job.cancel()
        assertTrue(canceled.await(5, TimeUnit.SECONDS))
        assertNotSame(cancellingThread, assertNotNull(cancelThread.get()))
        assertFailsWith<CancellationException> { job.await() }
    }

    @Test fun downloadEnforcesByteCapsFromHeaderAndStream() = runTest {
        val headerOverCap = fakeCallFactory { request, _ ->
            fakeResponse(
                request = request,
                code = 200,
                contentLength = 101L,
                inputStream = {
                    object : InputStream() {
                        override fun read(): Int = error("Must not read stream when Content-Length exceeds cap")
                    }
                },
            )
        }
        assertFailsWith<IOException> {
            download(headerOverCap, "https://example.com/big", limit = 100) { it.readBytes() }
        }

        var pulled = 0
        val streamOverCap = fakeCallFactory { request, _ ->
            fakeResponse(
                request = request,
                code = 200,
                contentLength = -1L,
                inputStream = {
                    object : InputStream() {
                        override fun read(): Int { pulled++; return 'a'.code }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            pulled += len
                            return len
                        }
                    }
                },
            )
        }
        assertFailsWith<IOException> {
            download(streamOverCap, "https://example.com/stream", limit = 100) { it.readBytes() }
        }
        // Okio buffers one 8 KiB segment on refill; verify we stop immediately without draining further.
        assertTrue(pulled <= 8192, "Read too many bytes past cap: $pulled")

        // Exact limit succeeds; skipping past the limit must not bypass the byte cap.
        val exact = ByteArray(100) { 'x'.code.toByte() }
        val exactFactory = fakeCallFactory { request, _ ->
            fakeResponse(request, code = 200, body = exact, contentLength = -1L)
        }
        assertEquals(100, download(exactFactory, "https://example.com/exact", limit = 100) { it.readBytes().size })

        boundedInputStream(ByteArray(100) { 1 }.inputStream(), limit = 100).use { stream ->
            assertEquals(50L, stream.skip(50L))
            assertEquals(50, stream.readBytes().size)
        }
        assertFailsWith<IOException> {
            boundedInputStream(ByteArray(200) { 1 }.inputStream(), limit = 100).use { stream ->
                stream.skip(150L)
            }
        }
        assertFailsWith<IOException> {
            boundedInputStream(ByteArray(101) { 1 }.inputStream(), limit = 100).use { stream ->
                assertEquals(50L, stream.skip(50L))
                stream.readBytes()
            }
        }

        // Subsequent reads/skips after exceeding limit keep failing instead of returning 0,
        // out-of-bounds buffer slices throw IndexOutOfBoundsException, and non-positive limits fail.
        boundedInputStream(ByteArray(20) { 1 }.inputStream(), limit = 10).use { stream ->
            val buf = ByteArray(20)
            assertFailsWith<IOException> { stream.read(buf, 0, buf.size) }
            assertFailsWith<IOException> { stream.read(buf, 0, 5) }
            assertFailsWith<IOException> { stream.skip(5L) }
            assertFailsWith<IOException> { stream.read() }
        }
        boundedInputStream(ByteArray(20) { 1 }.inputStream(), limit = 1).use { stream ->
            assertFailsWith<IndexOutOfBoundsException> { stream.read(ByteArray(4), 0, 10) }
        }
        assertFailsWith<IllegalArgumentException> { boundedInputStream(ByteArray(1).inputStream(), limit = 0) }
        assertFailsWith<IllegalArgumentException> { boundedInputStream(ByteArray(1).inputStream(), limit = -1) }
    }

    @Test fun sharedClientAndStandardEbooksConfigureHttpsOnlyRedirectPolicies() = runTest {
        val shared = createHttpClient()
        assertTrue(shared.followRedirects)
        assertFalse(shared.followSslRedirects)
        assertEquals(BOOK_DOWNLOAD_TIMEOUT_MILLIS.toInt(), shared.callTimeoutMillis)

        val seImporter = StandardEbooksImporter(shared)
        val derived = seImporter.callFactory as OkHttpClient
        assertFalse(derived.followRedirects)
        assertFalse(derived.followSslRedirects)
        assertEquals(shared.connectionPool, derived.connectionPool)

        val entry = standardEntry().metadata

        // Redirect and missing-repo responses are rejected by StandardEbooksImporter
        val redirecting = StandardEbooksImporter(
            fakeCallFactory { request, _ ->
                fakeResponse(request, code = 302, headers = mapOf("Location" to "https://github.com/other"))
            },
        )
        assertFailsWith<IOException> { redirecting.importBook(entry) }

        val notFound = StandardEbooksImporter(
            fakeCallFactory { request, _ ->
                fakeResponse(request, code = 401, body = "Repository not found.".toByteArray())
            },
        )
        assertFailsWith<IOException> { notFound.importBook(entry) }

        // Malformed Git protocol payload maps to ConversionFailure (allowing grouped edition fallback)
        val corruptGit = StandardEbooksImporter(
            fakeCallFactory { request, _ ->
                fakeResponse(
                    request,
                    code = 200,
                    headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
                    body = "not-a-pkt-line".toByteArray(),
                )
            },
        )
        assertFailsWith<ConversionFailure> { corruptGit.importBook(entry) }

        // Cancelling a Standard Ebooks import cancels the in-flight Git upload-pack Call
        val blobReadStarted = CompletableDeferred<Unit>()
        val blobCanceled = CountDownLatch(1)
        var step = 0
        val cancellableSe = StandardEbooksImporter(
            fakeCallFactory(onCancel = { blobCanceled.countDown() }) { request, _ ->
                assertEquals(standardUploadPackUrl, request.url.toString())
                step++
                if (step < 3) {
                    fakeResponse(
                        request = request,
                        code = 200,
                        headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
                        body = fixtureGitResponse(request),
                    )
                } else {
                    fakeResponse(
                        request = request,
                        code = 200,
                        headers = mapOf("Content-Type" to "application/x-git-upload-pack-result"),
                        contentLength = -1L,
                        inputStream = {
                            object : InputStream() {
                                override fun read(): Int {
                                    blobReadStarted.complete(Unit)
                                    check(blobCanceled.await(5, TimeUnit.SECONDS))
                                    return -1
                                }
                            }
                        },
                    )
                }
            },
        )
        val seJob = async(Dispatchers.IO) { cancellableSe.importBook(entry) }
        blobReadStarted.await()
        seJob.cancel()
        assertTrue(blobCanceled.await(5, TimeUnit.SECONDS))
        assertFailsWith<CancellationException> { seJob.await() }
    }
}
