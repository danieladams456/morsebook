package com.github.danieladams456.morsebook.app.catalog

import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CoverLoaderTest {
    @get:Rule val temp = TemporaryFolder()

    private companion object {
        const val BASE_TIME_MILLIS = 1_000_000L
    }

    private fun TestScope.testLoader(
        fetcher: CoverFetcher?,
        maxBytes: Long = DEFAULT_COVER_CACHE_MAX_BYTES,
        ttlMillis: Long = DEFAULT_COVER_CACHE_TTL_MILLIS,
        failureCooldownMillis: Long = DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS,
        maxUnavailableEntries: Int = DEFAULT_MAX_UNAVAILABLE_CACHE_ENTRIES,
        maxConcurrentFetches: Int = DEFAULT_MAX_CONCURRENT_COVER_FETCHES,
        clock: () -> Long = { BASE_TIME_MILLIS + testScheduler.currentTime },
        transcode: (ByteArray) -> ByteArray? = { it },
        dir: java.io.File = temp.newFolder(),
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        scope: CoroutineScope = backgroundScope,
    ) = CoverLoader(
        cache = CoverCache(
            directory = dir,
            maxBytes = maxBytes,
            ttlMillis = ttlMillis,
            clock = clock,
        ),
        fetcher = fetcher,
        failureCooldownMillis = failureCooldownMillis,
        maxUnavailableEntries = maxUnavailableEntries,
        maxConcurrentFetches = maxConcurrentFetches,
        clock = clock,
        transcode = transcode,
        ioDispatcher = ioDispatcher,
        scope = scope,
    )

    @Test fun loadPopulatesCacheAndServesSubsequentHitsWithoutRefetching() = runTest {
        val dir = temp.newFolder("covers")
        val fetches = AtomicInteger()
        val payload = "webp-bytes".toByteArray()
        val url = "https://example.com/a/cover.jpg"
        val loader = testLoader(
            fetcher = { fetches.incrementAndGet(); CoverFetchResult.Bytes(payload) },
            dir = dir,
        )

        assertNull(loader.peek(url))
        val first = assertIs<CoverLoadResult.Ready>(loader.load(url))
        assertContentEquals(payload, first.file.readBytes())
        assertEquals(1, fetches.get())

        advanceTimeBy(1_000_000L)
        assertEquals(first.file, loader.peek(url))
        assertEquals(2_000_000L, Files.getLastModifiedTime(first.file.toPath()).toMillis())

        advanceTimeBy(1_000_000L)
        val second = assertIs<CoverLoadResult.Ready>(loader.load(url))
        assertEquals(first.file, second.file)
        assertEquals(1, fetches.get())
        assertEquals(3_000_000L, Files.getLastModifiedTime(second.file.toPath()).toMillis())
    }

    @Test fun cacheWriteFailureReturnsFailed() = runTest {
        val dir = temp.newFolder("covers")
        val loader = testLoader(
            fetcher = { CoverFetchResult.Bytes(ByteArray(300)) },
            maxBytes = 250L,
            dir = dir,
        )
        assertEquals(CoverLoadResult.Failed, loader.load("https://example.com/huge"))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun concurrentRequestsCoalesceIntoOneFetchWithRefCountedCancellation() = runTest {
        val fetches = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<ByteArray>()
        val loader = testLoader(
            fetcher = {
                fetches.incrementAndGet()
                started.complete(Unit)
                CoverFetchResult.Bytes(gate.await())
            },
        )
        val url = "https://example.com/shared.jpg"

        val waiter1 = async { loader.load(url) }
        runCurrent()
        started.await()
        val waiter2 = async(start = CoroutineStart.UNDISPATCHED) { loader.load(url) }

        waiter1.cancel()
        assertTrue(runCatching { waiter1.await() }.exceptionOrNull() is CancellationException)

        val expected = "coalesced-image".toByteArray()
        gate.complete(expected)
        val result2 = assertIs<CoverLoadResult.Ready>(waiter2.await())
        assertContentEquals(expected, result2.file.readBytes())
        assertEquals(1, fetches.get())
    }

    @Test fun cancellingSoleWaiterCancelsFetchWithoutPoisoningCooldownOr404Cache() = runTest {
        val fetches = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val loader = testLoader(
            fetcher = {
                val attempt = fetches.incrementAndGet()
                if (attempt == 1) {
                    started.complete(Unit)
                    try {
                        CompletableDeferred<CoverFetchResult>().await()
                    } catch (e: CancellationException) {
                        cancelled.complete(Unit)
                        throw e
                    }
                } else {
                    CoverFetchResult.Bytes("recovered".toByteArray())
                }
            },
        )
        val url = "https://example.com/cancel-sole.jpg"

        val sole = async { loader.load(url) }
        runCurrent()
        started.await()
        sole.cancel()
        runCurrent()
        cancelled.await()

        // Immediate retry succeeds without waiting for transient cooldown
        val result = assertIs<CoverLoadResult.Ready>(loader.load(url))
        assertEquals("recovered", result.file.readText())
        assertEquals(2, fetches.get())
    }

    @Test fun abnormalJobExitsCleanUpInFlightWithoutDeadlockingWaiters() = runTest {
        // 1. Fetcher throws a stray CancellationException while the loader job itself is active
        val attempts = AtomicInteger()
        val strayLoader = testLoader(
            fetcher = {
                if (attempts.incrementAndGet() == 1) throw CancellationException("stray fetcher cancel")
                CoverFetchResult.Bytes("recovered".toByteArray())
            },
            failureCooldownMillis = 15_000L,
        )
        val strayUrl = "https://example.com/stray.jpg"
        assertEquals(CoverLoadResult.Failed, strayLoader.load(strayUrl))
        advanceTimeBy(15_000L)
        val recovered = assertIs<CoverLoadResult.Ready>(strayLoader.load(strayUrl))
        assertEquals("recovered", recovered.file.readText())
        assertEquals(2, attempts.get())

        // 2. External scope cancellation during an in-flight fetch (and on an already-cancelled scope)
        val externalScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val started = CompletableDeferred<Unit>()
        val scopedLoader = testLoader(
            fetcher = {
                started.complete(Unit)
                CompletableDeferred<CoverFetchResult>().await()
            },
            scope = externalScope,
        )
        val waiter = async { scopedLoader.load("https://example.com/scoped.jpg") }
        runCurrent()
        started.await()
        externalScope.cancel()
        assertFailsWith<CancellationException> { waiter.await() }
        assertFailsWith<CancellationException> { scopedLoader.load("https://example.com/after-cancel.jpg") }

        // 3. Non-Exception Error (e.g. OOM/AssertionError) during transcode cleans up inFlight and propagates
        val transcodeAttempts = AtomicInteger()
        val errorLoader = testLoader(
            fetcher = { CoverFetchResult.Bytes("raw".toByteArray()) },
            transcode = { bytes ->
                if (transcodeAttempts.incrementAndGet() == 1) throw AssertionError("simulated error")
                bytes
            },
        )
        val errorUrl = "https://example.com/error.jpg"
        assertFailsWith<AssertionError> { errorLoader.load(errorUrl) }
        val retried = assertIs<CoverLoadResult.Ready>(errorLoader.load(errorUrl))
        assertEquals("raw", retried.file.readText())
        assertEquals(2, transcodeAttempts.get())
    }

    @Test fun sessionUnavailableCacheIsBoundedAndSkipsRefetching() = runTest {
        val fetches = AtomicInteger()
        val loader = testLoader(
            fetcher = { fetches.incrementAndGet(); CoverFetchResult.Unavailable },
            maxUnavailableEntries = 2,
        )
        assertEquals(CoverLoadResult.Unavailable, loader.load("https://example.com/1"))
        assertEquals(CoverLoadResult.Unavailable, loader.load("https://example.com/1"))
        assertEquals(1, fetches.get())

        assertEquals(CoverLoadResult.Unavailable, loader.load("https://example.com/2"))
        assertEquals(CoverLoadResult.Unavailable, loader.load("https://example.com/3"))
        assertEquals(3, fetches.get())

        // Entry 1 was evicted by maxUnavailableEntries = 2, so it fetches again
        assertEquals(CoverLoadResult.Unavailable, loader.load("https://example.com/1"))
        assertEquals(4, fetches.get())
    }

    @Test fun invalidImageTranscodeClassifiesAsUnavailableAndCachesForSession() = runTest {
        val fetches = AtomicInteger()
        val loader = testLoader(
            fetcher = { fetches.incrementAndGet(); CoverFetchResult.Bytes("not-an-image".toByteArray()) },
            transcode = { null },
        )
        val url = "https://example.com/bad.jpg"
        assertEquals(CoverLoadResult.Unavailable, loader.load(url))
        assertEquals(CoverLoadResult.Unavailable, loader.load(url))
        assertEquals(1, fetches.get())
    }

    @Test fun transcodeEncodingFailureClassifiesAsRetryableFailed() = runTest {
        val attempts = AtomicInteger()
        val loader = testLoader(
            fetcher = { CoverFetchResult.Bytes("raw-cover".toByteArray()) },
            transcode = { bytes ->
                if (attempts.incrementAndGet() == 1) throw IOException("Failed to encode cover image")
                bytes
            },
            failureCooldownMillis = 15_000L,
        )
        val url = "https://example.com/encode-fail.jpg"

        assertEquals(CoverLoadResult.Failed, loader.load(url))
        assertEquals(1, attempts.get())

        advanceTimeBy(15_000L)
        val ready = assertIs<CoverLoadResult.Ready>(loader.load(url))
        assertEquals("raw-cover", ready.file.readText())
        assertEquals(2, attempts.get())
    }

    @Test fun transientFailureRespectsCooldownThenRetriesCleanly() = runTest {
        val fetches = AtomicInteger()
        val loader = testLoader(
            fetcher = {
                if (fetches.incrementAndGet() == 1) CoverFetchResult.Failed
                else CoverFetchResult.Bytes("ok".toByteArray())
            },
            failureCooldownMillis = 15_000L,
        )
        val url = "https://example.com/flaky.jpg"

        assertEquals(CoverLoadResult.Failed, loader.load(url))
        assertEquals(1, fetches.get())

        // Still within 15s cooldown -> no second fetch
        advanceTimeBy(14_999L)
        assertEquals(CoverLoadResult.Failed, loader.load(url))
        assertEquals(1, fetches.get())

        // Past 15s cooldown -> retries and succeeds
        advanceTimeBy(1L)
        val ready = assertIs<CoverLoadResult.Ready>(loader.load(url))
        assertEquals("ok", ready.file.readText())
        assertEquals(2, fetches.get())
    }

    @Test fun disabledFetcherMakesZeroNetworkCallsButPeekAndLoadStillReadLocalFiles() = runTest {
        val dir = temp.newFolder("covers")
        val cachedUrl = "https://example.com/already-cached.jpg"
        val missingUrl = "https://example.com/missing.jpg"
        val existing = dir.resolve(coverCacheKey(cachedUrl)).apply {
            writeBytes("existing-webp".toByteArray())
        }
        Files.setLastModifiedTime(existing.toPath(), FileTime.fromMillis(BASE_TIME_MILLIS))

        val loader = testLoader(fetcher = null, dir = dir)
        assertFalse(loader.isFetchingEnabled)
        assertNull(loader.peek(missingUrl))
        assertEquals(CoverLoadResult.Disabled, loader.load(missingUrl))
        assertEquals(existing, loader.peek(cachedUrl))
        assertEquals(CoverLoadResult.Ready(existing), loader.load(cachedUrl))
    }

    @Test fun concurrencyCapLimitsSimultaneousFetchesAndCancelsQueuedWaitersCleanly() = runTest {
        assertFailsWith<IllegalArgumentException> { testLoader(fetcher = null, maxConcurrentFetches = 0) }
        assertFailsWith<IllegalArgumentException> { testLoader(fetcher = null, maxUnavailableEntries = 0) }
        assertFailsWith<IllegalArgumentException> { testLoader(fetcher = null, failureCooldownMillis = -1L) }

        val active = AtomicInteger()
        val peakActive = AtomicInteger()
        val startedFirstTwo = CompletableDeferred<Unit>()
        val releaseFirstTwo = CompletableDeferred<Unit>()
        val startedUrls = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val loader = testLoader(
            fetcher = { url ->
                startedUrls += url
                val current = active.incrementAndGet()
                peakActive.accumulateAndGet(current, ::maxOf)
                if (startedUrls.size == 2) startedFirstTwo.complete(Unit)
                try {
                    if (url.endsWith("/1") || url.endsWith("/2")) {
                        releaseFirstTwo.await()
                    }
                    CoverFetchResult.Bytes(url.toByteArray())
                } finally {
                    active.decrementAndGet()
                }
            },
            maxConcurrentFetches = 2,
        )

        val r1 = async { loader.load("https://example.com/1") }
        val r2 = async { loader.load("https://example.com/2") }
        runCurrent()
        startedFirstTwo.await()

        val r3 = async { loader.load("https://example.com/3") }
        val r4 = async { loader.load("https://example.com/4") }
        runCurrent()

        // Both queued waiters are suspended on the semaphore; peak concurrency must stay at 2
        assertEquals(2, peakActive.get())
        assertFalse("https://example.com/3" in startedUrls)
        assertFalse("https://example.com/4" in startedUrls)

        // Cancel queued r3 before releasing permits -> fetcher must never be called for /3
        r3.cancel()
        assertTrue(runCatching { r3.await() }.exceptionOrNull() is CancellationException)

        releaseFirstTwo.complete(Unit)
        assertEquals("https://example.com/1", assertIs<CoverLoadResult.Ready>(r1.await()).file.readText())
        assertEquals("https://example.com/2", assertIs<CoverLoadResult.Ready>(r2.await()).file.readText())
        assertEquals("https://example.com/4", assertIs<CoverLoadResult.Ready>(r4.await()).file.readText())
        assertEquals(2, peakActive.get())
        assertFalse("https://example.com/3" in startedUrls)

        // Cancelled /3 can still be fetched immediately without cooldown
        val retried3 = assertIs<CoverLoadResult.Ready>(loader.load("https://example.com/3"))
        assertEquals("https://example.com/3", retried3.file.readText())
    }
}
