package com.github.danieladams456.morsebook.app.catalog

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class CoverCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private fun testCache(
        fetcher: CoverFetcher?,
        maxBytes: Long = DEFAULT_COVER_CACHE_MAX_BYTES,
        ttlMillis: Long = DEFAULT_COVER_CACHE_TTL_MILLIS,
        failureCooldownMillis: Long = DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS,
        maxUnavailableEntries: Int = DEFAULT_MAX_UNAVAILABLE_CACHE_ENTRIES,
        maxConcurrentFetches: Int = DEFAULT_MAX_CONCURRENT_COVER_FETCHES,
        clock: () -> Long = System::currentTimeMillis,
        transcode: (ByteArray) -> ByteArray? = { it },
        dir: java.io.File = temp.newFolder(),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) = CoverCache(
        directory = dir,
        fetcher = fetcher,
        maxBytes = maxBytes,
        ttlMillis = ttlMillis,
        failureCooldownMillis = failureCooldownMillis,
        maxUnavailableEntries = maxUnavailableEntries,
        maxConcurrentFetches = maxConcurrentFetches,
        clock = clock,
        transcode = transcode,
        scope = scope,
    )

    @Test fun cacheHitUsesSha256KeyCleansStrayTmpAndRefreshesLastModified() = runBlocking {
        val dir = temp.newFolder("covers")
        val stray = dir.resolve("stray.1234.tmp").apply { writeText("partial") }
        val now = AtomicLong(1_000_000L)
        val fetches = AtomicInteger()
        val payload = "webp-bytes".toByteArray()
        val url = "https://example.com/a/cover.jpg"
        val cache = testCache(
            fetcher = { fetches.incrementAndGet(); CoverFetchResult.Bytes(payload) },
            clock = now::get,
            dir = dir,
        )

        assertNull(cache.peek(url))
        val first = assertIs<CoverCacheResult.Ready>(cache.get(url))
        assertEquals(coverCacheKey(url), first.file.name)
        assertEquals(64, first.file.name.length)
        assertTrue(first.file.name.all { it in '0'..'9' || it in 'a'..'f' })
        assertContentEquals(payload, first.file.readBytes())
        assertFalse(stray.exists())
        assertEquals(1, fetches.get())
        assertEquals(1_000_000L, Files.getLastModifiedTime(first.file.toPath()).toMillis())

        now.set(2_000_000L)
        val peeked = assertNotNull(cache.peek(url))
        assertEquals(first.file, peeked)
        assertEquals(2_000_000L, Files.getLastModifiedTime(peeked.toPath()).toMillis())

        now.set(3_000_000L)
        val second = assertIs<CoverCacheResult.Ready>(cache.get(url))
        assertEquals(first.file, second.file)
        assertEquals(1, fetches.get())
        assertEquals(3_000_000L, Files.getLastModifiedTime(second.file.toPath()).toMillis())
    }

    @Test fun lruEvictionHonorsByteCapAndTouchesLastModifiedOnHit() = runBlocking {
        val dir = temp.newFolder("covers")
        val now = AtomicLong(1_000_000L)
        val cache = testCache(
            fetcher = { url -> CoverFetchResult.Bytes(ByteArray(100) { url.last().code.toByte() }) },
            maxBytes = 250L,
            clock = now::get,
            dir = dir,
        )
        val urlA = "https://example.com/a"
        val urlB = "https://example.com/b"
        val urlC = "https://example.com/c"

        val fileA = assertIs<CoverCacheResult.Ready>(cache.get(urlA)).file
        now.addAndGet(1_000L)
        val fileB = assertIs<CoverCacheResult.Ready>(cache.get(urlB)).file
        assertTrue(fileA.exists() && fileB.exists())

        // Touch A so B becomes the least-recently-used entry.
        now.addAndGet(1_000L)
        assertNotNull(cache.peek(urlA))

        now.addAndGet(1_000L)
        val fileC = assertIs<CoverCacheResult.Ready>(cache.get(urlC)).file
        assertTrue(fileA.exists(), "Recently touched A should be retained")
        assertFalse(fileB.exists(), "Oldest untouched B should be evicted")
        assertTrue(fileC.exists(), "Newly written C should be retained")

        // Even if clock moves backward, the just-written entry is not evicted before existing entries.
        now.set(500_000L)
        val urlD = "https://example.com/d"
        val fileD = assertIs<CoverCacheResult.Ready>(cache.get(urlD)).file
        assertTrue(fileD.exists(), "Just-written entry should never be evicted while older entries can be removed")

        // An entry larger than maxBytes alone is evicted after clearing other entries.
        val oversized = testCache(
            fetcher = { CoverFetchResult.Bytes(ByteArray(300)) },
            maxBytes = 250L,
            clock = now::get,
            dir = dir,
        )
        assertEquals(CoverCacheResult.Failed, oversized.get("https://example.com/huge"))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun ttlExpiryDeletesExpiredEntriesOnPeekAndWrite() = runBlocking {
        val dir = temp.newFolder("covers")
        val now = AtomicLong(10_000_000L)
        val fetches = AtomicInteger()
        val ttl = 14L * 24 * 60 * 60 * 1000
        val cache = testCache(
            fetcher = { CoverFetchResult.Bytes("v${fetches.incrementAndGet()}".toByteArray()) },
            ttlMillis = ttl,
            clock = now::get,
            dir = dir,
        )
        val urlA = "https://example.com/a"
        val urlB = "https://example.com/b"

        val fileA = assertIs<CoverCacheResult.Ready>(cache.get(urlA)).file
        assertEquals("v1", fileA.readText())

        // Still fresh just before 14 days
        now.addAndGet(ttl - 1L)
        assertNotNull(cache.peek(urlA))

        // Expire A after another 14 days
        now.addAndGet(ttl)
        assertNull(cache.peek(urlA))
        assertFalse(fileA.exists())

        // Re-fetching succeeds cleanly
        val refreshed = assertIs<CoverCacheResult.Ready>(cache.get(urlA)).file
        assertEquals("v2", refreshed.readText())
        assertEquals(2, fetches.get())

        // Writing B also sweeps expired A
        now.addAndGet(ttl)
        assertIs<CoverCacheResult.Ready>(cache.get(urlB))
        assertFalse(refreshed.exists())
    }

    @Test fun concurrentRequestsCoalesceIntoOneFetchWithRefCountedCancellation() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val fetches = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<ByteArray>()
            val cache = testCache(
                fetcher = {
                    fetches.incrementAndGet()
                    started.complete(Unit)
                    CoverFetchResult.Bytes(gate.await())
                },
                scope = scope,
            )
            val url = "https://example.com/shared.jpg"

            val waiter1 = async { cache.get(url) }
            started.await()
            val waiter2 = async(start = CoroutineStart.UNDISPATCHED) { cache.get(url) }

            waiter1.cancel()
            assertTrue(runCatching { waiter1.await() }.exceptionOrNull() is CancellationException)

            val expected = "coalesced-image".toByteArray()
            gate.complete(expected)
            val result2 = assertIs<CoverCacheResult.Ready>(waiter2.await())
            assertContentEquals(expected, result2.file.readBytes())
            assertEquals(1, fetches.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun cancellingSoleWaiterCancelsFetchWithoutPoisoningCooldownOr404Cache() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val fetches = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val cache = testCache(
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
                scope = scope,
            )
            val url = "https://example.com/cancel-sole.jpg"

            val sole = async { cache.get(url) }
            started.await()
            sole.cancel()
            cancelled.await()

            // Immediate retry succeeds without waiting for transient cooldown
            val result = assertIs<CoverCacheResult.Ready>(cache.get(url))
            assertEquals("recovered", result.file.readText())
            assertEquals(2, fetches.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun abnormalJobExitsCleanUpInFlightWithoutDeadlockingWaiters() = runBlocking {
        // 1. Fetcher throws a stray CancellationException while the cache job itself is active
        val now = AtomicLong(1_000_000L)
        val attempts = AtomicInteger()
        val strayCache = testCache(
            fetcher = {
                if (attempts.incrementAndGet() == 1) throw CancellationException("stray fetcher cancel")
                CoverFetchResult.Bytes("recovered".toByteArray())
            },
            failureCooldownMillis = 15_000L,
            clock = now::get,
        )
        val strayUrl = "https://example.com/stray.jpg"
        assertEquals(CoverCacheResult.Failed, withTimeout(5_000) { strayCache.get(strayUrl) })
        now.addAndGet(15_000L)
        val recovered = assertIs<CoverCacheResult.Ready>(withTimeout(5_000) { strayCache.get(strayUrl) })
        assertEquals("recovered", recovered.file.readText())
        assertEquals(2, attempts.get())

        // 2. External scope cancellation during an in-flight fetch (and on an already-cancelled scope)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val started = CompletableDeferred<Unit>()
        val scopedCache = testCache(
            fetcher = {
                started.complete(Unit)
                CompletableDeferred<CoverFetchResult>().await()
            },
            scope = scope,
        )
        val waiter = async { scopedCache.get("https://example.com/scoped.jpg") }
        started.await()
        scope.cancel()
        assertFailsWith<CancellationException> { withTimeout(5_000) { waiter.await() } }
        assertFailsWith<CancellationException> { withTimeout(5_000) { scopedCache.get("https://example.com/after-cancel.jpg") } }

        // 3. Non-Exception Error (e.g. OOM/AssertionError) during transcode cleans up inFlight and propagates
        val transcodeAttempts = AtomicInteger()
        val errorCache = testCache(
            fetcher = { CoverFetchResult.Bytes("raw".toByteArray()) },
            transcode = { bytes ->
                if (transcodeAttempts.incrementAndGet() == 1) throw AssertionError("simulated error")
                bytes
            },
        )
        val errorUrl = "https://example.com/error.jpg"
        assertFailsWith<AssertionError> { withTimeout(5_000) { errorCache.get(errorUrl) } }
        val retried = assertIs<CoverCacheResult.Ready>(withTimeout(5_000) { errorCache.get(errorUrl) })
        assertEquals("raw", retried.file.readText())
        assertEquals(2, transcodeAttempts.get())
    }

    @Test fun sessionUnavailableCacheIsBoundedAndSkipsRefetching() = runBlocking {
        val fetches = AtomicInteger()
        val cache = testCache(
            fetcher = { fetches.incrementAndGet(); CoverFetchResult.Unavailable },
            maxUnavailableEntries = 2,
        )
        assertEquals(CoverCacheResult.Unavailable, cache.get("https://example.com/1"))
        assertEquals(CoverCacheResult.Unavailable, cache.get("https://example.com/1"))
        assertEquals(1, fetches.get())

        assertEquals(CoverCacheResult.Unavailable, cache.get("https://example.com/2"))
        assertEquals(CoverCacheResult.Unavailable, cache.get("https://example.com/3"))
        assertEquals(3, fetches.get())

        // Entry 1 was evicted by maxUnavailableEntries = 2, so it fetches again
        assertEquals(CoverCacheResult.Unavailable, cache.get("https://example.com/1"))
        assertEquals(4, fetches.get())
    }

    @Test fun invalidImageTranscodeClassifiesAsUnavailableAndCachesForSession() = runBlocking {
        val fetches = AtomicInteger()
        val cache = testCache(
            fetcher = { fetches.incrementAndGet(); CoverFetchResult.Bytes("not-an-image".toByteArray()) },
            transcode = { null },
        )
        val url = "https://example.com/bad.jpg"
        assertEquals(CoverCacheResult.Unavailable, cache.get(url))
        assertEquals(CoverCacheResult.Unavailable, cache.get(url))
        assertEquals(1, fetches.get())
    }

    @Test fun transientFailureRespectsCooldownThenRetriesCleanly() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val fetches = AtomicInteger()
        val cache = testCache(
            fetcher = {
                if (fetches.incrementAndGet() == 1) CoverFetchResult.Failed
                else CoverFetchResult.Bytes("ok".toByteArray())
            },
            failureCooldownMillis = 15_000L,
            clock = now::get,
        )
        val url = "https://example.com/flaky.jpg"

        assertEquals(CoverCacheResult.Failed, cache.get(url))
        assertEquals(1, fetches.get())

        // Still within 15s cooldown -> no second fetch
        now.addAndGet(14_999L)
        assertEquals(CoverCacheResult.Failed, cache.get(url))
        assertEquals(1, fetches.get())

        // Past 15s cooldown -> retries and succeeds
        now.addAndGet(1L)
        val ready = assertIs<CoverCacheResult.Ready>(cache.get(url))
        assertEquals("ok", ready.file.readText())
        assertEquals(2, fetches.get())
    }

    @Test fun disabledFetcherMakesZeroNetworkCallsButPeekStillReadsLocalFiles() = runBlocking {
        val dir = temp.newFolder("covers")
        val now = AtomicLong(1_000_000L)
        val cachedUrl = "https://example.com/already-cached.jpg"
        val missingUrl = "https://example.com/missing.jpg"
        val existing = dir.resolve(coverCacheKey(cachedUrl)).apply {
            writeBytes("existing-webp".toByteArray())
        }
        Files.setLastModifiedTime(existing.toPath(), FileTime.fromMillis(now.get()))

        val cache = testCache(fetcher = null, clock = now::get, dir = dir)
        assertFalse(cache.isFetchingEnabled)
        assertNull(cache.peek(missingUrl))
        assertEquals(CoverCacheResult.Disabled, cache.get(missingUrl))
        assertEquals(existing, cache.peek(cachedUrl))
        assertEquals(CoverCacheResult.Ready(existing), cache.get(cachedUrl))
    }

    @Test fun concurrencyCapLimitsSimultaneousFetchesAndCancelsQueuedWaitersCleanly(): Unit = runBlocking {
        assertFailsWith<IllegalArgumentException> { testCache(fetcher = null, maxConcurrentFetches = 0) }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val active = AtomicInteger()
            val peakActive = AtomicInteger()
            val startedFirstTwo = CompletableDeferred<Unit>()
            val releaseFirstTwo = CompletableDeferred<Unit>()
            val startedUrls = java.util.Collections.synchronizedSet(mutableSetOf<String>())
            val cache = testCache(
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
                scope = scope,
            )

            val r1 = async(Dispatchers.IO) { cache.get("https://example.com/1") }
            val r2 = async(Dispatchers.IO) { cache.get("https://example.com/2") }
            withTimeout(5_000) { startedFirstTwo.await() }

            val r3 = async(Dispatchers.IO) { cache.get("https://example.com/3") }
            val r4 = async(Dispatchers.IO) { cache.get("https://example.com/4") }

            // Give r3 and r4 a moment to queue on the semaphore; peak concurrency must stay at 2
            kotlinx.coroutines.delay(50)
            assertEquals(2, peakActive.get())
            assertFalse("https://example.com/3" in startedUrls)
            assertFalse("https://example.com/4" in startedUrls)

            // Cancel queued r3 before releasing permits -> fetcher must never be called for /3
            r3.cancel()
            assertTrue(runCatching { r3.await() }.exceptionOrNull() is CancellationException)

            releaseFirstTwo.complete(Unit)
            assertEquals("https://example.com/1", assertIs<CoverCacheResult.Ready>(withTimeout(5_000) { r1.await() }).file.readText())
            assertEquals("https://example.com/2", assertIs<CoverCacheResult.Ready>(withTimeout(5_000) { r2.await() }).file.readText())
            assertEquals("https://example.com/4", assertIs<CoverCacheResult.Ready>(withTimeout(5_000) { r4.await() }).file.readText())
            assertEquals(2, peakActive.get())
            assertFalse("https://example.com/3" in startedUrls)

            // Cancelled /3 can still be fetched immediately without cooldown
            val retried3 = assertIs<CoverCacheResult.Ready>(withTimeout(5_000) { cache.get("https://example.com/3") })
            assertEquals("https://example.com/3", retried3.file.readText())
        } finally {
            scope.cancel()
        }
    }
}
